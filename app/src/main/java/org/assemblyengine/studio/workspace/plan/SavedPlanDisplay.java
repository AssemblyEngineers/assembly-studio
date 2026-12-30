package org.assemblyengine.studio.workspace.plan;

import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.plan.SavedArtifactSelection.PlanPresentation;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// Which saved plan or receipt the Plan pane shows: choosing one, reading its files, publishing
/// what was read, and leaving it.
///
/// Every choice is a new [SavedArtifactSelection] subject, and the files of one subject are read at
/// a time. A read publishes only while its subject is still the one chosen, so a newer choice, a
/// receipt opened meanwhile or [#close] retires it. A plan whose catalog version changed during its
/// read is read again before it shows, since what was read may already be retired. Publishing calls
/// out to the window, which can change the choice, so each step after one checks it again.
public final class SavedPlanDisplay {
  /// What the window updates as the detail changes. Each runs one of its ordered lists of panes.
  public interface Updates {
    /// A plan's inspection reached the Plan pane and is still chosen. The preview follows it.
    void presented(
        SavedArtifactSelection.Plan plan, PlanProvenance inspected, PlanInspection.Result result);

    /// The preview returns to the design, whether or not a plan was on show.
    void left();

    /// Brings the Plan pane into view.
    void reveal();

    /// The choice changed, so the commands that act on it may have.
    void chosen();

    /// A plan's inspection is on show.
    void shown();

    /// The receipt's Roll back and Check follow what the window allows now.
    void receiptActions();

    /// A receipt is on show.
    void receiptShown();
  }

  /// A catalog reread updates the plan wherever the pane is. An explicit opening can reveal it.
  private enum Opening {
    IN_PLACE,
    REVEAL_PANE
  }

  private static final String READ_PLAN = "read-plan";
  private static final String READ_RECEIPT = "read-receipt";
  private static final String NOTHING_APPLIED =
      "Nothing has been applied to the world from this site.";

  private final SavedArtifactSelection selection;
  private final SiteArtifactReads reads;
  private final PlanStanding standing;
  private final SavedArtifactCatalog saved;
  private final PlanPane pane;
  private final ReceiptSummary receipts;
  private final WorkspaceProblems problems;
  private final Updates updates;
  private boolean closed;
  // The plan read on its way, and the one that closing the pane stopped.
  private @Nullable Runnable reading;
  private @Nullable Runnable stopped;

  /// @param selection the detail's subject, which this alone changes
  /// @param reads where the chosen plan's or receipt's files are read
  /// @param saved the published catalog, for what a receipt's list row already says
  /// @param receipts the receipt card the Plan pane shows in place of a plan
  /// @param problems reports a failed read, with Details and Retry
  public SavedPlanDisplay(
      SavedArtifactSelection selection,
      SiteArtifactReads reads,
      PlanStanding standing,
      SavedArtifactCatalog saved,
      PlanPane pane,
      ReceiptSummary receipts,
      WorkspaceProblems problems,
      Updates updates) {
    this.selection = selection;
    this.reads = reads;
    this.standing = standing;
    this.saved = saved;
    this.pane = pane;
    this.receipts = receipts;
    this.problems = problems;
    this.updates = updates;
  }

  /// The chosen plan, which commands act on before the Plan pane has read it, or null.
  public @Nullable String selectedPlanId() {
    return selection.subject() instanceof SavedArtifactSelection.Plan plan ? plan.id() : null;
  }

  public @Nullable String selectedReceiptId() {
    return selection.subject() instanceof SavedArtifactSelection.Receipt receipt
        ? receipt.id()
        : null;
  }

  /// The ID of the plan or receipt chosen, or null.
  public @Nullable String selectedId() {
    var subject = selection.subject();
    return subject == null ? null : subject.id();
  }

  /// The inspection on show, or null.
  public @Nullable PlanProvenance displayed() {
    return selection.displayedPlan();
  }

  /// The inspection on show when it is of the plan `id`, or null.
  public @Nullable PlanProvenance displayed(@Nullable String id) {
    var displayed = selection.displayedPlan();
    return displayed != null && displayed.id().equals(id) ? displayed : null;
  }

  /// Opens a saved plan to inspect, bringing the Plan pane into view.
  public void open(String id) {
    open(id, null);
  }

  /// Opens a saved plan to inspect, bringing the Plan pane into view.
  ///
  /// @param afterSelection runs once the plan is on show, if it still is then
  public void open(String id, @Nullable Runnable afterSelection) {
    open(id, Opening.REVEAL_PANE, afterSelection);
  }

  /// Shows a plan whose files another workflow has already read.
  void show(String id, SiteArtifactReads.PlanDisplay display) {
    showRead(choose(id), Opening.REVEAL_PANE, display, null);
  }

  /// Shows a plan inspected outside the site's saved files.
  public void showInspected(String id, PlanInspection.Result result) {
    if (closed) return;
    var plan = choose(id);
    var inspected = PlanProvenance.fromInspection(id, null, result);
    if (!selection.publishPlan(plan, inspected)) return;
    present(plan, inspected, result);
    updates.shown();
  }

  /// Retires the plan on show, so the preview returns to the design. A receipt on show stays.
  public void leavePlan() {
    if (closed) return;
    if (selection.leavePlan()) {
      reads.clearDetails();
      problems.clear(READ_PLAN);
      pane.clearPlan();
    }
    updates.left();
  }

  /// The Plan pane was closed. A plan it was still reading stays chosen, and its read stops until
  /// the pane is opened again. A plan on show stays.
  public void paneClosed() {
    if (!reads.readingPlan()) return;
    reads.clearDetails();
    stopped = reading;
  }

  /// The Plan pane was opened again. Reading a plan that another choice has since replaced does
  /// nothing.
  public void paneOpened() {
    var read = stopped;
    stopped = null;
    if (read != null) read.run();
  }

  public void openReceipt(String id) {
    if (closed) return;
    var receipt = selection.selectReceipt(id);
    reads.clearDetails();
    receipts.loading(saved.receiptMetadata(id));
    problems.clear(READ_PLAN);
    problems.clear(READ_RECEIPT);
    pane.showReceipt(receipts);
    pane.showSummary();
    readReceipt(receipt);
    if (!selection.isCurrent(receipt)) return;
    updates.reveal();
    updates.chosen();
  }

  /// Follows a newly published catalog: a receipt on show is read again, and the summary plan is
  /// replaced or read again when the catalog says so.
  public void refresh() {
    if (selection.subject() instanceof SavedArtifactSelection.Receipt receipt) {
      if (selection.refreshReceiptNow(reads.readingReceipt())) readReceipt(receipt);
      return;
    }
    var preferred = standing.summaryPlan();
    var freshness = standing.freshness();
    var plan =
        selection.followPlanCatalog(
            preferred,
            displayed(preferred) != null && standing.catalogUse(freshness, preferred).readWhole(),
            freshness.planVersion(selectedPlanId()),
            reads.readingPlan());
    if (plan == null) return;
    // What closing the pane stopped waits for it to be opened, and so does what replaces that.
    if (stopped != null) stopped = () -> read(plan, Opening.IN_PLACE, null);
    else read(plan, Opening.IN_PLACE, null);
  }

  /// Binds the commands that choose what the Plan pane shows: the newest plan or receipt, and a
  /// second read of the plan or receipt on show.
  public void bind(CommandBindings commands) {
    commands.bind(
        "go.newest-plan",
        () -> {
          // A completed plan can reuse an older publication, which the catalog lists after newer
          // files, so the facts' newest plan comes before the first listed.
          var preferred = saved.facts().newestPlan();
          pane.showSummary();
          open(preferred == null ? saved.artifacts().plans().getFirst().id() : preferred);
        },
        () -> saved.artifacts().plans().isEmpty() ? "No saved plans in this site." : null);
    commands.bind(
        "plan.show-history",
        () -> {
          updates.reveal();
          pane.showHistory();
        },
        () -> saved.artifacts().receipts().isEmpty() ? NOTHING_APPLIED : null);
    commands.bind(
        "go.newest-receipt",
        () -> openReceipt(saved.artifacts().receipts().getFirst().id()),
        () -> saved.artifacts().receipts().isEmpty() ? NOTHING_APPLIED : null);
    commands.bind(
        "plan.retry-read",
        () -> open(Objects.requireNonNull(selectedPlanId())), // planRetryReason needs one.
        this::planRetryReason);
    commands.bind(
        "receipt.retry-read",
        // The reason below refuses without a receipt.
        () -> openReceipt(Objects.requireNonNull(selectedReceiptId())),
        () ->
            selectedReceiptId() != null && receipts.retryAvailable()
                ? null
                : "There is no applied change to read again.");
  }

  private @Nullable String planRetryReason() {
    var displayed = displayed();
    return displayed != null
            && displayed.id().equals(selectedPlanId())
            && !reads.readingPlan()
            && pane.retryReadAvailable()
        ? null
        : "There is no plan to read again.";
  }

  /// Drops every read still on its way, and ignores later choices.
  public void close() {
    closed = true;
  }

  private void open(String id, Opening opening, @Nullable Runnable afterSelection) {
    if (closed) return;
    var plan = choose(id);
    read(plan, opening, afterSelection);
    updates.chosen();
  }

  private SavedArtifactSelection.Plan choose(String id) {
    boolean leavingReceipt = selection.subject() instanceof SavedArtifactSelection.Receipt;
    var plan = selection.selectPlan(id, PlanPresentation.INSPECTION);
    reads.clearDetails();
    if (leavingReceipt) pane.clearPlan();
    problems.clear(READ_RECEIPT);
    return plan;
  }

  private void read(
      SavedArtifactSelection.Plan plan, Opening opening, @Nullable Runnable afterSelection) {
    if (closed || !selection.isCurrent(plan)) return;
    problems.clear(READ_PLAN);
    reading = () -> read(plan, opening, afterSelection);
    stopped = null;
    var id = plan.id();
    var requestedVersion = standing.freshness().planVersion(id);
    reads.plan(
        id,
        display -> {
          var publishedVersion = standing.freshness().planVersion(id);
          // A catalog that arrived during this read may already have retired its result.
          if (!Objects.equals(requestedVersion, publishedVersion)
              && !Objects.equals(display.plan().version(), publishedVersion))
            read(plan, opening, afterSelection);
          else showRead(plan, opening, display, afterSelection);
        },
        failure -> {
          if (closed || !selection.isCurrent(plan)) return;
          problems.report(
              READ_PLAN,
              "Open plan",
              "Studio couldn’t open plan " + CommandDefaults.shortId(id) + ".",
              failure,
              () -> read(plan, opening, afterSelection));
        });
  }

  private void showRead(
      SavedArtifactSelection.Plan plan,
      Opening opening,
      SiteArtifactReads.PlanDisplay display,
      @Nullable Runnable afterSelection) {
    var id = plan.id();
    var inspected = PlanProvenance.fromInspection(id, display.modified(), display.plan());
    if (closed || !selection.publishPlan(plan, inspected)) return;
    problems.clear(READ_PLAN);
    present(plan, inspected, display.plan());
    if (!selection.isCurrent(plan)) return;
    if (opening == Opening.REVEAL_PANE) updates.reveal();
    if (!selection.isCurrent(plan)) return;
    if (afterSelection != null) afterSelection.run();
    if (closed || !selection.isCurrent(plan)) return;
    pane.showInspectionRecord(id, PlanBrowser.formatRecord(display.record()));
    updates.shown();
  }

  private void present(
      SavedArtifactSelection.Plan plan, PlanProvenance inspected, PlanInspection.Result result) {
    pane.showPlan(inspected.id(), result, standing.metadata(inspected), inspected.modified());
    if (closed || !selection.isCurrent(plan)) return;
    updates.presented(plan, inspected, result);
  }

  private void readReceipt(SavedArtifactSelection.Receipt receipt) {
    if (closed || !selection.isCurrent(receipt)) return;
    reads.receipt(
        receipt.id(),
        result -> showReceipt(receipt, result),
        failure -> receiptReadFailed(receipt, failure));
  }

  private void showReceipt(
      SavedArtifactSelection.Receipt receipt, SiteArtifactReads.ReceiptDisplay result) {
    if (closed || !selection.isCurrent(receipt)) return;
    var inspected = result.receipt().receipt();
    var details = saved.receiptDetails(receipt.id(), inspected);
    receipts.showReceipt(details.metadata(), result.receipt(), result.rollbackStoreProblem());
    problems.clear(READ_RECEIPT);
    receipts.recordDate(details.date());
    var plan =
        standing
            .freshness()
            .plan(inspected == null ? details.metadata().planId() : inspected.planId());
    if (plan != null) receipts.showPlanDate(plan.id(), saved.date(plan.id(), plan.modified()));
    updates.receiptActions();
    followReceiptRead(receipt);
    updates.receiptShown();
  }

  private void receiptReadFailed(SavedArtifactSelection.Receipt receipt, Throwable failure) {
    if (closed || !selection.isCurrent(receipt)) return;
    problems.report(
        READ_RECEIPT,
        "Open applied change",
        "Studio couldn’t open applied change " + CommandDefaults.shortId(receipt.id()) + ".",
        failure,
        () -> readReceipt(receipt));
    followReceiptRead(receipt);
  }

  /// A catalog published while the receipt was read asks for one more read of it.
  private void followReceiptRead(SavedArtifactSelection.Receipt receipt) {
    if (selection.takeReceiptRefresh(receipt)) readReceipt(receipt);
  }
}
