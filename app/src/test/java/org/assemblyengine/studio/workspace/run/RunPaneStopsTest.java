package org.assemblyengine.studio.workspace.run;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.junit.jupiter.api.Test;

class RunPaneStopsTest {
  private static final String NONE = "The selected run has no stop to show.";

  private static final JobClient.Stop FIRST = new JobClient.Stop("No room under the deck.", box(4));
  private static final JobClient.Stop SECOND = new JobClient.Stop("The pier meets water.", box(9));

  @Test
  void aSurveyRunShowsEachOfItsPlacesAndTheCommandGoesRoundThem() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var log = new RunLog();
      var pane = new RunPane(log);
      var commands = new CommandBindings();
      pane.bind(commands);
      var shown = new ArrayList<JobClient.Stop>();
      var taken = new ArrayList<JobClient.Stop>();
      pane.onShowStop(stop -> {
        shown.add(stop);
        return () -> taken.add(stop);
      });
      try {
        assertEquals(NONE, commands.unavailableReason("run.show-stop"));

        log.surveyReport(0, report(), JobClient.Outcome.STOPPED, List.of(FIRST, SECOND));
        pane.flush();
        assertEquals(List.of(FIRST.reason(), SECOND.reason()), reasons(pane));
        var buttons = buttons(pane);
        assertEquals(2, buttons.size());
        buttons.getLast().doClick(0);
        assertEquals(List.of(SECOND), shown);

        shown.clear();
        assertNull(commands.unavailableReason("run.show-stop"));
        for (int i = 0; i < 3; i++) commands.dispatch("run.show-stop", null, null);
        assertEquals(List.of(FIRST, SECOND, FIRST), shown);
        assertEquals(List.of(), taken, "its run is still selected");

        // Another run starts from its first place.
        log.surveyReport(0, report(), JobClient.Outcome.STOPPED, List.of(SECOND));
        pane.flush();
        assertEquals(List.of(FIRST), taken, "the outline shown last goes with its run");
        assertEquals(List.of(), reasons(pane), "one place needs no reason beside it");
        assertEquals(1, buttons(pane).size());
        shown.clear();
        commands.dispatch("run.show-stop", null, null);
        assertEquals(List.of(SECOND), shown);

        taken.clear();
        log.clearFinished();
        pane.flush();
        assertEquals(List.of(SECOND), taken, "and with a run that is cleared");

        // Two places again, after the command has left off part of the way round the last ones.
        log.surveyReport(0, report(), JobClient.Outcome.STOPPED, List.of(FIRST, SECOND));
        pane.flush();
        commands.dispatch("run.show-stop", null, null);
        log.surveyReport(0, report(), JobClient.Outcome.STOPPED, List.of(FIRST, SECOND));
        pane.flush();
        shown.clear();
        commands.dispatch("run.show-stop", null, null);
        assertEquals(List.of(FIRST), shown, "another run starts from its first place");

        log.solverReport(0, report(), JobClient.Outcome.STOPPED);
        pane.flush();
        assertEquals(List.of(), buttons(pane), "a solve's stops are not shown here");
        assertEquals(NONE, commands.unavailableReason("run.show-stop"));
      } finally {
        pane.close();
      }
      return null;
    });
  }

  private static JobReport report() {
    return new JobReport(
        "a".repeat(64), Instant.EPOCH, "stopped", "Nothing fits.", List.of(), "It stopped.");
  }

  private static Span box(int x) {
    return new Span(new Point(x, 0, 0), new Point(x, 0, 0));
  }

  private static List<AbstractButton> buttons(Component root) {
    return named(root, "stopShow").stream().map(AbstractButton.class::cast).toList();
  }

  private static List<String> reasons(Component root) {
    return named(root, "stopReason").stream().map(found -> ((JTextArea) found).getText()).toList();
  }

  // Only what shows: the rows of a run that is not selected are gone or hidden.
  private static List<Component> named(Component root, String name) {
    var found = new ArrayList<Component>();
    if (!root.isVisible()) return found;
    if (name.equals(root.getName())) found.add(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) found.addAll(named(child, name));
    return found;
  }
}
