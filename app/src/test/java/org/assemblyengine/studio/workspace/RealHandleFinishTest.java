package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.ProposedEdits.Proposal;
import org.assemblyengine.studio.api.ProposedEdits.Replace;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RealHandleFinishTest {
  private static final Path PIECE = Path.of("piece.ae");
  private static final Path SITE = Path.of("site.ae");
  private static final String TOOL_ID = "reshape-piece";
  private static final String ACTION = "extension.fixture.test.action." + TOOL_ID;
  private static final String FOLLOW_UP = "# Reshaped\n";

  @ParameterizedTest(name = "Change source before commit: {0}")
  @ValueSource(booleans = {false, true})
  void reshapePublishesTheAppliedBufferAndLetsItsListenerJoinTheUndo(
      boolean changeSource, @TempDir Path temporary) throws Exception {
    var opened =
        ExtensionUiFixture.open(temporary, Theme.DARK, null, TestEngine.runtime().resolve("ae"));
    var view = opened.view();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var original = Files.readString(opened.site().root().resolve(PIECE));
      var events = new ArrayList<Viewport.Finished>();
      var module = onEdt(() -> view.extensionSession().loadedModules().getFirst().context());
      SwingUtilities.invokeAndWait(() -> {
        registerReshape(module, events);
        view.editorPanel().open(PIECE);
      });
      awaitState(() -> PIECE.equals(view.editorPanel().currentFile()), "the fixture design file");
      SwingUtilities.invokeAndWait(() -> view.selectElementForTest("sample"));
      awaitState(() -> view.unavailableReason(ACTION) == null, "the registered reshape action", 20);
      var before = onEdt(() -> module.selection().current());
      assertEquals(
          List.of("sample"), before.elements().stream().map(Workspace.Element::id).toList());
      moveHandle(view);
      if (changeSource) changeSource(view, module, before);
      var current = onEdt(() -> module.selection().current());
      SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, "tools.commit"));

      awaitState(
          () -> view.toolsForTest().session().tool() == null, "the committed handle edit", 20);
      assertNotEquals(original, onEdt(() -> pieceText(view)), "the worker edit applied");
      var result =
          onEdt(() -> {
            assertEquals(1, events.size());
            return events.getFirst();
          });
      assertEquals(List.of(), result.points());
      assertEquals(before, result.before());
      assertEquals(current, result.after());
      assertEquals(onEdt(() -> module.selection().current()), result.after());
      var applied = result.design().orElseThrow();
      assertEquals(PIECE.toString(), applied.file());
      assertEquals(original.replace("[2, 4, 4]", "[3, 4, 4]"), applied.text());
      awaitState(
          () -> pieceText(view).equals(applied.text() + FOLLOW_UP), "the listener's joined edit");
      assertTrue(onEdt(view::undoDesignEdit).get(20, TimeUnit.SECONDS).isEmpty());
      assertEquals(original, onEdt(() -> pieceText(view)));
      assertEquals(original, Files.readString(opened.site().root().resolve(PIECE)));
      assertEquals(1, onEdt(events::size));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void changeSource(
      WorkspaceView view, ModuleContext module, Workspace.Selected before) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(SITE));
    awaitState(
        () ->
            SITE.equals(view.editorPanel().currentFile())
                && !before.equals(module.selection().current()),
        "the changed selection");
  }

  private static void registerReshape(ModuleContext module, List<Viewport.Finished> events) {
    var tool =
        module.tool(
            new Viewport.Tool(
                TOOL_ID,
                "Reshape piece",
                "Edit the selected piece.",
                "area",
                "reshape",
                TOOL_ID,
                Optional::empty,
                true,
                "Update piece"));
    tool.listenFinished(finished -> {
      events.add(finished);
      finished
          .design()
          .ifPresent(design ->
              module
                  .proposedEdits()
                  .oneUndoStep(
                      TOOL_ID,
                      new Proposal(
                          "Mark the reshaped piece",
                          List.of(
                              new Replace(
                                  design.file(), design.text(), design.text() + FOLLOW_UP)))));
    });
  }

  private static String pieceText(WorkspaceView view) {
    return view.editorPanel().editBuffer(PIECE).orElseThrow().text();
  }

  private static void moveHandle(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, ACTION));
    var session = onEdt(() -> view.toolsForTest().session());
    awaitState(() -> session.handles().size() == 2 && !session.busy(), "live reshape handles", 20);
    SwingUtilities.invokeAndWait(() -> {
      var first = session.handles().getFirst();
      session.move(first.handle(), first.index(), new Point(3000, 4000, 4000));
    });
  }
}
