package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EarthworksDrawingTargetTest {
  @TempDir Path temporary;

  @Test
  void landformLineDrawsANewElementWhileTheHillStaysIntact() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var view = fixture.open(Theme.DARK, model);
    try {
      openHill(fixture, view, (LanguageServerSession) model.lsp());
      String outline = drawingAction(view, "Landform");
      String line = drawingAction(view, "Landform line");
      String original = onEdt(() -> view.editorPanel().currentText());
      activate(view, outline);
      assertTrue(onEdt(() -> prompt(view).guidance()).contains("Redrawing berm."));
      SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, "tools.cancel"));
      awaitState(
          () -> view.toolsForTest().session().unavailableReason("switch") == null,
          "outline cancellation",
          15);

      activate(view, line);
      SwingUtilities.invokeAndWait(() -> finishLine(view, original));
      awaitState(() -> view.toolsForTest().session().tool() == null, "new landform edit", 15);
      SwingUtilities.invokeAndWait(() -> {
        String text = view.editorPanel().currentText();
        assertTrue(text.contains("landform landform_1 {"), text);
        assertTrue(text.contains(original.substring(original.indexOf("landform berm"))), text);
        assertEquals("landform_1", view.selectedElementForTest());
        assertNull(view.toolsForTest().session().notice());
      });
      assertEquals(
          original, Files.readString(fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openHill(
      EarthworksWorkspaceFixture fixture, WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, SECONDS);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN, 1, 1));
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("berm");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    awaitState(
        () -> {
          var tools = view.toolsForTest();
          var selection = DrawingTestHooks.selection(tools);
          return !tools.loading()
              && selection != null
              && !selection.readOnly()
              && selection.members().element().name().equals("berm");
        },
        "retained hill settings",
        30);
  }

  private static String drawingAction(WorkspaceView view, String name) throws Exception {
    return onEdt(() ->
        view.siteActions().actions().stream()
            .filter(action ->
                action.name().equals(name) && view.toolsForTest().command(action.id()) != null)
            .findFirst()
            .orElseThrow(() -> new AssertionError(view.siteActions().actions()))
            .id());
  }

  private static void activate(WorkspaceView view, String action) throws Exception {
    awaitState(() -> view.unavailableReason(action) == null, "available drawing action", 15);
    SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, action));
    awaitState(() -> view.toolsForTest().session().session() != null, "worker drawing session", 15);
  }

  private static DrawingPrompt prompt(WorkspaceView view) {
    return component(view.view3dPane(), DrawingPrompt.class);
  }

  private static void finishLine(WorkspaceView view, String original) {
    assertEquals("berm", view.selectedElementForTest());
    assertEquals(original, view.editorPanel().currentText());
    assertTrue(
        prompt(view)
            .guidance()
            .contains("Drawing a new landform line. Use Landform to redraw the selected hill."),
        prompt(view).guidance());
    var session = view.toolsForTest().session();
    session.addCell(new Point(10, -60, 3));
    session.addCell(new Point(13, -60, 3));
    MenuBars.dispatch(view, "tools.commit");
  }
}
