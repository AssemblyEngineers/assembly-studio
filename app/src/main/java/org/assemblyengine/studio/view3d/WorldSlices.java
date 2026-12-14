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

/// A CPU underlay from the same world meshes already available to 3D. No tile is requested. Looking
/// down shows the highest exposed upward face at or below the cut. Looking north shows the nearest
/// exposed south face at or behind the cut. Only rectangular plane-parallel faces provide block
/// footprints. We cannot infer solid interiors or recover faces omitted at low detail.
final class WorldSlices implements AutoCloseable {
  record Cut(Mode mode, int at, int neutral) {}

  private final SceneSource source;
  private final Consumer<List<WorldPatch>> painted;
  private final Consumer<Throwable> failed;
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("studio-slice-world").factory());
  private volatile Cut wanted;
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
    source.onChange(this::changed);
  }

  private boolean held;
  private boolean published;

  // One running projection and one replaceable request, even during a burst of tile arrivals.
  void show(Cut cut) {
    boolean clear;
    synchronized (this) {
      if (closed || (!held && Objects.equals(wanted, cut))) return;
      clear = !Objects.equals(wanted, cut);
      if (clear) published = false;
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
  private Cut cachedCut;
  private String cachedAtlas;
  private IdentityHashMap<TileMesh, WorldPatch> cache = new IdentityHashMap<>();

  private void drain() {
    Cut cut = null;
    try {
      while (true) {
        final Cut current;
        synchronized (this) {
          if (!dirty || closed) return;
          dirty = false;
          cut = current = wanted;
        }
        if (cut == null) {
          cache.clear();
          cachedCut = null;
          continue;
        }
        var meshes = source.meshes();
        var atlas = meshes.isEmpty() ? null : source.atlas();
        String fingerprint = atlas == null ? null : atlas.fingerprint();
        boolean same = cut == cachedCut && Objects.equals(fingerprint, cachedAtlas);
        if (same && meshes.size() == cache.size() && meshes.stream().allMatch(cache::containsKey))
          continue;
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
          var patch =
              cache.containsKey(mesh)
                  ? cache.get(mesh)
                  : project(mesh, atlas, cut, () -> wanted != current);
          next.put(mesh, patch);
          if (patch != null) patches.add(patch);
        }
        cache = next;
        if (wanted == cut) publish(cut, patches);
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

  private void publish(Cut cut, List<WorldPatch> patches) {
    SwingUtilities.invokeLater(() -> {
      synchronized (this) {
        if (closed || wanted != cut || held) return;
        published = true;
      }
      painted.accept(patches);
    });
  }

  private void report(Cut cut, Throwable failure) {
    SwingUtilities.invokeLater(() -> {
      synchronized (this) {
        if (closed || wanted != cut || held) return;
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
  }

  static WorldPatch project(TileMesh mesh, TextureAtlas atlas, Cut cut, BooleanSupplier canceled) {
    var bounds = mesh.bounds();
    boolean top = cut.mode() == Mode.PLAN;
    if (top ? bounds.minY() > (long) cut.at() + 1 : bounds.oz() > (long) cut.at() + 1) return null;
    int side = TilePlan.TILE_BLOCKS;
    int height = top ? side : bounds.maxY() - bounds.minY();
    if (height <= 0) return null;
    var v = mesh.vertices();
    int stride = TileMesh.VERTEX_BYTES;
    int axis = top ? 2 : 4;
    int vertical = top ? 4 : 2;
    // Coordinates increase down a Top image and up a Side image.
    int origin = top ? 0 : bounds.maxY() * VertexLayout.UNITS;
    long cutUnits = ((long) cut.at() + 1 - (top ? 0 : bounds.oz())) * VertexLayout.UNITS;
    BufferedImage image = null;
    int[] depths = null;
    int[] pixels = null;
    int[] translucentDepths = null;
    int[] translucentPixels = null;
    int[] xs = new int[4], rows = new int[4];
    for (int q = 0; q < mesh.quadCount(); q++) {
      if ((q & 255) == 0 && canceled.getAsBoolean()) return null;
      int offset = v.position() + q * stride * 4;
      int depth = v.getShort(offset + axis);
      if (depth > cutUnits) continue;
      int u = 0, t = 0;
      boolean plane = true;
      for (int k = 0; k < 4; k++) {
        int i = offset + k * stride;
        if (v.getShort(i + axis) != depth) {
          plane = false;
          break;
        }
        xs[k] = v.getShort(i);
        rows[k] = top ? v.getShort(i + vertical) : origin - v.getShort(i + vertical);
        u += Short.toUnsignedInt(v.getShort(i + 6));
        t += Short.toUnsignedInt(v.getShort(i + 8));
      }
      if (!plane) continue;
      long area = 0;
      int left = xs[0], right = left, first = rows[0], last = first;
      boolean rectangle = true;
      for (int k = 0; k < 4; k++) {
        int n = (k + 1) % 4;
        if (xs[k] != xs[n] && rows[k] != rows[n]) {
          rectangle = false;
          break;
        }
        area += (long) xs[k] * rows[n] - (long) rows[k] * xs[n];
        left = Math.min(left, xs[k]);
        right = Math.max(right, xs[k]);
        first = Math.min(first, rows[k]);
        last = Math.max(last, rows[k]);
      }
      if (!rectangle || area >= 0) continue;
      int x0 = Math.max(0, Math.floorDiv(left, VertexLayout.UNITS));
      int x1 = Math.min(side, Math.ceilDiv(right, VertexLayout.UNITS));
      int y0 = Math.max(0, Math.floorDiv(first, VertexLayout.UNITS));
      int y1 = Math.min(height, Math.ceilDiv(last, VertexLayout.UNITS));
      if (x0 >= x1 || y0 >= y1) continue;
      int rgb = color(v, offset, atlas, u, t, cut.neutral());
      if (rgb == 0) continue;
      if (image == null) {
        image = new BufferedImage(side, height, BufferedImage.TYPE_INT_ARGB);
        pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        depths = new int[side * height];
        Arrays.fill(depths, Integer.MIN_VALUE);
      }
      boolean translucent =
          (Short.toUnsignedInt(v.getShort(offset + 10)) & VertexLayout.FLAG_TRANSLUCENT) != 0;
      if (translucent && translucentDepths == null) {
        translucentDepths = new int[side * height];
        translucentPixels = new int[side * height];
        Arrays.fill(translucentDepths, Integer.MIN_VALUE);
      }
      for (int y = y0; y < y1; y++) {
        for (int x = x0; x < x1; x++) {
          int pixel = y * side + x;
          if (translucent) {
            if (depth >= translucentDepths[pixel]) {
              translucentDepths[pixel] = depth;
              translucentPixels[pixel] = rgb;
            }
          } else if (depth >= depths[pixel]) {
            depths[pixel] = depth;
            pixels[pixel] = rgb;
          }
        }
      }
    }
    if (translucentDepths != null) {
      for (int i = 0; i < depths.length; i++) {
        if (translucentDepths[i] != Integer.MIN_VALUE && translucentDepths[i] >= depths[i]) {
          pixels[i] = over(translucentPixels[i], pixels[i]);
          depths[i] = translucentDepths[i];
        }
      }
    }
    if (top && depths != null)
      for (int i = 0; i < depths.length; i++)
        if (depths[i] != Integer.MIN_VALUE)
          depths[i] = Math.round((float) depths[i] / VertexLayout.UNITS);
    return image == null
        ? null
        : new WorldPatch(
            bounds.ox(), top ? bounds.oz() : bounds.maxY() - 1, image, top ? depths : null);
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

  private static int color(ByteBuffer v, int i, TextureAtlas atlas, int u, int t, int neutral) {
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
