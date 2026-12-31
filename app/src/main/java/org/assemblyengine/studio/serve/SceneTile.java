package org.assemblyengine.studio.serve;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.jspecify.annotations.Nullable;

/// A tile file of the scene store: the quads of one 64 by 64 column of cells in one layer, which a
/// renderer draws with the asset archive and nothing else.
///
/// A tile is read from the path a tiles reply gave, when a caller asks for it, and not by the
/// [#read] is blocking file input: call it on a bounded worker, or use [SceneClient.TileRef#load].
///
/// @param assets the fingerprint of the asset archive the textures are entries of, or empty for a
///   tile built with none
/// @param textures the texture texts the quads index, each `namespace:path`
/// @param unknown the count of cells in the tile's columns with no content in the world layer
public record SceneTile(
    Optional<String> assets,
    int detail,
    Layer layer,
    long tx,
    long tz,
    long unknown,
    List<String> textures,
    Quads quads) {
  /// A tile of the most quads the contract allows (1,048,576) is under 300 MB of canonical JSON, so
  /// this bound refuses only a file that no legal tile can be, such as endless input. Memory is
  /// bounded by the quad count instead: [TileReader] streams the numbers into arrays of at most
  /// that many quads and never holds the text or a tree of boxed values.
  static final long MAX_BYTES = 512L * 1024 * 1024;

  private static final Pattern STORE_PATH =
      Pattern.compile("\\.ae(-world)?/scene/tiles/[0-9a-f]{64}\\.json");
  static final ContractSchema SCHEMA = ContractSchema.named("scene-tile");
  static final int VERTEX_NUMBERS = 20;
  // A vertex position is in sixty-fourths of a block.
  private static final int CELL_UNITS = 64;

  public SceneTile {
    textures = List.copyOf(textures);
  }

  /// A layer of the scene.
  public enum Layer {
    /// The cells the stored snapshot holds.
    WORLD,
    /// The cells the retained compile's elements plan to set.
    DESIGN;

    /// The word the protocol uses.
    public String word() {
      return name().toLowerCase(Locale.ROOT);
    }

    static Layer ofWord(String word) {
      return valueOf(word.toUpperCase(Locale.ROOT));
    }
  }

  /// A tile file over the byte bound.
  public static final class TooLarge extends IOException {
    TooLarge(String path) {
      super("The tile file " + path + " is larger than " + MAX_BYTES + " bytes");
    }
  }

  /// The quads of a tile. Quad `i` has a mark, a shade, a texture, a tint, whether it is
  /// translucent and four vertices, each with `x`, `y` and `z` in units of 1/64 block and `u` and
  /// `v`.
  public static final class Quads {
    private final int count;
    private final IntColumn marks;
    private final IntColumn shades;
    private final IntColumn textures;
    private final IntColumn tints;
    private final @Nullable IntColumn translucent;
    private final IntColumn vertices;

    private Quads(
        IntColumn marks,
        IntColumn shades,
        IntColumn textures,
        IntColumn tints,
        @Nullable IntColumn translucent,
        IntColumn vertices) {
      this.count = marks.length();
      this.marks = marks;
      this.shades = shades;
      this.textures = textures;
      this.tints = tints;
      this.translucent = translucent;
      this.vertices = vertices;
    }

    public int count() {
      return count;
    }

    /// Why the quad's cell is in the layer: 0 none, 1 written, 2 in place, 3 held out, 4 cleared, 5
    /// in conflict.
    public int mark(int quad) {
      return marks.get(quad);
    }

    /// 1 when the face is shaded by its side, otherwise 0.
    public int shade(int quad) {
      return shades.get(quad);
    }

    /// The index into the tile's textures, or -1 for a quad with no texture.
    public int texture(int quad) {
      return textures.get(quad);
    }

    /// The color `65536 * red + 256 * green + blue` that multiplies the texture, or -1 for none.
    public int tint(int quad) {
      return tints.get(quad);
    }

    /// Whether the tile has the `translucent` member, which a tile of `format` 3 has and a tile of
    /// `format` 2 does not.
    public boolean hasTranslucent() {
      return translucent != null;
    }

    /// 1 for a quad of water, which a client draws blended, and otherwise 0. Every quad of a tile
    /// with no `translucent` member is 0, as the game's own water was drawn opaque before it.
    public int translucent(int quad) {
      return translucent == null ? 0 : translucent.get(quad);
    }

    /// One of the quad's twenty vertex numbers: for each of four vertices in order, `x`, `y`, `z`,
    /// `u` and `v`.
    public int vertex(int quad, int number) {
      if (number < 0 || number >= VERTEX_NUMBERS) throw new IndexOutOfBoundsException(number);
      return vertices.get(VERTEX_NUMBERS * quad + number);
    }
  }

  /// Collects quads Studio works out itself, in the numbers a tile file has, so they are drawn by
  /// the same code as the engine's.
  public static final class QuadsBuilder {
    /// The most quads one tile holds, which is the contract's own bound.
    public static final int MOST_QUADS = 1 << 20;

    private final IntColumn marks = new IntColumn(MOST_QUADS);
    private final IntColumn shades = new IntColumn(MOST_QUADS);
    private final IntColumn textures = new IntColumn(MOST_QUADS);
    private final IntColumn tints = new IntColumn(MOST_QUADS);
    private final IntColumn vertices = new IntColumn(MOST_QUADS * VERTEX_NUMBERS);

    /// Adds an unmarked quad of the cell at `x`, `y` and `z`.
    ///
    /// @param numbers the quad's twenty vertex numbers, measured from the cell's corner
    public void add(int x, int y, int z, boolean shade, int texture, int tint, int[] numbers) {
      Objects.checkIndex(VERTEX_NUMBERS - 1, numbers.length);
      marks.add(0);
      shades.add(shade ? 1 : 0);
      textures.add(texture);
      tints.add(tint);
      for (int vertex = 0; vertex < VERTEX_NUMBERS; vertex += 5) {
        vertices.add(CELL_UNITS * x + numbers[vertex]);
        vertices.add(CELL_UNITS * y + numbers[vertex + 1]);
        vertices.add(CELL_UNITS * z + numbers[vertex + 2]);
        vertices.add(numbers[vertex + 3]);
        vertices.add(numbers[vertex + 4]);
      }
    }

    public Quads build() {
      return new Quads(marks, shades, textures, tints, null, vertices);
    }
  }

  /// Reads the tile at `path`, which is relative to the site directory.
  ///
  /// @throws TooLarge if the file is over [#MAX_BYTES]
  /// @throws MalformedReply if the file is not a valid tile
  /// @throws IOException if the file cannot be read, or `path` is not one a tiles reply gives
  public static SceneTile read(Path site, String path) throws IOException {
    return read(site, path, MAX_BYTES);
  }

  /// [#read(Path, String)] with the byte bound given, so a test need not write 512 MiB.
  static SceneTile read(Path site, String path, long maxBytes) throws IOException {
    if (!STORE_PATH.matcher(path).matches())
      throw new IOException("Not a path of the scene store: " + path);
    Path file = site.resolve(path).normalize();
    if (!file.startsWith(site.normalize())) throw new IOException("Outside the site: " + path);
    requireRegularFile(file);
    try (var in = new Bounded(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), maxBytes)) {
      var parsed = new TileReader(in).parse();
      return of(parsed);
    } catch (Bounded.Over over) {
      throw new TooLarge(path);
    } catch (RuntimeException bad) {
      throw new MalformedReply("tile file", bad);
    }
  }

  /// Do not open pipes, devices or symbolic links from preview file paths.
  public static void requireRegularFile(Path file) throws IOException {
    if (!Files.readAttributes(
            file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isRegularFile()) throw new IOException("Not a regular file: " + file);
  }

  /// A stream that fails with [Over] once it has given more than its bound.
  private static final class Bounded extends FilterInputStream {
    static final class Over extends RuntimeException {
      Over() {
        super(null, null, false, false);
      }
    }

    private long left;

    Bounded(InputStream in, long bound) {
      super(in);
      this.left = bound;
    }

    @Override
    public int read(byte[] into, int offset, int length) throws IOException {
      checkInterrupted();
      int n = in.read(into, offset, length);
      if (n > 0 && (left -= n) < 0) throw new Over();
      return n;
    }

    @Override
    public int read() throws IOException {
      checkInterrupted();
      int b = in.read();
      if (b >= 0 && --left < 0) throw new Over();
      return b;
    }

    private static void checkInterrupted() throws java.io.InterruptedIOException {
      if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
    }
  }

  /// [TileReader] validates the header against the schema and checks the quad count, array lengths
  /// and numeric ranges before building the tile.
  private static SceneTile of(TileReader.Parsed parsed) {
    var json = parsed.head();
    var quads = parsed.quads();
    long count = Wire.integer(json, "count");
    if (quads.marks().length() != count
        || quads.shades().length() != count
        || quads.textures().length() != count
        || quads.tints().length() != count
        || (quads.translucent() != null && quads.translucent().length() != count)
        || quads.vertices().length() != (long) VERTEX_NUMBERS * count)
      throw new IllegalArgumentException("The arrays of a tile do not have the length of count");
    var textures = Wire.strings(json, "textures");
    var textureIndexes = quads.textures();
    var tints = quads.tints();
    for (int i = 0; i < count; i++) {
      if (textureIndexes.get(i) >= textures.size())
        throw new IllegalArgumentException("Quad " + i + " names a texture the tile lacks");
      if (textureIndexes.get(i) == -1 && tints.get(i) < 0)
        throw new IllegalArgumentException("Quad " + i + " has no texture and no color");
    }
    return new SceneTile(
        Wire.optionalString(json, "assets"),
        (int) Wire.integer(json, "detail"),
        Layer.ofWord(Wire.string(json, "layer")),
        Wire.integer(json, "tx"),
        Wire.integer(json, "tz"),
        Wire.integer(json, "unknown"),
        textures,
        new Quads(
            quads.marks(),
            quads.shades(),
            textureIndexes,
            tints,
            quads.translucent(),
            quads.vertices()));
  }
}
