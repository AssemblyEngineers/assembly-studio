package org.assemblyengine.studio.workspace.worldchange;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.assemblyengine.studio.workspace.command.SnapshotAge;
import org.jspecify.annotations.Nullable;

/// Captures a review and reads the facts the form shows beside it, on a worker.
///
/// This is the only part of the form that reads the disk to prepare a review. Everything the worker
/// reads is a final field or part of the [Request], and everything it learns travels back in the
/// [Outcome], so a worker the form has discarded cannot change what the form shows.
final class ReviewPreparation {
  // What MutationReview.unread leaves out, in the words the review's details use.
  static final String LEFT_OUT_FILES =
      "caches and annotations, engine job files, stores named by their contents such as snapshots, unfinished fetches, the plan’s renders, a top-level .git folder, and any plan this command does not apply";

  // A review that reached a limit did not finish, so it cannot say that Studio checked the files.
  // The limit's own message, shown first, names the folder or file where the review stopped.
  static final String LIMIT_LEFT_OUT =
      "Studio stopped before it had checked all of the site’s saved files, so this review cannot run the command. A review already leaves out "
          + LEFT_OUT_FILES
          + ", so the limit was reached in files it has to check. Move the folder named above out of the site, or the files in it that do not belong to the site, then review the command again.";

  /// What a review is prepared from: the inputs as the form held them when Review was pressed.
  record Request(
      MutationReview.Mode mode,
      Engine engine,
      Path configuration,
      String server,
      CommandTarget target,
      @Nullable SiteState remembered) {}

  /// This plan's earlier Apply on the server, which a roll back undid.
  ///
  /// @param rollback the receipt of the finished roll back, or null when none is on record
  /// @param modified that receipt file's date, or null
  record RolledBack(String apply, @Nullable String rollback, @Nullable Instant modified) {
    /// Names the earlier Apply a roll back undid, and which receipt did and when, as the Plan
    /// pane's own history does.
    ///
    /// @param date how the site names a receipt's date
    String describe(BiFunction<String, @Nullable Instant, String> date) {
      String text = "Apply " + CommandDefaults.shortId(apply) + " was rolled back";
      if (rollback == null) return text + ".";
      var when = date.apply(rollback, modified);
      return text
          + " by "
          + CommandDefaults.shortId(rollback)
          + ", "
          + Character.toLowerCase(when.charAt(0))
          + when.substring(1)
          + ".";
    }
  }

  record PriorApply(String activeReceipt, @Nullable RolledBack reversed) {
    private static final PriorApply NONE = new PriorApply("", null);
  }

  /// File-derived facts travel with the frozen command so a discarded worker cannot update the UI.
  ///
  /// @param counts what the plan of an Apply changes, or null when its cells can't be read
  record PreparedReview(
      MutationReview command,
      PlanEvidence.@Nullable CellCounts counts,
      @Nullable String serverNotice,
      String snapshotAge,
      String recordDate,
      PriorApply priorApply) {}

  /// How a preparation ended.
  sealed interface Outcome {}

  record Prepared(PreparedReview review) implements Outcome {}

  /// @param reason the review's own failure, or null when the problem was not one
  record Failed(String text, MutationReview.@Nullable Failure reason) implements Outcome {}

  /// The chosen servers file is in the site, where no review reads one.
  private static final class SiteRefusal extends Exception {
    private static final long serialVersionUID = 1L;

    SiteRefusal(String message) {
      super(message);
    }
  }

  private final Path site;
  private final MutationPanel.Capture capture;
  private @Nullable SwingWorker<PreparedReview, Void> worker;

  ReviewPreparation(Path site, MutationPanel.Capture capture) {
    this.site = site;
    this.capture = Objects.requireNonNull(capture);
  }

  /// Prepares the review on a worker and gives its outcome to `done` on the event thread.
  void start(Request request, Consumer<Outcome> done) {
    var job =
        new SwingWorker<PreparedReview, Void>() {
          @Override
          protected PreparedReview doInBackground() throws Exception {
            return captureReview(request);
          }

          @Override
          protected void done() {
            // A discarded worker can finish after a newer one started; close must still reach that.
            if (worker == this) worker = null;
            done.accept(outcome(this, request.mode()));
          }
        };
    worker = job;
    job.execute();
  }

  /// Cancels the worker that is preparing, if any.
  void close() {
    if (worker != null) worker.cancel(true);
  }

  private static Outcome outcome(
      SwingWorker<PreparedReview, Void> finished, MutationReview.Mode mode) {
    try {
      return new Prepared(finished.get());
    } catch (ExecutionException ex) {
      return failure(ex.getCause(), mode);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return new Failed("Review was interrupted.", null);
    } catch (CancellationException ex) {
      return new Failed("Review was cancelled.", null);
    }
  }

  private static Failed failure(@Nullable Throwable problem, MutationReview.Mode mode) {
    MutationReview.logRefusal(mode, problem);
    // A refusal and a review failure are always made with their words.
    if (problem instanceof SiteRefusal refused)
      return new Failed(Objects.requireNonNull(refused.getMessage()), null);
    String general = "Review could not be prepared. Check the inputs and local files.";
    if (!(problem instanceof MutationReview.ReviewException failure))
      return new Failed(general, null);
    var words = Objects.requireNonNull(failure.getMessage());
    return new Failed(
        switch (failure.reason()) {
          case LINK -> words;
          case LIMIT -> words + "\n\n" + LIMIT_LEFT_OUT;
          case TOO_LARGE_FOR_SERVER -> words;
          case CHANGED ->
              "A file changed while Studio was preparing the review. Review the command again.";
          case INVALID_CONFIGURATION ->
              "Server configuration is invalid or unavailable for this operation.";
          case INVALID_ARTIFACT ->
              mode == MutationReview.Mode.APPLY
                  ? "The selected plan or applied change could not be read. Choose another and review the"
                      + " command again."
                  : words;
          case LATER_STAGE ->
              "A later stage is still applied. Choose that stage or roll back all completed"
                  + " stages.";
          case RECONCILIATION_REQUIRED ->
              "Earlier records or the ownership index need repair. Inspect the site’s records"
                  + " before reviewing another world command. Studio has not repaired them.";
          case INVALID_INPUT -> "Check the paths, server name, and full plan or applied change ID.";
          default -> general;
        },
        failure.reason());
  }

  private PreparedReview captureReview(Request request) throws Exception {
    var configuration = request.configuration();
    var name = request.server();
    var target = request.target();
    // A review reads server keys, so the server file must be outside the site.
    var refusal = ServerFileLocation.refusal(site, configuration, false);
    if (refusal != null) throw new SiteRefusal(refusal);
    var id = target.id();
    var world = target.scope().inspection();
    var frozen =
        world == null
            ? capture.capture(request.mode(), request.engine(), site, configuration, name, id)
            : MutationReview.captureWorld(
                request.mode(), request.engine(), world, configuration, name, id);
    verifySelectedArtifact(target, frozen);
    var serverNotice =
        ServerChoices.changedSince(
            request.remembered(), frozen.config(), frozen.server().name(), serverFacts(frozen));
    var snapshotAge =
        world != null
            ? ""
            : frozen
                .planMetadata()
                .map(plan -> SnapshotAge.describe(site, plan.snapshot()))
                .orElse("");
    boolean applying = request.mode() == MutationReview.Mode.APPLY;
    var record =
        applying
            ? site.resolve(target.scope().store())
                .resolve("plans")
                .resolve(id)
                .resolve("manifest.json")
            : site.resolve(frozen.recordFolder()).resolve(id).resolve("receipt.json");
    return new PreparedReview(
        frozen,
        applying
            ? PlanEvidence.counts(
                (world == null
                        ? PlanInspection.inspect(site, id)
                        : PlanInspection.inspect(world.format(), id))
                    .cells())
            : null,
        serverNotice,
        snapshotAge,
        CommandDefaults.modified(record),
        applying ? priorApply(frozen, name, id) : PriorApply.NONE);
  }

  /// What the reviewed servers file said of the server, which is what the person confirms.
  private static SiteState.ServerFacts serverFacts(MutationReview review) {
    return new SiteState.ServerFacts(review.server().sandbox(), review.server().port());
  }

  private static void verifySelectedArtifact(CommandTarget target, MutationReview frozen)
      throws SiteRefusal, MutationReview.ReviewException {
    if (target.version() == null) return;
    if (frozen.mode() == MutationReview.Mode.APPLY) {
      var world = target.scope().world();
      var current =
          world == null
              ? PlanInspection.inspect(target.site(), target.id())
              : PlanInspection.inspect(world, target.id());
      if (target.changed(current.version()))
        throw new SiteRefusal(CommandForm.APPLY.selectionChangedReason());
      // Match the read to the capture before publishing it. The run revalidates the capture
      // again at launch, including the manifest and every file it recorded for this plan.
      frozen.checkInputs();
    } else {
      var record = Path.of(frozen.recordFolder(), target.id(), "receipt.json").toString();
      var fingerprint = frozen.receiptFileFingerprints().get(record);
      if (fingerprint == null || target.changed("sha256:" + fingerprint))
        throw new SiteRefusal(CommandForm.ROLLBACK.selectionChangedReason());
    }
  }

  private PriorApply priorApply(MutationReview frozen, String name, String id) {
    var receipts = frozen.receiptStore().receipts();
    var earlier =
        receipts.stream()
            .filter(receipt ->
                id.equals(receipt.planId())
                    && name.equals(receipt.server())
                    && receipt.kind().equals("apply")
                    && (receipt.state().equals("done") || receipt.state().equals("rolled_back")))
            .max(Comparator.comparing(receipt -> receipt.id()));
    if (earlier.isEmpty()) return PriorApply.NONE;

    var apply = earlier.get().id();
    // A finished rollback counts even if the engine stopped before updating the Apply receipt.
    var rollback =
        receipts.stream()
            .filter(receipt ->
                apply.equals(receipt.rollsBack())
                    && receipt.kind().equals("rollback")
                    && receipt.state().equals("done"))
            .max(Comparator.comparing(receipt -> receipt.id()));
    if (rollback.isPresent()) {
      var receipt = rollback.get().id();
      var date =
          modified(site.resolve(frozen.recordFolder()).resolve(receipt).resolve("receipt.json"));
      return new PriorApply("", new RolledBack(apply, receipt, date));
    }
    return earlier.get().state().equals("done")
        ? new PriorApply(apply, null)
        : new PriorApply("", new RolledBack(apply, null, null));
  }

  private static @Nullable Instant modified(Path file) {
    try {
      return Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant();
    } catch (IOException unavailable) {
      return null;
    }
  }
}
