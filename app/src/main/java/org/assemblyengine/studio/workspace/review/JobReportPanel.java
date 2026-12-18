package org.assemblyengine.studio.workspace.review;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.run.JobReport;

/// The solve's own summary and reasons for stopping, above the local files being reviewed.
///
/// Its text wraps to the width the pane gives it. The text asks for its height from that width, so
/// the panel hands the width down when it is laid out and asks for a new layout when it changed.
final class JobReportPanel extends StudioPanel {
  private final List<Prose> texts = new ArrayList<>();
  private int hinted;

  JobReportPanel(JobReport report) {
    super(new BorderLayout());
    setName("reviewJob");
    setOpaque(false);
    int gap = StudioTheme.px("space-8");
    var kind =
        switch (report.outcome()) {
          case "failed" -> new Chip("Solve failed", Chip.Kind.ERROR);
          case "stopped" -> new Chip("Solve stopped", Chip.Kind.WARN);
          default -> new Chip("Job result", Chip.Kind.INFO);
        };
    kind.setName("reviewJobKind");
    kind.setToolTipText(report.job());
    var received =
        Ui.small(
            report.received() == null ? "" : "Received " + Dates.format(report.received()),
            "text-secondary");
    received.setName("reviewJobReceived");
    received.setToolTipText(report.job());
    var parts = new ArrayList<Component>();
    parts.add(Ui.row(gap, kind, received));
    String introduction = report.reason();
    if (!introduction.isEmpty()) {
      var summary = Prose.small(introduction, "text-primary");
      summary.setName("reviewJobSummary");
      texts.add(summary);
      parts.add(summary);
    }
    if (!report.lines().isEmpty()) {
      parts.add(ProblemDetails.prose("reviewJobDetails", String.join("\n", report.lines())));
    }
    add(Ui.column(gap, parts.toArray(Component[]::new)), BorderLayout.NORTH);
  }

  @Override
  public void doLayout() {
    int width = getWidth() - getInsets().left - getInsets().right;
    if (width > 0 && width != hinted) {
      hinted = width;
      for (var text : texts) text.setWidthHint(width);
      forget(this);
      revalidate();
    }
    super.doLayout();
  }

  /// A box layout keeps the heights it measured until its container is invalidated.
  private static void forget(Container container) {
    container.invalidate();
    for (var child : container.getComponents()) if (child instanceof Container c) forget(c);
  }
}
