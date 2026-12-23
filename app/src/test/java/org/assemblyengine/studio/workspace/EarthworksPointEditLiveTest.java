package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.EarthworksWorkspaceFixture.DESIGN;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EarthworksPointEditLiveTest {
  private static final String FIRST_X = "Landform points Point 1 X";
  private static final String FIRST_Y = "source-y-points-0";
  private static final String ACCEPTED = "solveAcceptanceComplete";
  private static final Point ORIGINAL = new Point(4, -57, 4);
  private static final Point EDITED = new Point(5, -57, 4);

  @TempDir Path temporary;

  @Test
  void editingLandformXRetainsWrittenYThroughUndoAndRedo() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    fixture.editDesign(text -> {
      var withAuthoredY = text.replace("points = [[4, 0, 4]", "points = [[4, -57, 4]");
      assertNotEquals(text, withAuthoredY, "The copied berm must exercise nonzero written Y");
      return withAuthoredY;
    });
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try (var focus = new DesignEditUndoTest.Focus()) {
      WorkspaceTestSupport.awaitLoaded(view);
      onEdt(view::extensionSession).ready().get(15, SECONDS);
      fixture.selectStoredInputs(engine);
      EarthworksWorkspaceFixture.awaitGrade(engine, 60);
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      solveAndAccept(view);

      SwingUtilities.invokeAndWait(() -> {
        view.dockHost().showPane("inspector");
        view.reveal("berm");
      });
      var firstX = awaitPoint(view, engine, ORIGINAL);
      var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
      assertEquals(DESIGN, onEdt(() -> view.editorPanel().currentFile()));
      var original = onEdt(source::getText);
      var edited =
          original.replace(
              "points = [[4, -57, 4], [8, 0, 4], [7, 0, 8]]",
              "points = [[5, -57, 4], [8, 0, 4], [7, 0, 8]]");
      assertNotEquals(original, edited);
      awaitText(
          source,
          edited::equals,
          () -> {
            assertNotNull(named(view.statusBar(), ACCEPTED));
            firstX.setText("5");
            firstX.postActionEvent();
          },
          "the exact landform X edit in grade.ae");
      var committed = awaitPoint(view, engine, EDITED);
      assertNull(onEdt(() -> named(view.statusBar(), ACCEPTED)));

      awaitText(source, original::equals, () -> focus.press(committed, "edit.undo"), "point undo");
      var undone = awaitPoint(view, engine, ORIGINAL);
      awaitText(source, edited::equals, () -> focus.press(undone, "edit.redo"), "point redo");
      awaitPoint(view, engine, EDITED);
      assertEquals(edited, onEdt(source::getText));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void solveAndAccept(WorkspaceView view) throws Exception {
    runWhenAvailable(view, "extension.earthworks.action.solve");
    SolvePreviewSteps.start(view);
    runWhenAvailable(view, ProposalController.ACCEPT);
    awaitState(
        () -> named(view.statusBar(), ACCEPTED) != null && !view.proposals().isOpen(),
        "the accepted grade solve",
        60);
  }

  private static void runWhenAvailable(WorkspaceView view, String action) throws Exception {
    awaitState(
        () -> {
          if (view.unavailableReason(action) != null) return false;
          view.run(action);
          return true;
        },
        action + " to become available",
        60);
  }

  private static JTextField awaitPoint(
      WorkspaceView view, LanguageServerSession engine, Point expected) throws Exception {
    var inspector = view.elementInspector();
    awaitState(
        () -> currentPoint(inspector, engine, expected),
        "the current berm reply with first point " + expected,
        60);
    return onEdt(() -> {
      var input = assertInstanceOf(JTextField.class, named(inspector, FIRST_X));
      var writtenY = assertInstanceOf(Prose.class, named(inspector, FIRST_Y));
      assertEquals("Y " + expected.y() + " in file", writtenY.getText());
      assertTrue(input.isEditable() && input.isEnabled() && view.designUndoAt(input));
      return input;
    });
  }

  private static boolean currentPoint(
      ElementInspector inspector, LanguageServerSession engine, Point expected) {
    var selected = inspector.currentMembers();
    if (selected == null || selected.readOnly() || engine.checkingDesign()) return false;
    var reply = selected.members();
    var retained = reply.retained();
    if (!reply.element().name().equals("berm")
        || !retained.versions().equals(engine.fileVersions())
        || engine.elementsSnapshot().filter(retained.snapshot()::equals).isEmpty()) return false;
    // A draft already shows the new X. Wait for the Engine to bind the written point before undo.
    var written =
        reply.members().stream()
            .filter(member -> member.name().equals("points"))
            .findFirst()
            .orElseThrow()
            .written()
            .orElseThrow()
            .value();
    return written instanceof MemberValue.PositionsValue positions
        && positions.points().equals(List.of(expected, new Point(8, 0, 4), new Point(7, 0, 8)))
        && named(inspector, FIRST_X) instanceof JTextField field
        && Long.toString(expected.x()).equals(field.getText());
  }
}
