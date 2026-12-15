package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import javax.accessibility.AccessibleState;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class GripFocusLiveTest {
  @TempDir Path temporary;

  private enum Grip {
    EAST_CORNER(
        "grade",
        ViewMode.SCENE,
        "top north east corner",
        "[10, -56, 10]",
        "[11, -56, 10]",
        "[12, -56, 10]"),
    SECOND_POINT_TOP("berm", ViewMode.PLAN, "point 2", "[8, 0, 4]", "[9, 0, 4]", "[10, 0, 4]"),
    SECOND_POINT_3D("berm", ViewMode.SCENE, "point 2", "[8, 0, 4]", "[9, 0, 4]", "[10, 0, 4]");

    final String element;
    final ViewMode mode;
    final String label;
    final String before;
    final String first;
    final String second;

    Grip(String element, ViewMode mode, String label, String before, String first, String second) {
      this.element = element;
      this.mode = mode;
      this.label = label;
      this.before = before;
      this.first = first;
      this.second = second;
    }
  }

  @ParameterizedTest
  @EnumSource(Grip.class)
  void twoRightKeysEditTheSameGripAcrossLiveInspections(Grip grip) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try (var focus = new DesignEditUndoTest.Focus()) {
      WorkspaceTestSupport.awaitLoaded(view);
      onEdt(view::extensionSession).ready().get(15, SECONDS);
      fixture.selectStoredInputs(engine);
      EarthworksWorkspaceFixture.awaitGrade(engine, 60);
      SwingUtilities.invokeAndWait(() -> {
        view.dockHost().showPane("inspector");
        view.reveal(grip.element);
        view.view3dPane().setMode(grip.mode);
        view.setSize(1440, 900);
        layout(view);
      });
      awaitInspection(view, engine, grip.element, null);
      awaitState(
          () -> view.view3dPane().previewGripUnavailable() == null,
          "grips for " + grip.element + " in " + grip.mode,
          30);

      var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
      var original = onEdt(source::getText);
      var first = original.replace(grip.before, grip.first);
      var second = original.replace(grip.before, grip.second);
      assertNotEquals(original, first);
      assertNotEquals(original, second);
      var canvas = onEdt(() -> canvas(view.view3dPane(), grip));
      var inspected = onEdt(() -> view.elementInspector().currentMembers());
      awaitText(
          source,
          first::equals,
          () -> {
            assertNull(view.view3dPane().previewGripUnavailable());
            focus.focus(canvas);
            focusGrip(view.view3dPane(), grip.label);
            focus.press(canvas, "handles.right");
            focus.press(
                canvas, "handles.right"); // The Engine cannot deliver an inspection on this turn.
          },
          "first Right on " + grip.label);
      awaitInspection(view, engine, grip.element, inspected);
      var firstInspection = onEdt(() -> view.elementInspector().currentMembers());
      awaitText(
          source,
          second::equals,
          () -> focus.press(canvas, "handles.right"),
          "second Right on " + grip.label);
      awaitInspection(view, engine, grip.element, firstInspection);
      assertEquals(second, onEdt(source::getText));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitInspection(
      WorkspaceView view,
      LanguageServerSession engine,
      String element,
      ElementInspector.MemberSelection prior)
      throws Exception {
    awaitState(
        () -> {
          var current = view.elementInspector().currentMembers();
          if (current == null
              || current.readOnly()
              || engine.checkingDesign()
              || !EarthworksWorkspaceFixture.DESIGN.equals(view.editorPanel().currentFile())
              || view.editorPanel().isBusy()) return false;
          var reply = current.members();
          var retained = reply.retained();
          return reply.element().name().equals(element)
              && retained.versions().equals(engine.fileVersions())
              && engine.elementsSnapshot().filter(retained.snapshot()::equals).isPresent()
              && (prior == null
                  || !prior.members().retained().versions().equals(retained.versions()));
        },
        "current inspection of " + element,
        60);
  }

  private static Component canvas(View3dPane pane, Grip grip) {
    return grip.mode == ViewMode.PLAN ? pane.sliceView() : pane;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void focusGrip(View3dPane pane, String label) {
    var accessible = pane.getAccessibleContext();
    for (int index = 0; index < accessible.getAccessibleChildrenCount(); index++) {
      var grip = accessible.getAccessibleChild(index).getAccessibleContext();
      var name = grip.getAccessibleName();
      if (name == null || !name.contains(", " + label + ":")) continue;
      assertTrue(grip.getAccessibleAction().doAccessibleAction(0));
      assertTrue(grip.getAccessibleStateSet().contains(AccessibleState.FOCUSED), name);
      return;
    }
    throw new AssertionError("No preview grip for " + label);
  }
}
