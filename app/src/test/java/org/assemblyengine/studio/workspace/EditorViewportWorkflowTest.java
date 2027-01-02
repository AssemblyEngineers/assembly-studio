package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EditorViewportWorkflowTest {
  private static final Dimension WIDE = new Dimension(1440, 900);
  private static final Dimension COMPACT = new Dimension(1024, 680);
  private static final Path PIERS = Path.of("bay/piers.ae");
  private static final String SOURCE =
      "# Approach\n".repeat(52)
          + """
          cells pier {
            box = { min = [2, 0, 1] max = [2, 0, 1] }
            block = "minecraft:stnoe"
          }
          """
          + "# Viaduct\n".repeat(52);

  private enum Change {
    RESIZE,
    SHOW_DRAWER
  }

  @ParameterizedTest
  @EnumSource(Change.class)
  void sourceStaysVisibleAfterClosingFixReviewAndShrinkingTheWorkArea(
      Change change, @TempDir Path temporary) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.writeString(FixtureSite.inAssembly(fixture.site(), "piers.ae"), SOURCE);
    var model = fixture.world();
    var view = fixture.open(Theme.DARK, model);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      fixture.selectWorldInputs((LanguageServerSession) model.lsp());
      openFindings(view);
      var editor = visitFindingAndCloseComparison(view);
      checkLayout(view, editor, change);
      if (change == Change.RESIZE)
        ReviewScreenshotTest.shootEveryTheme("source-after-resize", view, COMPACT);
      else ReviewScreenshotTest.shootEveryTheme("source-with-drawer", view, WIDE);
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        view.dispose();
        if (view.isDisplayable()) view.removeNotify();
      });
    }
  }

  private static void checkLayout(WorkspaceView view, AeEditor editor, Change change)
      throws Exception {
    onEdt(() -> {
      if (change == Change.SHOW_DRAWER) view.dockHost().hideDrawer();
      // Exercise Swing validation with peers. Detach in the same turn, before Swing publishes
      // accessibility location changes that require a native window.
      view.addNotify();
      try {
        view.validate();
        Runnable shrink =
            switch (change) {
              case RESIZE -> () -> view.setSize(COMPACT);
              case SHOW_DRAWER -> () -> view.dockHost().showPane("findings");
            };
        assertShrinkKeepsCaret(view, editor, shrink);
        assertEquals("findings", view.dockHost().selectedDrawerPane());
      } finally {
        view.removeNotify();
      }
      return null;
    });
  }

  private static void openFindings(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, WIDE, () -> view.run("view.findings"));
      var query =
          WorkspaceTestSupport.component(
              FindingsTestHooks.surface(view.allFindings()), JTextField.class);
      query.setText("stnoe");
    });
    awaitState(
        () ->
            FindingsTestHooks.navigable(view.allFindings()).stream()
                    .anyMatch(finding -> PIERS.toString().equals(finding.diagnostic().file()))
                && view.editorPanel().currentFile() != null
                && !view.editorPanel().isBusy(),
        "the filtered pier finding",
        20);
  }

  private static AeEditor visitFindingAndCloseComparison(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var shortcut = Actions.get("go.next-finding").keyStroke();
      var binding = view.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(shortcut);
      assertEquals("go.next-finding", binding);
      view.getActionMap()
          .get(binding)
          .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, binding.toString()));
    });
    awaitState(
        () -> PIERS.equals(view.editorPanel().currentFile()) && !view.editorPanel().opening(),
        "F8 to reach the pier file");
    onEdt(() -> {
      var editor = view.editorPanel();
      var findings = FindingsTestHooks.navigable(view.allFindings());
      var pier =
          findings.stream()
              .filter(f -> PIERS.toString().equals(f.diagnostic().file()))
              .findFirst()
              .orElseThrow();
      assertEquals(55, editor.caretLine(), pier.diagnostic().toString());
      assertEquals(11, editor.caretColumn(), pier.diagnostic().toString());
      return null;
    });
    awaitState(
        () -> {
          if (view.unavailableReason(FindingsTestHooks.REVIEW) != null) return false;
          view.run(FindingsTestHooks.REVIEW);
          return view.editorPanel().comparing();
        },
        "the fix comparison",
        20);
    awaitState(
        () -> view.unavailableReason(FindingsTestHooks.APPLY) == null, "the proposed block fix");
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.editorPanel().comparing());
      view.run(FindingsTestHooks.CLOSE);
      assertFalse(view.editorPanel().comparing());
    });
    return onEdt(() -> view.editorPanel().selectedEditor());
  }

  private static void assertShrinkKeepsCaret(WorkspaceView view, AeEditor editor, Runnable shrink)
      throws Exception {
    var area = editor.area();
    var viewport = editor.component().getViewport();
    assertTrue(area.isShowing() && viewport.isValid(), "the source viewport has a live layout");
    int dot = area.getCaretPosition();
    var row = caretRow(editor);
    int oldHeight = viewport.getHeight();
    editor.component().getVerticalScrollBar().setValue(row.y + row.height - oldHeight);
    var before = viewport.getViewRect();
    assertTrue(before.contains(row), () -> row + " should start inside " + before);

    shrink.run();
    view.validate();
    var after = viewport.getViewRect();
    assertTrue(
        after.height < before.height, () -> "viewport should shrink: " + before + " to " + after);
    var withoutScroll = new Rectangle(before.getLocation(), after.getSize());
    assertFalse(withoutScroll.contains(row), () -> "unchanged scroll would still show " + row);
    assertTrue(area.isShowing() && viewport.isValid(), "the shrunk source viewport is laid out");
    var currentRow = caretRow(editor);
    assertTrue(after.contains(currentRow), () -> currentRow + " should stay inside " + after);
    assertEquals(currentRow.y + currentRow.height, after.y + after.height);
    assertEquals(before.x, after.x);
    assertEquals(dot, area.getCaretPosition());
    assertEquals(SOURCE, area.getText());
    assertFalse(area.canUndo());
  }

  private static Rectangle caretRow(AeEditor editor) throws Exception {
    var area = editor.area();
    var row = area.modelToView2D(area.getCaretPosition()).getBounds();
    row.width = 1;
    assertTrue(row.height > 0);
    return row;
  }
}
