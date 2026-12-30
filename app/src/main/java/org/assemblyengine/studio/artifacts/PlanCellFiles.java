package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.jspecify.annotations.Nullable;

/// Reads the cells a plan changes straight from its cell files, for the 3D view.
///
/// The plan's inspection keeps every field of every cell and lists fewer of them. This keeps only
/// what drawing the change needs, the position, the block on each side and the element that owns
/// the cell, so it can hold a plan the schematic refuses. It is still bounded: past [#MAX_CELLS]
/// changed cells it stops reading, reports the cells it has and says it stopped, so a plan the size
/// of a city is a partial drawing with a stated limit and not an unbounded allocation. It stops the
/// same way once the distinct blocks it keeps take the memory [PlanLimits] allows the listed cells,
/// since a block's properties are not bounded.
///
/// Each file goes through the same limits, canonical JSON check and schema as the inspection does,
/// a cell at a time, and a file that fails any of them fails the read as a whole, since a plan with
/// a bad file is not one whose cells can be trusted. It does not check fingerprints or freshness,
/// and a symbolic link is refused. Blocking I/O: a caller runs it off the event thread, and can
/// stop it by interrupting the thread.
public final class PlanCellFiles {
  /// The most changed cells one read keeps. Cells that hold the same block share one record of it,
  /// so this keeps the layer to a few tens of megabytes of heap and under 100 MiB of mesh.
  public static final int MAX_CELLS = 250_000;

  private static final Set<String> AIR =
      Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");

  /// What a changed cell does to the world: puts a block where there was none, puts one in place of
  /// another, or takes one away.
  public enum Kind {
    ADDED,
    REPLACED,
    REMOVED
  }

  /// One cell a plan writes or clears.
  ///
  /// @param element the element that owns the cell, or null when the plan names none
  /// @param from the block the world held when the plan was made, without its payload
  /// @param to the block the plan puts there, without its payload, or null when it clears the cell.
  ///   It equals `from` when only the payload changes.
  public record Change(
      int x, int y, int z, @Nullable String element, Content from, @Nullable Content to) {
    public Change {
      Objects.requireNonNull(from);
    }

    /// Clearing a cell is a removal whatever it held, since the plan leaves nothing there.
    public Kind kind() {
      return kindOf(from, to);
    }
  }

  /// How a cell changes from `from` to `to`, which is null for a cell the plan clears.
  public static Kind kindOf(@Nullable Content from, @Nullable Content to) {
    if (to == null) return Kind.REMOVED;
    return from != null && isAir(from) ? Kind.ADDED : Kind.REPLACED;
  }

  public static boolean isAir(Content content) {
    return AIR.contains(content.block());
  }

  public enum Status {
    AVAILABLE,
    UNAVAILABLE,
    UNREADABLE
  }

  /// What a read found.
  ///
  /// @param reason exact read diagnostic for Details
  /// @param cells the changed cells, in file order and then the file's order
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

    /// How many of the cells change in the way `kind` says.
    public long count(Kind kind) {
      return cells.stream().filter(cell -> cell.kind() == kind).count();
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

  /// The preview reads a second, bounded listing, including for plans too large for the slice view.
  public static Result read(WorldFormat world, String id) {
    try {
      var metadata = WorldPlan.metadata(world, id);
      var result =
          read(metadata.plan().directory(), MAX_CELLS, PlanLimits.DEFAULT, metadata.plan());
      world.checkCurrent();
      return result;
    } catch (IOException | SecurityException error) {
      return unreadable("Reading the world plan", error);
    }
  }

  static Result read(Path directory, int limit) {
    return read(directory, limit, PlanLimits.DEFAULT);
  }

  static Result read(Path directory, int limit, PlanLimits limits) {
    return read(directory, limit, limits, null);
  }

  private static Result read(
      Path directory, int limit, PlanLimits limits, @Nullable WorldPlan plan) {
    Path cells = directory.resolve("cells");
    if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(cells))
      return unavailable("The plan’s cell files are behind a symbolic link.");
    if (!Files.isDirectory(cells, LinkOption.NOFOLLOW_LINKS)) {
      return Files.notExists(cells, LinkOption.NOFOLLOW_LINKS)
          ? withoutCellDirectory(directory, plan)
          : unavailable("The plan’s cells path is not a directory.");
    }
    var files = new TreeSet<String>();
    try {
      String refusal = collectCellFiles(cells, files, limits.files());
      if (refusal != null) return unavailable(refusal);
    } catch (IOException | SecurityException | DirectoryIteratorException failure) {
      return unreadable("Listing the plan’s cell files", failure);
    }
    return readFiles(cells, files, limit, limits, plan);
  }

  private static Result withoutCellDirectory(Path directory, @Nullable WorldPlan plan) {
    // A validated plan may have no cell directory. A missing declared cell file is a failure.
    var inspected =
        plan == null
            ? PlanInspection.inspectDirectory(directory)
            : PlanInspection.inspect(plan.world(), directory.getFileName().toString());
    if (inspected.status() == PlanInspection.Status.UNVERIFIED)
      return new Result(Status.AVAILABLE, "", List.of(), false, 0, 0);
    if (inspected.readFailed())
      return new Result(Status.UNREADABLE, inspected.reason(), List.of(), false, 0, 0);
    return unavailable(inspected.reason());
  }

  /// Returns the first layout refusal. The caller reads the collected files only on success.
  private static @Nullable String collectCellFiles(Path cells, SortedSet<String> files, int maximum)
      throws IOException {
    try (var children = Files.newDirectoryStream(cells)) {
      for (Path child : children) {
        if (files.size() >= maximum)
          return "This plan has more cell files than the 3D preview can load.";
        // A folder with no file in it is passed over, as the plan's inspection passes over it.
        if (!Files.isSymbolicLink(child)
            && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
            && PlanDirectoryInspection.holdsNoFile(child)) continue;
        if (Files.isSymbolicLink(child) || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
          return "A cell file is not a regular file: " + child.getFileName();
        String name = child.getFileName().toString();
        if (name.endsWith(".gz")) return PlanManifestSchema.retiredLayout("cells/" + name);
        files.add(name);
      }
    }
    return null;
  }

  private static Result readFiles(
      Path cells, SortedSet<String> files, int limit, PlanLimits limits, @Nullable WorldPlan plan) {
    var preview = new PreviewCells(limit, limits.listedBytes(), plan);
    long total = 0;
    try {
      for (String name : files) {
        total += preview.addFile(cells.resolve(name), "cells/" + name, total, limits);
        if (!preview.reading()) break;
      }
    } catch (ArtifactJson.LimitException
        | CharacterCodingException
        | IllegalArgumentException invalid) {
      return unavailable(invalid.toString());
    } catch (IOException | SecurityException failure) {
      return unreadable("Reading the plan’s cell files", failure);
    }
    return preview.result();
  }

  private static final class PreviewCells {
    private enum Progress {
      READING,
      TRUNCATED,
      OUT_OF_RANGE
    }

    private final boolean world;
    private final @Nullable String assembly;
    private final String prefix;
    private final int limit;
    private final long limitBytes;
    // About the bytes the distinct blocks kept take.
    private long held;
    private final List<Change> changes = new ArrayList<>();
    // A plan sets a few kinds of block in very many cells.
    private final Map<Object, Object> shared = new HashMap<>();
    private int confirmed;
    private int conflicts;
    private Progress progress = Progress.READING;

    PreviewCells(int limit, long limitBytes, @Nullable WorldPlan plan) {
      world = plan != null;
      assembly = plan == null || plan.historical() ? null : plan.world().assembly();
      prefix = plan != null && plan.historical() ? plan.world().assembly() + "." : "";
      this.limit = limit;
      this.limitBytes = limitBytes;
    }

    boolean reading() {
      return progress == Progress.READING;
    }

    /// Reads one cell file, checking all of it, and returns its length. `before` is the bytes of
    /// the files read so far.
    long addFile(Path file, String name, long before, PlanLimits limits) throws IOException {
      long size = Files.size(file);
      if (size > limits.planBytes() - before)
        throw PlanLimits.tooLarge(
            "%s (%,d bytes) takes it past %,d bytes, the most Studio reads of one plan.",
            name, size, limits.planBytes());
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        var stream =
            new PlanJsonStream(
                input, null, name, limits.planBytes() - before, limits.documentBytes());
        int count = stream.array(() -> add(stream.value()));
        stream.end();
        PlanCellsSchema.require(count > 0);
        return stream.length();
      } catch (PlanJsonStream.Mismatch unexpected) {
        // Reading it whole says what is wrong with it.
        var text = ArtifactJson.decode(limits.document(file, name), limits.documentBytes());
        PlanCellsSchema.validate(ArtifactJson.parse(text), assembly);
        throw new IllegalArgumentException("Invalid plan cells");
      }
    }

    private void add(@Nullable Object value) {
      var cell = PlanCellsSchema.validateCell(value, assembly, world);
      if (!reading()) return;
      switch (ReceiptSchema.required(cell, "kind")) {
        case "confirm" -> confirmed++;
        case "conflict" -> conflicts++;
        case "write", "clear" -> addChange(cell);
        default -> throw new IllegalStateException("Unvalidated cell kind");
      }
    }

    private void addChange(Map<?, ?> cell) {
      // Confirmations and conflicts still count after reaching the limit, up to the next change.
      if (changes.size() >= limit || held > limitBytes) {
        progress = Progress.TRUNCATED;
        return;
      }
      var pos = PlanCellPosition.fromValidatedCell(cell);
      if (!pos.fitsPreview()) {
        progress = Progress.OUT_OF_RANGE;
        return;
      }
      changes.add(
          new Change(
              (int) pos.x(),
              (int) pos.y(),
              (int) pos.z(),
              element((Map<?, ?>) cell.get("owner")),
              // PlanCellsSchema holds a written or cleared cell to having this side.
              Objects.requireNonNull(content((Map<?, ?>) cell.get("from"))),
              content((Map<?, ?>) cell.get("to"))));
    }

    private @Nullable String element(@Nullable Map<?, ?> owner) {
      return owner == null ? null : share(prefix + ReceiptSchema.required(owner, "element"));
    }

    /// The block of a validated cell, or null for the side a cleared cell leaves out. A payload,
    /// such as what a chest holds, is not drawn and can be large, so it is left out.
    private @Nullable Content content(@Nullable Map<?, ?> value) {
      if (value == null) return null;
      var properties = new HashMap<String, String>();
      ((Map<?, ?>) Objects.requireNonNull(value.get("properties")))
          .forEach((name, state) -> properties.put((String) name, (String) state));
      var content = new Content(ReceiptSchema.required(value, "block"), properties, null);
      var known = (Content) shared.putIfAbsent(content, content);
      if (known != null) return known;
      held += ListedSize.of(content);
      return content;
    }

    @SuppressWarnings("unchecked")
    private <T> T share(T value) {
      return (T) shared.computeIfAbsent(value, same -> same);
    }

    Result result() {
      if (progress == Progress.OUT_OF_RANGE)
        return unavailable("A cell lies outside the range the 3D view can draw.");
      return new Result(
          Status.AVAILABLE, "", changes, progress == Progress.TRUNCATED, confirmed, conflicts);
    }
  }
}
