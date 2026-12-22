package org.assemblyengine.studio.workspace.worldchange;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.cli.DryRunScope;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.RollbackScope;
import org.assemblyengine.studio.cli.StagePresentation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandDefaults;

/** Consequences come before paths and arguments. Nothing here grants permission to run. */
final class FrozenReviewFacts extends StudioPanel {
  private final Prose designNotice = prose("mutationPlanOutOfDate", "", "warning-text");

  FrozenReviewFacts() {
    super(new BorderLayout(0, StudioTheme.px("space-8")));
    setOpaque(false);
    setVisible(false);
  }

  void showReview(
      MutationReview review,
      String snapshotAge,
      String confirmation,
      String outOfDate,
      String recordDate,
      String previousApply,
      String rolledBackApply,
      JButton fetch,
      String serverNotice) {
    removeAll();
    var facts = new Rows();
    if (review.mode() == MutationReview.Mode.APPLY) {
      addApplyFacts(
          facts,
          review,
          snapshotAge,
          confirmation,
          outOfDate,
          previousApply,
          rolledBackApply,
          fetch);
    } else {
      addRollbackFacts(facts, review);
    }
    addConnectionFacts(facts, review, recordDate);
    add(facts);
    var effect = Prose.of(effect(review), "text-primary");
    effect.setName("mutationEffect");
    // Above the facts, the whole width: what the command does leads, then the one thing here the
    // person did not choose.
    var lead = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
    lead.setOpaque(false);
    lead.add(effect, BorderLayout.NORTH);
    if (serverNotice != null)
      lead.add(prose("mutationServerNotice", serverNotice, "warning-text"), BorderLayout.CENTER);
    add(lead, BorderLayout.NORTH);
    setVisible(true);
  }

  private void addApplyFacts(
      Rows facts,
      MutationReview review,
      String snapshotAge,
      String confirmation,
      String outOfDate,
      String previousApply,
      String rolledBackApply,
      JButton fetch) {
    var plan = review.planMetadata().orElseThrow();
    facts.exact("Recorded dimension", plan.dimension());
    addSnapshotFacts(facts, snapshotAge, confirmation, outOfDate, fetch);
    if (plan.staged()) addStageProgress(facts, review, plan);
    if (!previousApply.isEmpty()) facts.exact("Earlier receipt", previousApply);
    else if (!rolledBackApply.isEmpty()) facts.row("Earlier apply", rolledBackApply);
    else facts.row("Earlier apply", "No finished receipt recorded.");
    // The effect line already says a live server cannot be rolled back.
    if (review.server().sandbox())
      facts.row("Afterwards", "Roll back is available on this sandbox.");
    facts.exact("Plan", review.artifact());
  }

  private void addSnapshotFacts(
      Rows facts, String snapshotAge, String confirmation, String outOfDate, JButton fetch) {
    facts.row(
        "World snapshot",
        snapshotAge.isEmpty()
            ? "File date unavailable. The server may have changed since the snapshot was fetched."
            : "File modified " + snapshotAge + ". The server may have changed since the fetch.");
    // The date belongs to the manifest's snapshot. Confirmation and staleness can refer to a
    // different snapshot, so they have their own rows.
    if (!confirmation.isEmpty())
      facts.control(prose("mutationPlanConfirmation", confirmation, "text-primary"));
    planFreshness(outOfDate);
    facts.control(designNotice);
    facts.control(fetch);
  }

  /// The comparison with the current design can change while the reviewed command stays frozen.
  boolean planFreshness(String text) {
    boolean visible = !text.isEmpty();
    if (text.equals(designNotice.getText()) && visible == designNotice.isVisible()) return false;
    designNotice.setText(text);
    designNotice.getAccessibleContext().setAccessibleName(text);
    designNotice.setVisible(visible);
    return true;
  }

  private static void addStageProgress(
      Rows facts, MutationReview review, MutationArtifactInspection.Plan plan) {
    facts.exact("Stages", Integer.toString(plan.stageUnits().size()));
    var scope =
        DryRunScope.of(plan, review.artifact(), review.server().name(), review.receiptStore());
    if (scope instanceof DryRunScope.Staged staged) {
      facts.row(
          "Apply starts at",
          "Stage " + StagePresentation.number(staged.pending()) + " of " + staged.stages());
      for (int i = 0; i < staged.stages(); i++) {
        long units = plan.stageUnits().get(i);
        facts.row(
            "Stage " + StagePresentation.number(i),
            units
                + (units == 1 ? " plan unit. " : " plan units. ")
                + (i < staged.pending() ? "Applied." : "Pending."));
      }
    } else if (scope instanceof DryRunScope.Unknown) {
      facts.control(
          Prose.small(
              "Studio couldn’t identify the first pending stage from the saved receipts.",
              "text-secondary"));
    }
  }

  private static void addRollbackFacts(Rows facts, MutationReview review) {
    var receipt = review.receiptMetadata().orElseThrow();
    var scope = review.rollbackScope().orElseThrow();
    boolean staged = review.mode() == MutationReview.Mode.ROLLBACK_STAGED;
    if (staged) addStagedRollbackFacts(facts, scope);
    else addSingleRollbackFacts(facts, review, receipt);
    facts.row("Reversal request", RollbackReport.reviewRequest(scope.total()));
    facts.row(
        "World read",
        "The optional world read lets Results compare cells requested for reversal with the"
            + " original block states recorded by the rollback. Cells left alone have a separate count.");
    facts.row(
        "Afterwards",
        staged
            ? "The engine starts with the last stage and saves a receipt for each finished stage."
            : "A rollback receipt records the result.");
    facts.exact("Target receipt", review.artifact());
    facts.exact("Original server", receipt.originalServer());
    String server = review.server().name();
    if (!server.equals(receipt.originalServer()))
      facts.row("Rollback destination", "This command sends the rollback to " + server + ".");
  }

  private static void addStagedRollbackFacts(Rows facts, RollbackScope scope) {
    // The selected receipt can account for only one stage. Show the whole scope up front.
    var total = scope.total();
    facts.row(
        "Original Apply scope",
        total.isPresent()
            ? RollbackReport.cells(total.getAsLong()) + " across " + stages(scope.stages().size())
            : "Total unknown. "
                + (scope.complete()
                    ? "A receipt’s cell count is not recorded."
                    : "The site’s records do not account for every completed stage, so"
                        + " Studio cannot name everything this would roll back."));
    for (var stage : scope.stages())
      facts.exact(
          stage.label(),
          CommandDefaults.shortId(stage.receipt())
              + " · "
              + (stage.cells().isPresent()
                  ? RollbackReport.cells(stage.cells().getAsLong())
                  : "cells not recorded"));
  }

  private static void addSingleRollbackFacts(
      Rows facts, MutationReview review, MutationArtifactInspection.Receipt receipt) {
    facts.row(
        "Original Apply scope",
        receipt.cells().isPresent()
            ? RollbackReport.cells(receipt.cells().getAsLong())
            : "Cell count unknown.");
    if (receipt.stage().isPresent()) {
      int known = remainingStages(review, receipt);
      facts.row(
          "Stage",
          "Stage "
              + StagePresentation.number(receipt.stage().getAsLong())
              + (known > 0
                  ? ". The site still records " + stages(known) + " of this plan as applied."
                  : ". Only this stage is in scope."));
    }
  }

  private static void addConnectionFacts(Rows facts, MutationReview review, String recordDate) {
    var server = review.server();
    if (!recordDate.isBlank())
      facts.row(
          review.mode() == MutationReview.Mode.APPLY ? "Plan file" : "Receipt file", recordDate);
    facts.row("Server type", server.sandbox() ? "Sandbox" : "Not marked as a sandbox");
    facts.exact("Loopback port", Long.toString(server.port()));
    facts.exact("Servers file", review.config().toString());
    facts.exact("Engine", review.executable().toString());
  }

  private static Prose prose(String name, String value, String color) {
    var text = Prose.small(value, color);
    text.setName(name);
    return text;
  }

  /// One sentence on what the command does and to what, for a reader who will not read it.
  ///
  /// It names the plan or receipt by the exact id the command takes, the same text as the Plan or
  /// Target receipt row under it, so the lead and the row never look like two different records.
  static String effect(MutationReview review) {
    String server = review.server().name();
    return switch (review.mode()) {
      case APPLY -> {
        var plan = review.planMetadata().orElseThrow();
        var text =
            "Studio will send plan "
                + review.artifact()
                + " to "
                + server
                + " and change cells in "
                + plan.dimension()
                + ".";
        yield review.server().sandbox()
            ? text
            : text + " Studio can’t undo this. Take a server backup first if you need a way back.";
      }
      case ROLLBACK ->
          "Studio will ask "
              + server
              + " to put back the blocks recorded in receipt "
              + review.artifact()
              + ".";
      case ROLLBACK_STAGED ->
          "Studio will ask "
              + server
              + " to put back the blocks of "
              + stages(review.rollbackScope().orElseThrow().stages().size())
              + ", last stage first.";
    };
  }

  static String heading(MutationReview review) {
    String server = review.server().name();
    return switch (review.mode()) {
      case APPLY -> "Apply " + changes(review) + " to " + server + ".";
      case ROLLBACK_STAGED -> {
        var scope = review.rollbackScope().orElseThrow();
        var total = scope.total();
        yield total.isPresent()
            ? "Roll back "
                + RollbackReport.cells(total.getAsLong())
                + " across "
                + stages(scope.stages().size())
                + " on "
                + server
                + "."
            : "Roll back completed stages on " + server + ". The total is unknown.";
      }
      case ROLLBACK -> {
        var cells = review.receiptMetadata().orElseThrow().cells();
        if (cells.isPresent() && cells.getAsLong() == 0)
          yield "Roll back the Apply on " + server + ".";
        yield "Roll back "
            + (cells.isPresent() ? RollbackReport.cells(cells.getAsLong()) : "the recorded Apply")
            + " on "
            + server
            + ".";
      }
    };
  }

  static String stages(int count) {
    return count == 1 ? "1 stage" : count + " stages";
  }

  /// The other done stages of the receipt's plan on its server, which a single rollback leaves.
  private static int remainingStages(
      MutationReview review, MutationArtifactInspection.Receipt receipt) {
    return (int)
        review.receiptStore().receipts().stream()
            .filter(other ->
                other.kind().equals("apply")
                    && other.state().equals("done")
                    && other.planId().equals(receipt.planId())
                    && other.server().equals(receipt.originalServer())
                    && other.stage().isPresent()
                    && !other.id().equals(review.artifact()))
            .count();
  }

  static String changes(MutationReview review) {
    var p = review.planMetadata().orElseThrow();
    return p.writes() < 0
        ? p.cells() + " cells"
        : p.writes() + " writes and " + p.clears() + " clears";
  }

  private static final class Rows extends StudioPanel {
    private final GridBagConstraints c = new GridBagConstraints();
    private final ArrayList<Prose> values = new ArrayList<>();
    private int labelWidth;

    Rows() {
      super(new GridBagLayout());
      setOpaque(false);
      c.anchor = GridBagConstraints.NORTHWEST;
      c.gridy = 0;
      c.insets = new Insets(0, 0, StudioTheme.px("space-2"), StudioTheme.px("space-6"));
    }

    void row(String key, String value) {
      row(key, Prose.small(value, "text-primary"));
    }

    void exact(String key, String value) {
      row(key, Prose.mono(value, "text-primary"));
    }

    private void row(String key, Prose text) {
      var label = Ui.small(key, "text-secondary");
      labelWidth = Math.max(labelWidth, label.getPreferredSize().width);
      label.setLabelFor(text);
      c.gridx = 0;
      c.weightx = 0;
      c.fill = GridBagConstraints.NONE;
      add(label, c);
      control(text);
    }

    void control(JComponent value) {
      if (value instanceof Prose text) values.add(text);
      c.gridx = 1;
      c.weightx = 1;
      c.fill = value instanceof JButton ? GridBagConstraints.NONE : GridBagConstraints.HORIZONTAL;
      add(value, c);
      c.gridy++;
    }

    @Override
    public Dimension getPreferredSize() {
      int width =
          getWidth() > 0
              ? getWidth()
              : DialogScaffold.Width.COMPACT.pixels() - 2 * DialogScaffold.inset();
      int available = Math.max(1, width - labelWidth - 2 * c.insets.right);
      for (var value : values) value.setWidthHint(available);
      return super.getPreferredSize();
    }
  }
}
