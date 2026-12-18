package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.drawing.ToolPanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Picking something in the live design while the preview shows a saved plan returns the preview to
/// the design, so the Inspector and the preview never describe two different things.
class LeavePlanOnPickTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", ".."));
  private static final String PLAN = "p-6078b9ce6df0ac89";

  private WorkspaceView view;

  @BeforeEach
  void openWithAPlanOnShow() throws Exception {
    var site = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = new WorkspaceView(site);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    var plan = PlanInspection.inspect(site.root(), PLAN);
    SwingUtilities.invokeAndWait(() -> {
      view.showInspectedPlan(PLAN, plan);
      assertTrue(view.previewData().isPlanShowing());
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void goingToASettingLeavesThePlan() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.runAt(new DesignAddress("platform_deck", null), DesignMessages.GO_TO_SETTING);
      assertEquals("platform_deck", view.selectedElementForTest());
      assertFalse(view.previewData().isPlanShowing());
    });
  }

  @Test
  void startingADrawingLeavesThePlan() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      DrawingTestHooks.startDrawing(
          view.toolsForTest(),
          new ToolSession.HostDraft(
              "Add box",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, value, done) -> done.accept(null),
              null,
              "Add box",
              null));
      assertFalse(view.previewData().isPlanShowing());
    });
  }

  /// A drawing can finish after a plan was put back on show, so the result it selects must leave
  /// the plan too. The demo engine serves no drawing tools, so the test calls the callback the
  /// workspace registers with the tool panel, which the panel runs for a finished drawing.
  @Test
  void finishingADrawingLeavesThePlan() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var field = selectElementCallback();
      var element = new Workspace.Element("platform_deck", Optional.of("plots/east.ae"));
      field.accept(element, new WorkspaceEdit.Position(0, 0));
      assertEquals("platform_deck", view.selectedElementForTest());
      assertFalse(view.previewData().isPlanShowing());
    });
  }

  @SuppressWarnings("unchecked")
  private BiConsumer<Workspace.Element, WorkspaceEdit.Position> selectElementCallback() {
    try {
      var field = ToolPanel.class.getDeclaredField("selectElement");
      field.setAccessible(true);
      return (BiConsumer<Workspace.Element, WorkspaceEdit.Position>) field.get(view.toolsForTest());
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void openingAFindingLeavesThePlan() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("go.next-finding"));
    SwingTestSignals.awaitState(
        () -> !view.previewData().isPlanShowing(), "the preview to return to the design");
  }
}
