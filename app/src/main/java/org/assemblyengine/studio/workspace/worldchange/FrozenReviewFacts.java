package org.assemblyengine.studio.workspace.worldchange;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.OptionalLong;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.artifacts.ApplyRequestSize;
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
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.jspecify.annotations.Nullable;

/// What a reviewed command will do, where, and what to weigh before running it. Paths, full IDs and
/// what each stage holds are in [#details()], which the form keeps behind its Details toggle with
/// the exact commands. Nothing here grants permission to run.
final class FrozenReviewFacts extends StudioPanel {
  /// What a review says besides what the frozen command itself holds.
  ///
  /// @param counts what the plan of an Apply changes, or null when its cells can't be read
  /// @param snapshotAge the date and age of the plan's world snapshot, or empty when unknown
  /// @param confirmation what an earlier run confirmed of the plan, or empty
  /// @param outOfDate why the plan is out of date, or empty
  /// @param recordDate the date of the plan's or applied change's file, or empty
  /// @param previousApply the applied change that still holds this plan on the server, or empty
  /// @param rolledBackApply how an earlier Apply of this plan was undone, or empty
  /// @param serverNotice what changed about the server since it was chosen, or null
  record Said(
      PlanEvidence.@Nullable CellCounts counts,
      String snapshotAge,
      String confirmation,
      String outOfDate,
      String recordDate,
      String previousApply,
      String rolledBackApply,
      @Nullable String serverNotice) {}

  private final Prose designNotice = prose("mutationPlanOutOfDate", "", "warning-text");
  private final JPanel details = new StudioPanel(new BorderLayout());

  FrozenReviewFacts() {
    super(new BorderLayout(0, StudioTheme.px("space-8")));
    setOpaque(false);
    setVisible(false);
    details.setOpaque(false);
    details.setName("mutationExactFacts");
  }

  /// The exact plan, stages, server entry and files of the command.
  JComponent details() {
    return details;
  }

  /// @param fetch reads the world before an Apply, beside the age of the snapshot it would replace
  void showReview(MutationReview review, Said said, JButton fetch) {
    removeAll();
    details.removeAll();
    var facts = new Rows();
    var exact = new Rows();
    facts.row(
        "Server",
        review.server().name()
            + (review.server().sandbox() ? ", marked as a sandbox" : ", not marked as a sandbox"));
    if (review.mode() == MutationReview.Mode.APPLY) {
      addApplyFacts(facts, review, said, fetch);
      addPlanDetails(exact, review);
    } else {
      addRollbackFacts(facts, review);
      addRollbackDetails(exact, review);
    }
    addConnectionDetails(exact, review, said.recordDate());
    add(facts);
    details.add(exact);
    var effect = Prose.of(effect(review, said.counts()), "text-primary");
    effect.setName("mutationEffect");
    // Above the facts, the whole width: what the command does leads, then the one thing here the
    // person did not choose.
    var lead = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
    lead.setOpaque(false);
    lead.add(effect, BorderLayout.NORTH);
    if (said.serverNotice() != null)
      lead.add(
          prose("mutationServerNotice", said.serverNotice(), "warning-text"), BorderLayout.CENTER);
    add(lead, BorderLayout.NORTH);
    setVisible(true);
  }

  private void addApplyFacts(Rows facts, MutationReview review, Said said, JButton fetch) {
    addSnapshotFacts(facts, said, fetch);
    addNextStage(facts, review);
    var size = closeToTooLarge(review.requestSize());
    if (!size.isEmpty()) facts.row("Size", size);
    if (!said.previousApply().isEmpty())
      facts.row(
          "Earlier apply",
          "Applied change " + CommandDefaults.shortId(said.previousApply()) + " holds this plan.");
    else if (!said.rolledBackApply().isEmpty()) facts.row("Earlier apply", said.rolledBackApply());
    facts.row("Roll back", rollback(review.server().sandbox(), review.rollbackBeyondLimits()));
  }

  /// What the confirmation says of an apply close to the most the server takes, or empty.
  static String closeToTooLarge(ApplyRequestSize.Result size) {
    if (size.verdict() != ApplyRequestSize.Verdict.CLOSE_IN_BYTES) return "";
    boolean staged = size.stage() >= 0;
    return (staged ? "Stage " + StagePresentation.number(size.stage()) + " is" : "This plan is")
        + " close to the most the server takes in one request, 64 MB. If the server refuses it,"
        + " plan it again with "
        + (staged ? "a smaller --stage." : "--stage.");
  }

  /// What the confirmation says of undoing the apply, which promises only what Studio can offer.
  static String rollback(boolean sandbox, boolean beyondLimits) {
    if (!sandbox)
      return "Studio can’t undo this. Take a server backup first if you need a way back.";
    if (beyondLimits)
      return "Studio can’t offer it afterwards: this site’s records would be past what it checks."
          + " You can roll the change back with ae rollback from the command line.";
    return "Available afterwards.";
  }

  private void addSnapshotFacts(Rows facts, Said said, JButton fetch) {
    facts.row(
        "World snapshot",
        said.snapshotAge().isEmpty()
            ? "File date unavailable. The server may have changed since the snapshot was fetched."
            : "File modified "
                + said.snapshotAge()
                + ". The server may have changed since the fetch.");
    // The date belongs to the manifest's snapshot. Confirmation and staleness can refer to a
    // different snapshot, so they have their own rows.
    if (!said.confirmation().isEmpty())
      facts.control(prose("mutationPlanConfirmation", said.confirmation(), "text-primary"));
    planFreshness(said.outOfDate());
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

  /// The counts above are the whole plan's, so an Apply that goes on from a later stage says so.
  private static void addNextStage(Rows facts, MutationReview review) {
    var plan = review.planMetadata().orElseThrow();
    if (!plan.staged()) return;
    if (scope(review) instanceof DryRunScope.Staged staged)
      facts.row(
          "Stages",
          staged.pending() == 0
              ? staged.stages() + ", one after the other."
              : "Starts at stage "
                  + StagePresentation.number(staged.pending())
                  + " of "
                  + staged.stages()
                  + ". The counts above are for every stage.");
    else
      facts.row(
          "Stages",
          plan.stageUnits().size()
              + ". Studio couldn’t identify the first pending stage from the saved records.");
  }

  private static DryRunScope scope(MutationReview review) {
    return DryRunScope.of(
        review.planMetadata().orElseThrow(),
        review.artifact(),
        review.server().name(),
        review.receiptStore());
  }

  private static void addPlanDetails(Rows exact, MutationReview review) {
    var plan = review.planMetadata().orElseThrow();
    exact.exact("Plan", review.artifact());
    exact.exact("Recorded dimension", plan.dimension());
    if (!plan.staged() || !(scope(review) instanceof DryRunScope.Staged staged)) return;
    for (int i = 0; i < staged.stages(); i++) {
      long units = plan.stageUnits().get(i);
      exact.row(
          "Stage " + StagePresentation.number(i),
          units
              + (units == 1 ? " plan unit. " : " plan units. ")
              + (i < staged.pending() ? "Applied." : "Pending."));
    }
  }

  private static void addRollbackFacts(Rows facts, MutationReview review) {
    var receipt = review.receiptMetadata().orElseThrow();
    String server = review.server().name();
    if (!server.equals(receipt.originalServer()))
      facts.row(
          "Applied on",
          receipt.originalServer() + ". This command sends the rollback to " + server + ".");
    if (review.mode() == MutationReview.Mode.ROLLBACK_STAGED) {
      var scope = review.rollbackScope().orElseThrow();
      facts.row("Stages", scope.stages().size() + ", last stage first.");
    } else if (receipt.stage().isPresent()) {
      int known = remainingStages(review, receipt);
      facts.row(
          "Stage",
          "Stage "
              + StagePresentation.number(receipt.stage().getAsLong())
              + (known > 0
                  ? ". The site still records " + stages(known) + " of this plan as applied."
                  : ". Only this stage is in scope."));
    }
    facts.row("Left alone", RollbackReport.reviewLeft());
  }

  private static void addRollbackDetails(Rows exact, MutationReview review) {
    exact.exact("Applied change", review.artifact());
    exact.exact("Original server", review.receiptMetadata().orElseThrow().originalServer());
    if (review.mode() == MutationReview.Mode.ROLLBACK_STAGED)
      for (var stage : review.rollbackScope().orElseThrow().stages())
        exact.exact(
            stage.label(),
            CommandDefaults.shortId(stage.receipt())
                + " · "
                + (stage.cells().isPresent()
                    ? RollbackReport.cells(stage.cells().getAsLong())
                    : stage.tooLarge() ? "record too large to read" : "cells not recorded"));
    exact.row(
        "World read",
        "The optional world read lets Results compare cells requested for reversal with the"
            + " original block states recorded by the rollback. Cells left alone have a separate count.");
  }

  private static void addConnectionDetails(Rows exact, MutationReview review, String recordDate) {
    if (!recordDate.isBlank())
      exact.row(
          review.mode() == MutationReview.Mode.APPLY ? "Plan file" : "Record file", recordDate);
    exact.exact("Loopback port", Long.toString(review.server().port()));
    var world = review.format();
    if (world != null) {
      exact.exact("World", world.world());
      exact.exact("Assembly", world.assembly());
    }
    exact.exact(world == null ? "Site" : "World folder", review.site().toString());
    exact.exact("Servers file", review.config().toString());
    exact.exact("Engine", review.executable().toString());
  }

  private static Prose prose(String name, String value, String color) {
    var text = Prose.small(value, color);
    text.setName(name);
    return text;
  }

  /// What the command does to the world and to the site's own files.
  static String effect(MutationReview review, PlanEvidence.@Nullable CellCounts counts) {
    return switch (review.mode()) {
      case APPLY -> {
        var plan = review.planMetadata().orElseThrow();
        yield "Changes "
            + (counts == null
                ? RollbackReport.cells(plan.cells())
                : RollbackReport.cells(counts.changed()))
            + " in "
            + plan.dimension()
            + (counts == null || counts.changed() == 0 ? "." : ": " + counts.changeText() + ".")
            + " The engine saves a record in the "
            + siteName(review)
            + (review.world() == null ? " site folder." : " world folder.");
      }
      case ROLLBACK ->
          restores(review, review.receiptMetadata().orElseThrow().cells(), "this change", NO_COUNT);
      case ROLLBACK_STAGED -> {
        var scope = review.rollbackScope().orElseThrow();
        yield restores(review, scope.total(), "these stages", whyNoCount(scope))
            + (scope.complete()
                ? ""
                : " The site’s records do not account for every completed stage, so Studio cannot"
                    + " name everything this would roll back.");
      }
    };
  }

  private static final String NO_COUNT = "The records don’t say how many cells.";

  /// Why a staged rollback's cells cannot be counted, naming the stages that were too large to
  /// read.
  static String whyNoCount(RollbackScope scope) {
    var large =
        scope.stages().stream()
            .filter(RollbackScope.Stage::tooLarge)
            .map(stage -> StagePresentation.number(stage.stage().orElseThrow()))
            .sorted()
            .map(String::valueOf)
            .toList();
    if (large.isEmpty()) return NO_COUNT;
    int last = large.size() - 1;
    String named;
    if (last == 0) named = "The record of stage " + large.getFirst() + " is";
    else if (last < NAMED_STAGES)
      named =
          "The records of stages "
              + String.join(", ", large.subList(0, last))
              + " and "
              + large.get(last)
              + " are";
    else
      named =
          "The records of stages "
              + String.join(", ", large.subList(0, NAMED_STAGES))
              + " and "
              + (large.size() - NAMED_STAGES)
              + " more are";
    return named + " too large for Studio to read, so it can’t say how many cells.";
  }

  private static final int NAMED_STAGES = 10;

  private static String restores(
      MutationReview review, OptionalLong cells, String change, String noCount) {
    String record =
        " The engine saves a record in the "
            + siteName(review)
            + (review.world() == null ? " site folder." : " world folder.");
    if (cells.isPresent() && cells.getAsLong() == 0)
      return "The original Apply made no cell request. This rollback is for the ownership records."
          + record;
    return "Puts back the blocks that "
        + change
        + " replaced in "
        + review.receiptMetadata().orElseThrow().dimension()
        + (cells.isPresent()
            ? ": up to " + RollbackReport.cells(cells.getAsLong()) + "."
            : ". " + noCount)
        + record;
  }

  private static String siteName(MutationReview review) {
    var world = review.format();
    return world == null ? review.site().getFileName().toString() : world.world();
  }

  static String heading(MutationReview review) {
    String server = " on " + review.server().name() + "?";
    String id = CommandDefaults.shortId(review.artifact());
    return switch (review.mode()) {
      case APPLY -> "Apply plan " + id + " to " + review.server().name() + "?";
      case ROLLBACK -> "Roll back applied change " + id + server;
      case ROLLBACK_STAGED ->
          "Roll back " + stages(review.rollbackScope().orElseThrow().stages().size()) + server;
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
    return p.writes() + " writes and " + p.clears() + " clears";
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
