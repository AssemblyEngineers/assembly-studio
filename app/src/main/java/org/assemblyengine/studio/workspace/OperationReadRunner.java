package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;

/// Routes post-write reads through the same queue as manual commands so they share the site's
/// scheduling and cancellation rules. A stored snapshot may survive a failed registry read. Only a
/// complete pair can become the workspace's active inputs.
final class OperationReadRunner implements OperationFollowThrough.Runner {
  private static final int FETCH_TIMEOUT_MS = 10 * 60_000;
  private static final int CHECK_TIMEOUT_MS = 120_000;
  private final LocalCommandRuns localCommandRuns;
  private final LongConsumer claimFetch;
  private final BiConsumer<String, String> publishPair;

  OperationReadRunner(
      LocalCommandRuns localCommandRuns,
      LongConsumer claimFetch,
      BiConsumer<String, String> publishPair) {
    this.localCommandRuns = localCommandRuns;
    this.claimFetch = claimFetch;
    this.publishPair = publishPair;
  }

  @Override
  public void read(
      List<Invocation> reads, String staged, Consumer<OperationFollowThrough.ReadResult> done) {
    var fetch = new FetchWorld(reads);
    LocalCommandRuns.Entry entry;
    try {
      if (staged != null) {
        entry =
            localCommandRuns.submit(
                "fetchRegistry",
                reads.getLast(),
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
            entry,
            () -> {
              String registry = storedDigest(entry.report(), true);
              boolean complete = entry.succeeded() && registry != null;
              if (complete) publishPair.accept(staged, registry);
              done.accept(new OperationFollowThrough.ReadResult(staged, complete));
            });
        return;
      }
      entry =
          localCommandRuns.submitBatch(
              "fetchWorld",
              reads,
              new LocalCommandRuns.BatchRun() {
                @Override
                public List<Invocation> invocations() {
                  return reads;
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
              FETCH_TIMEOUT_MS,
              () -> null);
    } catch (RuntimeException refused) {
      done.accept(new OperationFollowThrough.ReadResult(staged, false));
      return;
    }
    // A partial operation refresh must not change the working pair.
    claimFetch.accept(entry.id);
    whenFinished(
        entry,
        () -> {
          var batch = entry.batchReport();
          var children = batch == null ? List.<RenderBatch.Child>of() : batch.children();
          String snapshot =
              children.isEmpty() ? null : storedDigest(children.getFirst().report(), false);
          String registry =
              children.size() == 2 ? storedDigest(children.getLast().report(), true) : null;
          boolean complete = entry.succeeded() && snapshot != null && registry != null;
          if (complete) publishPair.accept(snapshot, registry);
          done.accept(new OperationFollowThrough.ReadResult(snapshot, complete));
        });
  }

  @Override
  public void check(Invocation check, Consumer<CheckEvents.Result> done) {
    var evidence = new CheckEvidence();
    LocalCommandRuns.Entry entry;
    try {
      entry =
          localCommandRuns.submit(
              "checkEvidence",
              check,
              new CheckEvidencePanel.Run() {
                @Override
                public CommandReport run(Invocation invocation) {
                  return evidence.run(invocation);
                }

                @Override
                public void cancel() {
                  evidence.cancel();
                }
              },
              CHECK_TIMEOUT_MS);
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

  private static String storedDigest(CommandReport report, boolean registry) {
    if (report == null
        || report.lifecycle().releaseBlocked()
        || !(report.observation() instanceof CommandReport.Fetch fetch)
        || !fetch.stored()
        || fetch.path().startsWith(".ae/registry/") != registry) return null;
    return FetchTiles.digest(fetch.path());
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
