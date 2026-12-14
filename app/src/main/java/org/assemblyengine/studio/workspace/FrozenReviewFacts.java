package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/** Consequences come before paths and arguments. Nothing here grants permission to run. */
final class FrozenReviewFacts extends StudioPanel {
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
    var server = review.server();
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    var facts = new Rows();
    if (apply) {
      var plan = review.planMetadata().orElseThrow();
      facts.exact("Recorded dimension", plan.dimension());
      facts.row(
          "World snapshot",
          snapshotAge.isEmpty()
              ? "File date unavailable. The server may have changed since the snapshot was fetched."
              : "File modified " + snapshotAge + ". The server may have changed since the fetch.");
      if (!confirmation.isEmpty()) {
        // The snapshot above is the one the plan's manifest records. This says why a plan with
        // an older one is still the plan of what the site uses.
        var confirmed = Prose.small(confirmation, "text-primary");
        confirmed.setName("mutationPlanConfirmation");
        facts.control(confirmed);
      }
      if (!outOfDate.isEmpty()) {
        // What the Plan pane and the render say of this plan. After a Roll back and a fetch the
        // form said only that the server may have changed, while the pane said the plan was made
        // from an older world snapshot.
        var late = Prose.small(outOfDate, "warning-text");
        late.setName("mutationPlanOutOfDate");
        facts.control(late);
      }
      facts.control(fetch);
      if (plan.staged()) {
        facts.exact("Stages", Integer.toString(plan.stageUnits().size()));
        var scope =
            org.assemblyengine.studio.cli.DryRunScope.of(
                plan, review.artifact(), server.name(), review.receiptStore());
        if (scope instanceof org.assemblyengine.studio.cli.DryRunScope.Staged staged) {
          facts.row(
              "Apply starts at", "Stage " + (staged.pending() + 1) + " of " + staged.stages());
          for (int i = 0; i < staged.stages(); i++) {
            long units = plan.stageUnits().get(i);
            facts.row(
                "Stage " + (i + 1),
                units
                    + (units == 1 ? " plan unit. " : " plan units. ")
                    + (i < staged.pending() ? "Applied." : "Pending."));
          }
        } else if (scope instanceof org.assemblyengine.studio.cli.DryRunScope.Unknown) {
          facts.control(
              Prose.small(
                  "Studio couldn't identify the first pending stage from the saved receipts.",
                  "text-secondary"));
        }
      }
      if (!previousApply.isEmpty()) facts.exact("Earlier receipt", previousApply);
      else if (!rolledBackApply.isEmpty()) facts.row("Earlier apply", rolledBackApply);
      else facts.row("Earlier apply", "No finished receipt recorded.");
      facts.row(
          "Afterwards",
          server.sandbox()
              ? "Roll back is available on this sandbox."
              : "Studio cannot roll this back. Take a server backup if you need a way back.");
      facts.exact("Plan", review.artifact());
    } else {
      var r = review.receiptMetadata().orElseThrow();
      var scope = review.rollbackScope().orElseThrow();
      if (review.mode() == MutationReview.Mode.ROLLBACK_STAGED) {
        // The total and every receipt come before the acknowledgement, since the selected receipt's
        // own count is only one stage of what this command reverses.
        var total = scope.total();
        facts.row(
            "Scope",
            total.isPresent()
                ? total.getAsLong() + " cells across " + stages(scope.stages().size())
                : "Total unknown. "
                    + (scope.complete()
                        ? "A receipt's cell count is not recorded."
                        : "The site's records do not account for every completed stage, so"
                            + " Studio cannot name everything this would roll back."));
        for (var stage : scope.stages())
          facts.exact(
              stage.label(),
              CommandDefaults.shortId(stage.receipt())
                  + " · "
                  + (stage.cells().isPresent()
                      ? stage.cells().getAsLong() + " cells"
                      : "cells not recorded"));
        facts.row(
            "Afterwards",
            "Each stage gets a rollback receipt. The stages are rolled back last first.");
      } else {
        if (r.clearedCells().isPresent() && r.cells().isPresent()) {
          facts.exact(
              "Writes", Long.toString(r.cells().getAsLong() - r.clearedCells().getAsLong()));
          facts.exact("Clears", Long.toString(r.clearedCells().getAsLong()));
        }
        if (r.stage().isPresent()) {
          int known = remainingStages(review);
          facts.row(
              "Stage",
              "Stage "
                  + (r.stage().getAsLong() + 1)
                  + (known > 0
                      ? ". " + stages(known) + " of this plan stay applied."
                      : ". Only this stage is rolled back."));
        }
        facts.row("Afterwards", "A new receipt records the roll back.");
      }
      facts.exact("Target receipt", review.artifact());
      facts.exact("Original server", r.originalServer());
      if (!server.name().equals(r.originalServer()))
        facts.row(
            "Rollback destination", "This command sends the rollback to " + server.name() + ".");
    }
    if (!recordDate.isBlank()) facts.row(apply ? "Plan file" : "Receipt file", recordDate);
    facts.row("Server type", server.sandbox() ? "Sandbox" : "Not marked as a sandbox");
    facts.exact("Loopback port", Long.toString(server.port()));
    facts.exact("Servers file", review.config().toString());
    facts.exact("Engine", review.executable().toString());
    if (serverNotice != null) {
      // Above the facts: it is the one thing here the person did not choose.
      var notice = Prose.small(serverNotice, "warning-text");
      notice.setName("mutationServerNotice");
      add(notice, BorderLayout.NORTH);
    }
    add(facts);
    setVisible(true);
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
                + total.getAsLong()
                + " cells across "
                + stages(scope.stages().size())
                + " on "
                + server
                + "."
            : "Roll back completed stages on " + server + ". The total is unknown.";
      }
      case ROLLBACK -> {
        var cells = review.receiptMetadata().orElseThrow().cells();
        yield "Roll back "
            + (cells.isPresent() ? cells.getAsLong() + " cells" : "recorded cells")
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
  private static int remainingStages(MutationReview review) {
    var r = review.receiptMetadata().orElseThrow();
    return (int)
        review.receiptStore().receipts().stream()
            .filter(other ->
                other.kind().equals("apply")
                    && other.state().equals("done")
                    && other.planId().equals(r.planId())
                    && other.server().equals(r.originalServer())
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
    private final java.util.ArrayList<Prose> values = new java.util.ArrayList<>();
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
