package org.assemblyengine.studio.workspace.worldchange;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.ReceiptClient;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ComparisonFailure;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ReadResult;
import org.jspecify.annotations.Nullable;

/// Routes post-write reads through the same queue as manual commands so they share the site's
/// scheduling and cancellation rules. A stored snapshot may survive a failed registry read. Only a
/// complete pair can become the workspace's active inputs.
public final class OperationReadRunner implements OperationFollowThrough.Runner {
  private static final int FETCH_TIMEOUT_MS = 10 * 60_000;
  private static final int CHECK_TIMEOUT_MS = 120_000;
  private final LocalCommandRuns localCommandRuns;
  private final BiConsumer<String, String> publishPair;
  private final LanguageServer server;
  private final Supplier<? extends LocalCommandPanel.Run> receiptChecks;

  public OperationReadRunner(
      LocalCommandRuns localCommandRuns,
      BiConsumer<String, String> publishPair,
      LanguageServer server) {
    this(localCommandRuns, publishPair, server, OperationReadRunner::receiptCheck);
  }

  OperationReadRunner(
      LocalCommandRuns localCommandRuns,
      BiConsumer<String, String> publishPair,
      LanguageServer server,
      Supplier<? extends LocalCommandPanel.Run> receiptChecks) {
    this.localCommandRuns = localCommandRuns;
    this.publishPair = publishPair;
    this.server = server;
    this.receiptChecks = receiptChecks;
  }

  @Override
  public void read(List<Invocation> reads, @Nullable String staged, Consumer<ReadResult> done) {
    try {
      var fetch = new FetchWorld(reads);
      if (staged == null) fetchPair(fetch, done);
      else fetchMissingRegistry(fetch, staged, done);
    } catch (RuntimeException refused) {
      done.accept(new ReadResult(staged, false));
    }
  }

  private void fetchMissingRegistry(FetchWorld fetch, String staged, Consumer<ReadResult> done) {
    var entry =
        localCommandRuns.submit(
            "fetchRegistry",
            fetch.invocations().getLast(),
            new LocalCommandPanel.Run() {
              @Override
              public CommandReport run(Invocation invocation) {
                return fetch.resumeRegistry(invocation);
              }

              @Override
              public void cancel() {
                fetch.cancel();
              }
            },
            FETCH_TIMEOUT_MS);
    whenFinished(
        entry, () -> done.accept(readResult(entry, staged, storedDigest(entry.report(), true))));
  }

  private void fetchPair(FetchWorld fetch, Consumer<ReadResult> done) {
    var entry =
        localCommandRuns.submitFollowThroughFetch(
            fetch.invocations(),
            new LocalCommandRuns.BatchRun() {
              @Override
              public List<Invocation> invocations() {
                return fetch.invocations();
              }

              @Override
              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                return fetch.run(progress::fetchProgress);
              }

              @Override
              public void cancel() {
                fetch.cancel();
              }
            },
            FETCH_TIMEOUT_MS);
    whenFinished(
        entry,
        () -> {
          var batch = entry.batchReport();
          var children = batch == null ? List.<RenderBatch.Child>of() : batch.children();
          var snapshot =
              children.isEmpty() ? null : storedDigest(children.getFirst().report(), false);
          var registry =
              children.size() == 2 ? storedDigest(children.getLast().report(), true) : null;
          done.accept(readResult(entry, snapshot, registry));
        });
  }

  private static ReadResult readResult(
      LocalCommandRuns.Entry entry, @Nullable String snapshot, @Nullable String registry) {
    return entry.succeeded() && snapshot != null && registry != null
        ? new ReadResult(snapshot, true, registry)
        : new ReadResult(snapshot, false);
  }

  @Override
  public void publishRead(ReadResult result) {
    publishPair.accept(result.snapshot(), result.registry());
  }

  @Override
  public void compare(
      Operation operation,
      Query query,
      BooleanSupplier current,
      BiConsumer<@Nullable RollbackComparison, @Nullable ComparisonFailure> done) {
    var connection =
        server instanceof LanguageServerSession session ? session.connection().orElse(null) : null;
    if (connection == null
        || !connection.command().equals(List.of(operation.executable().toString(), "serve"))
        || !matchesWorld(operation)) {
      done.accept(null, ComparisonFailure.CONNECTION);
      return;
    }
    if (!operation.matchesComparison(query)) {
      done.accept(null, ComparisonFailure.TARGET);
      return;
    }
    // The process must still be the one whose site we checked when the request is sent.
    var channel = ServeChannel.over(server);
    long generation = connection.generation();
    var client = new ReceiptClient(ServeChannel.pinned(channel, generation, () -> {}));
    new BackgroundRead<>(
            BackgroundRead.readers(),
            Duration.ofSeconds(10),
            () -> comparisonTarget(operation, connection.site()))
        .result()
        .whenCompleteAsync(
            (targetFailure, failure) -> {
              if (!current.getAsBoolean()) return;
              if (channel.generation() != generation)
                done.accept(null, ComparisonFailure.CONNECTION);
              else if (failure != null) done.accept(null, comparisonFailure(failure));
              else if (targetFailure != null) done.accept(null, targetFailure);
              else
                // ServeChannel.over uses LiveLanguageServer's request deadline and cancellation.
                client
                    .compareRollback(query)
                    .whenCompleteAsync(
                        (result, error) -> {
                          if (channel.generation() != generation)
                            done.accept(null, ComparisonFailure.CONNECTION);
                          else if (error != null) done.accept(null, comparisonFailure(error));
                          else if (!matchesReviewedDimension(operation, result))
                            done.accept(null, ComparisonFailure.REPLY);
                          else done.accept(result, null);
                        },
                        SwingUtilities::invokeLater);
            },
            SwingUtilities::invokeLater);
  }

  private boolean matchesWorld(Operation operation) {
    var expected = operation.reads().isEmpty() ? null : operation.reads().getFirst().world();
    return expected == null
        || server instanceof LanguageServerSession session
            && session.world().filter(expected::sameScope).isPresent();
  }

  private static @Nullable ComparisonFailure comparisonTarget(
      Operation operation, Path connectedSite) {
    try {
      if (!operation.site().toRealPath().equals(connectedSite)) return ComparisonFailure.CONNECTION;
    } catch (IOException | SecurityException unavailable) {
      return ComparisonFailure.CONNECTION;
    }
    return operation.matchesReviewedTarget() ? null : ComparisonFailure.TARGET;
  }

  private static boolean matchesReviewedDimension(Operation operation, RollbackComparison result) {
    if (!(result instanceof Compared compared)) return true;
    var dimension =
        FetchWorld.reviewedDimension(
            operation.reads(), operation.executable(), operation.site(), operation.server());
    return compared.dimension().equals(dimension);
  }

  private static ComparisonFailure comparisonFailure(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null) {
      failure = failure.getCause();
    }
    if (failure instanceof TimeoutException) return ComparisonFailure.TIMEOUT;
    if (failure instanceof MalformedReply) return ComparisonFailure.REPLY;
    return ComparisonFailure.CONNECTION;
  }

  @Override
  public void check(Invocation check, Consumer<CheckEvents.@Nullable Result> done) {
    LocalCommandRuns.Entry entry;
    try {
      // The queue checks identity under the site lease, before it creates the process adapter.
      entry =
          localCommandRuns.submitChecked(
              "checkEvidence",
              check,
              receiptChecks,
              CHECK_TIMEOUT_MS,
              () -> receiptCheckRefusal(check));
    } catch (RuntimeException refused) {
      done.accept(null);
      return;
    }
    whenFinished(
        entry,
        () ->
            done.accept(
                entry.report() != null
                        && entry.report().observation() instanceof CommandReport.Check c
                    ? c.result()
                    : null));
  }

  private static @Nullable String receiptCheckRefusal(Invocation check) {
    var target = check.readTarget();
    if (target == null)
      return "The saved check has no reviewed engine. Open Check applied change against world to"
          + " review a new check.";
    return switch (target.validateExecutable(check.executable())) {
      case MATCH -> null;
      case CHANGED -> "The reviewed engine has changed. Restore it before retrying.";
      case UNAVAILABLE -> "Studio couldn’t access the reviewed engine. Restore access and retry.";
      case INVALID -> "Studio couldn’t verify the reviewed engine.";
    };
  }

  private static LocalCommandPanel.Run receiptCheck() {
    var evidence = new CheckEvidence();
    return new LocalCommandPanel.Run() {
      @Override
      public CommandReport run(Invocation invocation) {
        return evidence.run(invocation);
      }

      @Override
      public void cancel() {
        evidence.cancel();
      }
    };
  }

  private static @Nullable String storedDigest(@Nullable CommandReport report, boolean registry) {
    if (report == null
        || report.lifecycle().releaseBlocked()
        || !(report.observation() instanceof CommandReport.Fetch fetch)
        || !fetch.stored()) return null;
    var path = Objects.requireNonNull(fetch.path()); // A stored fetch has its path.
    if (path.contains("/registry/") != registry) return null;
    return FetchTiles.digest(path);
  }

  private static void whenFinished(LocalCommandRuns.Entry entry, Runnable then) {
    // The command may already have finished by the time we subscribe. Both the immediate
    // check and the completion event can observe it, but only one may advance recovery.
    class Completion implements Runnable {
      private final AtomicBoolean fired = new AtomicBoolean();

      @Override
      public void run() {
        if (!entry.running() && fired.compareAndSet(false, true)) {
          entry.unsubscribe(this);
          SwingUtilities.invokeLater(then);
        }
      }
    }
    var listener = new Completion();
    entry.subscribe(listener);
    listener.run();
  }
}
