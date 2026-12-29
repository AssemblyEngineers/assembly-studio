package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Looks at what is left of a plan too large to read, to say what the command line can do with it.
final class PlanOversize {
  private static final Map<String, Object> AIR =
      Map.of("block", "minecraft:air", "properties", Map.of());

  /// The cells and units of a plan's order.
  private record Order(long cells, long units) {
    /// The bytes these add to the cells in a request's `units`: the brackets of the list and of
    /// each unit, and the commas between units and between the cells of one.
    long punctuation() {
      return cells + 2 * units + 1;
    }
  }

  private PlanOversize() {}

  /// @param manifest the plan's manifest, already validated
  /// @param limits whose most cells and request bytes are also the most one apply takes
  static PlanInspection.CommandLine commandLine(
      Path directory, Map<?, ?> manifest, PlanLimits limits) {
    // The manifest schema requires blocking and files.
    if ((Boolean) Objects.requireNonNull(manifest.get("blocking")))
      return PlanInspection.CommandLine.BLOCKED;
    var files = (Map<?, ?>) Objects.requireNonNull(manifest.get("files"));
    if (files.containsKey("stages.json")) return PlanInspection.CommandLine.APPLIES;
    try {
      // The order lists every cell the plan writes or clears, and nothing else.
      var order = order(directory.resolve("order.json"), limits);
      if (order.cells() > limits.cells()) return PlanInspection.CommandLine.NEEDS_STAGES;
      return byBytes(directory, files, order, limits);
    } catch (IOException | IllegalArgumentException | SecurityException unknown) {
      return PlanInspection.CommandLine.NOTHING;
    }
  }

  private static Order order(Path file, PlanLimits limits) throws IOException {
    var counted = new Counted();
    read(
        file,
        limits,
        "{\"units\":",
        "}",
        value -> {
          if (!(value instanceof List<?> unit)) throw new PlanJsonStream.Mismatch();
          counted.cells += unit.size();
          counted.units++;
        });
    return new Order(counted.cells, counted.units);
  }

  /// A request is limited in bytes as well as in cells, so the cells are measured as the engine
  /// measures them for a stage. The engine keeps a 64th of the body for the request's other
  /// members, and between that and the whole body nothing can be said.
  private static PlanInspection.CommandLine byBytes(
      Path directory, Map<?, ?> files, Order order, PlanLimits limits) throws IOException {
    long body = limits.requestBytes();
    var sent = new Counted();
    long read = 0;
    for (var name : files.keySet()) {
      if (!name.toString().startsWith("cells/")) continue;
      Path file = directory.resolve(name.toString());
      read += Files.size(file);
      if (read > limits.planBytes()) return PlanInspection.CommandLine.NOTHING;
      read(file, limits, "", "", value -> sent.add(requestBytes(value)));
      // More cells only add to this, so the rest of a plan past the body is not read.
      if (sent.bytes > body) return PlanInspection.CommandLine.NEEDS_STAGES;
    }
    if (sent.cells != order.cells()) return PlanInspection.CommandLine.NOTHING;
    long units = sent.bytes + order.punctuation();
    if (units > body) return PlanInspection.CommandLine.NEEDS_STAGES;
    return units <= body - body / 64
        ? PlanInspection.CommandLine.APPLIES
        : PlanInspection.CommandLine.NOTHING;
  }

  /// Reads the entries of the one list in a plan's file, between the text around it.
  static void read(Path file, PlanLimits limits, String before, String after, Values each)
      throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new PlanJsonStream.Mismatch();
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var stream =
          new PlanJsonStream(
              input,
              null,
              file.getFileName().toString(),
              limits.planBytes(),
              limits.documentBytes());
      stream.expect(before);
      stream.array(() -> each.take(stream.value()));
      stream.expect(after);
      stream.end();
    }
  }

  /// The bytes of the request cell for this cell of a plan, or zero when the plan sends none.
  static long requestBytes(@Nullable Object value) throws PlanJsonStream.Mismatch {
    if (!(value instanceof Map<?, ?> cell)) throw new PlanJsonStream.Mismatch();
    var kind = cell.get("kind");
    if (!"write".equals(kind) && !"clear".equals(kind)) return 0;
    var write = "clear".equals(kind) ? AIR : cell.get("to");
    var at = cell.get("at");
    var from = cell.get("from");
    if (at == null || from == null || write == null) throw new PlanJsonStream.Mismatch();
    return CanonicalJson.encode(Map.of("at", at, "expect", from, "write", write))
        .getBytes(StandardCharsets.UTF_8)
        .length;
  }

  interface Values {
    void take(@Nullable Object value) throws IOException;
  }

  private static final class Counted {
    long bytes;
    long cells;
    long units;

    void add(long requestCell) {
      if (requestCell == 0) return;
      bytes += requestCell;
      cells++;
    }
  }
}
