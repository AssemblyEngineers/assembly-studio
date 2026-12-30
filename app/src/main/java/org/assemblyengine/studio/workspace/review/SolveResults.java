package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Reads, checks and retires job results. Each fetch keeps its original connection and job owner
/// through preparation on the worker and publication on the event thread.
final class SolveResults {
  private static final int JOB_WAIT_SECONDS = 120;
  private static final int DISCARD_WAIT_SECONDS = 30;
  static final int SHORT_JOB = 12;

  record JobQuery(
      String id,
      long connection,
      JobPreviews.@Nullable Origin origin,
      @Nullable Instant received,
      JobPreviews.@Nullable Data data,
      @Nullable Callable<Jobs.Preview> preparation) {}

  record Fetched(
      JobReport report, @Nullable WorkspaceEdit edit, SolveReviews.@Nullable Single store) {}

  record PreviewResult(Fetched fetched, Jobs.@Nullable Preview preview, boolean previewFailed) {}

  record Run(StaleSolve command, long designGeneration) {}

  /// @param started the [System#nanoTime] before the engine read anything for the set
  record PreparedSet(
      StaleSolveEvents.Outcome outcome, List<SolveReviews.Member> members, long started) {
    PreparedSet {
      members = List.copyOf(members);
    }

    /// A cancel after the command ends still retires the set, including while binding its jobs.
    PreparedSet afterCancellation(Run run) {
      if (run.command().cancelled() && outcome instanceof StaleSolveEvents.ReviewSet set)
        return new PreparedSet(
            new StaleSolveEvents.Cancelled(set.jobs(), true), List.of(), started);
      return this;
    }
  }

  private final SiteScope scope;
  private final LanguageServer lsp;
  private final java.util.function.Supplier<Engine> engines;
  private final JobPreviews previews;
  private @Nullable JobClient jobs;
  private Runnable unsubscribeProgress = () -> {};

  private record Suggestion(String job, long connection) {}

  private volatile @Nullable Suggestion lastJob;
  private @Nullable Run running;
  private @Nullable Function<@Nullable Invocation, StaleSolveEvents.Outcome> staleRunner;
  private @Nullable Function<String, JobClient.Binding> setBindings;

  Path site() {
    return scope.root();
  }

  String store() {
    return scope.store();
  }

  SolverAcceptance acceptance() throws IOException {
    var world = scope.world();
    return world == null ? new SolverAcceptance(scope.root()) : new SolverAcceptance(world);
  }

  SolveResults(Path site, LanguageServer lsp) {
    this(site, lsp, () -> null);
  }

  SolveResults(Path site, LanguageServer lsp, java.util.function.Supplier<Engine> engines) {
    this(SiteScope.legacy(site), lsp, engines);
  }

  SolveResults(SiteScope scope, LanguageServer lsp, java.util.function.Supplier<Engine> engines) {
    this.scope = scope;
    this.lsp = lsp;
    this.engines = engines;
    previews = new JobPreviews(scope);
  }

  JobPreviews previews() {
    return previews;
  }

  void connect() {
    jobs = new JobClient(ServeChannel.over(lsp));
    try {
      // Progress supplies the suggested job. If unavailable, the builder enters the id.
      unsubscribeProgress =
          jobs.subscribeProgressWithGeneration(
              (progress, connection) -> {
                if (connection == lsp.connectionGeneration())
                  lastJob = new Suggestion(progress.job(), connection);
              },
              malformed -> {});
    } catch (RuntimeException unavailable) {
      // The service has nothing to subscribe to.
    }
  }

  void unsubscribeProgress() {
    unsubscribeProgress.run();
  }

  String lastJob() {
    var suggestion = lastJob;
    return suggestion != null && suggestion.connection() == lsp.connectionGeneration()
        ? suggestion.job()
        : "";
  }

  void suggest(String job) {
    lastJob = new Suggestion(job, lsp.connectionGeneration());
  }

  JobQuery query(String id) {
    suggest(id);
    long connection = lsp.connectionGeneration();
    var origin = previews.origin(id, connection);
    var data = previews.offered(id, origin);
    return new JobQuery(
        id,
        connection,
        origin,
        previews.received(id, connection),
        data,
        data == null ? null : data.preparation());
  }

  boolean current(JobQuery query) {
    return query.connection() == lsp.connectionGeneration()
        && previews.origin(query.id(), query.connection()) == query.origin();
  }

  boolean owns(SolveReviews.Single review) {
    return previews.origin(review.offer().job(), lsp.connectionGeneration()) == review.origin();
  }

  PreviewResult prepare(Proposal proposal, JobQuery query)
      throws IOException, InterruptedException {
    var fetched = fetch(proposal, query);
    if (fetched.store() == null || query.preparation() == null)
      return new PreviewResult(fetched, null, false);
    var preview =
        ExtensionCalls.call(
            fetched.store().origin().component(),
            "prepare " + fetched.store().origin().kind() + " preview",
            query.preparation(),
            () -> null);
    return new PreviewResult(fetched, preview, preview == null);
  }

  private JobClient jobClient(long connection) throws IOException {
    if (jobs == null)
      throw new IOException(
          "Studio is not connected to the engine. Open Engine settings to connect.");
    return jobs.onConnection(connection);
  }

  /// Gets the result and, when it has an edit, starts the proposal that previews it. Runs off the
  /// event thread.
  private Fetched fetch(Proposal proposal, JobQuery query)
      throws IOException, InterruptedException {
    var id = query.id();
    var origin = query.origin();
    JobClient.Result result;
    try {
      if (!current(query)) throw new LanguageServer.EngineRestartedException();
      result = jobClient(query.connection()).result(id).get(JOB_WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (ExecutionException | TimeoutException e) {
      var cause = e.getCause() == null ? e : e.getCause();
      if (cause instanceof MalformedReply) result = null;
      else if (cause instanceof IOException io) throw io;
      else throw new IOException("The engine did not return the job result.", cause);
    }
    var at = query.received() == null ? Instant.now() : query.received();
    if (result != null && result.edit().isEmpty()) {
      if (!result.job().equals(id))
        throw new IOException("The engine returned a different job’s result.");
      return new Fetched(JobReport.of(result, at), null, null);
    }
    var request =
        new SolverOffer.Request(
            id,
            origin == null ? null : origin.component(),
            origin == null ? null : origin.binding(),
            result,
            origin == null ? null : origin.survey(),
            checkFor(result));
    var acceptance = acceptance();
    var offer =
        acceptance.inspect(
            request, () -> origin != null && current(query), proposal::checkpointRolledBack);
    // Inspect refuses a result that was not read whole, or whose job Studio no longer has.
    var read = Objects.requireNonNull(result);
    var owner = Objects.requireNonNull(origin);
    var files = acceptance.preview(offer);
    var designs = acceptance.designTexts(List.of(offer)).getFirst();
    return new Fetched(
        JobReport.of(read, at),
        read.edit().orElseThrow(),
        new SolveReviews.Single(request, offer, owner, files, designs));
  }

  /// Selectors are captured with the review. The Engine also verifies them against its evidence.
  private @Nullable Invocation checkFor(JobClient.@Nullable Result result) {
    return result == null || !result.guarded() ? null : check(result.surveyGuard().isPresent());
  }

  @Nullable Invocation check(boolean survey) {
    var engine = engines.get();
    if (engine == null) return null;
    // The survey's capture is retained by the job. A different current selection is allowed.
    if (survey) return CheckSolve.invocation(engine, scope.root(), null, null);
    var context = lsp.context().orElse(null);
    var snapshot =
        context == null || context.snapshot() == null ? null : context.snapshot().selector();
    var registry =
        context == null || context.registry() == null ? null : context.registry().selector();
    return CheckSolve.invocation(engine, scope.root(), snapshot, registry);
  }

  Run startRun(long designGeneration) {
    running = new Run(new StaleSolve(), designGeneration);
    return running;
  }

  @Nullable Run running() {
    return running;
  }

  boolean finishRun(Run run) {
    if (running != run) return false;
    running = null;
    return true;
  }

  boolean canRun(boolean engineReady) {
    return engineReady || staleRunner != null;
  }

  PreparedSet prepareSet(
      Proposal proposal,
      Run run,
      @Nullable Invocation invocation,
      Consumer<StaleSolveEvents.Progress> progress)
      throws IOException, InterruptedException {
    lsp.dateDesigns().join();
    long started = System.nanoTime();
    var outcome =
        staleRunner != null
            ? staleRunner.apply(invocation)
            // canRun: without a runner of its own, a run starts only when an engine built this.
            : run.command().run(Objects.requireNonNull(invocation), progress);
    return prepareSet(proposal, run, outcome, invocation, started);
  }

  /// Binds each result to its element and reads what accepting it would save. Runs off the event
  /// thread. Every offer is checked as it would be on Accept, so a set Studio could never accept
  /// does not open.
  private PreparedSet prepareSet(
      Proposal proposal,
      Run run,
      StaleSolveEvents.Outcome outcome,
      @Nullable Invocation invocation,
      long started)
      throws IOException, InterruptedException {
    if (!(outcome instanceof StaleSolveEvents.ReviewSet set) || set.jobs().isEmpty())
      return new PreparedSet(outcome, List.of(), started);
    var acceptance = acceptance();
    var requests = new ArrayList<SolverOffer.Request>();
    var offers = new ArrayList<SolverOffer>();
    for (var job : set.jobs()) {
      // Matching asks the engine once per element; a cancel stops it here rather than at the end.
      if (run.command().cancelled()) return new PreparedSet(outcome, List.of(), started);
      var result = job.result().orElseThrow();
      var bound = setBindings != null ? setBindings.apply(job.element()) : binding(job.element());
      var check =
          result.guard().isPresent() && invocation != null ? CheckSolve.forBatch(invocation) : null;
      var request = new SolverOffer.Request(job.id(), job.component(), bound, result, null, check);
      requests.add(request);
      offers.add(acceptance.inspect(request, () -> true, proposal::checkpointRolledBack));
    }
    return new PreparedSet(outcome, members(acceptance, set, requests, offers), started);
  }

  /// Reads what Review shows of each offer. A later offer's design text is what it does to what the
  /// earlier ones leave.
  private static List<SolveReviews.Member> members(
      SolverAcceptance acceptance,
      StaleSolveEvents.ReviewSet set,
      List<SolverOffer.Request> requests,
      List<SolverOffer> offers)
      throws IOException {
    var designs = acceptance.designTexts(offers);
    var members = new ArrayList<SolveReviews.Member>();
    var received = Instant.now();
    for (int i = 0; i < offers.size(); i++) {
      var job = set.jobs().get(i);
      members.add(
          new SolveReviews.Member(
              job,
              requests.get(i),
              offers.get(i),
              acceptance.preview(offers.get(i)),
              designs.get(i),
              JobReport.of(job.result().orElseThrow(), received)));
    }
    return members;
  }

  /// The element's design file and solved members as the engine has them now, read apart from the
  /// result, so a result cannot name its own destination.
  private JobClient.Binding binding(String element) throws IOException, InterruptedException {
    if (jobs == null)
      throw new IOException(
          "Studio is not connected to the engine. Open Engine settings to connect.");
    var declared =
        lsp.elements().stream()
            .filter(e -> e.name().equals(element))
            .findFirst()
            .orElseThrow(() -> new IOException("The design has no element " + element + " now."));
    try {
      var members =
          new WorkspaceClient(ServeChannel.over(lsp))
              .members(
                  declared.path(),
                  new WorkspaceEdit.Position(declared.first(), declared.firstCharacter()))
              .get(JOB_WAIT_SECONDS, TimeUnit.SECONDS);
      return new JobClient.Binding(
          declared.path(), members.element().name(), members.solved().keySet());
    } catch (ExecutionException | TimeoutException e) {
      throw new IOException("The engine did not describe " + element + ".", e);
    }
  }

  /// A job id is meaningful only to the engine that issued it. Recheck the binding at dispatch
  /// because Review can queue this behind another operation.
  CompletableFuture<Void> discard(SolveReviews.Single review) {
    if (!owns(review))
      return CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
    try {
      return jobClient(review.origin().generation())
          .discard(review.offer().job())
          .orTimeout(DISCARD_WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (IOException | RuntimeException e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  static String discardFailure(String job, Throwable failure) {
    var cause = failure.getCause() == null ? failure : failure.getCause();
    return " The engine did not discard job "
        + job.substring(0, SHORT_JOB)
        + ": "
        + words(cause)
        + ". The accept stands, and the job’s directory stays until the session ends.";
  }

  /// What a failure says, without a final period, for a sentence that goes on.
  private static String words(Throwable cause) {
    var text =
        (cause.getMessage() == null ? cause.toString() : cause.getMessage())
            .replace("ae serve", "the engine");
    return text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
  }

  void jobsForTest(JobClient client) {
    jobs = client;
  }

  void staleSolveForTest(Function<@Nullable Invocation, StaleSolveEvents.Outcome> runner) {
    staleRunner = runner;
  }

  void setBindingsForTest(Function<String, JobClient.Binding> bindings) {
    setBindings = bindings;
  }
}
