package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Whether the requests an Apply of a plan sends fit what the server takes: a body of at most 64
/// MiB (`R-SYNC-35`) and 2,000,000 cells (`R-SYNC-36`), for each stage of a staged plan.
///
/// The units of a request are measured exactly as the engine writes them, each cell as
/// `{"at":[x,y,z],"expect":from,"write":to}` in canonical JSON. The other members can only be
/// estimated, since the block masks follow the server. So a request is refused only when its units
/// and the shortest other members are already past the body, and is close to it past what the
/// engine itself allows the units of a stage, 63 MiB.
public final class ApplyRequestSize {
  public static final long MOST_BYTES = PlanLimits.DEFAULT.requestBytes();
  public static final int MOST_CELLS = PlanLimits.DEFAULT.cells();

  /// From best to worst.
  public enum Verdict {
    FITS,
    CLOSE_IN_BYTES,
    OVER_BYTES,
    OVER_CELLS
  }

  /// @param stage the first stage with that verdict, counted from 0, or -1 for a plan with no
  ///   stages
  public record Result(Verdict verdict, int stage) {
    public static final Result FITS = new Result(Verdict.FITS, -1);
  }

  private ApplyRequestSize() {}

  /// Reads the plan's cells again, so not for the event thread. A plan whose files are far under
  /// the limits is not read.
  ///
  /// @param directory a plan already read whole
  /// @param cells the cells the plan records
  /// @param stageUnits the units of each stage, or empty for a plan with no stages
  public static Result of(
      Path directory,
      String planId,
      String dimension,
      long cells,
      List<Long> stageUnits,
      long mostBytes,
      int mostCells)
      throws IOException {
    var files = cellFiles(directory);
    long stored = 0;
    for (Path file : files) stored += Files.size(file);
    // A request's cell is well under twice the bytes of the plan's, punctuation included.
    if (stored <= mostBytes / 2 && cells <= mostCells) return Result.FITS;

    var stages = new Stages(stageUnits);
    var limits = PlanLimits.DEFAULT;
    PlanOversize.read(directory.resolve("order.json"), limits, "{\"units\":", "}", stages::unit);
    for (Path file : files) PlanOversize.read(file, limits, "", "", stages::cell);
    var head =
        Map.of(
            "dimension",
            dimension,
            "key",
            planId + ":r-000000000000",
            "masks",
            Map.of(),
            "not_after_tick",
            0L,
            "units",
            List.of());
    // Less the brackets of the empty list, which the units bring.
    long around = CanonicalJson.encode(head).getBytes(StandardCharsets.UTF_8).length - 2;
    return stages.judge(around, mostBytes, mostCells, !stageUnits.isEmpty());
  }

  /// A plan that writes and clears nothing, such as one that only releases ownership, has no folder
  /// of cells.
  private static List<Path> cellFiles(Path directory) throws IOException {
    var files = new ArrayList<Path>();
    Path cells = directory.resolve("cells");
    if (Files.notExists(cells, LinkOption.NOFOLLOW_LINKS)) return files;
    // Anything else in its place is not the plan that was read.
    if (!Files.isDirectory(cells, LinkOption.NOFOLLOW_LINKS))
      throw new NotDirectoryException(cells.toString());
    try (var listed = Files.newDirectoryStream(cells, "*.json")) {
      listed.forEach(files::add);
    }
    return files;
  }

  /// What each stage's request holds. A plan with no stages is one.
  private static final class Stages {
    private final List<Long> stageUnits;
    // Which stage sends the cell at each position, kept only when there is more than one.
    private final Map<PlanCellPosition, Integer> sentBy = new HashMap<>();
    private final long[] bytes;
    private final long[] cells;
    private final long[] units;
    private int stage;

    Stages(List<Long> stageUnits) {
      this.stageUnits = stageUnits;
      int count = Math.max(1, stageUnits.size());
      bytes = new long[count];
      cells = new long[count];
      units = new long[count];
    }

    void unit(@Nullable Object value) throws IOException {
      if (!(value instanceof List<?> unit)) throw new PlanJsonStream.Mismatch();
      while (stage < stageUnits.size() - 1 && units[stage] == stageUnits.get(stage)) stage++;
      units[stage]++;
      if (bytes.length == 1) return;
      for (Object at : unit) sentBy.put(position(at), stage);
    }

    void cell(@Nullable Object value) throws IOException {
      long size = PlanOversize.requestBytes(value);
      if (size == 0) return;
      Integer in =
          bytes.length == 1
              ? Integer.valueOf(0)
              // Only a cell that is a map has a size.
              : sentBy.get(position(((Map<?, ?>) Objects.requireNonNull(value)).get("at")));
      if (in == null) throw new PlanJsonStream.Mismatch();
      bytes[in] += size;
      cells[in]++;
    }

    private static PlanCellPosition position(@Nullable Object value) throws IOException {
      if (value instanceof List<?> at
          && at.size() == 3
          && at.get(0) instanceof Long x
          && at.get(1) instanceof Long y
          && at.get(2) instanceof Long z) return new PlanCellPosition(x, y, z);
      throw new PlanJsonStream.Mismatch();
    }

    Result judge(long around, long mostBytes, int mostCells, boolean staged) {
      var worst = Result.FITS;
      for (int i = 0; i < bytes.length; i++) {
        // The brackets of the list and of each unit, and the commas between units and cells.
        long sent = bytes[i] + cells[i] + 2 * units[i] + 1;
        Verdict verdict =
            cells[i] > mostCells
                ? Verdict.OVER_CELLS
                : sent + around > mostBytes
                    ? Verdict.OVER_BYTES
                    : sent > mostBytes - mostBytes / 64 ? Verdict.CLOSE_IN_BYTES : Verdict.FITS;
        if (verdict.compareTo(worst.verdict()) > 0) worst = new Result(verdict, staged ? i : -1);
      }
      return worst;
    }
  }
}
