package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class SurveyStopOutlineTest {
  @Test
  void oneCellIsOutlinedUntilAnotherPlaceOrAClearingTakesItsOutline() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new SwitchingScene(null), text -> {});
      try {
        view.clearSurveyStop();
        view.setMode(ViewMode.PLAN);
        view.showSurveyStop(box(3, 3));
        assertEquals(ViewMode.SCENE, view.mode(), "the camera is in the 3D view");
        var shown = view.surveyStopForTest();
        assertEquals(
            new Viewport.Outline(
                new Workspace.Point(3, 3, 3),
                new Workspace.Point(4, 4, 4),
                "cad-conflict",
                "stroke-selection",
                Viewport.LineStyle.SOLID),
            shown.primitives().getFirst());
        assertEquals(
            List.of(new Viewport.LegendEntry("Survey stop", "cad-conflict")), shown.legend());

        view.showSurveyStop(box(7, 9));
        var next = (Viewport.Outline) view.surveyStopForTest().primitives().getFirst();
        assertEquals(new Workspace.Point(7, 7, 7), next.minimum());
        assertEquals(new Workspace.Point(10, 10, 10), next.maximum());

        view.clearSurveyStop();
        assertNull(view.surveyStopForTest());
        view.clearSurveyStop();
        view.showSurveyStop(box(1, 1));
        view.showStop(null, null);
        assertEquals(1, view.surveyStopForTest().primitives().size(), "no stop was shown");
        view.showStop(box(5, 5), null);
        assertNull(view.surveyStopForTest());
      } finally {
        view.close();
      }
      // Taking a module's notice down as the window closes reaches a closed view.
      view.clearSurveyStop();
      return null;
    });
  }

  @Test
  void escapeLeavesAWalkFirstAndThenTakesTheOutlineAway() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new SwitchingScene(null), text -> {});
      try {
        var key = view.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke("ESCAPE"));
        var escape = view.getActionMap().get(key);
        assertFalse(escape.isEnabled(), "Escape is left to others");

        view.showSurveyStop(box(3, 3));
        view.toggleWalk();
        assertTrue(view.isWalking());
        escape.actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, null));
        assertFalse(view.isWalking());
        assertNotNull(view.surveyStopForTest());

        assertTrue(escape.isEnabled());
        escape.actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, null));
        assertNull(view.surveyStopForTest());
        assertFalse(escape.isEnabled());
      } finally {
        view.close();
      }
      return null;
    });
  }

  // Plant: what took an earlier outline away takes a later one.
  @Test
  void theHandleOfAnOutlineTakesNoLaterOneAway() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new SwitchingScene(null), text -> {});
      try {
        var first = view.showSurveyStop(box(3, 3));
        var second = view.showSurveyStop(box(7, 7));
        first.close();
        assertNotNull(view.surveyStopForTest());
        second.close();
        assertNull(view.surveyStopForTest());
      } finally {
        view.close();
      }
      return null;
    });
  }

  // Plant: the outline goes up where the builder isn't looking.
  @Test
  void showingAPlaceMovesTheCameraSoThatItsCellsAreInView() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new SwitchingScene(null), text -> {});
      try {
        view.setSize(800, 600);
        layoutAll(view);
        var before = view.camera();
        view.showSurveyStop(box(60, 62));
        var after = view.camera();
        assertNotEquals(before, after);
        var pixels =
            OutlineFramingTest.projected(
                after, 800, 600, new SliceSource.Extent(60, 60, 60, 62, 62, 62));
        assertNotNull(pixels);
        var usable = view.editBounds();
        assertTrue(pixels[0] >= usable.x && pixels[1] <= usable.getMaxX(), "across");
        assertTrue(pixels[2] >= usable.y && pixels[3] <= usable.getMaxY(), "down");
      } finally {
        view.close();
      }
      return null;
    });
  }

  private static void layoutAll(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layoutAll(nested);
  }

  private static Span box(int from, int to) {
    return new Span(new Point(from, from, from), new Point(to, to, to));
  }
}
