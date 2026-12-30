package org.assemblyengine.studio.workspace.command;

import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchRegistryEvents;
import org.assemblyengine.studio.cli.FetchSnapshotEvents;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/// Explains where a fetch stopped and what it had already saved.
final class FetchCommandFeedback {
  private static final String RAW_RESULT = " Open the raw result for details.";

  private FetchCommandFeedback() {}

  static String stoppedBeforeStart(
      RenderBatch.Result batch, RenderBatch.Child stopped, Predicate<String> snapshotInUse) {
    var step = Step.of(stopped);
    // Fetch only starts the block list step after the snapshot is saved.
    String previous =
        step == Step.SNAPSHOT ? "Nothing was fetched." : savedSnapshot(batch, snapshotInUse);
    return step.subject
        + " stopped with an error before it started. "
        + previous
        + " "
        + CommandReport.Stopped.DETAILS;
  }

  static String failure(RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    String failure = stepFailure(batch);
    String saved = savedSnapshot(batch, snapshotInUse);
    if (saved == null) return failure;
    // The pointer to the raw result follows both the failure and any saved work.
    return failure.endsWith(RAW_RESULT)
        ? failure.substring(0, failure.length() - RAW_RESULT.length()) + " " + saved + RAW_RESULT
        : failure + " " + saved;
  }

  private static @Nullable String savedSnapshot(
      RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    for (var child : batch.children()) {
      if (child.status() != RenderBatch.Status.RENDERED
          || Step.of(child) != Step.SNAPSHOT
          || child.report() == null
          || !(child.report().observation() instanceof CommandReport.Fetch fetch)
          || !fetch.stored()) continue;
      var digest = FetchTiles.digest(Objects.requireNonNull(fetch.path())); // It is stored.
      return digest != null && snapshotInUse.test(digest)
          ? "The world snapshot was saved and the site uses it."
          : "The world snapshot was saved.";
    }
    return null;
  }

  private static String stepFailure(RenderBatch.Result batch) {
    if (batch.cancelled()) return "Fetch cancelled." + RAW_RESULT;
    var stopped =
        batch.children().stream()
            .filter(child -> child.status() == RenderBatch.Status.STOPPED)
            .findFirst()
            .orElse(null);
    if (stopped == null) return "Fetch did not finish." + RAW_RESULT;
    var step = Step.of(stopped);
    String server = stopped.invocation().arguments().get(6);
    var report = stopped.report();
    if (report != null && CommandReport.Fetch.NOT_STORED.equals(report.observation())) {
      String described =
          step.describeRefusalOrFault(report.stdout(), server, stopped.invocation().store());
      if (described != null) return described;
    }
    return step.subject
        + " stopped for server "
        + server
        + ". Check the server and your servers file, then try again."
        + RAW_RESULT;
  }

  private enum Step {
    SNAPSHOT("The world snapshot fetch"),
    REGISTRY("The block list fetch");

    private final String subject;

    Step(String subject) {
      this.subject = subject;
    }

    // FetchWorld validates these command arguments before it creates the batch.
    static Step of(RenderBatch.Child child) {
      return child.invocation().arguments().get(2).equals("snapshot") ? SNAPSHOT : REGISTRY;
    }

    @Nullable String describeRefusalOrFault(String output, String server, String store) {
      // Only use details that validate against the expected event, command and server.
      if (this == SNAPSHOT) {
        var refusal = FetchSnapshotEvents.parse(output, 1, server, true, store);
        if (refusal instanceof FetchSnapshotEvents.Refused r && unauthorized(r.findings()))
          return credentials(server);
        var failure = FetchSnapshotEvents.parse(output, 4, server, true, store);
        return failure instanceof FetchSnapshotEvents.Failure f && f.kind().equals("io")
            ? connectionFailure(server, f.detail())
            : null;
      }
      var refusal = FetchRegistryEvents.parse(output, 1, server, store);
      if (refusal instanceof FetchRegistryEvents.Refused r && unauthorized(r.findings()))
        return credentials(server);
      var failure = FetchRegistryEvents.parse(output, 4, server, store);
      return failure instanceof FetchRegistryEvents.Failure f && f.kind().equals("io")
          ? connectionFailure(server, f.detail())
          : null;
    }

    private String credentials(String server) {
      return subject
          + " was refused by server "
          + server
          + ". Check the server credentials in your servers file."
          + RAW_RESULT;
    }

    private @Nullable String connectionFailure(String server, String path) {
      var uri = httpEndpoint(path);
      if (uri == null) return null;
      String address = uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
      String retry =
          ". Check that the server is running and its address in your servers file, then retry.";
      if ("/v1/info".equals(uri.getPath())) {
        return "Couldn’t reach or get a response from the server "
            + server
            + " at "
            + address
            + " while getting server information"
            + retry
            + RAW_RESULT;
      }
      return subject
          + " could not reach or get a response from the server at "
          + address
          + retry
          + RAW_RESULT;
    }
  }

  private static boolean unauthorized(List<EngineFinding> findings) {
    return findings.stream()
        .anyMatch(f -> f.code().equals("AE6001") && f.cause().equals("unauthorized"));
  }

  private static @Nullable URI httpEndpoint(String path) {
    try {
      var uri = URI.create(path);
      if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          && uri.getHost() != null) return uri;
    } catch (IllegalArgumentException ignored) {
      // A malformed URL cannot identify the server for a connection message.
    }
    return null;
  }
}
