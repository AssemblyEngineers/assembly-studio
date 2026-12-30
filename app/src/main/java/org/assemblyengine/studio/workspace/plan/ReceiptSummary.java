package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.plan.PlanPane.artifactFact;
import static org.assemblyengine.studio.workspace.plan.PlanPane.artifactFacts;
import static org.assemblyengine.studio.workspace.plan.PlanPane.exactText;
import static org.assemblyengine.studio.workspace.plan.PlanPane.exactValue;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.ReceiptEligibility;
import org.assemblyengine.studio.workspace.worldchange.RollbackReport;
import org.jspecify.annotations.Nullable;

/// Shows a saved receipt and opens the existing command forms for it.
public final class ReceiptSummary extends StudioPanel implements Scrollable {
  private static final String READING = "Reading the saved record";

  private final JLabel id = exactValue("receiptId");
  private final JLabel date = named("receiptDate", Ui.small("", "text-secondary"));
  private final JPanel state = new StudioPanel(new BorderLayout());
  private final JLabel plan = exactValue("receiptPlan");
  private final JLabel planDate = Ui.small("", "text-secondary");
  private final JLabel server = exactValue("receiptServer");
  private final JLabel target = exactValue("receiptRollbackTarget");
  // The engine's word for what the receipt records, `apply` or `rollback`.
  private final JLabel kind = exactValue("receiptKind");
  private final JPanel kindRow = artifactFact("Kind", kind);
  private final JPanel planRow = artifactFact("Plan", plan);
  private final JPanel serverRow = artifactFact("Server", server);
  private final JPanel targetRow = artifactFact("Rolls back", target);
  private final JLabel cells = named("receiptCells", Ui.label("", "text-primary"));
  private final JLabel changesTitle = Ui.title("Recorded changes");
  private final Prose rollbackDetails =
      named("receiptRollbackDetails", Prose.small("", "text-primary"));
  // Facts and recorded changes each sit in a quiet card, as the plan's counts and the Inspector's
  // settings do. The wording inside them is the receipt's own and stays as it was.
  private final JPanel changes =
      new InspectorGroup(
          changesTitle, Ui.column(StudioTheme.px("space-2"), cells, rollbackDetails));
  private final InspectorGroup factsCard;
  private final Prose note = named("receiptNote", Prose.of("", "text-secondary"));
  private final JPanel diagnostic = new StudioPanel(new BorderLayout());
  // How to roll back a change Studio can't open.
  private final CommandBlock commandBlock =
      new CommandBlock("receiptCli").foldNames("the rollback command").open();
  private final Function<SiteArtifacts.Receipt, @Nullable RollbackCommand> rollbackLine;
  private final JButton retry =
      named("receiptRetry", Buttons.secondary("Retry", Buttons.Height.COMPACT));
  // The state is said on show, above the facts: under the collapsed Details nobody read it.
  private final Disclosure details =
      new Disclosure(
          "Details",
          "receiptDetailsDisclosure",
          PlanPane.artifactHeader(id, date, new StudioPanel(new BorderLayout())));
  private final JButton rollback =
      named("receiptRollback", Buttons.secondary("Roll back…", Buttons.Height.COMPACT));
  private final JButton check =
      named("receiptCheck", Buttons.secondary("Check…", Buttons.Height.COMPACT));

  private @Nullable String selectedReceiptId;
  private @Nullable String recordedKind;
  private @Nullable String recordedPlan;
  private boolean retryAvailable;
  private @Nullable ReceiptActions receiptActions;
  private @Nullable String receiptReason = READING;
  private @Nullable String rollbackReason;
  private @Nullable String rollbackStoreProblem;
  private @Nullable String checkReason;
  private final Prose actionReason =
      named("receiptActionReason", Prose.small("", "text-secondary"));
  private int viewportWidth;

  public ReceiptSummary(
      Consumer<String> rollbackRequested,
      Consumer<String> checkRequested,
      Consumer<String> retryRequested) {
    this(rollbackRequested, checkRequested, retryRequested, receipt -> null);
  }

  /// The command that rolls a listed change back.
  ///
  /// @param everyStage whether it takes back every applied stage of the change's plan, since later
  ///   stages are applied and the change can't be rolled back alone
  public record RollbackCommand(String line, boolean everyStage) {}

  /// @param rollbackLine the command for a listed change, or null to show none
  public ReceiptSummary(
      Consumer<String> rollbackRequested,
      Consumer<String> checkRequested,
      Consumer<String> retryRequested,
      Function<SiteArtifacts.Receipt, @Nullable RollbackCommand> rollbackLine) {
    super(new BorderLayout());
    this.rollbackLine = rollbackLine;
    setName("receiptSummary");
    StudioTheme.bg(this, "surface-panel");
    state.setOpaque(false);
    diagnostic.setOpaque(false);
    int gap = StudioTheme.px("space-6");
    factsCard =
        new InspectorGroup(null, artifactFacts(kindRow, planRow, planDate, serverRow, targetRow));
    var actions = Ui.column(StudioTheme.px("space-4"), Ui.row(gap, rollback, check), actionReason);
    var stateRow = new StudioPanel(new BorderLayout());
    stateRow.setOpaque(false);
    stateRow.add(state, BorderLayout.WEST);
    add(
        PaneContent.top(
            Ui.column(
                gap,
                stateRow,
                factsCard,
                changes,
                note,
                commandBlock,
                actions,
                retry,
                diagnostic,
                details)));

    rollback.addActionListener(event -> {
      if (receiptActions != null) rollbackRequested.accept(receiptActions.receiptId());
    });
    check.addActionListener(event -> {
      if (receiptActions != null) checkRequested.accept(receiptActions.receiptId());
    });
    retry.setActionCommand("receipt.retry-read");
    retry.getAccessibleContext().setAccessibleName("Retry reading applied change");
    retry.addActionListener(event -> {
      if (selectedReceiptId != null) retryRequested.accept(selectedReceiptId);
    });
    retry.setVisible(false);
    updateActions();
  }

  @Override
  public Dimension getPreferredScrollableViewportSize() {
    return getPreferredSize();
  }

  @Override
  public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
    return StudioTheme.px("row-height-compact");
  }

  @Override
  public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
    return visible.height;
  }

  @Override
  public boolean getScrollableTracksViewportWidth() {
    return true;
  }

  @Override
  public boolean getScrollableTracksViewportHeight() {
    return false;
  }

  void viewportChanged(int width) {
    if (viewportWidth == width) return;
    viewportWidth = width;
    note.setWidthHint(Math.max(1, width - 2 * PaneContent.inset()));
    actionReason.setWidthHint(Math.max(1, width - 2 * PaneContent.inset()));
    commandBlock.setWidthHint(Math.max(1, width - 2 * PaneContent.inset()));
    rollbackDetails.setWidthHint(
        Math.max(1, InspectorGroup.contentWidth(width - 2 * PaneContent.inset())));
    revalidate();
  }

  void loading(SiteArtifacts.Receipt metadata) {
    present(metadata, null);
  }

  void showReceipt(SiteArtifacts.Receipt metadata, ReceiptInspection.Result result) {
    showReceipt(metadata, result, null);
  }

  void showReceipt(
      SiteArtifacts.Receipt metadata,
      ReceiptInspection.Result result,
      @Nullable String rollbackStoreProblem) {
    this.rollbackStoreProblem = rollbackStoreProblem;
    present(metadata, result);
  }

  void recordDate(String label) {
    date.setText(label);
    date.setToolTipText(label);
  }

  void showPlanDate(String planId, String date) {
    exactText(plan, CommandDefaults.shortId(planId), planId);
    planDate.setText(date);
    planDate.setToolTipText(date);
    planDate.setVisible(!date.isBlank());
  }

  public void availability(@Nullable String rollbackReason, @Nullable String checkReason) {
    this.rollbackReason = rollbackReason;
    this.checkReason = checkReason;
    updateActions();
  }

  public @Nullable String version(String id) {
    return receiptActions != null && id.equals(receiptActions.receiptId())
        ? receiptActions.version()
        : null;
  }

  /// Only a read of this exact receipt can establish a recorded-state refusal.
  public @Nullable String checkRefusal(@Nullable String id) {
    return receiptActions != null && receiptActions.receiptId().equals(id)
        ? receiptActions.checkRefusal()
        : null;
  }

  private void present(SiteArtifacts.Receipt metadata, ReceiptInspection.@Nullable Result result) {
    var receipt = result == null ? null : result.receipt();
    boolean sameReadableReceipt = receipt != null && receipt.receiptId().equals(selectedReceiptId);
    receiptActions = result == null || receipt == null ? null : ReceiptActions.of(result);
    receiptReason = result == null ? READING : ReceiptEligibility.readReason(result);
    selectedReceiptId = receipt == null ? metadata.id() : receipt.receiptId();
    retryAvailable =
        receipt == null && result != null && result.status() == ReceiptInspection.Status.UNREADABLE;
    retry.setVisible(retryAvailable);
    diagnostic.removeAll();
    diagnostic.setVisible(false);
    commandBlock.setVisible(false);
    showIdentity(metadata, receipt);
    if (receipt == null) showUnavailable(metadata, result);
    else showRecorded(Objects.requireNonNull(result)); // The receipt came from it.
    updateActions();
    note.getAccessibleContext().setAccessibleName(note.getText());
    details.setVisible(receipt != null);
    if (!sameReadableReceipt) details.setExpanded(false);
    revalidate();
    repaint();
  }

  private void showIdentity(
      SiteArtifacts.Receipt metadata, ReceiptInspection.@Nullable Receipt receipt) {
    var selected = Objects.requireNonNull(selectedReceiptId); // present() has just set it.
    exactText(id, shortReceiptId(selected), selected);
    recordDate(ArtifactDate.fileTime(metadata.modified()));
    var kindWord = receipt == null ? metadata.kind() : receipt.kind();
    kind.setText(PlanHistory.kindName(kindWord));
    kind.setToolTipText(kindWord.isBlank() ? null : "Recorded as: " + kindWord);
    recordedKind = kindWord;
    recordedPlan = receipt == null ? metadata.planId() : receipt.planId();
    kindRow.setVisible(!kindWord.isBlank());
    showFacts(receipt == null ? metadata.planId() : receipt.planId(), receipt);
  }

  private void showRecorded(ReceiptInspection.Result result) {
    var receipt = Objects.requireNonNull(result.receipt()); // present() saw one.
    showSavedState(receipt);
    showCounts(result);
    var checkRefusal = checkRefusal(selectedReceiptId);
    note.setText(
        checkRefusal == null
            ? "This record does not show what is in the world now."
            : checkRefusal);
  }

  private void showUnavailable(
      SiteArtifacts.Receipt metadata, ReceiptInspection.@Nullable Result result) {
    state.removeAll();
    changes.setVisible(false);
    note.setText(receiptReason);
    showCommandLine(metadata, result);
    if (result != null && !result.reason().isBlank()) {
      diagnostic.add(ProblemDetails.disclosure("receiptProblemDetails", result.reason()));
      diagnostic.setVisible(true);
    }
  }

  /// A change that is only too large, or a file that could not be read, is still the engine's to
  /// roll back. One whose record is wrong gets no command.
  private void showCommandLine(
      SiteArtifacts.Receipt metadata, ReceiptInspection.@Nullable Result result) {
    if (result == null
        || !result.tooLarge() && result.status() != ReceiptInspection.Status.UNREADABLE
        || metadata.kind().equals("rollback")
        || metadata.state().equals("rolled_back")
        || metadata.state().equals("failed")) return;
    var command = rollbackLine.apply(metadata);
    if (command == null) return;
    note.setText(
        receiptReason
            + (command.everyStage()
                ? " Later stages of its plan are applied, so it can’t be rolled back alone. From"
                    + " the command line, in the site’s folder, you can take back every applied"
                    + " stage of the plan, the later ones included."
                : " You can roll it back from the command line, in the site’s folder."));
    commandBlock.show(command.line());
    commandBlock.setVisible(true);
  }

  private void showFacts(String planId, ReceiptInspection.@Nullable Receipt receipt) {
    exactText(plan, CommandDefaults.shortId(planId), planId);
    planDate.setVisible(false);
    planRow.setVisible(!planId.isBlank());
    var serverId = receipt == null ? null : receipt.server();
    exactText(server, serverId, serverId);
    serverRow.setVisible(serverId != null);
    var targetId = receipt == null ? null : receipt.rollsBack();
    exactText(target, targetId == null ? null : shortReceiptId(targetId), targetId);
    targetRow.setVisible(targetId != null);
    // A card with no fact to hold would be an empty band.
    factsCard.setVisible(
        kindRow.isVisible()
            || planRow.isVisible()
            || serverRow.isVisible()
            || targetRow.isVisible());
  }

  private void showCounts(ReceiptInspection.Result result) {
    var receipt = Objects.requireNonNull(result.receipt()); // present() saw one.
    boolean reversing = receipt.kind().equals("rollback");
    changesTitle.setText(reversing ? "Reversal report" : "Recorded changes");
    var written = writtenCount(receipt);
    String count;
    String details = "";
    if (reversing) {
      count = RollbackReport.recordedRequest(result);
      var left = RollbackReport.recordedLeft(receipt.left());
      details = written.isEmpty() ? left : "Recorded result (" + written + ").\n" + left;
      details = details.stripTrailing();
    } else {
      count = written.isEmpty() ? "Cell counts not recorded" : written;
      if (receipt.cells() != null && !receipt.cells().equals(receipt.written()))
        count += " · " + RollbackReport.cells(receipt.cells()) + " in the request";
    }
    cells.setText(count);
    cells.setToolTipText(count);
    rollbackDetails.setText(details);
    rollbackDetails.getAccessibleContext().setAccessibleName(details);
    rollbackDetails.setVisible(!details.isEmpty());
    changes.setVisible(true);
  }

  private static String writtenCount(ReceiptInspection.Receipt receipt) {
    var written = receipt.written();
    if (written == null) return "";
    return receipt.clears() == null
        ? RollbackReport.cells(written) + " written"
        : String.format(
            Locale.ROOT, "%,d writes, %,d clears", written - receipt.clears(), receipt.clears());
  }

  private void showSavedState(ReceiptInspection.Receipt receipt) {
    var kind = receipt.state().equals("failed") ? Chip.Kind.ERROR : Chip.Kind.PLAIN;
    showState(ReceiptEligibility.stateLabel(receipt.recordedStatus()), kind);
  }

  private void showState(String text, Chip.Kind kind) {
    state.removeAll();
    state.add(named("receiptState", new Chip(text, kind)));
  }

  public boolean retryAvailable() {
    return retryAvailable;
  }

  private void updateActions() {
    String rollbackExplanation = null;
    if (receiptActions == null) {
      setAvailable(rollback, receiptReason);
      setAvailable(check, receiptReason);
    } else {
      rollbackExplanation = receiptActions.rollbackRefusal();
      if (rollbackExplanation == null) rollbackExplanation = rollbackStoreProblem;
      var checkRefusal = checkRefusal(selectedReceiptId);
      setAvailable(rollback, rollbackExplanation == null ? rollbackReason : rollbackExplanation);
      setAvailable(check, checkRefusal == null ? checkReason : checkRefusal);
    }
    // A receipt can still show its recorded facts when its store cannot support Roll back.
    boolean showExplanation =
        rollbackExplanation != null && receiptActions != null && !receiptActions.rolledBackApply();
    String explanation = showExplanation ? rollbackExplanation : "";
    actionReason.setText(explanation);
    actionReason.getAccessibleContext().setAccessibleName(explanation);
    actionReason.setVisible(showExplanation);
  }

  /// Selection metadata can name a receipt for retry. Only inspected data can name a command
  /// target.
  private record ReceiptActions(
      String receiptId,
      @Nullable String version,
      @Nullable String rollbackRefusal,
      RecordedStatus status) {
    boolean rolledBackApply() {
      return status.kind().equals("apply") && status.state().equals("rolled_back");
    }

    @Nullable String checkRefusal() {
      return ReceiptEligibility.checkReason(status);
    }

    static ReceiptActions of(ReceiptInspection.Result result) {
      var receipt = Objects.requireNonNull(result.receipt()); // present() saw one.
      return new ReceiptActions(
          receipt.receiptId(),
          result.version(),
          ReceiptEligibility.rollbackReason(receipt),
          receipt.recordedStatus());
    }
  }

  private static void setAvailable(JButton button, @Nullable String reason) {
    Buttons.block(button, reason);
  }

  /// The full ID of the receipt on show, or null before one was chosen.
  @Nullable String selectedId() {
    return selectedReceiptId;
  }

  /// The kind the record gives, `apply` or `rollback`, or null before one was chosen.
  @Nullable String recordedKind() {
    return recordedKind;
  }

  /// The plan the change on show came from, or null when its record names none.
  @Nullable String planId() {
    return recordedPlan == null || recordedPlan.isBlank() ? null : recordedPlan;
  }

  private static String shortReceiptId(String id) {
    if (!id.startsWith("r-")) return id;
    int first = 2;
    while (first < id.length() - 1 && id.charAt(first) == '0') first++;
    return first == 2 ? id : "r-" + id.substring(first);
  }

  private static <T extends JComponent> T named(String name, T component) {
    component.setName(name);
    return component;
  }
}
