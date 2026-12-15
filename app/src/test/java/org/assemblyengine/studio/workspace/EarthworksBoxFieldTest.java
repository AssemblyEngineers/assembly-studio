package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EarthworksBoxFieldTest {
  private static final ShapeId AREA = new ShapeId("areas", 0, "box");
  private static final BoxField.Point ORIGINAL_MAX = new BoxField.Point(10, -56, 10);
  private static final BoxField.Point UPDATED_MAX = new BoxField.Point(11, -56, 10);

  @TempDir Path temporary;

  @Test
  void areaCornersAndSizeFollowTheAcceptedDesignEdit() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var view = fixture.open(Theme.DARK, model);
    var file = fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN);
    var original = Files.readString(file);
    try {
      openGrade(fixture, view, (LanguageServerSession) model.lsp());
      SwingUtilities.invokeAndWait(() -> editArea(view, original));
      awaitState(
          () -> {
            var box = area(view);
            return box != null
                && box.maximumValue().equals(UPDATED_MAX)
                && "8 × 9 × 7".equals(box.sizeText())
                && view.editorPanel().currentText().contains("max = [11, -56, 10]");
          },
          "the accepted Earthworks area and its dimensions",
          30);
      SwingUtilities.invokeAndWait(() -> view.run("edit.undo-workspace-edit"));
      awaitState(
          () -> {
            var box = area(view);
            return box != null
                && box.maximumValue().equals(ORIGINAL_MAX)
                && original.equals(view.editorPanel().currentText());
          },
          "the original area after Undo",
          30);
      assertEquals(original, Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openGrade(
      EarthworksWorkspaceFixture fixture, WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, SECONDS);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
    awaitState(
        () -> area(view) != null && area(view).maximum().axis(0).input().isEnabled(),
        "the editable Earthworks area",
        30);
  }

  private static void editArea(WorkspaceView view, String original) {
    assertTrue(view.elementInspector().revealAddress(AREA));
    var box = area(view);
    var axis = box.maximum().axis(0);
    axis.input().setText("3");
    axis.input().postActionEvent();
    assertEquals("Max X must be at least min X (4).", axis.invalidMessage());
    assertEquals("3", axis.input().getText());
    assertEquals(ORIGINAL_MAX, box.maximumValue());
    assertEquals("7 × 9 × 7", box.sizeText());
    assertEquals(original, view.editorPanel().currentText());

    axis.input().setText("11");
    axis.input().postActionEvent();
    assertEquals(ORIGINAL_MAX, box.maximumValue());
    assertEquals("7 × 9 × 7", box.sizeText());
  }

  private static BoxField area(WorkspaceView view) {
    var row = named(view.elementInspector(), "shape-areas-0-box");
    return row == null ? null : component(row, BoxField.class);
  }
}
