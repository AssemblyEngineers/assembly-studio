package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Path;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.event.CaretListener;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.junit.jupiter.api.Test;

class EditorScrollPaneTest {
  private static final String LINE = "  " + "a sentence that can wrap at each word ".repeat(5);
  private static final String SOURCE = (LINE + "\n").repeat(70);
  private static final int DOT = (LINE.length() + 1) * 35 + 97;

  @Test
  void narrowingAWindowKeepsTheWrappedSelectionEndInView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(true)) {
        var before = source.showCaretAtBottom();
        var row = source.caretRow();
        var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        var selection = source.area.getSelectedText();
        source.resize(340, 400);

        var after = source.viewport.getViewRect();
        var reflowed = source.caretRow();
        assertTrue(after.width < before.width);
        assertEquals(before.height, after.height);
        assertTrue(reflowed.y > row.y, "wrapping moves the caret's visual row down");
        assertTrue(after.contains(reflowed), () -> reflowed + " outside " + after);
        assertEquals(reflowed.y + reflowed.height, after.y + after.height);
        assertEquals(DOT, source.area.getCaret().getDot());
        assertEquals(DOT + 5, source.area.getCaret().getMark());
        assertEquals(selection, source.area.getSelectedText());
        assertEquals(focus, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        assertEquals(SOURCE, source.area.getText());
        assertFalse(source.area.canUndo());
        source.viewport.doLayout();
        assertEquals(after, source.viewport.getViewRect());
      }
    });
  }

  @Test
  void narrowingMeasuresTheInlineCardBeforeRevealingRowsBelowIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(true)) {
        var card =
            new JPanel() {
              @Override
              public Dimension getPreferredSize() {
                return new Dimension(0, getWidth() < 500 ? 120 : 24);
              }
            };
        source.editor.showCard(12, card, false);
        source.host.validate();
        source.showCaretAtBottom();
        int oldCardHeight = card.getHeight();
        source.resize(340, 400);
        assertTrue(card.getHeight() > oldCardHeight);
        var row = source.caretRow();
        var visible = source.viewport.getViewRect();
        assertTrue(visible.contains(row), () -> row + " outside " + visible);
      }
    });
  }

  @Test
  void aScrollbarClampOnTheGrowingAxisDoesNotPreventVerticalRetention() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        source.showCaretAtBottom();
        var horizontal = source.scroll.getHorizontalScrollBar();
        horizontal.setValue(horizontal.getMaximum() - horizontal.getVisibleAmount());
        var before = source.viewport.getViewRect();
        assertTrue(before.x > 0 && before.contains(source.caretRow()));
        source.resize(1100, 215);
        var after = source.viewport.getViewRect();
        assertTrue(after.x < before.x && after.height < before.height);
        assertTrue(after.contains(source.caretRow()));
      }
    });
  }

  @Test
  void firstLayoutDoesNotRevealTheCaret() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        assertTrue(source.area.isShowing() && source.viewport.isValid());
        assertEquals(new Point(), source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().intersects(source.caretRow()));
      }
    });
  }

  @Test
  void aShrinkThatStillFitsTheCaretLeavesTheScrollPositionAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        var before = source.showCaretAtBottom();
        var position = new Point(0, before.y + 100);
        source.viewport.setViewPosition(position);
        source.resize(900, 350);
        assertTrue(source.viewport.getHeight() < before.height);
        assertEquals(position, source.viewport.getViewPosition());
        assertTrue(source.viewport.getViewRect().contains(source.caretRow()));
      }
    });
  }

  @Test
  void resizingLeavesTheViewWhereTheUserScrolled() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        source.showCaretAtBottom();
        var position = new Point(0, 3 * source.area.getLineHeight());
        source.viewport.setViewPosition(position);
        assertFalse(source.viewport.getViewRect().intersects(source.caretRow()));
        source.resize(900, 215);
        assertEquals(position, source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().intersects(source.caretRow()));
      }
    });
  }

  @Test
  void theCaretFollowsAnEditorReparentedIntoADrawerSplit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        var before = source.showCaretAtBottom();
        source.host.remove(source.scroll);
        assertFalse(source.area.isShowing());
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, source.scroll, new JPanel());
        source.host.add(split);
        split.setDividerLocation(215);
        source.host.validate();
        var after = source.viewport.getViewRect();
        assertTrue(source.area.isShowing() && source.viewport.isValid());
        assertTrue(after.height < before.height);
        assertTrue(after.y > before.y, "the old scroll position left the caret behind the drawer");
        assertTrue(after.contains(source.caretRow()));
      }
    });
  }

  @Test
  void scrollingBetweenExtentChangeAndLayoutSupersedesTheResize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        source.showCaretAtBottom();
        source.beginResize();
        var position =
            new Point(0, source.viewport.getViewPosition().y + source.area.getLineHeight());
        source.viewport.setViewPosition(position);
        source.viewport.doLayout();
        assertEquals(position, source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().contains(source.caretRow()));
      }
    });
  }

  @Test
  void aNewCaretMoveSupersedesTheResizeEvenAtTheSameOffset() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        var before = source.showCaretAtBottom();
        source.beginResize();
        // A peer-only headless tree has no screen coordinates for the accessibility event.
        var accessible = (CaretListener) source.area.getAccessibleContext();
        source.area.removeCaretListener(accessible);
        try {
          source.area.setCaretPosition(DOT + 5);
          source.area.moveCaretPosition(DOT);
        } finally {
          source.area.addCaretListener(accessible);
        }
        source.viewport.doLayout();
        assertEquals(before.getLocation(), source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().contains(source.caretRow()));
      }
    });
  }

  @Test
  void aHiddenEditorDoesNotFollowItsCaretOnResize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        var before = source.showCaretAtBottom();
        source.scroll.setVisible(false);
        assertFalse(source.area.isShowing());
        source.resize(900, 215);
        source.scroll.setVisible(true);
        source.host.validate();
        assertTrue(source.area.isShowing());
        assertTrue(source.viewport.getHeight() < before.height);
        assertEquals(before.getLocation(), source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().contains(source.caretRow()));
      }
    });
  }

  @Test
  void disposalDiscardsAnUnfinishedResize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var source = new Source(false)) {
        var before = source.showCaretAtBottom();
        source.beginResize();
        source.disposeEditor();
        source.viewport.doLayout();
        assertEquals(before.getLocation(), source.viewport.getViewPosition());
        assertFalse(source.viewport.getViewRect().contains(source.caretRow()));
      }
    });
  }

  private static final class Source implements AutoCloseable {
    private final AeEditor editor;
    private final JPanel host = new JPanel(new BorderLayout());
    private final RTextScrollPane scroll;
    private final RSyntaxTextArea area;
    private final JViewport viewport;
    private boolean disposed;

    Source(boolean wrap) {
      StudioTheme.install(Theme.DARK);
      editor = AeEditor.plainText(Path.of("notes.txt"), SOURCE);
      scroll = editor.component();
      viewport = scroll.getViewport();
      area = editor.area();
      area.setLineWrap(wrap);
      area.setCaretPosition(DOT + 5);
      area.moveCaretPosition(DOT);
      host.add(scroll);
      host.addNotify();
      resize(900, 400);
    }

    void resize(int width, int height) {
      host.setSize(width, height);
      host.validate();
    }

    void beginResize() {
      // Split the normal parent and child layout passes to exercise activity between them.
      scroll.setSize(900, 215);
      scroll.doLayout();
    }

    Rectangle showCaretAtBottom() {
      assertTrue(area.isShowing() && viewport.isValid());
      var row = caretRow();
      viewport.setViewPosition(new Point(0, row.y + row.height - viewport.getHeight()));
      var view = viewport.getViewRect();
      assertTrue(view.contains(row), () -> row + " outside " + view);
      return view;
    }

    Rectangle caretRow() {
      try {
        var row = area.modelToView2D(area.getCaretPosition()).getBounds();
        row.width = 1;
        assertTrue(row.height > 0);
        return row;
      } catch (BadLocationException e) {
        throw new AssertionError(e);
      }
    }

    void disposeEditor() {
      editor.dispose();
      disposed = true;
    }

    @Override
    public void close() {
      if (!disposed) disposeEditor();
      host.removeNotify();
    }
  }
}
