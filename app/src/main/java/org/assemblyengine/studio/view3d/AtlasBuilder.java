package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

/// The texture atlas of one asset archive, filled in as tiles name textures.
///
/// The grid is sized once, from the number of textures the archive holds and the largest block
/// texture in it, so a texture's place never changes and a mesh built early stays right when later
/// tiles add more. Slot 0 is a white pixel block that flat-color quads sample, and slot 1 is the
/// contract's fallback `FF00FF`, which a texture the archive lacks or a build cannot read gets.
/// Every other slot is taken in the order tiles first name a texture.
///
/// Textures are read from `assets/<namespace>/textures/<path>.png`. Only the first frame is used,
/// which is the top square of a texture taller than it is wide, and it is resampled to the cell
/// size by nearest pixel. Use the fallback for an entry over the size limit, an interlaced PNG, or
/// a first frame over 4,194,304 pixels.
///
/// The pixels live in one direct buffer made when the atlas is, at the size the grid needs, and
/// every [#atlas] shares it, so a texture added later costs the writing of its own cell and no copy
/// of the atlas. A published [TextureAtlas] says which rows are final, so the renderer sends only
/// the rows a new texture touched.
///
/// ZIP reads and decoding do not hold the publication lock. Only committed pixels are published.
final class AtlasBuilder {
  static final int WHITE = 0;
  static final int MISSING = 1;

  /// The bits of a pixel that are its red, green and blue, eight each, under its alpha. Read as a
  /// color they are white, which leaves a texture it is multiplied by as it is: the tint of a quad
  /// that has none, and the mean of a texture that was not read.
  static final int RGB = (1 << 24) - 1;

  // One channel of a pixel.
  private static final int CHANNEL = (1 << 8) - 1;

  /// The name of the atlas of a tile built with no archive.
  static final String NO_ARCHIVE = "none";

  // The slot a flat atlas gives every texture, the first one a tile would otherwise take.
  private static final int FLAT = 2;

  // Fallback texture alpha keeps water translucent while passing the opaque-face cutoff.
  private static final int FLAT_ALPHA = 160 << 24;

  /// The archive's own bound on one entry.
  private static final int MAX_ENTRY_BYTES = 64 * 1024 * 1024;

  private static final int MAX_FIRST_FRAME_PIXELS = 4_194_304;
  private static final int MAX_IMAGE_PIXELS = 16_777_216;
  private static final int MIN_CELL = 16;
  private static final int MAX_CELL = 64;
  private static final int MAX_SIDE = 4096;
  private static final Pattern TEXTURE = Pattern.compile("assets/([^/]*)/textures/(.+)\\.png");
  private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};

  /// Where a texture is in the atlas and the rows and columns of the grid.
  record Cell(int column, int row) {}

  private static final AtomicLong BUILT = new AtomicLong();

  private final String fingerprint;
  // Names this builder's pixels. Two builders of one archive place its textures in the order each
  // is asked, so what a renderer holds of one is no part of the other's, however many each has.
  private final String lineage;
  private final Optional<Path> archive;
  private final Optional<Integer> flat;
  private final int cell;
  private final int grid;
  private final ByteBuffer pixels;
  private final Map<String, Integer> slots = new HashMap<>();
  // The slots whose texture has a pixel that is see-through.
  private final BitSet clear = new BitSet();
  // The mean color of each slot's pixels that are not see-through, as RGB.
  private final Map<Integer, Integer> means = new HashMap<>();
  private int next = 2;
  private int missing;
  private volatile @Nullable TextureAtlas published;
  private @Nullable BlockMeshes blocks;
  private int publishedSlots;

  /// An atlas for the archive at `archive`, or for none, whose textures are all the fallback.
  ///
  /// @throws IOException if the archive cannot be read as a zip file
  AtlasBuilder(String fingerprint, Optional<Path> archive) throws IOException {
    this(fingerprint, archive, Optional.empty());
  }

  /// An atlas of a tile built with an archive that is not at hand, where every texture is one flat
  /// color, so the quads show their shape and light and not the fallback magenta.
  ///
  /// @param color the color of every texture, as opaque RGB
  static AtlasBuilder flat(String fingerprint, int color) {
    try {
      return new AtlasBuilder(fingerprint, Optional.empty(), Optional.of(color));
    } catch (IOException impossible) {
      // With no archive there is nothing to read.
      throw new IllegalStateException(impossible);
    }
  }

  private AtlasBuilder(String fingerprint, Optional<Path> archive, Optional<Integer> flat)
      throws IOException {
    this.fingerprint = fingerprint;
    this.lineage = fingerprint + "@" + BUILT.incrementAndGet();
    this.archive = archive;
    this.flat = flat;
    int count = 0;
    int widest = 0;
    if (archive.isPresent()) {
      SceneTile.requireRegularFile(archive.get());
      try (var zip = new ZipFile(archive.get().toFile())) {
        for (var entries = zip.entries(); entries.hasMoreElements(); ) {
          if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException();
          ZipEntry entry = entries.nextElement();
          Matcher match = TEXTURE.matcher(entry.getName());
          if (entry.isDirectory() || !match.matches()) continue;
          count++;
          if (match.group(2).startsWith("block/")) widest = Math.max(widest, width(zip, entry));
        }
      }
    }
    this.grid = (int) Math.ceil(Math.sqrt(count + 2));
    int size = Math.max(MIN_CELL, Math.min(MAX_CELL, widest));
    while (size > 1 && grid * size > MAX_SIDE) size /= 2;
    this.cell = size;
    this.pixels =
        ByteBuffer.allocateDirect(grid * cell * grid * cell * 4).order(ByteOrder.LITTLE_ENDIAN);
    fill(WHITE, 0xFFFFFFFF);
    fill(MISSING, 0xFFFF00FF);
    if (flat.isPresent()) fill(FLAT, FLAT_ALPHA | flat.get());
    publish();
  }

  /// The archive's fingerprint, which tiles and replies name and every builder of the archive
  /// shares. The published [TextureAtlas] is named apart for each builder.
  String fingerprint() {
    return fingerprint;
  }

  int cell() {
    return cell;
  }

  int side() {
    return grid * cell;
  }

  /// Builds blocks from the models of this atlas's archive, with this atlas's textures. The same
  /// object for as long as the atlas lives. An atlas of no archive has no models.
  synchronized BlockMeshes blocks() {
    if (blocks == null) blocks = new BlockMeshes(this, archive);
    return blocks;
  }

  /// The textures that were named and are not in the archive or could not be read.
  synchronized int missing() {
    return missing;
  }

  /// The slot of each texture text, which are `namespace:path`. A texture not placed yet is read
  /// from the archive now.
  int[] slots(List<String> names) {
    int[] result = new int[names.size()];
    if (flat.isPresent()) {
      Arrays.fill(result, FLAT);
      return result;
    }
    List<String> fresh = new ArrayList<>();
    synchronized (this) {
      for (String name : names) if (!slots.containsKey(name)) fresh.add(name);
    }
    if (!fresh.isEmpty()) {
      try (var zip = archive.isPresent() ? openArchive() : null) {
        for (String name : fresh) {
          if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException();
          // Decoded and resampled before the monitor is taken, which only claims a slot and
          // copies a cell's worth of pixels.
          var pixels = resample(texture(zip, name));
          synchronized (this) {
            if (!slots.containsKey(name)) place(name, pixels);
          }
        }
      } catch (IOException unreadable) {
        synchronized (this) {
          for (String name : fresh) if (!slots.containsKey(name)) slots.put(name, missed());
        }
      }
    }
    synchronized (this) {
      publish();
      // Every name has a slot by now: placed before, placed above or marked missing.
      for (int i = 0; i < result.length; i++)
        result[i] = Objects.requireNonNull(slots.get(names.get(i)));
    }
    return result;
  }

  /// Whether a face with the texture of a slot hides what is behind it: no pixel of the texture is
  /// see-through, which is the contract's rule for a face that hides one beside it. Stone does and
  /// leaves do not. A texture that was not read counts as one that does.
  synchronized boolean hides(int slot) {
    return !clear.get(slot);
  }

  /// The mean color of the texture of a slot, as RGB, over its pixels that are not see-through:
  /// what the texture is from too far to tell its pixels apart.
  synchronized int color(int slot) {
    return means.getOrDefault(slot, RGB);
  }

  /// The cell of a slot, in whole cells from the atlas's top left.
  Cell cellOf(int slot) {
    return new Cell(slot % grid, slot / grid);
  }

  /// The atlas as it is now. The same object until a texture is added.
  TextureAtlas atlas() {
    // The constructor publishes the first atlas.
    return Objects.requireNonNull(published);
  }

  private void publish() {
    int used = flat.isPresent() ? FLAT + 1 : next;
    if (publishedSlots == used) return;
    publishedSlots = used;
    int settled = Math.min(side(), used / grid * cell);
    int filled = Math.min(side(), (used + grid - 1) / grid * cell);
    published =
        new TextureAtlas(
            lineage + "#" + next,
            side(),
            side(),
            pixels.duplicate().order(ByteOrder.LITTLE_ENDIAN),
            lineage,
            settled,
            filled);
  }

  private ZipFile openArchive() throws IOException {
    var file = archive.orElseThrow();
    SceneTile.requireRegularFile(file);
    return new ZipFile(file.toFile());
  }

  static @Nullable BufferedImage texture(@Nullable ZipFile zip, String name) {
    int colon = name.indexOf(':');
    if (zip == null || colon < 0) return null;
    String entry =
        "assets/" + name.substring(0, colon) + "/textures/" + name.substring(colon + 1) + ".png";
    return read(zip, zip.getEntry(entry));
  }

  /// The texture's first frame as `cell` by `cell` pixels of ARGB, by nearest pixel, or null.
  private int @Nullable [] resample(@Nullable BufferedImage image) {
    if (image == null) return null;
    int side = Math.min(image.getWidth(), image.getHeight());
    int[] argb = new int[cell * cell];
    for (int y = 0; y < cell; y++)
      for (int x = 0; x < cell; x++)
        argb[y * cell + x] =
            image.getRGB((2 * x + 1) * side / (2 * cell), (2 * y + 1) * side / (2 * cell));
    return argb;
  }

  private void place(String name, int @Nullable [] argb) {
    if (argb == null) {
      slots.put(name, missed());
      return;
    }
    if (next >= grid * grid) {
      // Unreachable while names are unique entries, but a full grid must not write past itself.
      slots.put(name, missed());
      return;
    }
    int slot = next++;
    slots.put(name, slot);
    int left = slot % grid * cell;
    int top = slot / grid * cell;
    long red = 0;
    long green = 0;
    long blue = 0;
    int solid = 0;
    for (int y = 0; y < cell; y++) {
      for (int x = 0; x < cell; x++) {
        // Alpha is kept as the texture has it: an opaque quad is cut at 128 by the shader, and a
        // translucent one blends with it, which is how the game's water is see-through.
        int pixel = argb[y * cell + x];
        put(left + x, top + y, pixel);
        if (pixel >>> 24 < 128) {
          clear.set(slot);
          continue;
        }
        red += (pixel >> 16) & CHANNEL;
        green += (pixel >> 8) & CHANNEL;
        blue += pixel & CHANNEL;
        solid++;
      }
    }
    if (solid > 0)
      means.put(slot, (int) ((red / solid) << 16 | (green / solid) << 8 | (blue / solid)));
  }

  /// A color with each of its channels scaled by the same channel of a tint, as the renderer tints
  /// a texture.
  static int tinted(int rgb, int tint) {
    int out = 0;
    for (int shift = 16; shift >= 0; shift -= 8)
      out |= (((rgb >> shift) & CHANNEL) * ((tint >> shift) & CHANNEL) / CHANNEL) << shift;
    return out;
  }

  private int missed() {
    missing++;
    return MISSING;
  }

  private static @Nullable BufferedImage read(ZipFile zip, @Nullable ZipEntry entry) {
    if (entry == null) return null;
    try (InputStream in = zip.getInputStream(entry)) {
      byte[] bytes = in.readNBytes(MAX_ENTRY_BYTES + 1);
      if (bytes.length > MAX_ENTRY_BYTES || !readable(bytes)) return null;
      return ImageIO.read(new ByteArrayInputStream(bytes));
    } catch (IOException | RuntimeException unreadable) {
      return null;
    }
  }

  /// Whether the build reads the PNG: its header says it is not interlaced and its first frame and
  /// its whole are within the bounds, before anything is decoded.
  private static boolean readable(byte[] png) {
    if (png.length < 33) return false;
    for (int i = 0; i < PNG_SIGNATURE.length; i++) if (png[i] != PNG_SIGNATURE[i]) return false;
    long width = ihdr(png, 16);
    long height = ihdr(png, 20);
    return png[28] == 0
        && width > 0
        && height > 0
        && width * width <= MAX_FIRST_FRAME_PIXELS
        && width * height <= MAX_IMAGE_PIXELS;
  }

  private static int width(ZipFile zip, ZipEntry entry) throws IOException {
    try (InputStream in = zip.getInputStream(entry)) {
      byte[] header = in.readNBytes(24);
      return header.length < 24 ? 0 : (int) Math.min(ihdr(header, 16), MAX_CELL);
    }
  }

  private static long ihdr(byte[] png, int at) {
    return ((png[at] & 0xffL) << 24)
        | ((png[at + 1] & 0xffL) << 16)
        | ((png[at + 2] & 0xffL) << 8)
        | (png[at + 3] & 0xffL);
  }

  private void fill(int slot, int argb) {
    means.put(slot, argb & RGB);
    int left = slot % grid * cell;
    int top = slot / grid * cell;
    for (int y = 0; y < cell; y++) for (int x = 0; x < cell; x++) put(left + x, top + y, argb);
  }

  private void put(int x, int y, int argb) {
    int at = (y * side() + x) * 4;
    pixels.put(at, (byte) (argb >> 16));
    pixels.put(at + 1, (byte) (argb >> 8));
    pixels.put(at + 2, (byte) argb);
    pixels.put(at + 3, (byte) (argb >>> 24));
  }
}
