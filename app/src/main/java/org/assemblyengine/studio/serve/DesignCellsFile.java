package org.assemblyengine.studio.serve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A design cells file of the scene store: the cells the elements of the retained compile plan to
/// set in a box, as runs along X.
///
/// It is read from the path an `ae/scene/designCells` reply gave. [#read] is blocking file input:
/// call it off the event dispatch thread, or use [SceneClient.DesignCells#load].
///
/// @param region the box the request asked for
/// @param runs the runs in the order of the file: ascending y, then z, then x
public record DesignCellsFile(Span region, List<Run> runs) {
  /// A file over this many bytes is refused, so endless input cannot fill the heap.
  static final long MAX_BYTES = 256L * 1024 * 1024;

  private static final Pattern STORE_PATH =
      Pattern.compile("\\.ae(-world)?/scene/cells/[0-9a-f]{64}\\.json");
  private static final ContractSchema SCHEMA = ContractSchema.named("scene-cells");

  public DesignCellsFile {
    runs = List.copyOf(runs);
  }

  /// What a run does to its cells.
  public enum Role {
    /// The owner sets the cells to a block.
    WRITE,
    /// The owner sets the cells to air.
    CLEAR,
    /// Two or more elements claim the cells and cannot share them.
    CONFLICT
  }

  /// Cells `x` through `x + length - 1` at one `y` and `z`.
  ///
  /// @param elements the owner of an owned run, alone, or the contenders of a conflict in ascending
  ///   code point order
  /// @param block the planned block id, or empty for a conflict, which has no content
  /// @param held whether the owner is held out of the plan
  /// @param inPlace whether the cells already hold what the plan sets and the owner is not held
  /// @param properties the block state properties of the planned block by name, empty for a clear
  ///   run and a conflict
  public record Run(
      int x,
      int y,
      int z,
      int length,
      Role role,
      List<String> elements,
      String block,
      boolean held,
      boolean inPlace,
      Map<String, String> properties) {
    public Run {
      elements = List.copyOf(elements);
      properties = Map.copyOf(properties);
    }

    /// A run whose planned block has no properties.
    public Run(
        int x,
        int y,
        int z,
        int length,
        Role role,
        List<String> elements,
        String block,
        boolean held,
        boolean inPlace) {
      this(x, y, z, length, role, elements, block, held, inPlace, Map.of());
    }

    /// The last x of the run, inclusive.
    public int lastX() {
      return x + length - 1;
    }

    /// The mark a tile quad of this run carries: 5 conflict, 3 held out, 4 clear, 2 in place, else
    /// 1.
    public int mark() {
      if (role == Role.CONFLICT) return 5;
      if (held) return 3;
      if (role == Role.CLEAR) return 4;
      return inPlace ? 2 : 1;
    }

    /// The element a click on these cells selects: the owner, or the first contender.
    public String owner() {
      return elements.getFirst();
    }

    /// The same cells cut to x from `from` through `to`, or null when none of them lie there.
    public @Nullable Run clipped(int from, int to) {
      int low = Math.max(x, from);
      int high = Math.min(lastX(), to);
      if (low > high) return null;
      if (low == x && high == lastX()) return this;
      return new Run(low, y, z, high - low + 1, role, elements, block, held, inPlace, properties);
    }
  }

  /// Reads the file at `path`, which is relative to the site directory.
  ///
  /// @throws IOException if the file cannot be read, is over [#MAX_BYTES], or `path` is not one a
  ///   designCells reply gives
  /// @throws MalformedReply if the file is not a valid design cells file
  public static DesignCellsFile read(Path site, String path) throws IOException {
    if (!STORE_PATH.matcher(path).matches())
      throw new IOException("Not a path of the scene store: " + path);
    Path file = site.resolve(path).normalize();
    if (!file.startsWith(site.normalize())) throw new IOException("Outside the site: " + path);
    return readAt(file);
  }

  /// Reads a design cells file kept anywhere, such as the copy a checkpoint holds, and checks it
  /// against the same schema as one in the scene store.
  ///
  /// @throws IOException if the file cannot be read or is over [#MAX_BYTES]
  /// @throws MalformedReply if the file is not a valid design cells file
  public static DesignCellsFile readAt(Path file) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Not a regular file: " + file.getFileName());
    if (Files.size(file) > MAX_BYTES)
      throw new IOException(
          "The cells file " + file.getFileName() + " is larger than " + MAX_BYTES + " bytes");
    try {
      var json = Json.read(file);
      SCHEMA.validate(json);
      Objects.requireNonNull(json);
      var runs = new ArrayList<Run>();
      for (Object item : Wire.array(json, "runs")) runs.add(run(item));
      return new DesignCellsFile(Span.of(Wire.value(json, "region")), runs);
    } catch (RuntimeException bad) {
      throw new MalformedReply("design cells file", bad);
    }
  }

  private static Map<String, String> properties(Object json) {
    var properties = new LinkedHashMap<String, String>();
    for (var entry : Json.object(json).entrySet())
      properties.put(entry.getKey(), (String) Objects.requireNonNull(entry.getValue()));
    return properties;
  }

  private static Run run(Object json) {
    var run = Json.object(json);
    boolean conflict = "conflict".equals(run.get("role"));
    var elements = conflict ? Wire.strings(json, "elements") : List.of(Wire.string(json, "owner"));
    return new Run(
        Math.toIntExact(Wire.integer(json, "x")),
        Math.toIntExact(Wire.integer(json, "y")),
        Math.toIntExact(Wire.integer(json, "z")),
        Math.toIntExact(Wire.integer(json, "length")),
        conflict ? Role.CONFLICT : "clear".equals(run.get("role")) ? Role.CLEAR : Role.WRITE,
        elements,
        conflict ? "" : Wire.string(json, "block"),
        !conflict && Wire.flag(json, "held"),
        !conflict && Wire.flag(json, "in_place"),
        conflict ? Map.of() : properties(Wire.value(json, "properties")));
  }
}
