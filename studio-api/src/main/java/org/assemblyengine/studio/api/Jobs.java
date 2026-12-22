package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/// Runs published solvers of this module's component through Studio. Studio disables drawing tools
/// while a job owns the site and requests cancellation when the context closes.
public interface Jobs {
  /// Saves open, modified design files before asking the engine to start. A save failure prevents
  /// the solver from starting and appears in the update. Files already saved stay saved.
  ///
  /// @param request the solver and its design target
  /// @return a handle for this request, including while it waits to start
  /// @throws IllegalArgumentException if the solver ID or target arguments are malformed
  /// @throws IllegalStateException if this service is closed, a solve is already in progress, or
  ///   the request is refused locally, for example when the engine is unavailable
  OwnedJob start(Request request);

  /// Asks Studio to solve everything out of date, as its own command does. Studio chooses the
  /// elements and their order and opens the results in its review, so the module gets no handle to
  /// follow or stop it. Unless the builder has turned the preview off, Studio first shows the
  /// command and the elements, and nothing runs until the builder starts it there.
  ///
  /// @throws IllegalStateException if this service is closed or Studio can't start the solve now,
  ///   with the reason as its message
  /// @throws UnsupportedOperationException if the host has no such solve
  default void solveOutOfDate() {
    throw new UnsupportedOperationException("This host can’t solve everything out of date.");
  }

  /// The age of a retained solver stop relative to the site's design source revision.
  enum StopAge {
    /// The source revision still matches the revision at the start of the solve.
    CURRENT,
    /// The source revision has changed since the solve began.
    EARLIER
  }

  /// Looks up a stopped solve retained for the current engine connection. A new solve of the same
  /// element clears it once that solve starts, so one that is cancelled or refused first leaves it.
  /// Replacing an addressed value can retire that stop from the lookup.
  ///
  /// @param element the exact name of the element targeted by the solve
  /// @return the age of the retained stop report, or empty if none is available
  default Optional<StopAge> latestStop(String element) {
    return Optional.empty();
  }

  /// Identifies a published solver and one target in its design input. Prefer [#forElement(String,
  /// String)] when the element name is known.
  ///
  /// @param jobId the published solver name in this component, matching `[a-z][a-z0-9_]*`
  /// @param arguments immutable copy of either the single `element` entry or `path`, `line` and
  ///   `character` with optional `snapshot`. Use a slash-separated site-relative file path with no
  ///   empty, dot or parent segments. Positions are nonnegative decimal integers with a zero-based
  ///   line and UTF-16 column. A snapshot is a lowercase SHA-256 hex digest.
  /// @param stopReasonsForBuilders whether the first sentence of each stop can be shown directly to
  ///   builders. With false, the solver's wording is available in Details.
  record Request(String jobId, Map<String, String> arguments, boolean stopReasonsForBuilders) {
    /// Captures the target arguments. Studio checks their format when the request starts.
    ///
    /// @param jobId the published solver name in this component
    /// @param arguments the target entries described by [Request]
    /// @param stopReasonsForBuilders whether the first sentence of each stop is builder-facing
    /// @throws NullPointerException if the map, a key or a value is null
    public Request {
      arguments = Map.copyOf(arguments);
    }

    /// Creates a request whose solver wording stays in Details.
    ///
    /// @param jobId the published solver name in this component
    /// @param arguments the target entries described by [Request]
    public Request(String jobId, Map<String, String> arguments) {
      this(jobId, arguments, false);
    }

    /// Targets a unique named element and keeps the solver's own wording in Details.
    ///
    /// @param jobId the published solver name in this component
    /// @param element the exact element name to resolve in the checked design
    /// @return the name-bound request
    /// @throws IllegalArgumentException if the name is blank
    public static Request forElement(String jobId, String element) {
      return forElement(jobId, element, false);
    }

    /// Targets a unique named element. If a design check is needed, Studio waits for it and uses
    /// the retained location and snapshot. A binding that moves during the wait is refused.
    ///
    /// @param jobId the published solver name in this component
    /// @param element the exact element name to resolve in the checked design
    /// @param stopReasonsForBuilders whether the first sentence of each stop is builder-facing
    /// @return the name-bound request
    /// @throws IllegalArgumentException if the name is blank
    public static Request forElement(String jobId, String element, boolean stopReasonsForBuilders) {
      if (element.isBlank()) throw new IllegalArgumentException("An element name is required.");
      return new Request(jobId, Map.of("element", element), stopReasonsForBuilders);
    }
  }

  /// An integer cell coordinate in a solver report.
  ///
  /// @param x the cell index along the world's X axis
  /// @param y the cell's vertical index, increasing upward
  /// @param z the cell index along the world's Z axis
  record Cell(long x, long y, long z) {}

  /// The inclusive cell bounds reported by the solver.
  ///
  /// @param min the corner with the lowest index on each axis
  /// @param max the corner with the highest index on each axis
  record Box(Cell min, Cell max) {}

  /// The design setting the solver attributes a stop to.
  ///
  /// @param element the name of the element containing the setting
  /// @param member the declared setting name within the element
  /// @param row the zero-based list index, if the stop addresses a particular row
  /// @param field the field name within the addressed value, if the stop is that specific
  record Subject(String element, String member, OptionalInt row, Optional<String> field) {}

  /// A reported obstacle and the cells it concerns.
  ///
  /// @param reason the solver's wording, kept verbatim
  /// @param box the inclusive cell bounds of the stop
  /// @param subject the design setting to which the stop was attributed, if supplied
  record Stop(String reason, Box box, Optional<Subject> subject) {
    /// Creates a stop with no address in the design source.
    ///
    /// @param reason the solver's wording
    /// @param box the cells concerned
    public Stop(String reason, Box box) {
      this(reason, box, Optional.empty());
    }
  }

  /// Result data available independently of any edit the builder can review.
  ///
  /// @param summary the solver's outcome summary
  /// @param stops an immutable copy of the obstacles in solver order
  record Report(String summary, List<Stop> stops) {
    /// Copies the stop list so the report can be kept after the job closes.
    ///
    /// @param summary the solver's outcome summary
    /// @param stops the stops in the order reported by the solver
    /// @throws NullPointerException if the list or any stop is null
    public Report {
      stops = List.copyOf(stops);
    }
  }

  /// An observation of a solve request. A `done` result can have no edit to review, and a `failed`
  /// update after losing the engine connection can leave the worker's state unknown.
  ///
  /// @param state `pending`, `running`, `cancelling`, `done`, `stopped`, `failed`, `cancelled` or
  ///   `legacy-store`. The last value means the engine refused admission because the component's
  ///   earlier store must move.
  /// @param message the builder-facing status or explanation for this observation
  /// @param progress a fraction from zero to one, or `-1` when progress is indeterminate
  /// @param report the engine's terminal report when one was received, including on failure or
  ///   cancellation. Local updates and failures carry an empty value.
  record Update(String state, String message, double progress, Optional<Report> report) {
    /// Creates an observation without an engine report.
    ///
    /// @param state the observation's state as described by [Update]
    /// @param message the builder-facing status or explanation
    /// @param progress the fraction completed, or `-1` if indeterminate
    public Update(String state, String message, double progress) {
      this(state, message, progress, Optional.empty());
    }
  }

  /// The two views available while deciding a local job result.
  enum PreviewSide {
    /// The saved result, if one exists.
    BEFORE,
    /// The result being offered for acceptance.
    PROPOSED
  }

  /// A comparison prepared for the builder's review of a proposed result.
  ///
  /// @param before the saved result's overlay, or an empty overlay if there is no saved result
  /// @param proposed the overlay for the result offered for acceptance
  /// @param summary the text Studio shows in Review and uses for the accessible name and tooltip
  /// @param compactSummary a short form kept with the comparison. The current Review pane displays
  ///   the full summary.
  /// @param shown an EDT callback for synchronizing other contributions when Studio shows a side,
  ///   starting with [PreviewSide#PROPOSED]. Use [ProposedData#onDecision] for cleanup.
  record Preview(
      Viewport.Overlay before,
      Viewport.Overlay proposed,
      String summary,
      String compactSummary,
      Consumer<PreviewSide> shown) {
    /// Uses one text for both the full and short forms of the comparison summary.
    ///
    /// @param before the saved result's overlay, or an empty overlay
    /// @param proposed the proposed result's overlay
    /// @param summary the text to show in Review
    /// @param shown the callback invoked on the EDT when a side is shown
    public Preview(
        Viewport.Overlay before,
        Viewport.Overlay proposed,
        String summary,
        Consumer<PreviewSide> shown) {
      this(before, proposed, summary, summary, shown);
    }

    /// Captures both forms of the summary with the comparison overlays.
    ///
    /// @param before the saved result's overlay, or an empty overlay
    /// @param proposed the proposed result's overlay
    /// @param summary the full comparison text
    /// @param compactSummary the shorter form kept in the preview
    /// @param shown the callback invoked on the EDT when a side is shown
    /// @throws NullPointerException if any argument is null
    public Preview {
      Objects.requireNonNull(before);
      Objects.requireNonNull(proposed);
      Objects.requireNonNull(summary);
      Objects.requireNonNull(compactSummary);
      Objects.requireNonNull(shown);
    }
  }

  /// Read access to the proposed solved file in this job's undecided result.
  interface ProposedData {
    /// Reads the whole proposed file, including the solved envelope, on a background thread. Studio
    /// checks that the file still matches the engine's offer.
    ///
    /// @param maxBytes the inclusive byte limit
    /// @return the complete file as a new byte array
    /// @throws IllegalArgumentException if the limit is negative
    /// @throws IllegalStateException if called on the EDT or the proposal is no longer pending
    /// @throws Exception if the file is too large, changed or unavailable
    byte[] read(int maxBytes) throws Exception;

    /// Recheck on the EDT after a background read, before displaying the result.
    ///
    /// @return whether this result is still offered or under review
    boolean pending();

    /// Subscribes to a future decision while the result is pending. Closing the job directly
    /// releases its decision listeners without notifying them.
    ///
    /// @param listener receives `accepted`, `rejected` or `discarded` once. Discard includes
    ///   invalidation or replacement before review.
    /// @return a registration that removes this listener
    /// @throws IllegalStateException if the result is no longer pending
    Registration onDecision(Consumer<String> listener);

    /// Supplies an optional comparison during the terminal update, before Studio opens Review. If
    /// preparation fails, the builder can still review the files. Use [#onDecision] to restore
    /// other contributions when the proposal ends, including if preparation never runs.
    ///
    /// @param prepare a callable Studio runs in the background if it opens this result for review.
    ///   It may call [#read(int)] and must leave Swing and site files untouched.
    /// @throws IllegalStateException if the offer has ended, review has started or a comparison has
    ///   already been supplied
    void preparePreview(Callable<Preview> prepare);
  }

  /// A module-owned solve request. Closing drops subscriptions, revokes access to any proposed data
  /// and requests cancellation if the job is still active.
  interface OwnedJob extends Registration {
    /// {@return the latest recorded observation, which may be the initial pending update} Each
    /// returned value can be kept. The observation can still change while cancellation settles
    /// after the handle closes.
    Update current();

    /// Read this from the terminal update to supply a preview before Studio opens Review.
    ///
    /// @return read access to the proposed solved file while its result is undecided, or empty
    default Optional<ProposedData> proposedData() {
      return Optional.empty();
    }

    /// Subscribes to subsequent observations on the EDT. Read [#current()] separately for the
    /// initial update. The listener can receive updates during a call such as [#cancel()].
    ///
    /// @param listener the consumer of job observations
    /// @return a registration that removes only this subscription
    /// @throws IllegalStateException if the handle is closed
    Registration follow(Consumer<Update> listener);

    /// Requests cancellation and returns without waiting for the worker. Keep following updates for
    /// the outcome. A job can finish before the stop takes effect, and Studio can lose contact
    /// while it is still running. Calling this on a closed or finished handle has no effect.
    void cancel();
  }
}
