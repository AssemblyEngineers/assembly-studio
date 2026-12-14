package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.PlanPane.artifactFact;
import static org.assemblyengine.studio.workspace.PlanPane.artifactFacts;
import static org.assemblyengine.studio.workspace.PlanPane.exactText;
import static org.assemblyengine.studio.workspace.PlanPane.exactValue;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Shows a saved receipt and opens the existing command forms for it.
final class ReceiptSummary extends StudioPanel implements Scrollable {
  private static final String READING = "Reading receipt";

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
  private final JPanel targetRow = artifactFact("Target receipt", target);
  private final JLabel cells = named("receiptCells", Ui.label("", "text-primary"));
  private final JPanel changes =
      Ui.column(StudioTheme.px("space-2"), Ui.title("Recorded changes"), cells);
  private final Prose note = named("receiptNote", Prose.of("", "text-secondary"));
  private final JPanel diagnostic = new StudioPanel(new BorderLayout());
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

  private String selectedReceiptId;
  private boolean retryAvailable;
  private ReceiptActions receiptActions;
  private String receiptReason = READING;
  private String rollbackReason;
  private String checkReason;
  private final Prose actionReason =
      named("receiptActionReason", Prose.small("", "text-secondary"));
  private int viewportWidth;

  ReceiptSummary(
      Consumer<String> rollbackRequested,
      Consumer<String> checkRequested,
      Consumer<String> retryRequested) {
    super(new BorderLayout());
    setName("receiptSummary");
    StudioTheme.bg(this, "surface-panel");
    state.setOpaque(false);
    diagnostic.setOpaque(false);
    int gap = StudioTheme.px("space-6");
    var facts = artifactFacts(kindRow, planRow, planDate, serverRow, targetRow);
    var actions = Ui.column(StudioTheme.px("space-4"), Ui.row(gap, rollback, check), actionReason);
    var stateRow = new StudioPanel(new BorderLayout());
    stateRow.setOpaque(false);
    stateRow.add(state, BorderLayout.WEST);
    add(
        PaneContent.top(
            Ui.column(gap, stateRow, facts, changes, note, actions, retry, diagnostic, details)));

    rollback.addActionListener(event -> {
      if (receiptActions != null) rollbackRequested.accept(receiptActions.receiptId());
    });
    check.addActionListener(event -> {
      if (receiptActions != null) checkRequested.accept(receiptActions.receiptId());
    });
    retry.setActionCommand("receipt.retry-read");
    retry.getAccessibleContext().setAccessibleName("Retry reading receipt");
    retry.addActionListener(event -> retryRequested.accept(selectedReceiptId));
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
    revalidate();
  }

  void loading(SiteArtifacts.Receipt metadata) {
    present(metadata, null);
  }

  void showReceipt(SiteArtifacts.Receipt metadata, ReceiptInspection.Result result) {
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

  void availability(String rollbackReason, String checkReason) {
    this.rollbackReason = rollbackReason;
    this.checkReason = checkReason;
    updateActions();
  }

  private void present(SiteArtifacts.Receipt metadata, ReceiptInspection.Result result) {
    var receipt = result == null ? null : result.receipt();
    receiptActions = receipt == null ? null : ReceiptActions.of(receipt);
    receiptReason = receipt == null ? unavailableReason(result) : null;
    selectedReceiptId = receipt == null ? metadata.id() : receipt.receiptId();
    retryAvailable =
        receipt == null && result != null && result.status() == ReceiptInspection.Status.UNREADABLE;
    retry.setVisible(retryAvailable);
    diagnostic.removeAll();
    diagnostic.setVisible(false);
    showIdentity(metadata, receipt);
    if (receipt == null) showUnavailable(result);
    else showRecorded(receipt);
    updateActions();
    note.getAccessibleContext().setAccessibleName(note.getText());
    details.setVisible(receipt != null);
    details.setExpanded(false);
    revalidate();
    repaint();
  }

  private void showIdentity(SiteArtifacts.Receipt metadata, ReceiptInspection.Receipt receipt) {
    exactText(id, shortReceiptId(selectedReceiptId), selectedReceiptId);
    recordDate(ArtifactDate.fileTime(metadata.modified()));
    var kindWord = receipt == null ? metadata.kind() : receipt.kind();
    kind.setText(PlanHistory.kindName(kindWord));
    kind.setToolTipText(PlanList.kindRecorded(kindWord));
    kindRow.setVisible(!kindWord.isBlank());
    showFacts(receipt == null ? metadata.planId() : receipt.planId(), receipt);
  }

  private void showRecorded(ReceiptInspection.Receipt receipt) {
    showSavedState(receipt);
    var checkRefusal = receiptActions.checkRefusal();
    note.setText(
        checkRefusal == null
            ? "This receipt does not show what is in the world now."
            : checkRefusal);
  }

  private void showUnavailable(ReceiptInspection.Result result) {
    state.removeAll();
    note.setText(receiptReason);
    if (result != null && !result.reason().isBlank()) {
      diagnostic.add(ProblemDetails.disclosure("receiptProblemDetails", result.reason()));
      diagnostic.setVisible(true);
    }
  }

  private static String unavailableReason(ReceiptInspection.Result result) {
    if (result == null) return READING;
    return switch (result.status()) {
      case ABSENT -> "The receipt file is missing.";
      case MALFORMED -> "The receipt file is not valid. It does not record a verified result.";
      case UNSUPPORTED -> "This receipt uses a format Studio cannot read.";
      case REFUSED -> "Studio did not open this receipt.";
      default -> "Studio couldn’t read this receipt.";
    };
  }

  private void showFacts(String planId, ReceiptInspection.Receipt receipt) {
    exactText(plan, CommandDefaults.shortId(planId), planId);
    planDate.setVisible(false);
    planRow.setVisible(!planId.isBlank());
    var serverId = receipt == null ? null : receipt.server();
    exactText(server, serverId, serverId);
    serverRow.setVisible(serverId != null);
    var targetId = receipt == null ? null : receipt.rollsBack();
    exactText(target, targetId == null ? null : shortReceiptId(targetId), targetId);
    targetRow.setVisible(targetId != null);
    changes.setVisible(receipt != null);
    if (receipt == null) return;
    var written = receipt.written();
    var requested = receipt.cells();
    String text =
        written != null && receipt.clears() != null
            ? String.format(
                java.util.Locale.ROOT,
                "%,d writes, %,d clears",
                written - receipt.clears(),
                receipt.clears())
            : written == null ? "Cell counts not recorded" : count(written) + " written";
    if (requested != null && !requested.equals(written))
      text += " · " + count(requested) + " in the request";
    cells.setText(text);
    cells.setToolTipText(text);
  }

  static final String ROLL_BACK_RECORDED = "Roll back recorded";

  private void showSavedState(ReceiptInspection.Receipt receipt) {
    switch (receipt.state()) {
      case "done" -> {
        if (receipt.kind().equals("apply"))
          showState(CommandDefaults.APPLY_RECORDED, Chip.Kind.PLAIN);
        // A finished roll back is a command on record, as a finished Apply is. "Rolled back"
        // is kept for the apply receipt a roll back undid.
        else showState(ROLL_BACK_RECORDED, Chip.Kind.PLAIN);
      }
      case "rolled_back" -> showState("Rolled back", Chip.Kind.PLAIN);
      case "prepared" -> showState("Completion not recorded", Chip.Kind.PLAIN);
      case "failed" ->
          showState(
              receipt.kind().equals("apply")
                  ? "Apply failure recorded"
                  : "Roll back failure recorded",
              Chip.Kind.ERROR);
      default -> showState("Unavailable", Chip.Kind.PLAIN);
    }
  }

  static final String NOT_CHECKABLE =
      "Check takes an Apply receipt. To see whether this rollback restored the blocks, fetch the"
          + " world and compare it with the snapshot from before the Apply.";

  private void showState(String text, Chip.Kind kind) {
    state.removeAll();
    state.add(named("receiptState", new Chip(text, kind)));
  }

  boolean retryAvailable() {
    return retryAvailable;
  }

  private void updateActions() {
    String rollbackExplanation = null;
    if (receiptActions == null) {
      setAvailable(rollback, receiptReason);
      setAvailable(check, receiptReason);
    } else {
      rollbackExplanation = receiptActions.rollbackRefusal();
      var checkRefusal = receiptActions.checkRefusal();
      setAvailable(rollback, rollbackExplanation == null ? rollbackReason : rollbackExplanation);
      setAvailable(check, checkRefusal == null ? checkReason : checkRefusal);
    }
    // Keep the receipt's own Roll back restriction visible. Transient blockers use the tooltip.
    String explanation = rollbackExplanation == null ? "" : rollbackExplanation;
    actionReason.setText(explanation);
    actionReason.getAccessibleContext().setAccessibleName(explanation);
    actionReason.setVisible(rollbackExplanation != null);
  }

  /// Selection metadata can name a receipt for retry. Only inspected data can name a command
  /// target.
  private record ReceiptActions(String receiptId, String rollbackRefusal, String checkRefusal) {
    static ReceiptActions of(ReceiptInspection.Receipt receipt) {
      var checkRefusal = receipt.kind().equals("apply") ? null : NOT_CHECKABLE;
      return new ReceiptActions(receipt.receiptId(), rollbackRefusal(receipt), checkRefusal);
    }

    private static String rollbackRefusal(ReceiptInspection.Receipt receipt) {
      if (receipt.kind().equals("rollback")) return "A roll back cannot itself be rolled back.";
      return switch (receipt.state()) {
        case "done" ->
            receipt.kind().equals("apply") ? null : "Only a completed Apply can be rolled back.";
        case "rolled_back" -> "This Apply has been rolled back already.";
        default -> "Only a completed Apply can be rolled back.";
      };
    }
  }

  private static void setAvailable(JButton button, String reason) {
    button.setEnabled(reason == null);
    button.setToolTipText(reason);
    button.getAccessibleContext().setAccessibleDescription(reason);
  }

  private static String count(long cells) {
    return String.format(java.util.Locale.ROOT, "%,d %s", cells, cells == 1 ? "cell" : "cells");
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
