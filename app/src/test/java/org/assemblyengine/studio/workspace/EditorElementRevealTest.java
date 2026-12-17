package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.nio.file.Path;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.ElementSourceView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EditorElementRevealTest {
  private static final Path DESIGN = Path.of("pavilion.ae");
  private static final int RIDGE = 76;
  private static final int RIDGE_END = 79;
  private static final Dimension WIDE = new Dimension(1440, 900);
  private static final Dimension NARROW = new Dimension(960, 640);
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void previewPickShowsTheBlockThroughInspectorAndPaneReflow(Theme theme) throws Exception {
    var view = openPavilion(theme);
    try {
      size(view, WIDE);
      SwingUtilities.invokeAndWait(() -> view.dockHost().hideTaskSlot());
      size(view, WIDE);
      SwingUtilities.invokeAndWait(() -> view.previewSlice().choose("ridge"));
      onEdt(() -> {
        assertRidgeVisible(view);
        return null;
      });
      SwingUtilities.invokeAndWait(() -> {
        if (!"inspector".equals(view.dockHost().selectedTaskPane())) view.run("view.inspector");
      });
      size(view, WIDE);
      onEdt(() -> {
        assertEquals("inspector", view.dockHost().selectedTaskPane());
        assertRidgeVisible(view);
        return null;
      });
      ReviewScreenshotTest.shoot("editor-ridge-inspector", theme, view, WIDE);
      int wideHeight = onEdt(() -> sourceViewport(view).height);
      size(view, NARROW);
      onEdt(() -> {
        assertTrue(sourceViewport(view).height < wideHeight);
        assertRidgeVisible(view);
        return null;
      });
      size(view, new Dimension(1280, 800));
      int sourceHeight = onEdt(() -> sourceViewport(view).height);
      SwingUtilities.invokeAndWait(() -> view.run("view.runs"));
      size(view, new Dimension(1280, 800));
      onEdt(() -> {
        assertEquals("run", view.dockHost().selectedDrawerPane());
        assertTrue(sourceViewport(view).height < sourceHeight);
        assertRidgeVisible(view);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPreviewPickShowsContextWhenItReopensTheDesignTab() throws Exception {
    var view = openPavilion(Theme.LIGHT);
    try {
      size(view, WIDE);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.editorPanel().closeCurrent());
        view.previewSlice().choose("ridge");
      });
      awaitState(() -> DESIGN.equals(view.editorPanel().currentFile()), "the pavilion source tab");
      size(view, NARROW);
      onEdt(() -> {
        assertRidgeVisible(view);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void editingReleasesTheRevealWithoutRepositioningTheCaret() throws Exception {
    var scroll =
        onEdt(() -> {
          var area = new JTextArea("Source line\n".repeat(120));
          var pane = new JScrollPane(area);
          pane.setSize(420, 360);
          layout(pane);
          var reveal = new ElementSourceView(area, pane.getViewport());
          area.setCaretPosition(area.getLineStartOffset(75));
          reveal.reveal(79);
          return pane;
        });
    onEdt(() -> {
      var area = (JTextArea) scroll.getViewport().getView();
      int caret = area.getCaretPosition();
      var row = area.modelToView2D(caret).getBounds();
      var viewport = scroll.getViewport();
      assertTrue(viewport.getViewRect().contains(row));
      area.append("Another line");
      assertEquals(caret, area.getCaretPosition());
      scroll.setSize(420, 160);
      layout(scroll);
      return null;
    });
    onEdt(() -> {
      var area = (JTextArea) scroll.getViewport().getView();
      assertEquals(area.getLineStartOffset(75), area.getCaretPosition());
      var row = area.modelToView2D(area.getCaretPosition()).getBounds();
      assertFalse(scroll.getViewport().getViewRect().contains(row));
      return null;
    });
  }

  @Test
  void reflowKeepsAVisibleBlockButRespectsScrollingAway() throws Exception {
    var view = openPavilion(Theme.LIGHT);
    try {
      size(view, WIDE);
      SwingUtilities.invokeAndWait(() -> view.previewSlice().choose("ridge"));
      onEdt(() -> {
        var editor = view.editorPanel().selectedEditor();
        var viewport = editor.component().getViewport();
        var lastLine = line(editor, RIDGE_END);
        editor
            .component()
            .getVerticalScrollBar()
            .setValue(lastLine.y + lastLine.height - viewport.getExtentSize().height);
        assertRidgeVisible(view);
        return null;
      });
      size(view, NARROW);
      onEdt(() -> {
        assertRidgeVisible(view);
        var editor = view.editorPanel().selectedEditor();
        editor.component().getVerticalScrollBar().setValue(0);
        assertFalse(editor.component().getViewport().getViewRect().contains(line(editor, RIDGE)));
        return null;
      });
      size(view, WIDE);
      onEdt(() -> {
        var editor = view.editorPanel().selectedEditor();
        assertEquals(0, editor.component().getVerticalScrollBar().getValue());
        assertEquals(RIDGE, view.editorPanel().caretLine());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openPavilion(Theme theme) throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    var site = DemoSite.openSample(root.resolve("demo/starter/sites/pavilion"), DESIGN);
    var preferences = new StudioPreferences(temporary.resolve("preferences.json"));
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(site).changeTheme(ignored -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      return view;
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private static void assertRidgeVisible(WorkspaceView view) throws Exception {
    var editor = view.editorPanel().selectedEditor();
    var viewport = sourceViewport(view);
    assertEquals(DESIGN, view.editorPanel().currentFile());
    assertEquals(RIDGE, view.editorPanel().caretLine());
    assertEquals(1, view.editorPanel().caretColumn());
    for (int number = RIDGE; number <= RIDGE_END; number++) {
      var row = line(editor, number);
      assertTrue(viewport.contains(row), "Line " + number + " at " + row + " in " + viewport);
    }
  }

  private static Rectangle sourceViewport(WorkspaceView view) {
    return view.editorPanel().selectedEditor().component().getViewport().getViewRect();
  }

  private static Rectangle line(AeEditor editor, int number) throws Exception {
    var area = editor.area();
    return area.modelToView2D(area.getLineStartOffset(number - 1)).getBounds();
  }

  private static void size(WorkspaceView view, Dimension size) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(size);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
