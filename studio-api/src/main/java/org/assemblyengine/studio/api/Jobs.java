package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/// Starts published worker jobs, not arbitrary commands. Handles refer only to jobs started by this
/// module. Studio disables tools while a job owns the site; module close requests cancellation.
public interface Jobs {
  /// Saves open, modified design files before asking the engine to start. If a save fails, the job
  /// does not run and the handle reports a failed update with the reason.
  OwnedJob start(Request request);

  /// The source revision on which the latest stopped job ran.
  enum StopAge {
    CURRENT,
    EARLIER
  }

  /// EDT. Whether the latest job stopped on this design or before a source edit. Starting a new job
  /// and changing the engine connection clear the observation. Browsing files and saving solver
  /// output do not change it.
  default Optional<StopAge> latestStop(String element) {
    return Optional.empty();
  }

  /// Starts the named published solver of this module's component, never another component. Supply
  /// a retained element name with [#forElement], or `path`, `line` and `character`, with optional
  /// `snapshot`: a confined site-relative path, zero-based decimal positions and a retained
  /// snapshot's SHA-256 digest. `stopReasonsForBuilders` declares that the first sentence of each
  /// stop names the problem in builder-facing words. Older solvers should leave it false; their
  /// text stays under Details.
  record Request(String jobId, Map<String, String> arguments, boolean stopReasonsForBuilders) {
    public Request {
      arguments = Map.copyOf(arguments);
    }

    public Request(String jobId, Map<String, String> arguments) {
      this(jobId, arguments, false);
    }

    /// Targets a unique named element. When Studio saves unsaved edits, it waits for the design
    /// check and pins the checked location and snapshot. It never falls back to a disk position.
    public static Request forElement(String jobId, String element) {
      return forElement(jobId, element, false);
    }

    public static Request forElement(String jobId, String element, boolean stopReasonsForBuilders) {
      if (element.isBlank()) throw new IllegalArgumentException("An element name is required.");
      return new Request(jobId, Map.of("element", element), stopReasonsForBuilders);
    }
  }

  /// An integer cell coordinate in a solver report.
  record Cell(long x, long y, long z) {}

  /// Opposite inclusive corners of the cells named by the solver.
  record Box(Cell min, Cell max) {}

  /// The design setting that caused a stop. The optional row is the zero-based list index.
  record Subject(String element, String member, OptionalInt row, Optional<String> field) {}

  /// One stop in engine order, with the solver's reason verbatim. Older reports have no subject.
  record Stop(String reason, Box box, Optional<Subject> subject) {
    public Stop(String reason, Box box) {
      this(reason, box, Optional.empty());
    }
  }

  /// Immutable result data from the engine, independent of whether the job has an edit to preview.
  record Report(String summary, List<Stop> stops) {
    public Report {
      stops = List.copyOf(stops);
    }
  }

  /// A job observation. Completed output is offered through Studio's proposal review, never written
  /// to a world or silently accepted by an extension. Progress is a fraction from zero to one, or
  /// -1 when the worker has supplied no usable total. The report is present when the engine
  /// returned a terminal result, not for a local failure to start or observe a job. `legacy-store`
  /// means the engine refused admission because the component's old store must move.
  record Update(String state, String message, double progress, Optional<Report> report) {
    public Update(String state, String message, double progress) {
      this(state, message, progress, Optional.empty());
    }
  }

  /// The two views available while deciding a local job result.
  enum PreviewSide {
    BEFORE,
    PROPOSED
  }

  /// Immutable vector overlays and a short decision summary. Use an empty before overlay when there
  /// is no saved result. Studio initially shows proposed, then calls `shown` on the EDT whenever
  /// the displayed side changes so the module can update synchronized contributions. Supply
  /// `compactSummary` to keep the essential totals readable in the narrow Review dock. Studio
  /// always exposes the full `summary` in the accessible name and tooltip.
  record Preview(
      Viewport.Overlay before,
      Viewport.Overlay proposed,
      String summary,
      String compactSummary,
      Consumer<PreviewSide> shown) {
    public Preview(
        Viewport.Overlay before,
        Viewport.Overlay proposed,
        String summary,
        Consumer<PreviewSide> shown) {
      this(before, proposed, summary, summary, shown);
    }

    public Preview {
      Objects.requireNonNull(before);
      Objects.requireNonNull(proposed);
      Objects.requireNonNull(summary);
      Objects.requireNonNull(compactSummary);
      Objects.requireNonNull(shown);
    }
  }

  /// The staged solved file in this solver's guarded result. It names no other job or member.
  interface ProposedData {
    /// Background thread only. Reads the complete proposed file (including the solved envelope),
    /// never truncating. Refuses a negative limit, an oversized, changed or unavailable file, and a
    /// closed handle or decided review. Do not scan job directories.
    byte[] read(int maxBytes) throws Exception;

    /// EDT. Whether this result is still offered or under review. Recheck on the EDT after any
    /// background read before displaying it.
    boolean pending();

    /// EDT. Reports a subsequent terminal decision once: "accepted", "rejected" or "discarded"
    /// (including invalidation/replacement before review). A closed handle stops notifications.
    Registration onDecision(Consumer<String> listener);

    /// EDT. Supply an optional comparison during the terminal update, before Studio opens Review.
    /// Studio runs the callable in the background, where it can call [#read], and opens Review with
    /// the result. It never installs files here. Use [#onDecision] to restore module-owned
    /// contributions when the proposal ends, including if preparation fails or never runs.
    void preparePreview(Callable<Preview> prepare);
  }

  /// A module-owned job. Notifications and cancellation are EDT operations; closing cancels it.
  interface OwnedJob extends Registration {
    Update current();

    /// EDT. Present only while this job offers an undecided proposed solved file. Read this on the
    /// terminal update. A result with no proposed file has no capability.
    default Optional<ProposedData> proposedData() {
      return Optional.empty();
    }

    Registration follow(Consumer<Update> listener);

    void cancel();
  }
}
