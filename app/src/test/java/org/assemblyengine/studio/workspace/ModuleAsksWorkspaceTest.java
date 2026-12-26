package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// What a module asks and what a survey's stop shows, in a whole window that is never shown.
@Timeout(60)
class ModuleAsksWorkspaceTest {
  private static final JobClient.Stop FIRST =
      new JobClient.Stop(
          "No room under the deck.", new Span(new Point(4, 5, 6), new Point(4, 5, 6)));
  private static final JobClient.Stop SECOND =
      new JobClient.Stop("", new Span(new Point(7, 5, 6), new Point(9, 8, 6)));

  private static final String ELEMENTS =
      """
      [{"name": "wall_1", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": true, "box": {"min": [0, 0, 0], "max": [4, 4, 4]},
        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 1, "character": 1}}}]
      """;
  private static final String REPLY = "{\"members\": [], \"solved\": {\"solution\": \"absent\"}}";

  @TempDir Path temporary;

  @Test
  void aStoppedSurveysPlacesAreShownFromItsRunByButtonAndByCommand() throws Exception {
    var open = open(new StandIns());
    var view = open.view();
    try {
      ExtensionUiFixture.edt(() -> {
        view.runLog()
            .surveyReport(view.runLog().now(), report(), JobClient.Outcome.STOPPED, stops());
        return null;
      });
      ExtensionUiFixture.edt(() -> null);
      ExtensionUiFixture.edt(() -> {
        var pane = view.view3dPane();
        assertNull(pane.surveyStopForTest());
        view.run("run.show-stop");
        assertOutline(pane.surveyStopForTest(), 4, 5);
        view.run("run.show-stop");
        assertOutline(pane.surveyStopForTest(), 7, 10);
        view.extensionHost().clearSurveyStop();
        assertNull(pane.surveyStopForTest());

        view.extensionHost().solveWindow().showStop(FIRST);
        assertOutline(pane.surveyStopForTest(), 4, 5);
        // A solver's stop shown in the Inspector takes the outline's place.
        pane.showStop(SECOND.box(), null);
        assertNull(pane.surveyStopForTest());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  // Plant: a stop shown from the notice stays after the notice is closed or a new survey starts.
  @Test
  void theOutlineGoesWithItsNoticeAndWithTheNextSurvey() throws Exception {
    var open = open(new StandIns());
    var view = open.view();
    try {
      ScriptedSolveEngine.connect(
          open.site().lsp(), open.site().root(), temporary, ELEMENTS, REPLY);
      open.site().lsp().request("test/stop", Map.of("reason", "No room under the deck.")).get();
      ExtensionUiFixture.edt(() -> {
        view.reveal("wall_1");
        return null;
      });
      var pane = ExtensionUiFixture.edt(view::view3dPane);

      stoppedSurvey(view);
      ExtensionUiFixture.edt(() -> {
        assertNull(pane.surveyStopForTest(), "nothing is shown until it is asked for");
        button(view, "stopShow").doClick(0);
        assertNotNull(pane.surveyStopForTest());
        button(view, "extensionSolveNoticeClose").doClick(0);
        assertNull(pane.surveyStopForTest());
        assertNull(ExtensionUiFixture.named(view, "extensionSolveNotice"), "the notice closed");

        // The run keeps the place after the notice has gone.
        view.run("run.show-stop");
        assertNotNull(pane.surveyStopForTest());
        return null;
      });

      stoppedSurvey(view);
      ExtensionUiFixture.edt(() -> {
        assertNull(pane.surveyStopForTest(), "a new survey starts with nothing shown");
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void anOutlineShownFromRunsGoesWithItsRunAndWithThePane() throws Exception {
    var open = open(new StandIns());
    var view = open.view();
    try {
      ExtensionUiFixture.edt(() -> {
        view.runLog()
            .surveyReport(view.runLog().now(), report(), JobClient.Outcome.STOPPED, stops());
        return null;
      });
      ExtensionUiFixture.edt(() -> null);
      var pane = ExtensionUiFixture.edt(view::view3dPane);
      ExtensionUiFixture.edt(() -> {
        view.dockHost().showPane("run");
        view.run("run.show-stop");
        // Swing tells a component that it was hidden only once it is displayable.
        view.addNotify();
        view.dockHost().showPane("findings");
        return null;
      });
      ExtensionUiFixture.edt(() -> {
        assertNotNull(pane.surveyStopForTest(), "Runs is only behind another tab");
        view.dockHost().hideDrawer();
        return null;
      });
      ExtensionUiFixture.edt(() -> {
        assertNull(pane.surveyStopForTest(), "Runs was closed");

        // A notice's stop is not the pane's to take away.
        view.dockHost().showPane("run");
        view.extensionHost().solveWindow().showStop(FIRST);
        view.dockHost().hideDrawer();
        return null;
      });
      ExtensionUiFixture.edt(() -> {
        assertNotNull(pane.surveyStopForTest());
        view.dockHost().showPane("run");
        view.run("run.show-stop");
        view.runLog().solverReport(view.runLog().now(), report(), JobClient.Outcome.STOPPED);
        return null;
      });
      ExtensionUiFixture.edt(() -> {
        assertNull(pane.surveyStopForTest(), "another run is selected");
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void showingAStopBringsBackAPreviewOutOfSightAndEscapeThereTakesItAway() throws Exception {
    var open = open(new StandIns());
    var view = open.view();
    try {
      ExtensionUiFixture.edt(() -> {
        var pane = view.view3dPane();
        assertTrue(view.dockHost().toggleBottom(), "the drawer covers the preview");
        view.extensionHost().solveWindow().showStop(FIRST);
        assertFalse(view.dockHost().bottomExpanded());

        // Over the preview's own bindings, which the grips and drawing tools put first.
        var key = pane.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke("ESCAPE"));
        pane.getActionMap()
            .get(key)
            .actionPerformed(new ActionEvent(pane, ActionEvent.ACTION_PERFORMED, null));
        assertNull(pane.surveyStopForTest());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  // Plant: any extension's notice takes the outline, whether or not it named a place.
  @Test
  void anExtensionThatShowedNoPlaceLeavesTheOutlineWhenItGoes() throws Exception {
    var open = open(new StandIns());
    var view = open.view();
    try {
      ExtensionUiFixture.edt(() -> {
        view.extensionHost().solveWindow().showStop(FIRST);
        // Closing its context takes the module's notice down, as taking the module away does.
        view.extensionSession().loadedModules().getFirst().context().close();
        assertOutline(view.view3dPane().surveyStopForTest(), 4, 5);
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  // Starts the survey of the selection as the module would, and waits for its stopped notice.
  private static void stoppedSurvey(WorkspaceView view) throws Exception {
    SwingTestSignals.awaitState(
        () -> {
          var module = view.extensionSession().loadedModules().getFirst().context();
          return module.selection().current().elements().size() == 1
              && ExtensionUiFixture.named(view, "extensionSolveNoticeClose") == null;
        },
        "the selection, with no survey's notice");
    var started =
        ExtensionUiFixture.edt(() ->
            view.extensionSession()
                .loadedModules()
                .getFirst()
                .context()
                .jobs()
                .startSurvey(
                    new Jobs.SurveyRequest(
                        "ridge", Jobs.SurveyArea.SELECTION, Map.of(), "surveyed.ae")));
    assertNotNull(started);
    // Pressed until the notice is there. The card is one component for every survey, so it can be
    // found before this survey's question is on it, and Start shows a card that has changed since
    // it was drawn before it runs anything.
    SwingTestSignals.awaitState(
        () -> {
          if (ExtensionUiFixture.named(view, "solvePreviewStart") instanceof JButton start
              && Buttons.acts(start)) start.doClick(0);
          return ExtensionUiFixture.named(view, "extensionSolveNoticeClose") != null;
        },
        "the stopped survey's notice");
  }

  private static AbstractButton button(Component root, String name) {
    var found = ExtensionUiFixture.named(root, name);
    assertNotNull(found, name);
    return (AbstractButton) found;
  }

  @Test
  void aModulesQuestionIsAskedOverTheWindowAndGoesWithIt() throws Exception {
    var standIns = new StandIns();
    var dialogs = new ArrayList<DialogScaffold>();
    standIns.moduleQuestion.set(dialogs::add);
    var open = open(standIns);
    var view = open.view();
    var confirmed = new ArrayList<String>();
    try {
      ExtensionUiFixture.edt(() -> {
        var context = ExtensionUiFixture.extra(open, "fixture.asks");
        context.ask(
            new Contributions.Question(
                "Name the structure",
                new JPanel(),
                "Copy style",
                Optional::empty,
                () -> confirmed.add("confirmed")));
        assertEquals(1, dialogs.size());
        assertEquals("Name the structure", dialogs.getFirst().headingText());
        // Closing the context is what taking the module away does.
        context.close();
        assertTrue(dialogs.getFirst().dismissed());

        var loaded = view.extensionSession().loadedModules().getFirst().context();
        loaded.ask(
            new Contributions.Question(
                "Name the other",
                new JPanel(),
                "Copy style",
                Optional::empty,
                () -> confirmed.add("confirmed")));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
    ExtensionUiFixture.edt(() -> {
      assertTrue(dialogs.getLast().dismissed(), "closing the site cancels");
      return null;
    });
    assertEquals(List.of(), confirmed);
  }

  private ExtensionUiFixture.Open open(StandIns standIns) throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    var preferences =
        new StudioPreferences(temporary.resolve("state").resolve("preferences.properties"));
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
    return ExtensionUiFixture.openSite(site, preferences, Theme.DARK, null, standIns);
  }

  private static List<JobClient.Stop> stops() {
    return List.of(FIRST, SECOND);
  }

  private static JobReport report() {
    return new JobReport(
        "a".repeat(64),
        Instant.EPOCH,
        "stopped",
        "Nothing fits.",
        stops().stream().map(JobReport::stopDetail).toList(),
        "The survey stopped before producing a result.");
  }

  // The outline runs from the lowest cell to past the highest.
  private static void assertOutline(Viewport.Overlay overlay, int west, int east) {
    assertNotNull(overlay);
    var outline = (Viewport.Outline) overlay.primitives().getFirst();
    assertEquals(new Workspace.Point(west, 5, 6), outline.minimum());
    assertEquals(east, outline.maximum().x());
    assertEquals("cad-conflict", outline.colorToken());
  }
}
