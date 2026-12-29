package org.assemblyengine.studio.serve;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.jspecify.annotations.Nullable;

/// Read-only comparison of saved rollback evidence through `ae serve`.
public final class ReceiptClient {
  private static final String METHOD = "ae/receipts/compareRollback";
  private static final Set<String> COMPARED_FIELDS =
      Set.of(
          "plan_id",
          "server",
          "snapshot",
          "receipts",
          "outcome",
          "dimension",
          "tick",
          "compared",
          "different",
          "left",
          "examples");
  private static final Set<String> UNAVAILABLE_FIELDS =
      Set.of("plan_id", "server", "snapshot", "receipts", "outcome", "reason");

  private final ServeChannel channel;

  public ReceiptClient(ServeChannel channel) {
    this.channel = Objects.requireNonNull(channel, "channel");
  }

  /// Compares on the connection current when called. Cancellation propagates to the wire request.
  /// The caller guards its active operation and site and marshals UI work to the event dispatch
  /// thread. Transport failures and malformed replies complete the future exceptionally.
  public CompletableFuture<RollbackComparison> compareRollback(Query query) {
    Objects.requireNonNull(query, "query");
    CompletableFuture<Object> wire;
    Map<String, Object> params;
    try {
      var pinned = ServeChannel.pinned(channel, channel.generation(), () -> {});
      params = params(query);
      wire = pinned.request(METHOD, params);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
    Function<Object, RollbackComparison> read =
        UnreadReply.reading(METHOD, result -> readReply(result, params));
    var reply =
        wire.handle(
            (result, failure) -> failure == null ? read.apply(result) : handleFailure(failure));
    reply.whenComplete((result, failure) -> {
      if (reply.isCancelled()) wire.cancel(false);
    });
    return reply;
  }

  private static Map<String, Object> params(Query query) {
    return Map.of(
        "plan_id", query.planId(),
        "server", query.server(),
        "snapshot", query.snapshot(),
        "receipts", query.receipts().stream().map(ReceiptClient::receiptParams).toList());
  }

  private static Map<String, Object> receiptParams(Receipt receipt) {
    return receipt
        .request()
        .<Map<String, Object>>map(request ->
            Map.of(
                "receipt_id", receipt.id(), "rolls_back", receipt.rollsBack(), "request", request))
        .orElseGet(() -> Map.of("receipt_id", receipt.id(), "rolls_back", receipt.rollsBack()));
  }

  private static RollbackComparison handleFailure(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null) {
      failure = failure.getCause();
    }
    if (failure instanceof ServeRefusal refusal) {
      if (refusal.code() == -32601) return new Unavailable(Reason.UNSUPPORTED);
      throw new CompletionException(ServeError.of(refusal));
    }
    throw new CompletionException(failure);
  }

  private static RollbackComparison readReply(Object result, Map<String, Object> params) {
    try {
      if (!(result instanceof Map<?, ?> fields)) {
        throw new IllegalArgumentException("Expected a comparison object");
      }
      // Equality checks nested receipt fields, omission of request, and execution order.
      for (var param : params.entrySet()) {
        if (!param.getValue().equals(fields.get(param.getKey()))) {
          throw new IllegalArgumentException("Reply did not echo " + param.getKey());
        }
      }
      return switch (text(fields, "outcome")) {
        case "compared" -> readCompared(fields);
        case "unavailable" -> readUnavailable(fields);
        default -> throw new IllegalArgumentException("Unknown comparison outcome");
      };
    } catch (RuntimeException bad) {
      throw new CompletionException(new MalformedReply(METHOD, bad));
    }
  }

  private static Compared readCompared(Map<?, ?> fields) {
    requireFields(fields, COMPARED_FIELDS);
    if (!(fields.get("examples") instanceof List<?> examples)
        || examples.size() > Compared.MAX_EXAMPLES) {
      throw new IllegalArgumentException("Expected an array of at most eight examples");
    }
    return new Compared(
        text(fields, "dimension"),
        integer(fields.get("tick"), "tick"),
        integer(fields.get("compared"), "compared"),
        integer(fields.get("different"), "different"),
        integer(fields.get("left"), "left"),
        examples.stream().map(ReceiptClient::coordinate).toList());
  }

  private static Unavailable readUnavailable(Map<?, ?> fields) {
    requireFields(fields, UNAVAILABLE_FIELDS);
    return new Unavailable(
        switch (text(fields, "reason")) {
          case "receipts" -> Reason.RECEIPTS;
          case "snapshot" -> Reason.SNAPSHOT;
          case "dimension" -> Reason.DIMENSION;
          case "early" -> Reason.EARLY;
          case "coverage" -> Reason.COVERAGE;
          case "overlap" -> Reason.OVERLAP;
          case "limit" -> Reason.LIMIT;
          case "unreadable" -> Reason.UNREADABLE;
          default ->
              throw new IllegalArgumentException("Unknown reason for unavailable comparison");
        });
  }

  private static At coordinate(Object value) {
    if (!(value instanceof List<?> axes) || axes.size() != 3) {
      throw new IllegalArgumentException("Expected three coordinates in each example");
    }
    return new At(
        Math.toIntExact(integer(axes.get(0), "example x")),
        Math.toIntExact(integer(axes.get(1), "example y")),
        Math.toIntExact(integer(axes.get(2), "example z")));
  }

  private static void requireFields(Map<?, ?> fields, Set<String> expected) {
    if (!fields.keySet().equals(expected)) {
      throw new IllegalArgumentException("Unexpected or missing comparison fields");
    }
  }

  private static String text(Map<?, ?> fields, String name) {
    if (fields.get(name) instanceof String text) return text;
    throw new IllegalArgumentException("Expected a string for " + name);
  }

  private static long integer(@Nullable Object value, String name) {
    if (value instanceof Long integer) return integer;
    throw new IllegalArgumentException("Expected an integer for " + name);
  }
}
