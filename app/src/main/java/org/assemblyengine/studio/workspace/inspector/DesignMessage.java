package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.diagnostic;
import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.knownReason;
import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.unwrap;

import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.ServeError;
import org.jspecify.annotations.Nullable;

/// Builder-facing explanation and one repair, with verbatim details kept out of the main line.
///
/// A stop that names a setting offers that setting's own action first, and may also offer to show
/// where it stopped as a quieter `secondary` link.
public record DesignMessage(
    Kind kind, String text, String details, @Nullable Action action, @Nullable Action secondary) {
  public DesignMessage(Kind kind, String text, String details, @Nullable Action action) {
    this(kind, text, details, action, null);
  }

  public enum Kind {
    STATE("solve", "text-secondary"),
    WARNING("warning", "warning-text"),
    FINDING("error", "danger-text"),
    PROBLEM("error", "danger-text"),
    STOP("warning", "warning-text"),
    EARLIER_STOP("warning", "text-secondary");

    final String icon;
    final String token;

    Kind(String icon, String token) {
      this.icon = icon;
      this.token = token;
    }

    boolean stop() {
      return this == STOP || this == EARLIER_STOP;
    }
  }

  /// @param description what the action does in full, for its tooltip, when the label is short for
  ///   it, or null
  /// @param unavailable why the action cannot run yet, or null when it can
  public record Action(
      String id,
      String label,
      Runnable run,
      @Nullable String description,
      @Nullable String unavailable) {
    public Action(String id, String label, Runnable run, @Nullable String description) {
      this(id, label, run, description, null);
    }

    public void invoke() {
      if (unavailable == null) run.run();
    }

    Action before(Runnable first) {
      return new Action(
          id,
          label,
          () -> {
            first.run();
            run.run();
          },
          description,
          unavailable);
    }

    public Action(String id, String label, Runnable run) {
      this(id, label, run, null);
    }

    /// `action` when it has the id `id`, or null.
    static @Nullable Action matching(@Nullable Action action, String id) {
      return action != null && action.id().equals(id) ? action : null;
    }
  }

  /// The id of the action that reads settings again after a read failed.
  static final String RETRY_SETTINGS = "inspector.retry-settings";

  /// Says why settings could not be read, or null for a superseded reply that a request for the
  /// next snapshot will replace.
  static @Nullable DesignMessage loadProblem(Throwable failure, String headline, Runnable retry) {
    var cause = unwrap(failure);
    if (cause instanceof ServeError.ContentModified) return null;
    if (cause instanceof RecordedServe.MissingRecording missing) {
      return new DesignMessage(
          Kind.PROBLEM,
          "The demo does not include these settings.",
          missing.getMessage() + "\n" + missing.details(),
          null);
    }
    return new DesignMessage(
        Kind.PROBLEM,
        headline + knownReason(cause),
        diagnostic(cause),
        new Action(RETRY_SETTINGS, "Retry", retry));
  }
}
