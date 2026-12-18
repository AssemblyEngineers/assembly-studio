package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.JobSite;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A failed solve separates the builder's outcome from the engine's exact report.
class JobFailureScreenshotTest {
  private static final Instant RECEIVED = Instant.parse("2026-11-20T08:24:00Z");
  private static final String SUMMARY = "java.lang.IllegalArgumentException: invalid solver store";
  private static final String LONG_SUMMARY =
      SUMMARY
          + ": data/stores/org.example.solver/crossing/ground_profile_samples_for_the_northern_"
          + "approach.bin is a symbolic link, so the store was not read.";
  private static final Dimension SIZE = new Dimension(460, 620);

  private static JobReport failed(String summary) {
    return JobReport.of(
        new JobClient.Result(
            JobSite.DONE,
            JobClient.Outcome.FAILED,
            List.of(),
            new JobClient.Report(summary, List.of()),
            Optional.empty(),
            Optional.empty()),
        RECEIVED);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aFailedSolveKeepsItsRawReportInCopyableDetails(Theme theme) throws Exception {
    for (var shown : List.of(failed(SUMMARY), failed(LONG_SUMMARY))) {
      var rendered = new java.util.concurrent.atomic.AtomicReference<javax.swing.JPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var surface = new javax.swing.JPanel(new java.awt.BorderLayout());
        StudioTheme.bg(surface, "surface-panel");
        surface.add(new JobReportPanel(shown));
        rendered.set(surface);
      });
      var panel = rendered.get();
      var name = shown.summary().equals(SUMMARY) ? "review-job-failed" : "review-job-failed-long";
      ReviewScreenshotTest.shoot(name, theme, panel, SIZE);
      SwingUtilities.invokeAndWait(() -> {
        var chip = named(panel, Chip.class, "reviewJobKind");
        assertEquals("Solve failed", chip.getText());
        var outcome = named(panel, Prose.class, "reviewJobSummary");
        assertEquals("The solve failed before producing a result.", outcome.getText());
        assertEquals(left(panel, chip), left(panel, outcome));
        assertTrue(outcome.getHeight() >= outcome.getPreferredSize().height);
        var details = named(panel, JToggleButton.class, "reviewJobDetails");
        assertFalse(details.isSelected());
        details.doClick(0);
        assertTrue(details.isSelected());
        assertEquals(
            shown.summary(),
            named(panel, JTextComponent.class, "reviewJobDetailsOutput").getText());
        assertEquals(
            "edit.copy", named(panel, JButton.class, "reviewJobDetailsCopy").getActionCommand());
      });
      ReviewScreenshotTest.shoot(name + "-details", theme, panel, SIZE);
    }
  }

  private static int left(Component pane, Component part) {
    return SwingUtilities.convertPoint(part.getParent(), part.getLocation(), pane).x;
  }

  private static <T extends Component> T named(Component component, Class<T> type, String name) {
    if (type.isInstance(component) && name.equals(component.getName())) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = named(child, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
