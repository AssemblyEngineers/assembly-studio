package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/// Reads the cells a plan changes straight from its cell files, for the 3D view.
///
/// The schematic's inspection keeps every field of every cell and stops at 4,096 of them. This
/// keeps only what a box in the world needs, the position and whether the cell is written or
/// cleared, so it can hold a plan the schematic refuses. It is still bounded: past [#MAX_CELLS]
/// changed cells it stops reading, reports the cells it has and says it stopped, so a plan the size
/// of a city is a partial drawing with a stated limit and not an unbounded allocation.
///
/// Each file goes through the same byte limits, canonical JSON check and schema as the inspection
/// does, and a file that fails any of them fails the read as a whole, since a plan with a bad file
/// is not one whose cells can be trusted. Like that inspection it does not check fingerprints or
/// freshness, and a symbolic link is refused. Blocking I/O: a caller runs it off the event thread.
public final class PlanCellFiles {
  /// The most changed cells one read keeps. A cell is two bounded records and a box in a mesh, so
  /// this keeps the layer to a few tens of megabytes of heap and under 100 MiB of mesh.
  public static final int MAX_CELLS = 250_000;

  private static final int MAX_FILE_BYTES = 1_048_576;
  private static final int MAX_FILES = 10_000;

  /// What a changed cell does to the world.
  public enum Kind {
    WRITE,
    CLEAR
  }

  /// One cell a plan writes or clears.
  public record Change(int x, int y, int z, Kind kind) {}

  public enum Status {
    AVAILABLE,
    UNAVAILABLE,
    UNREADABLE
  }

  /// What a read found.
  ///
  /// @param reason exact read diagnostic for Details
  /// @param cells the written and cleared cells, in file order and then the file's order
  /// @param truncated whether the plan has more changed cells than were kept
  /// @param confirmed how many cells the plan confirms, which are not drawn
  /// @param conflicts how many cells are in conflict, which are not drawn
  public record Result(
      Status status,
      String reason,
      List<Change> cells,
      boolean truncated,
      int confirmed,
      int conflicts) {
    public Result {
      cells = List.copyOf(cells);
    }

    /// How many of the cells are written.
    public long written() {
      return cells.stream().filter(c -> c.kind() == Kind.WRITE).count();
    }

    /// How many of the cells are cleared.
    public long cleared() {
      return cells.stream().filter(c -> c.kind() == Kind.CLEAR).count();
    }
  }

  private PlanCellFiles() {}

  private static Result unavailable(String reason) {
    return new Result(Status.UNAVAILABLE, reason, List.of(), false, 0, 0);
  }

  private static Result unreadable(String operation, Exception error) {
    return new Result(Status.UNREADABLE, operation + ": " + error, List.of(), false, 0, 0);
  }

  /// Reads the changed cells of the plan in `directory`.
  public static Result read(Path directory) {
    return read(directory, MAX_CELLS);
  }

  static Result read(Path directory, int limit) {
    Path cells = directory.resolve("cells");
    if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(cells))
      return unavailable("The plan's cell files are behind a symbolic link.");
    if (!Files.isDirectory(cells, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.notExists(cells, LinkOption.NOFOLLOW_LINKS)) {
        var inspected = PlanInspection.inspectDirectory(directory);
        if (inspected.status() == PlanInspection.Status.UNVERIFIED)
          return new Result(Status.AVAILABLE, "", List.of(), false, 0, 0);
        if (inspected.readFailed())
          return new Result(Status.UNREADABLE, inspected.reason(), List.of(), false, 0, 0);
        return unavailable(inspected.reason());
      }
      return unavailable("The plan's cells path is not a directory.");
    }
    var files = new TreeSet<String>();
    try (var children = Files.newDirectoryStream(cells)) {
      for (Path child : children) {
        if (files.size() >= MAX_FILES)
          return unavailable("This plan has more cell files than the 3D preview can load.");
        // A folder with no file in it is passed over, as the plan's inspection passes over it.
        if (!Files.isSymbolicLink(child)
            && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
            && PlanDirectoryInspection.holdsNoFile(child)) continue;
        if (Files.isSymbolicLink(child) || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
          return unavailable("A cell file is not a regular file: " + child.getFileName());
        String name = child.getFileName().toString();
        if (name.endsWith(".gz"))
          return unavailable(PlanManifestSchema.retiredLayout("cells/" + name));
        files.add(name);
      }
    } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException failure) {
      return unreadable("Listing the plan’s cell files", failure);
    }
    var changes = new ArrayList<Change>();
    int confirmed = 0;
    int conflicts = 0;
    boolean truncated = false;
    try {
      for (String name : files) {
        if (truncated) break;
        for (Object item : (List<?>) parse(cells.resolve(name), name)) {
          var cell = (Map<?, ?>) item;
          switch ((String) cell.get("kind")) {
            case "confirm" -> confirmed++;
            case "conflict" -> conflicts++;
            default -> {
              if (changes.size() >= limit) {
                truncated = true;
                break;
              }
              var at = (List<?>) cell.get("at");
              long x = (Long) at.get(0);
              long y = (Long) at.get(1);
              long z = (Long) at.get(2);
              if (outOfRange(x) || outOfRange(y) || outOfRange(z))
                return unavailable("A cell lies outside the range the 3D view can draw.");
              changes.add(
                  new Change(
                      (int) x,
                      (int) y,
                      (int) z,
                      cell.get("kind").equals("write") ? Kind.WRITE : Kind.CLEAR));
            }
          }
          if (truncated) break;
        }
      }
    } catch (ArtifactJson.LimitException
        | java.nio.charset.CharacterCodingException
        | IllegalArgumentException invalid) {
      return unavailable(invalid.toString());
    } catch (IOException | SecurityException failure) {
      return unreadable("Reading the plan’s cell files", failure);
    }
    return new Result(Status.AVAILABLE, "", changes, truncated, confirmed, conflicts);
  }

  private static boolean outOfRange(long value) {
    return value < Integer.MIN_VALUE || value > Integer.MAX_VALUE;
  }

  private static Object parse(Path file, String name) throws IOException {
    byte[] bytes;
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(MAX_FILE_BYTES + 1);
    }
    if (bytes.length > MAX_FILE_BYTES)
      throw new ArtifactJson.LimitException("Cell file " + name + " exceeds the byte limit");
    Object value = ArtifactJson.parse(ArtifactJson.decode(bytes));
    PlanCellsSchema.validate(value);
    return value;
  }
}
