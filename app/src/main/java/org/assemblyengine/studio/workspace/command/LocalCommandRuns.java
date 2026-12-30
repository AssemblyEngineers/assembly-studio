package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.cli.SiteListeners;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/** Session-only ownership of local command observations, independent of their dialogs. */
public final class LocalCommandRuns {
  public interface BatchRun {
    List<Invocation> invocations();

    RenderBatch.Result run(Entry progress);

    void cancel();
  }

  /// A possible write carries both a history change and a request to read the saved files.
  public enum HistoryChange {
    ACTIVITY,
    RESULTS,
    POSSIBLE_WRITE
  }

  public record TaskProgress(String title, String detail, long completed, long total, String unit) {
    TaskProgress(String title, String detail) {
      this(title, detail, 0, 0, "");
    }
  }

  static boolean supportsBackground(String operation) {
    return switch (operation) {
      case "fetchWorld", "planGeneration", "renderAll" -> true;
      default -> false;
    };
  }

  static final int ACTIVE_LIMIT = 8;
  static final int HISTORY_LIMIT = 100;
  static final long TEXT_LIMIT = 16L * 1024 * 1024;
  private final SiteCommandOwnership ownership;
  private final int historyLimit;
  private final long textLimit;

  public LocalCommandRuns() {
    this(new SiteCommandOwnership(), HISTORY_LIMIT, TEXT_LIMIT);
  }

  public LocalCommandRuns(SiteCommandOwnership ownership) {
    this(ownership, HISTORY_LIMIT, TEXT_LIMIT);
  }

  LocalCommandRuns(int historyLimit, long textLimit) {
    this(new SiteCommandOwnership(), historyLimit, textLimit);
  }

  LocalCommandRuns(SiteCommandOwnership ownership, int historyLimit, long textLimit) {
    this.ownership = Objects.requireNonNull(ownership);
    if (historyLimit < 1 || textLimit < 1)
      throw new IllegalArgumentException("Limits must be positive");
    this.historyLimit = historyLimit;
    this.textLimit = textLimit;
  }

  private final List<Entry> entries = new ArrayList<>();
  private final List<Runnable> historyListeners = new ArrayList<>();
  private final SiteListeners<Consumer<HistoryChange>> siteListeners = new SiteListeners<>();
  private final Runnable ownershipChanged = this::notifyHistoryListeners;
  private boolean quitting;
  private long nextId;

  public final class Entry {
    public final long id;
    public final String operation;
    public final Invocation invocation;
    public final List<Invocation> invocations;
    private final SiteScope scope;
    private final long startedAt = System.nanoTime();
    private LocalCommandPanel.@Nullable Run command;
    private @Nullable BatchRun batch;
    private final boolean batchCommand;
    private final boolean followThroughFetch;
    private @Nullable Supplier<? extends LocalCommandPanel.Run> single;
    private @Nullable Supplier<@Nullable String> preflight;
    private RenderBatch.@Nullable Result batchReport;
    private final List<Runnable> listeners = new ArrayList<>();
    private final List<Runnable> progressListeners = new ArrayList<>();
    private TaskProgress progress;
    private boolean backgrounded;
    private boolean openedInRun;
    private long endedAt;
    private @Nullable CommandReport report;
    private boolean running = true;
    private boolean cancellation;
    private boolean deadline;
    private boolean launched;
    private boolean reconciliationBlocked;
    private boolean reconciling;
    private Optional<CompletableFuture<Void>> terminationConfirmation = Optional.empty();
    private boolean terminationConfirmed;
    private volatile @Nullable Path canonicalSite;
    private volatile SiteCommandOwnership.@Nullable Lease lease;
    private SiteCommandOwnership.@Nullable Lease reservedLease;
    private SiteCommandOwnership.@Nullable Claim reservedClaim;
    private @Nullable Function<CommandReport, CompletionStage<CommandReport>> reconciliation;
    private @Nullable ConfirmedPlan confirmedPlan;

    public synchronized SiteState.@Nullable Planned planConfirmation() {
      return confirmedPlan == null ? null : confirmedPlan.plan();
    }

    public synchronized @Nullable String inPlaceManifest() {
      return confirmedPlan == null || !confirmedPlan.allInPlace()
          ? null
          : confirmedPlan.plan().manifestFingerprint();
    }

    /// A successful event is evidence for the exact publication observed after the command.
    public synchronized PlanEvents.@Nullable Finished finishedPlan(
        String id, @Nullable String version) {
      var planConfirmation = planConfirmation();
      if (version == null
          || planConfirmation == null
          || !version.equals(planConfirmation.manifestFingerprint())
          || !id.equals(planConfirmation.planId())
          || report == null
          || !(report.observation() instanceof CommandReport.Plan plan)
          || !(plan.result() instanceof PlanEvents.Finished finished)
          || !id.equals(finished.planId())
          || !planPath(id).equals(finished.path())) return null;
      return finished;
    }

    private Entry(
        String operation,
        Invocation invocation,
        Supplier<? extends LocalCommandPanel.Run> single,
        @Nullable Supplier<@Nullable String> preflight) {
      this(
          operation,
          invocation,
          single,
          preflight,
          invocation.world() == null
              ? SiteScope.legacy(invocation.directory())
              : new SiteScope(invocation.directory(), invocation.world()));
    }

    private Entry(
        String operation,
        Invocation invocation,
        Supplier<? extends LocalCommandPanel.Run> single,
        @Nullable Supplier<@Nullable String> preflight,
        SiteScope scope) {
      this.scope = scope;
      this.id = ++nextId;
      this.operation = operation;
      this.invocation = invocation;
      this.invocations = List.of(invocation);
      this.progress = new TaskProgress(taskTitle(), "");
      this.single = single;
      this.preflight = preflight;
      this.batchCommand = false;
      this.followThroughFetch = false;
    }

    private Entry(
        String operation,
        List<Invocation> invocations,
        BatchRun batch,
        Supplier<@Nullable String> preflight,
        boolean followThroughFetch) {
      this.id = ++nextId;
      this.operation = operation;
      this.invocations = List.copyOf(invocations);
      this.invocation = this.invocations.get(0);
      this.scope =
          invocation.world() == null
              ? SiteScope.legacy(invocation.directory())
              : new SiteScope(invocation.directory(), invocation.world());
      this.batch = batch;
      this.batchCommand = true;
      this.followThroughFetch = followThroughFetch;
      this.preflight = preflight;
      this.progress =
          operation.equals("renderAll") && invocations.size() > 1
              ? new TaskProgress(taskTitle(), "", 0, invocations.size(), "views")
              : new TaskProgress(taskTitle(), "");
    }

    public synchronized boolean running() {
      return running;
    }

    synchronized boolean backgrounded() {
      return backgrounded;
    }

    /// An active command appears in Run after detaching or when opened from close feedback.
    public synchronized boolean visibleInRunHistory() {
      return openedInRun || backgrounded || !running;
    }

    public synchronized void openInRun() {
      openedInRun = true;
    }

    public boolean retained() {
      synchronized (LocalCommandRuns.this) {
        return entries.contains(this);
      }
    }

    boolean background() {
      synchronized (this) {
        if (!running || backgrounded || cancellation || !supportsBackground(operation))
          return false;
        // Only the previewed plan, render and read-only fetch commands may be detached.
        if (operation.equals("planGeneration")) {
          var arguments = invocation.arguments();
          if (arguments.size() < 2
              || !arguments.get(0).equals("--json")
              || !arguments.get(1).equals("plan")) return false;
        } else if (!batchCommand) {
          return false;
        }
        backgrounded = true;
      }
      activityChanged();
      return true;
    }

    String taskTitle() {
      return switch (operation) {
        case "fetchWorld" -> "Fetching world";
        case "planGeneration" -> "Creating plan";
        case "renderAll" -> invocations.size() == 1 ? "Rendering view" : "Rendering views";
        default -> "Running command";
      };
    }

    public String historyTitle() {
      return switch (operation) {
        case "fetchWorld" -> "Fetch world";
        case "fetchRegistry" -> "Fetch block list";
        case "planGeneration" -> "Create plan";
        case "renderAll", "renderGeneration" ->
            invocations.size() == 1 ? "Render view" : "Render views";
        case "applyDryRun" -> "Apply dry run";
        case "checkEvidence" -> "Check applied change";
        case "worldSettlement" -> "Settle world";
        case "receiptNote" -> ReceiptNotePanel.TITLE;
        case "formatCheck" -> "Check formatting";
        case "formatRewrite" -> scope.world() == null ? "Format site" : "Format assembly";
        default -> "Run command";
      };
    }

    public synchronized String cancelLabel() {
      return launched ? "Stop" : "Cancel";
    }

    public synchronized boolean launched() {
      return launched;
    }

    public synchronized TaskProgress progress() {
      return progress;
    }

    public void renderProgress(int completed, @Nullable Invocation current) {
      var detail = new StringBuilder();
      if (completed > 0) {
        detail.append(invocations.get(completed - 1).arguments().get(6)).append(" ready");
      }
      if (current != null) {
        if (!detail.isEmpty()) detail.append(" · ");
        detail.append(current.arguments().get(6)).append(" rendering");
      }
      setProgress(
          invocations.size() == 1
              ? new TaskProgress(taskTitle(), detail.toString())
              : new TaskProgress(
                  taskTitle(), detail.toString(), completed, invocations.size(), "views"));
    }

    public void fetchProgress(boolean snapshot, long completed, long total) {
      setProgress(
          snapshot
              ? new TaskProgress("Fetching world snapshot", "", completed, total, "tiles")
              : new TaskProgress("Fetching block list", "World snapshot saved"));
    }

    private void setProgress(TaskProgress next) {
      List<Runnable> callbacks;
      synchronized (this) {
        if (!running || next.equals(progress)) return;
        progress = next;
        callbacks = List.copyOf(progressListeners);
      }
      notifyListeners(callbacks);
    }

    public synchronized void subscribeProgress(Runnable listener) {
      progressListeners.add(listener);
    }

    public synchronized void unsubscribeProgress(Runnable listener) {
      progressListeners.remove(listener);
    }

    public synchronized long elapsedNanos() {
      return (running ? System.nanoTime() : endedAt) - startedAt;
    }

    public long startedAt() {
      return startedAt;
    }

    public synchronized boolean succeeded() {
      if (cancellation || !finishedWithUsableResult()) return false;
      if (batchReport != null)
        return batchReport.children().stream()
            .allMatch(child -> child.status() == RenderBatch.Status.RENDERED);
      if (report == null) return false;
      return switch (report.observation()) {
        case CommandReport.Plan plan -> plan.result() instanceof PlanEvents.Finished;
        case CommandReport.Settled ignored -> true;
        case CommandReport.DryRun ignored -> true;
        case CommandReport.Fetch fetch -> fetch.stored();
        case CommandReport.Check check ->
            check.result() instanceof CheckEvents.Landed
                || check.result() instanceof CheckEvents.Differs;
        case null, default -> false;
      };
    }

    /// Formatting and inspection adapters explain their outcome in the report text. An observed
    /// exit makes that result available without assigning a success or failure to the report.
    public synchronized boolean hasReportOnlyResult() {
      return switch (operation) {
        case "formatCheck", "formatRewrite", "receiptNote" ->
            report != null
                && report.observation() == null
                && !terminationWasUnconfirmed()
                && report.lifecycle().direct() == ProcessRunner.DirectTermination.EXIT_OBSERVED;
        default -> false;
      };
    }

    public synchronized boolean dryRunCanRetry() {
      return !cancellation
          && finishedWithUsableResult()
          && report != null
          && report.observation() instanceof CommandReport.DryRunFailure;
    }

    public synchronized boolean planNeedsSolve() {
      return report != null
          && report.observation() instanceof CommandReport.Plan plan
          && plan.result() instanceof PlanEvents.Refused refused
          && refused.needsSolve();
    }

    synchronized boolean renderFailure() {
      return operation.equals("renderAll")
          && finishedWithUsableResult()
          && !cancellation
          && !succeeded();
    }

    public synchronized @Nullable CommandReport renderFailureReport() {
      if (!renderFailure()) return null;
      if (report != null) return report;
      if (batchReport != null) {
        for (var child : batchReport.children()) {
          if (child.status() != RenderBatch.Status.RENDERED && child.report() != null)
            return child.report();
        }
      }
      return null;
    }

    public List<EngineFinding> renderFindings() {
      var failure = renderFailureReport();
      return failure != null && failure.observation() instanceof CommandReport.Render render
          ? render.findings()
          : List.of();
    }

    /// Why a check could not judge the applied change, or none for any other run.
    public synchronized List<EngineFinding> uncheckedFindings() {
      return finishedWithUsableResult()
              && report != null
              && report.observation() instanceof CommandReport.Check check
              && check.result() instanceof CheckEvents.NotChecked unchecked
          ? unchecked.findings()
          : List.of();
    }

    public synchronized @Nullable String resultActionLabel() {
      if (!finishedWithUsableResult()) return null;
      if (!uncheckedFindings().isEmpty()) return "Show findings";
      if (operation.equals("planGeneration")
          && report != null
          && report.observation() instanceof CommandReport.Plan plan) {
        if (plan.result() instanceof PlanEvents.Finished) return "Show plan";
        if (plan.result() instanceof PlanEvents.Refused refused
            && refused.needsSolve()
            && !refused.solveElements().isEmpty()) return "Solve";
      }
      if (operation.equals("renderAll")) {
        if (!renderFindings().isEmpty()) return "Show findings";
        if (batchReport != null
            && batchReport.children().stream()
                .anyMatch(child -> child.status() == RenderBatch.Status.RENDERED)) {
          return "Show renders";
        }
      }
      return null;
    }

    public synchronized boolean releaseBlocked() {
      return running || reconciliationBlocked || processTerminationUnconfirmed();
    }

    public synchronized boolean processTerminationUnconfirmed() {
      return !terminationConfirmed && terminationWasUnconfirmed();
    }

    public synchronized boolean terminationWasUnconfirmed() {
      return requiresTermination(report) || (batchReport != null && batchReport.releaseBlocked());
    }

    private boolean finishedWithUsableResult() {
      // Exit confirmed after capture permits new work. It cannot validate the saved result.
      return !running && !reconciliationBlocked && !terminationWasUnconfirmed();
    }

    synchronized boolean followingTermination() {
      return terminationConfirmation
          .filter(future -> !future.isCompletedExceptionally())
          .isPresent();
    }

    synchronized boolean reconciliationBlocked() {
      return reconciliationBlocked;
    }

    synchronized boolean reconciling() {
      return reconciling;
    }

    public synchronized boolean cancellationRequested() {
      return cancellation;
    }

    synchronized boolean deadlineReached() {
      return deadline;
    }

    public synchronized @Nullable CommandReport report() {
      return report;
    }

    public synchronized RenderBatch.@Nullable Result batchReport() {
      return batchReport;
    }

    public String preview() {
      return invocations.stream().map(Invocation::preview).collect(Collectors.joining("\n\n"));
    }

    public synchronized String resultText() {
      var text = new StringBuilder();
      if (report != null) appendReport(text, report);
      if (batchReport != null) {
        if (batchReport.cancelled()) text.append("Cancellation was requested.\n");
        if (batchReport.evidenceTruncated()) text.append("Some command output is not shown.\n");
        for (var child : batchReport.children()) {
          text.append("\nCommand\n")
              .append(child.invocation().preview())
              .append("\n\nStatus: ")
              .append(
                  switch (child.status()) {
                    case RENDERED -> operation.equals("fetchWorld") ? "Fetched" : "Rendered";
                    case STOPPED -> "Stopped";
                    case NOT_STARTED -> "Not started";
                  })
              .append("\n");
          if (child.report() != null) appendReport(text, child.report());
        }
      }
      return text.toString();
    }

    private void appendReport(StringBuilder text, CommandReport value) {
      text.append(value.summary())
          .append("\n\nStandard output\n")
          .append(value.stdout())
          .append("\n\nStandard error\n")
          .append(value.stderr())
          .append("\n");
    }

    private long retainedText() {
      long size = report == null ? 0 : (batchCommand ? reportBytes(report) : reportSize(report));
      if (batchCommand) {
        size += preview().getBytes(StandardCharsets.UTF_8).length;
        if (batchReport != null)
          for (var child : batchReport.children())
            if (child.report() != null) size += reportBytes(child.report());
      }
      return size;
    }

    public synchronized void subscribe(Runnable listener) {
      listeners.add(listener);
    }

    public synchronized void unsubscribe(Runnable listener) {
      listeners.remove(listener);
    }

    public void cancel(boolean timedOut) {
      LocalCommandPanel.Run current;
      BatchRun currentBatch;
      List<Runnable> callbacks;
      synchronized (this) {
        if (!running) return;
        boolean newDeadline = timedOut && !deadline;
        if (timedOut) deadline = true;
        if (cancellation && !newDeadline) return;
        current = !cancellation && launched && !reconciling ? command : null;
        currentBatch = !cancellation && launched ? batch : null;
        cancellation = true;
        callbacks = List.copyOf(listeners);
      }
      notifyListeners(callbacks);
      if (backgrounded()) activityChanged();
      if (current != null) Thread.startVirtualThread(current::cancel);
      if (currentBatch != null) currentBatch.cancel();
    }

    private void notifyListeners(List<Runnable> callbacks) {
      for (Runnable listener : callbacks) {
        try {
          listener.run();
        } catch (RuntimeException ignored) {
          /* One observer cannot stop retention. */
        }
      }
    }

    private void activityChanged() {
      // A workspace submits from its resolved root and can detach immediately, even while
      // the worker is still checking that location. An alias joins that history on resolution.
      notifySiteHistory(historySite(), HistoryChange.ACTIVITY);
      notifyHistoryListeners();
    }

    private Path historySite() {
      // Once resolved, history belongs to that site even if the submitted alias is retargeted.
      var resolved = canonicalSite;
      return resolved == null ? invocation.directory() : resolved;
    }

    private boolean belongsTo(Path site) {
      return site.equals(historySite());
    }

    private boolean matchesSubmittedOrResolvedSite(Path site) {
      return belongsTo(site) || invocation.directory().equals(site);
    }

    private void execute(int timeoutMillis) {
      ScheduledExecutorService timer = null;
      ScheduledFuture<?> alarm = null;
      activityChanged();
      CommandReport value = null;
      RenderBatch.Result batchValue = null;
      boolean pending = reservedLease == null;
      boolean started = false;
      DesignFingerprint.Prepared plannedDesign = null;
      try {
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
        alarm = timer.schedule(() -> cancel(true), timeoutMillis, TimeUnit.MILLISECONDS);
        Path canonical = ownership.resolve(invocation.directory());
        if (reservedLease == null) {
          canonicalSite = canonical;
          if (!canonical.equals(invocation.directory()))
            notifySiteHistory(canonical, HistoryChange.ACTIVITY);
          lease = ownership.acquire(canonical);
          ownership.end();
          pending = false;
          if (lease == null)
            throw new IOException("Another command is using this site. Wait for it to finish.");
        } else if (!canonical.equals(canonicalSite)
            || !ownership.owns(reservedLease, canonicalSite)) {
          throw new IOException("Formatting can no longer start. Review the command again.");
        }
        prepareLaunch(canonical);
        if (operation.equals("planGeneration")) plannedDesign = preparePlan(canonical);
        started = beginLaunch();
        if (!started) {
          value = new CommandReport("Cancellation was requested before command start.", "", "");
        } else if (batch != null) {
          batchValue = runReviewedBatch();
        } else {
          // prepareLaunch built it: a launch that begins had no cancellation to skip it.
          value = Objects.requireNonNull(command).run(invocation);
          if (value == null) throw new IllegalStateException("Missing command report");
        }
      } catch (IOException | SecurityException failure) {
        value = commandFailure(failure, started, false);
      } catch (Throwable failure) {
        value = commandFailure(failure, started, true);
      } finally {
        if (pending) ownership.end();
        if (alarm != null) alarm.cancel(false);
        if (timer != null) timer.shutdownNow();
      }

      finishExecution(started, plannedDesign, value, batchValue);
    }

    /// Reconcile editor content while the site is still owned. A command whose process may still be
    /// running must keep the lease even after its report reaches history.
    private void finishExecution(
        boolean started,
        DesignFingerprint.@Nullable Prepared plannedDesign,
        @Nullable CommandReport value,
        RenderBatch.@Nullable Result batchValue) {
      var confirmed = confirmPlan(plannedDesign, value);
      var confirmation = terminationConfirmation(value, batchValue);
      if (reconciliation != null && confirmation.isEmpty()) {
        // Only a reserved command reconciles. It is a single command, so it has a report and a
        // claim.
        value = reconcile(Objects.requireNonNull(value));
        if (!requiresTermination(value) && !reconciliationBlocked())
          Objects.requireNonNull(reservedClaim).release();
      }
      if (batchCommand && batchValue == null && !started) {
        batchValue =
            new RenderBatch.Result(
                invocations.stream()
                    .map(i -> new RenderBatch.Child(i, RenderBatch.Status.NOT_STARTED, null))
                    .toList(),
                cancellationRequested(),
                false);
      }
      if (lease != null
          && !requiresTermination(value)
          && (batchValue == null || !batchValue.releaseBlocked())) lease.release();
      publishResult(value, batchValue, confirmed, confirmation);
      confirmation.ifPresent(
          stage -> stage.thenRunAsync(this::retireLateOwnership, Thread::startVirtualThread));
    }

    private void retireLateOwnership() {
      var value = reconciliation == null ? report() : reconcile(Objects.requireNonNull(report()));
      List<Runnable> callbacks;
      synchronized (this) {
        report = value;
        reconciling = false;
        terminationConfirmed = true;
        callbacks = List.copyOf(listeners);
      }
      // The report is already settled. A transferred lease still requires editor reconciliation.
      if (reservedClaim != null && !reconciliationBlocked()) reservedClaim.release();
      if (lease != null) lease.release();
      // A tracked process may have written files since the scan triggered by the saved report.
      publishFinishedHistory(value, batchReport(), callbacks);
    }

    private void prepareLaunch(Path canonical) throws IOException {
      if (!canonical.equals(ownership.resolve(invocation.directory())))
        throw new IOException("Site location changed.");
      if (operation.equals("planGeneration") || scope.world() != null) {
        if (scope.world() != null && !canonical.equals(scope.root()))
          throw new IOException("World location changed.");
        scope.checkCurrent();
      }
      if (preflight != null) {
        synchronized (this) {
          if (cancellation)
            throw new IOException("Cancellation was requested before command start.");
        }
        String refusal = preflight.get();
        if (refusal != null) throw new IOException(refusal);
      }
      // A cancellation during verification must never reach an adapter. The launch
      // barrier checks again in case the builder cancelled while it was being created.
      if (single != null && !cancellationRequested()) {
        command = Objects.requireNonNull(single.get());
      }
    }

    /// The cancellation path uses the same monitor to decide whether to signal a running process.
    private boolean beginLaunch() {
      synchronized (this) {
        if (cancellation) return false;
        launched = true;
      }
      activityChanged();
      return true;
    }

    private RenderBatch.Result runReviewedBatch() {
      var result = Objects.requireNonNull(Objects.requireNonNull(batch).run(this));
      if (!result.children().stream()
          .map(RenderBatch.Child::invocation)
          .toList()
          .equals(invocations))
        throw new IllegalStateException("Batch result does not match previewed commands.");
      return result;
    }

    private String planPath(String id) {
      return scope.store() + "/plans/" + id;
    }

    private DesignFingerprint.@Nullable Prepared preparePlan(Path site) {
      try {
        var previous =
            historyForCanonical(site, operation).reversed().stream()
                .filter(entry -> entry.id < id)
                .map(Entry::planConfirmation)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        return DesignFingerprint.prepare(
            scope.world() == null ? SiteScope.legacy(site) : scope, previous);
      } catch (IOException | SecurityException | IllegalArgumentException unreadable) {
        // Engine can still diagnose unreadable inputs, but Studio cannot confirm their identity.
        return null;
      }
    }

    private static CommandReport commandFailure(
        Throwable failure, boolean started, boolean unexpected) {
      if (!started) {
        var reason = unexpected ? failure.toString() : failure.getMessage();
        return new CommandReport(
            "Command was not started: " + reason,
            "",
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            null,
            "The command did not start.");
      }
      var summary =
          unexpected
              ? "Studio couldn’t collect the command result; local effects are uncertain. "
                  + "Inspect local files before retrying. "
              : "Studio couldn’t collect the command result: ";
      var detail =
          unexpected
              ? "Studio couldn’t read the command result. Some files may already have changed."
              : "Studio couldn’t read the command result.";
      return new CommandReport(
          summary + failure, "", "", ProcessRunner.Lifecycle.unknown(), null, detail);
    }

    private @Nullable ConfirmedPlan confirmPlan(
        DesignFingerprint.@Nullable Prepared plannedDesign, @Nullable CommandReport value) {
      if (cancellationRequested()
          || deadlineReached()
          || value == null
          || value.lifecycle().releaseBlocked()
          || !(value.observation() instanceof CommandReport.Plan plan)
          || !(plan.result() instanceof PlanEvents.Finished finished)) return null;
      var site = invocation.directory();
      if (!planPath(finished.planId()).equals(finished.path())) return null;
      var world = scope.world();
      PlanDesignInputs.Observation manifest;
      try {
        manifest =
            world == null
                ? PlanDesignInputs.observe(
                    site, finished.planId(), finished.alreadyInPlaceElements())
                : PlanDesignInputs.observe(
                    world, finished.planId(), finished.alreadyInPlaceElements());
      } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
        return null;
      }
      if (manifest.historical()) return null;
      String fingerprint = settlePlan(site, plannedDesign, manifest.inputs());
      var snapshot = optionValue(invocation.arguments(), "--snapshot");
      var registry = optionValue(invocation.arguments(), "--registry");
      var confirmation =
          new SiteState.Planned(
              finished.planId(),
              fingerprint,
              System.currentTimeMillis(),
              SiteArtifacts.digest(snapshot),
              SiteArtifacts.digest(registry),
              manifest.inputs().manifestFingerprint());
      var confirmed = confirmInspectedPlan(finished, confirmation, manifest.coversElements());
      return cancellationRequested() || deadlineReached() ? null : confirmed;
    }

    private record ConfirmedPlan(SiteState.Planned plan, boolean allInPlace) {}

    private ConfirmedPlan confirmInspectedPlan(
        PlanEvents.Finished finished, SiteState.Planned confirmation, boolean coversElements) {
      var unverified = confirmation.withStage(SiteState.StageChoice.UNKNOWN, List.of());
      if (!confirmation.hasExactInputs() || !planPath(finished.planId()).equals(finished.path()))
        return new ConfirmedPlan(unverified, false);
      var world = scope.world();
      var inspected =
          world == null
              ? PlanInspection.inspect(invocation.directory(), finished.planId())
              : PlanInspection.inspect(world, finished.planId());
      // hasExactInputs has established the fingerprint.
      if (!Objects.requireNonNull(confirmation.manifestFingerprint()).equals(inspected.version()))
        return new ConfirmedPlan(unverified, false);
      // Only a readable manifest has a version to match.
      var manifest = Objects.requireNonNull(inspected.manifest());
      if (manifest.historical()) return new ConfirmedPlan(unverified, false);
      var stage = inspectedStage(confirmation, manifest);
      return new ConfirmedPlan(
          confirmation.withStage(stage, List.of()),
          coversElements && alreadyInPlace(confirmation, inspected));
    }

    /// A reused plan ID can retain a manifest from another snapshot. Only findings for the recorded
    /// inputs can explain the empty cells in that manifest.
    private static boolean alreadyInPlace(
        SiteState.Planned confirmation, PlanInspection.Result inspected) {
      var manifest = Objects.requireNonNull(inspected.manifest());
      var recorded = manifest.provenance();
      return !manifest.blocking()
          && !manifest.releases()
          && inspected.cells().tally() != null
          && inspected.cells().tally().cells() == 0
          && Objects.requireNonNull(confirmation.snapshot())
              .equals(SiteArtifacts.digest(recorded.snapshot()))
          && Objects.requireNonNull(confirmation.registry())
              .equals(SiteArtifacts.digest(recorded.registry()));
    }

    private SiteState.StageChoice inspectedStage(
        SiteState.Planned confirmation, PlanInspection.Manifest manifest) {
      var observed = PlanConfirmations.inspectedStage(manifest);
      // The confirmation's digests came from these two options, and an inspected stage has a limit.
      var expected =
          PlanGeneration.invocation(
              invocation.executable(),
              invocation.directory(),
              Objects.requireNonNull(optionValue(invocation.arguments(), "--snapshot")),
              Objects.requireNonNull(optionValue(invocation.arguments(), "--registry")),
              PlanConfirmations.stageArgument(Objects.requireNonNull(observed.limit())),
              scope.world());
      return invocation.arguments().equals(expected.arguments())
          ? observed
          : SiteState.StageChoice.UNKNOWN;
    }

    private static @Nullable String settlePlan(
        Path site, DesignFingerprint.@Nullable Prepared prepared, PlanDesignInputs manifest) {
      if (prepared == null) return null;
      try {
        return prepared.settle(site, manifest);
      } catch (IOException | SecurityException | IllegalArgumentException unreadable) {
        // A finished command still gives a saved plan. Its date cannot stand in for input identity.
        return null;
      }
    }

    private CommandReport reconcile(CommandReport observed) {
      List<Runnable> callbacks;
      synchronized (this) {
        reconciling = true;
        callbacks = List.copyOf(listeners);
      }
      notifyListeners(callbacks);
      try {
        var value =
            Objects.requireNonNull(
                Objects.requireNonNull(reconciliation)
                    .apply(observed)
                    .toCompletableFuture()
                    .join());
        if (!value.lifecycle().equals(observed.lifecycle())
            || !value.stdout().equals(observed.stdout())
            || !value.stderr().equals(observed.stderr()))
          throw new IllegalStateException("Updating editors changed the saved command result.");
        return value;
      } catch (Throwable failure) {
        synchronized (this) {
          reconciliationBlocked = true;
        }
        return new CommandReport(
            observed.summary()
                + "\nOpen editors could not be updated. This site stays blocked: "
                + failure,
            observed.stdout(),
            observed.stderr(),
            observed.lifecycle());
      }
    }

    private void publishResult(
        @Nullable CommandReport value,
        RenderBatch.@Nullable Result batchValue,
        @Nullable ConfirmedPlan confirmed,
        Optional<CompletableFuture<Void>> terminationConfirmation) {
      List<Runnable> callbacks;
      synchronized (this) {
        report = value;
        confirmedPlan = confirmed;
        batchReport = batchValue;
        this.terminationConfirmation = terminationConfirmation;
        reconciling = false;
        command = null;
        single = null;
        preflight = null;
        batch = null;
        endedAt = System.nanoTime();
        running = false;
        callbacks = List.copyOf(listeners);
      }
      publishFinishedHistory(value, batchValue, callbacks);
    }

    private void publishFinishedHistory(
        @Nullable CommandReport value,
        RenderBatch.@Nullable Result batchValue,
        List<Runnable> callbacks) {
      var change =
          savedFilesMayHaveChanged(value, batchValue)
              ? HistoryChange.POSSIBLE_WRITE
              : HistoryChange.RESULTS;
      Set<Path> evicted;
      List<Runnable> historyCallbacks;
      synchronized (LocalCommandRuns.this) {
        evicted = trim();
        historyCallbacks = List.copyOf(historyListeners);
      }
      notifyListeners(callbacks);
      var site = historySite();
      notifySiteHistory(site, change);
      for (var affected : evicted) {
        if (!affected.equals(site)) notifySiteHistory(affected, HistoryChange.RESULTS);
      }
      notifyListeners(historyCallbacks);
    }

    private boolean savedFilesMayHaveChanged(
        @Nullable CommandReport value, RenderBatch.@Nullable Result batchValue) {
      return switch (operation) {
        case "worldSettlement" -> true;
        case "planGeneration",
            "renderGeneration",
            "renderAll",
            "fetchWorld",
            "fetchRegistry",
            "receiptNote",
            "formatRewrite" ->
            reportsPossibleWrite(value)
                || (batchValue != null
                    && batchValue.children().stream()
                        .anyMatch(child ->
                            child.status() == RenderBatch.Status.RENDERED
                                || reportsPossibleWrite(child.report())));
        default -> false;
      };
    }
  }

  private static boolean requiresTermination(@Nullable CommandReport report) {
    return report != null && report.lifecycle().releaseBlocked();
  }

  private static Optional<CompletableFuture<Void>> terminationConfirmation(
      @Nullable CommandReport report, RenderBatch.@Nullable Result batch) {
    var children =
        batch == null
            ? Stream.<CommandReport>empty()
            : batch.children().stream().map(RenderBatch.Child::report);
    var confirmations =
        Stream.concat(Stream.ofNullable(report), children)
            .filter(LocalCommandRuns::requiresTermination)
            .map(value -> value.lifecycle().terminationConfirmation())
            .toList();
    if (confirmations.isEmpty() || confirmations.stream().anyMatch(Optional::isEmpty))
      return Optional.empty();
    return Optional.of(
        CompletableFuture.allOf(
            confirmations.stream()
                .map(Optional::orElseThrow)
                .map(CompletionStage::toCompletableFuture)
                .toArray(CompletableFuture<?>[]::new)));
  }

  private static boolean reportsPossibleWrite(@Nullable CommandReport report) {
    if (report == null) return false;
    // An observed result can establish a saved artifact. Otherwise a process that got started
    // can leave partial files even if Studio could not collect a successful result.
    return switch (report.observation()) {
      case CommandReport.Stopped ignored -> false;
      case CommandReport.Fetch fetch when fetch.stored() -> true;
      case CommandReport.Plan plan when plan.result() instanceof PlanEvents.Finished -> true;
      case null, default -> report.lifecycle().launch() == ProcessRunner.Launch.LAUNCHED;
    };
  }

  public synchronized Entry submit(
      String operation, Invocation invocation, LocalCommandPanel.Run command, int timeoutMillis) {
    Objects.requireNonNull(operation);
    Objects.requireNonNull(invocation);
    Objects.requireNonNull(command);
    return submitEntry(new Entry(operation, invocation, () -> command, null), timeoutMillis);
  }

  synchronized Entry submitPlan(
      SiteScope scope,
      Invocation invocation,
      Supplier<? extends LocalCommandPanel.Run> command,
      int timeoutMillis,
      @Nullable Supplier<@Nullable String> preflight) {
    if (scope.world() == null || !scope.root().equals(invocation.directory()))
      throw new IllegalArgumentException("World plan scope mismatch");
    return submitEntry(
        new Entry("planGeneration", invocation, command, preflight, scope), timeoutMillis);
  }

  public synchronized Entry submitChecked(
      String operation,
      Invocation invocation,
      Supplier<? extends LocalCommandPanel.Run> command,
      int timeoutMillis,
      Supplier<@Nullable String> preflight) {
    Objects.requireNonNull(operation);
    Objects.requireNonNull(invocation);
    Objects.requireNonNull(command);
    Objects.requireNonNull(preflight);
    return submitEntry(new Entry(operation, invocation, command, preflight), timeoutMillis);
  }

  Entry submitReserved(
      String operation,
      Invocation invocation,
      LocalCommandPanel.Run command,
      int timeoutMillis,
      Path canonical,
      SiteCommandOwnership.Lease lease,
      Function<CommandReport, CompletionStage<CommandReport>> reconciliation) {
    Objects.requireNonNull(operation);
    Objects.requireNonNull(invocation);
    Objects.requireNonNull(command);
    Objects.requireNonNull(canonical);
    Objects.requireNonNull(reconciliation);
    SiteCommandOwnership.Claim claim = null;
    try {
      synchronized (this) {
        if (!ownership.owns(lease, canonical))
          throw new IllegalArgumentException("The reservation must own this site.");
        var entry = new Entry(operation, invocation, () -> command, null);
        entry.canonicalSite = canonical;
        entry.reservedLease = lease;
        entry.reconciliation = reconciliation;
        claim = ownership.claim(lease, canonical);
        entry.reservedClaim = claim;
        return submitEntry(entry, timeoutMillis);
      }
    } catch (RuntimeException | Error failure) {
      // Restoring a reservation whose caller has released it can publish a lease change.
      if (claim != null) claim.restore();
      throw failure;
    }
  }

  synchronized Entry submitBatch(
      String operation,
      List<Invocation> invocations,
      BatchRun batch,
      int timeoutMillis,
      Supplier<@Nullable String> preflight) {
    return submitBatch(operation, invocations, batch, timeoutMillis, preflight, false);
  }

  public synchronized Entry submitFollowThroughFetch(
      List<Invocation> invocations, BatchRun batch, int timeoutMillis) {
    return submitBatch("fetchWorld", invocations, batch, timeoutMillis, () -> null, true);
  }

  private Entry submitBatch(
      String operation,
      List<Invocation> invocations,
      BatchRun batch,
      int timeoutMillis,
      Supplier<@Nullable String> preflight,
      boolean followThroughFetch) {
    Objects.requireNonNull(operation);
    Objects.requireNonNull(batch);
    Objects.requireNonNull(preflight);
    var frozen = List.copyOf(invocations);
    if (operation.equals("fetchWorld")) FetchWorld.validate(frozen);
    else new RenderBatch(frozen);
    if (!frozen.equals(batch.invocations()))
      throw new IllegalArgumentException("Batch does not match previewed commands.");
    return submitEntry(
        new Entry(operation, frozen, batch, preflight, followThroughFetch), timeoutMillis);
  }

  private Entry submitEntry(Entry entry, int timeoutMillis) {
    if (timeoutMillis < 1) throw new IllegalArgumentException("Deadline must be positive.");
    if (quitting) throw new IllegalStateException("Studio is preparing to quit.");
    Path site = entry.invocation.directory().toAbsolutePath().normalize();
    if (entries.stream()
        .anyMatch(e ->
            e.releaseBlocked()
                && e.invocation.directory().toAbsolutePath().normalize().equals(site)))
      throw new IllegalStateException(
          "A command may still be running for this site. Check and stop it and its child processes"
              + " before trying again. Its output does not prove what changed in the world.");
    if (entries.stream().filter(Entry::releaseBlocked).count() >= ACTIVE_LIMIT)
      throw new IllegalStateException(
          "Eight commands are running or may still be running. Check and stop them before starting"
              + " another.");
    if (entry.reservedLease == null) ownership.begin();
    entries.add(entry);
    try {
      Thread.ofVirtual().name("studio-local-command").start(() -> entry.execute(timeoutMillis));
    } catch (RuntimeException | Error e) {
      entries.remove(entry);
      if (entry.reservedLease == null) ownership.end();
      throw e;
    }
    return entry;
  }

  public synchronized boolean blocked(Path site) {
    Path normalized = site.toAbsolutePath().normalize();
    return ownership.blocked(normalized)
        || entries.stream()
            .anyMatch(e ->
                e.releaseBlocked()
                    && e.invocation.directory().toAbsolutePath().normalize().equals(normalized));
  }

  public synchronized @Nullable Entry leaseHolder(Path site) {
    return entries.stream()
        .filter(entry ->
            ownership.owns(entry.reservedLease == null ? entry.lease : entry.reservedLease, site))
        .findFirst()
        .orElse(null);
  }

  private void notifyHistoryListeners() {
    List<Runnable> callbacks;
    synchronized (this) {
      callbacks = List.copyOf(historyListeners);
    }
    for (var callback : callbacks) {
      try {
        callback.run();
      } catch (RuntimeException ignored) {
        /* One observer cannot stop ownership. */
      }
    }
  }

  private void notifySiteHistory(Path canonicalSite, HistoryChange change) {
    siteListeners.publish(canonicalSite, listener -> listener.accept(change));
  }

  /// Observes history for a workspace's resolved root, without resolving it on the event thread.
  public Runnable onHistoryChange(Path canonicalSite, Consumer<HistoryChange> listener) {
    return siteListeners.add(canonicalSite, listener);
  }

  public synchronized List<Entry> history(Path site, String operation) {
    // Dialog history can reopen the command under the path spelling shown in its preview.
    return history(site.toAbsolutePath().normalize(), operation, true);
  }

  public synchronized List<Entry> historyForCanonical(Path site, String operation) {
    return history(site, operation, false);
  }

  /// Only the verification that requested a follow-through fetch may publish its inputs. The
  /// command can outlive that verification or its window and still appear in Run.
  public synchronized List<Entry> manualFetchesForCanonical(Path site) {
    return historyForCanonical(site, "fetchWorld").stream()
        .filter(entry -> !entry.followThroughFetch)
        .toList();
  }

  private List<Entry> history(Path site, String operation, boolean includeSubmittedPath) {
    return entries.stream()
        .filter(e ->
            e.operation.equals(operation)
                && (includeSubmittedPath
                    ? e.matchesSubmittedOrResolvedSite(site)
                    : e.belongsTo(site)))
        .toList();
  }

  /// Projects retained results and detached work for the site, newest submission first.
  public synchronized List<Entry> runHistoryForCanonical(Path canonicalSite) {
    return entries.reversed().stream()
        .filter(e -> e.belongsTo(canonicalSite) && e.visibleInRunHistory())
        .toList();
  }

  public synchronized @Nullable Entry backgroundTask(Path normalizedSite) {
    for (int i = entries.size() - 1; i >= 0; i--) {
      var entry = entries.get(i);
      if (entry.matchesSubmittedOrResolvedSite(normalizedSite)
          && entry.backgrounded()
          && entry.running()) return entry;
    }
    return null;
  }

  synchronized void subscribeHistory(Runnable listener) {
    if (historyListeners.isEmpty()) ownership.subscribe(ownershipChanged);
    historyListeners.add(listener);
  }

  synchronized void unsubscribeHistory(Runnable listener) {
    if (historyListeners.remove(listener) && historyListeners.isEmpty())
      ownership.unsubscribe(ownershipChanged);
  }

  synchronized int historyListenerCount() {
    return historyListeners.size() + siteListeners.size();
  }

  public synchronized boolean prepareQuit() {
    if (quitting || active() || !ownership.prepareQuit()) return false;
    quitting = true;
    return true;
  }

  public synchronized void resumeAfterQuit() {
    quitting = false;
    ownership.resumeAfterQuit();
  }

  public synchronized boolean active() {
    return entries.stream().anyMatch(Entry::releaseBlocked);
  }

  private Set<Path> trim() {
    Set<Path> evicted = new HashSet<>();
    while (entries.stream().filter(e -> !e.releaseBlocked()).count() > historyLimit
        || entries.stream().filter(e -> !e.releaseBlocked()).mapToLong(Entry::retainedText).sum()
            > textLimit) {
      var oldest = entries.stream().filter(e -> !e.releaseBlocked()).findFirst().orElseThrow();
      entries.remove(oldest);
      evicted.add(oldest.historySite());
    }
    return evicted;
  }

  /// Keep the original spelling for verification against the plan command factory. A shortened
  /// selector can reach the engine, but does not identify a saved input by itself.
  private static @Nullable String optionValue(List<String> arguments, String option) {
    int at = arguments.indexOf(option);
    if (at < 0 || at + 1 >= arguments.size()) return null;
    return arguments.get(at + 1);
  }

  private static long reportSize(CommandReport report) {
    return (long) report.summary().length()
        + report.stdout().length()
        + report.stderr().length()
        + observationSize(report);
  }

  private static long observationSize(CommandReport report) {
    if (report.observation() == null) return 0;
    long count =
        switch (report.observation()) {
          case CommandReport.Plan p ->
              switch (p.result()) {
                case PlanEvents.Finished f -> f.findings().size();
                case PlanEvents.Refused f -> f.findings().size();
                default -> 0;
              };
          case CommandReport.Check c ->
              switch (c.result()) {
                case CheckEvents.NotChecked f -> f.findings().size();
                default -> 0;
              };
          case CommandReport.Render render -> render.findings().size();
          case CommandReport.Fetch ignored -> 0;
          case CommandReport.DryRun ignored -> 0;
          case CommandReport.DryRunFailure ignored -> 0;
          case CommandReport.Stopped ignored -> 0;
          case CommandReport.Settled ignored -> 0;
        };
    // Include duplicated strings and conservative per-finding object overhead.
    return 2L * report.stdout().length() + 256L * count;
  }

  private static long reportBytes(CommandReport report) {
    return (long) report.summary().getBytes(StandardCharsets.UTF_8).length
        + report.stdout().getBytes(StandardCharsets.UTF_8).length
        + report.stderr().getBytes(StandardCharsets.UTF_8).length
        + observationSize(report);
  }
}
