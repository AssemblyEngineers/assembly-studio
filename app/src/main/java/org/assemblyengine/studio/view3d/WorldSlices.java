package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.WorldPatch;
import org.jspecify.annotations.Nullable;

/// A CPU underlay from the same world meshes already available to 3D. No tile is requested. Looking
/// down shows the highest exposed upward face at or below the cut. Looking north shows the nearest
/// exposed south face at or behind the cut. Only rectangular plane-parallel faces provide block
/// footprints. We cannot infer solid interiors or recover faces omitted at low detail.
final class WorldSlices implements AutoCloseable {
  record Cut(Mode mode, int at, int neutral) {}

  private final SceneSource source;
  private final Consumer<List<WorldPatch>> painted;
  private final Consumer<Throwable> failed;
  // The one instance given to the source, so close can take it back.
  private final Runnable sourceChanged = this::changed;
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("studio-slice-world").factory());
  private volatile @Nullable Cut wanted;
  private boolean queued;
  private boolean dirty;
  private boolean closed;

  WorldSlices(SceneSource source, Consumer<List<WorldPatch>> painted) {
    this(source, painted, ignored -> {});
  }

  WorldSlices(SceneSource source, Consumer<List<WorldPatch>> painted, Consumer<Throwable> failed) {
    this.source = source;
    this.painted = painted;
    this.failed = failed;
    source.onChange(sourceChanged);
  }

  private boolean held;
  private boolean published;
  // Set when the current cut's failure has been reported, so a waiting caller stops waiting.
  private boolean reported;

  // One running projection and one replaceable request, even during a burst of tile arrivals.
  void show(@Nullable Cut cut) {
    boolean clear;
    synchronized (this) {
      if (closed || (!held && Objects.equals(wanted, cut))) return;
      clear = !Objects.equals(wanted, cut);
      if (clear) {
        published = false;
        reported = false;
      }
      held = false;
      wanted = cut;
      schedule();
    }
    if (clear) painted.accept(List.of());
  }

  // Keep the published images, but reject a background answer made before the compile began.
  void hold(Cut cut) {
    synchronized (this) {
      if (Objects.equals(wanted, cut) && published) {
        held = true;
        return;
      }
    }
    show(cut);
  }

  void retry() {
    changed();
  }

  /// Whether the images on screen answer the present cut: nothing is asked for, or the cut's images
  /// (or its failure) have been delivered and no newer projection is queued. A capture asks this so
  /// it does not photograph a Top or Side view before its terrain arrives.
  synchronized boolean settled() {
    if (wanted == null || held) return true;
    return (published || reported) && !queued && !dirty;
  }

  private synchronized void changed() {
    if (!closed && !held && wanted != null) schedule();
  }

  private void schedule() {
    dirty = true;
    if (!queued) {
      queued = true;
      try {
        worker.execute(this::drain);
      } catch (java.util.concurrent.RejectedExecutionException refused) {
        queued = false;
        dirty = false;
        report(wanted, refused);
      }
    }
  }

  // Worker-owned. Keep at most the world meshes in the latest view and results for just one cut.
  private @Nullable Cut cachedCut;
  private @Nullable String cachedAtlas;
  private IdentityHashMap<TileMesh, WorldPatch> cache = new IdentityHashMap<>();

  private void drain() {
    Cut cut = null;
    try {
      while (true) {
        synchronized (this) {
          if (!dirty || closed) return;
          dirty = false;
          cut = wanted;
        }
        if (cut == null) {
          cache.clear();
          cachedCut = null;
        } else {
          projectCut(cut);
        }
      }
    } catch (Throwable failure) {
      cache.clear();
      cachedCut = null;
      report(cut, failure);
      if (failure instanceof Error fatal) throw fatal;
    } finally {
      synchronized (this) {
        queued = false;
        if (closed) cache.clear();
        else if (dirty) schedule();
      }
    }
  }

  private void projectCut(Cut cut) {
    var meshes = source.meshes();
    var atlas = meshes.isEmpty() ? null : source.atlas();
    String fingerprint = atlas == null ? null : atlas.fingerprint();
    // The cache follows the request instance, including when its coordinates match a prior cut.
    boolean same = cut == cachedCut && Objects.equals(fingerprint, cachedAtlas);
    if (same && meshes.size() == cache.size() && meshes.stream().allMatch(cache::containsKey))
      return;
    if (!same) cache.clear();
    cachedCut = cut;
    cachedAtlas = fingerprint;
    if (cut.mode() == Mode.ELEVATION) {
      meshes = new ArrayList<>(meshes);
      meshes.sort(Comparator.comparingInt(m -> m.bounds().oz()));
    }
    var next = new IdentityHashMap<TileMesh, WorldPatch>();
    var patches = new ArrayList<WorldPatch>();
    for (var mesh : meshes) {
      if (wanted != cut) break;
      // A cached null means this mesh was projected and has no visible footprint.
      var patch =
          cache.containsKey(mesh)
              ? cache.get(mesh)
              : project(mesh, atlas, cut, () -> wanted != cut);
      next.put(mesh, patch);
      if (patch != null) patches.add(patch);
    }
    cache = next;
    if (wanted == cut) publish(cut, patches);
  }

  private void publish(Cut cut, List<WorldPatch> patches) {
    SwingUtilities.invokeLater(() -> {
      synchronized (this) {
        if (closed || wanted != cut || held) return;
        published = true;
      }
      painted.accept(patches);
    });
  }

  private void report(@Nullable Cut cut, Throwable failure) {
    SwingUtilities.invokeLater(() -> {
      synchronized (this) {
        if (closed || wanted != cut || held) return;
        reported = true;
      }
      failed.accept(failure);
    });
  }

  @Override
  public synchronized void close() {
    closed = true;
    wanted = null;
    if (!queued) cache.clear();
    worker.shutdown();
    // A change already under way on the publishing thread still finds the slices closed.
    source.removeChangeListener(sourceChanged);
  }

  static @Nullable WorldPatch project(
      TileMesh mesh, @Nullable TextureAtlas atlas, Cut cut, BooleanSupplier canceled) {
    var bounds = mesh.bounds();
    boolean top = cut.mode() == Mode.PLAN;
    if (top ? bounds.minY() > (long) cut.at() + 1 : bounds.oz() > (long) cut.at() + 1) return null;
    int height = top ? TilePlan.TILE_BLOCKS : bounds.maxY() - bounds.minY();
    if (height <= 0) return null;

    var plane =
        new SlicePlane(
            top,
            top ? 0 : bounds.maxY() * VertexLayout.UNITS,
            ((long) cut.at() + 1 - (top ? 0 : bounds.oz())) * VertexLayout.UNITS);
    var vertices = mesh.vertices();
    var footprint = new QuadFootprint();
    SliceRaster raster = null;
    for (int q = 0; q < mesh.quadCount(); q++) {
      if ((q & 255) == 0 && canceled.getAsBoolean()) return null;
      int offset = vertices.position() + q * TileMesh.VERTEX_BYTES * 4;
      if (!footprint.read(vertices, offset, plane) || !footprint.clip(height)) continue;
      int argb = color(vertices, offset, atlas, footprint.u, footprint.v, cut.neutral());
      if (argb == 0) continue;
      if (raster == null) raster = new SliceRaster(height);
      boolean translucent =
          (Short.toUnsignedInt(vertices.getShort(offset + 10)) & VertexLayout.FLAG_TRANSLUCENT)
              != 0;
      raster.paint(footprint, argb, translucent);
    }
    return raster == null ? null : raster.finish(bounds, top);
  }

  private record SlicePlane(boolean top, int origin, long cutUnits) {
    int depthAxis() {
      return top ? 2 : 4;
    }

    int row(ByteBuffer vertices, int offset) {
      // World Z increases down a Top image, and world Y increases up a Side image.
      return top ? vertices.getShort(offset + 4) : origin - vertices.getShort(offset + 2);
    }
  }

  /// Reused for every quad. Its clipped rectangle is valid only after both read and clip succeed.
  private static final class QuadFootprint {
    private final int[] xs = new int[4], rows = new int[4];
    private int depth, u, v;
    private int x0, x1, y0, y1;

    boolean read(ByteBuffer vertices, int offset, SlicePlane plane) {
      int axis = plane.depthAxis();
      depth = vertices.getShort(offset + axis);
      if (depth > plane.cutUnits()) return false;
      u = v = 0;
      for (int k = 0; k < 4; k++) {
        int at = offset + k * TileMesh.VERTEX_BYTES;
        if (vertices.getShort(at + axis) != depth) return false;
        xs[k] = vertices.getShort(at);
        rows[k] = plane.row(vertices, at);
        u += Short.toUnsignedInt(vertices.getShort(at + 6));
        v += Short.toUnsignedInt(vertices.getShort(at + 8));
      }
      return true;
    }

    boolean clip(int height) {
      long area = 0;
      int left = xs[0], right = left, first = rows[0], last = first;
      for (int k = 0; k < 4; k++) {
        int next = (k + 1) % 4;
        if (xs[k] != xs[next] && rows[k] != rows[next]) return false;
        area += (long) xs[k] * rows[next] - (long) rows[k] * xs[next];
        left = Math.min(left, xs[k]);
        right = Math.max(right, xs[k]);
        first = Math.min(first, rows[k]);
        last = Math.max(last, rows[k]);
      }
      // Only the visible winding of a nondegenerate rectangle contributes to a slice.
      if (area >= 0) return false;
      x0 = Math.max(0, Math.floorDiv(left, VertexLayout.UNITS));
      x1 = Math.min(TilePlan.TILE_BLOCKS, Math.ceilDiv(right, VertexLayout.UNITS));
      y0 = Math.max(0, Math.floorDiv(first, VertexLayout.UNITS));
      y1 = Math.min(height, Math.ceilDiv(last, VertexLayout.UNITS));
      return x0 < x1 && y0 < y1;
    }
  }

  /// Tracks the nearest face separately for opaque and translucent pixels. Equal depths keep the
  /// later quad in mesh order. Only the nearest translucent face can blend over the opaque layer.
  private static final class SliceRaster {
    private final BufferedImage image;
    private final DepthLayer opaque;
    private @Nullable DepthLayer translucent;

    SliceRaster(int height) {
      image = new BufferedImage(TilePlan.TILE_BLOCKS, height, BufferedImage.TYPE_INT_ARGB);
      opaque = new DepthLayer(((DataBufferInt) image.getRaster().getDataBuffer()).getData());
    }

    void paint(QuadFootprint face, int argb, boolean translucentFace) {
      if (translucentFace && translucent == null)
        translucent = new DepthLayer(new int[opaque.depths.length]);
      var layer = opaque;
      if (translucentFace) layer = Objects.requireNonNull(translucent);
      for (int y = face.y0; y < face.y1; y++) {
        for (int x = face.x0; x < face.x1; x++) {
          int pixel = y * TilePlan.TILE_BLOCKS + x;
          if (face.depth >= layer.depths[pixel]) {
            layer.depths[pixel] = face.depth;
            layer.pixels[pixel] = argb;
          }
        }
      }
    }

    WorldPatch finish(Bounds bounds, boolean top) {
      if (translucent != null) blendTranslucent();
      if (top) {
        // Top patches use block levels to compare depth across tiles.
        for (int i = 0; i < opaque.depths.length; i++)
          if (opaque.depths[i] != Integer.MIN_VALUE)
            opaque.depths[i] = Math.round((float) opaque.depths[i] / VertexLayout.UNITS);
      }
      return new WorldPatch(
          bounds.ox(), top ? bounds.oz() : bounds.maxY() - 1, image, top ? opaque.depths : null);
    }

    private void blendTranslucent() {
      // finish blends only when a translucent face made the layer.
      var above = Objects.requireNonNull(translucent);
      for (int i = 0; i < opaque.depths.length; i++) {
        int depth = above.depths[i];
        if (depth != Integer.MIN_VALUE && depth >= opaque.depths[i]) {
          opaque.pixels[i] = over(above.pixels[i], opaque.pixels[i]);
          opaque.depths[i] = depth;
        }
      }
    }
  }

  private static final class DepthLayer {
    private final int[] pixels, depths;

    DepthLayer(int[] pixels) {
      this.pixels = pixels;
      depths = new int[pixels.length];
      Arrays.fill(depths, Integer.MIN_VALUE);
    }
  }

  private static int over(int front, int back) {
    int a = front >>> 24, b = back >>> 24;
    int out = a + (b * (255 - a) + 127) / 255;
    if (out == 0) return 0;
    int result = out << 24;
    for (int shift = 0; shift <= 16; shift += 8) {
      int f = (front >>> shift) & 255, d = (back >>> shift) & 255;
      int channel = (f * a * 255 + d * b * (255 - a) + out * 127) / (out * 255);
      result |= channel << shift;
    }
    return result;
  }

  private static int color(
      ByteBuffer v, int i, @Nullable TextureAtlas atlas, int u, int t, int neutral) {
    int flags = Short.toUnsignedInt(v.getShort(i + 10));
    int r = Byte.toUnsignedInt(v.get(i + 12)),
        g = Byte.toUnsignedInt(v.get(i + 13)),
        b = Byte.toUnsignedInt(v.get(i + 14));
    int alpha = (flags & VertexLayout.FLAG_TRANSLUCENT) != 0 ? 160 : 255;
    // The floor under a tile is no face of the world.
    if (VertexLayout.isBackstop(v, i)) return 0;
    if ((flags & TileMesh.UNTEXTURED) != 0) {
      if (r == 255 && g == 0 && b == 255) return neutral;
    } else if (atlas != null) {
      int x = (int) ((long) u * atlas.width() / (4L * 65536));
      int y = (int) ((long) t * atlas.height() / (4L * 65536));
      var rgba = atlas.rgba();
      int pixel = rgba.position() + (y * atlas.width() + x) * 4;
      int textureAlpha = Byte.toUnsignedInt(rgba.get(pixel + 3));
      if (textureAlpha == 0 || ((flags & VertexLayout.FLAG_TRANSLUCENT) == 0 && textureAlpha < 128))
        return 0;
      if ((flags & VertexLayout.FLAG_TRANSLUCENT) != 0) alpha = textureAlpha;
      r = r * Byte.toUnsignedInt(rgba.get(pixel)) / 255;
      g = g * Byte.toUnsignedInt(rgba.get(pixel + 1)) / 255;
      b = b * Byte.toUnsignedInt(rgba.get(pixel + 2)) / 255;
    } else return neutral;
    return (alpha << 24) | (r << 16) | (g << 8) | b;
  }
}
