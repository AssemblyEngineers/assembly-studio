package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/// Looks at what is left of a plan too large to read, to say what the command line can do with it.
final class PlanOversize {
  private PlanOversize() {}

  /// @param manifest the plan's manifest, already validated
  /// @param limits whose most cells is also the most one apply writes or clears
  static PlanInspection.CommandLine commandLine(
      Path directory, Map<?, ?> manifest, PlanLimits limits) {
    if ((Boolean) manifest.get("blocking")) return PlanInspection.CommandLine.BLOCKED;
    if (((Map<?, ?>) manifest.get("files")).containsKey("stages.json"))
      return PlanInspection.CommandLine.APPLIES;
    // The order lists every cell the plan writes or clears, and nothing else.
    Path order = directory.resolve("order.json");
    if (!Files.isRegularFile(order, LinkOption.NOFOLLOW_LINKS))
      return PlanInspection.CommandLine.NOTHING;
    try (var input = Files.newInputStream(order, LinkOption.NOFOLLOW_LINKS)) {
      var stream =
          new PlanJsonStream(input, null, "order.json", limits.planBytes(), limits.documentBytes());
      long[] written = {0};
      stream.expect("{\"units\":");
      stream.array(() -> {
        if (!(stream.value() instanceof List<?> unit)) throw new PlanJsonStream.Mismatch();
        written[0] += unit.size();
      });
      stream.expect("}");
      stream.end();
      return written[0] > limits.cells()
          ? PlanInspection.CommandLine.NEEDS_STAGES
          : PlanInspection.CommandLine.APPLIES;
    } catch (IOException | IllegalArgumentException | SecurityException unknown) {
      return PlanInspection.CommandLine.NOTHING;
    }
  }
}
