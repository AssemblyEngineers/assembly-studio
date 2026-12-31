package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.contracts.ContractSchema;

/// Reads columns and block membership from a saved snapshot and block list through `ae serve`.
public final class ColumnProbeClient {
  private static final String METHOD = "ae/scene/probeColumns";
  private static final ContractSchema SCHEMA = ContractSchema.named("serve-column-probe");
  private static final int MAX_CELLS = 512;

  private final ServeChannel channel;

  public ColumnProbeClient(ServeChannel channel) {
    this.channel = Objects.requireNonNull(channel, "channel");
  }

  /// A vertical interval, inclusive at both ends, in signed 64-bit coordinates.
  public record Column(long x, long z, long minY, long maxY) {
    private Map<String, Object> toJson() {
      return Map.of("x", x, "z", z, "minY", minY, "maxY", maxY);
    }

    private static Column read(Object json) {
      return new Column(
          Wire.integer(json, "x"),
          Wire.integer(json, "z"),
          Wire.integer(json, "minY"),
          Wire.integer(json, "maxY"));
    }

    private void checkSpan() {
      final long difference;
      try {
        difference = Math.subtractExact(maxY, minY);
      } catch (ArithmeticException overflow) {
        throw new IllegalArgumentException(
            "Column endpoint difference exceeds the long range", overflow);
      }
      // An inclusive interval of 512 cells has endpoints 511 cells apart.
      if (difference < 0 || difference >= MAX_CELLS) {
        throw new IllegalArgumentException("A column must contain 1 to 512 cells");
      }
    }
  }

  /// The full prefixed digests of a saved snapshot or tiled manifest and a block list. Repeated
  /// columns and block IDs are allowed and retain their order.
  public record Query(
      String snapshot, String registry, List<Column> columns, List<String> blockIds) {
    public Query {
      Objects.requireNonNull(snapshot, "snapshot");
      Objects.requireNonNull(registry, "registry");
      columns = List.copyOf(columns);
      blockIds = List.copyOf(blockIds);
    }

    private Map<String, Object> toJson() {
      return Map.of(
          "snapshot", snapshot,
          "registry", registry,
          "columns", columns.stream().map(Column::toJson).toList(),
          "blockIds", blockIds);
    }
  }

  /// The conclusion of a read from the top of the interval down.
  public enum Status {
    /// The entire interval is known air.
    CLEAR,
    /// The first non-air block has a sturdy top face. The planner determines overall stability.
    STURDY,
    /// The first non-air block is a known obstruction without a sturdy top face.
    BLOCKED,
    /// An unknown cell or unclassified block state prevented a conclusion.
    UNKNOWN;

    private static Status read(Object json) {
      return switch (Wire.string(json, "status")) {
        case "clear" -> CLEAR;
        case "sturdy" -> STURDY;
        case "blocked" -> BLOCKED;
        case "unknown" -> UNKNOWN;
        default -> throw new IllegalArgumentException("Unrecognized column status");
      };
    }
  }

  /// The height and block ID of the first non-air block found.
  public record Hit(long y, String block) {}

  /// One observation. A hit exists exactly for sturdy and blocked and lies within the column.
  public record Answer(Column column, Status status, Optional<Hit> hit) {
    public Answer {
      Objects.requireNonNull(column, "column");
      Objects.requireNonNull(status, "status");
      Objects.requireNonNull(hit, "hit");
      if (hit.isPresent() != (status == Status.STURDY || status == Status.BLOCKED)) {
        throw new IllegalArgumentException("Column status and hit disagree");
      }
      hit.ifPresent(found -> {
        if (found.y() < column.minY() || found.y() > column.maxY()) {
          throw new IllegalArgumentException("Hit y is outside the column");
        }
      });
    }
  }

  /// Whether the named block ID appears in the requested block list.
  public record Block(String id, boolean listed) {}

  /// The echoed digests, the snapshot's dimension, and one answer per input in request order.
  public record Result(
      String snapshot,
      String registry,
      String dimension,
      List<Answer> columns,
      List<Block> blocks) {
    public Result {
      columns = List.copyOf(columns);
      blocks = List.copyOf(blocks);
    }
  }

  /// Probes on the generation current when called, using its request deadline. A replacement
  /// connection invalidates pending replies, and cancellation propagates to the wire request.
  /// Invalid query values, refusals, and malformed replies fail the future.
  public CompletableFuture<Result> probe(Query query) {
    Objects.requireNonNull(query, "query");
    try {
      var pinned = ServeChannel.pinned(channel, channel.generation(), () -> {});
      var params = query.toJson();
      SCHEMA.validate(params, "params");
      query.columns().forEach(Column::checkSpan);
      return Calls.request(
          pinned, METHOD, params, SCHEMA, "result", json -> readResult(json, query));
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  private static Result readResult(Object json, Query query) {
    var snapshot = Wire.string(json, "snapshot");
    var registry = Wire.string(json, "registry");
    if (!query.snapshot().equals(snapshot) || !query.registry().equals(registry)) {
      throw new IllegalArgumentException("Reply did not echo the snapshot and registry digests");
    }
    return new Result(
        snapshot,
        registry,
        Wire.string(json, "dimension"),
        readAnswers(Wire.array(json, "columns"), query.columns()),
        readBlocks(Wire.array(json, "blocks"), query.blockIds()));
  }

  private static List<Answer> readAnswers(List<Object> replies, List<Column> requested) {
    if (replies.size() != requested.size()) {
      throw new IllegalArgumentException("Reply column count differs from the request");
    }
    var answers = new ArrayList<Answer>(replies.size());
    for (int i = 0; i < replies.size(); i++) {
      var json = replies.get(i);
      var column = Column.read(json);
      if (!column.equals(requested.get(i))) {
        throw new IllegalArgumentException("Reply did not echo column at index " + i);
      }
      var status = Status.read(json);
      Optional<Hit> hit =
          switch (status) {
            case STURDY, BLOCKED ->
                Optional.of(new Hit(Wire.integer(json, "y"), Wire.string(json, "block")));
            case CLEAR, UNKNOWN -> Optional.empty();
          };
      answers.add(new Answer(column, status, hit));
    }
    return answers;
  }

  private static List<Block> readBlocks(List<Object> replies, List<String> requested) {
    if (replies.size() != requested.size()) {
      throw new IllegalArgumentException("Reply block count differs from the request");
    }
    var blocks = new ArrayList<Block>(replies.size());
    for (int i = 0; i < replies.size(); i++) {
      var json = replies.get(i);
      var id = Wire.string(json, "id");
      if (!id.equals(requested.get(i))) {
        throw new IllegalArgumentException("Reply did not echo block ID at index " + i);
      }
      blocks.add(new Block(id, Wire.flag(json, "listed")));
    }
    return blocks;
  }
}
