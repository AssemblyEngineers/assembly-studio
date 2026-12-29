package org.assemblyengine.studio.tools;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ToolClient;
import org.jspecify.annotations.Nullable;

/// The tool session's three engine subscriptions, and the gate that drops what an ended connection
/// sent.
///
/// The channel delivers on its reader thread. Each notification captures the lifetime there, before
/// it is queued for the EDT, and is dropped on the EDT if [#invalidate] or [#close] ran in between.
/// A replacement connection can hand out the same generation and session ids, so only this lifetime
/// tells a queued notification from the old connection apart from one for the new tool. Every
/// [Updates] call runs on the EDT.
final class WorkerNotifications {
  /// What the session does with a notification that is still current.
  interface Updates {
    void preview(ToolClient.Preview preview, long arrived);

    void progress(JobClient.Progress progress, long arrived);

    void stopped(WorkerStop stop, long arrived);

    /// An `ae/worker/stopped` whose parameters do not follow the contract.
    void malformedStop(Map<String, Object> params);

    void failed(MalformedReply failure);
  }

  /// A worker stop as the contract gives it. Ids are per connection, so the receiver compares them
  /// only with ids from the connection the stop arrived on.
  record WorkerStop(String reason, List<String> sessions, List<String> jobs) {
    private static final Set<String> REASONS =
        Set.of("overflow", "exited", "unresponsive", "cancel_timeout", "tool_failure");

    WorkerStop {
      sessions = List.copyOf(sessions);
      jobs = List.copyOf(jobs);
    }

    /// Empty for an unknown reason, a missing list or an id that is not a string.
    static Optional<WorkerStop> parse(Map<String, Object> params) {
      if (!(params.get("reason") instanceof String reason) || !REASONS.contains(reason))
        return Optional.empty();
      var sessions = ids(params.get("sessions"));
      var jobs = ids(params.get("jobs"));
      if (sessions == null || jobs == null) return Optional.empty();
      return Optional.of(new WorkerStop(reason, sessions, jobs));
    }

    private static @Nullable List<String> ids(@Nullable Object value) {
      if (!(value instanceof List<?> list)) return null;
      if (!list.stream().allMatch(id -> id instanceof String)) return null;
      return list.stream().map(String.class::cast).toList();
    }
  }

  private final List<Runnable> subscriptions;
  private final Updates updates;
  // Read on the reader thread when a notification arrives, and again on the EDT before it runs.
  private volatile long lifetime;
  private boolean closed;

  // Each notification comes with the connection it was read from. Ids are per connection, so one
  // from another connection than the tool's or job's is not about them.
  WorkerNotifications(ServeChannel channel, Updates updates) {
    this.updates = updates;
    subscriptions =
        List.of(
            new ToolClient(channel)
                .subscribePreviewWithGeneration(
                    (preview, arrived) -> deliver(() -> updates.preview(preview, arrived)),
                    failure -> deliver(() -> updates.failed(failure))),
            new JobClient(channel)
                .subscribeProgressWithGeneration(
                    (progress, arrived) -> deliver(() -> updates.progress(progress, arrived)),
                    failure -> deliver(() -> updates.failed(failure))),
            channel.subscribeWithGeneration(
                "ae/worker/stopped", (params, arrived) -> deliver(() -> stopped(params, arrived))));
  }

  private void stopped(Map<String, Object> params, long arrived) {
    WorkerStop.parse(params)
        .ifPresentOrElse(
            stop -> updates.stopped(stop, arrived), () -> updates.malformedStop(params));
  }

  /// Drops every notification read so far that has not run yet. Call on the EDT.
  void invalidate() {
    lifetime++;
  }

  /// Unsubscribes all three and drops anything already queued. Call on the EDT.
  void close() {
    closed = true;
    subscriptions.forEach(Runnable::run);
  }

  private void deliver(Runnable task) {
    long arrived = lifetime;
    Runnable checked =
        () -> {
          if (!closed && arrived == lifetime) task.run();
        };
    if (SwingUtilities.isEventDispatchThread()) checked.run();
    else SwingUtilities.invokeLater(checked);
  }
}
