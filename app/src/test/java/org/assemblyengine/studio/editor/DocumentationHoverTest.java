package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import javax.swing.JMenuItem;
import javax.swing.JViewport;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.editor.DocumentationHover.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DocumentationHoverTest {
  private static final String SOURCE = "shadow floor {\n  mode = 4\n  on = landing\n}\n";
  private static final int MEMBER = SOURCE.indexOf("mode") + 1;
  private static final int ELEMENT = 2;
  private static final String TEXT = "mode: INTEGER (required)\n\nSet it inside the element block.";
  private static final Map<String, Object> REPLY =
      Map.of("contents", Map.of("kind", "plaintext", "value", TEXT));
  private Fixture editor;

  @BeforeEach
  void open() throws Exception {
    SwingUtilities.invokeAndWait(() -> editor = new Fixture());
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(editor.hover::dispose);
  }

  @Test
  void pointerPreviewDoesNotMoveTheCaretOrConsumeTyping() throws Exception {
    var keys = new Keys[1];
    SwingUtilities.invokeAndWait(() -> keys[0] = new Keys());
    try {
      SwingUtilities.invokeAndWait(() -> {
        editor.moveToMember();
        assertEquals(-1, editor.requestOffset, "the pointer must settle before asking");
        editor.hover.pointerSettled();
        assertEquals(MEMBER, editor.requestOffset);
        editor.reply.complete(REPLY);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Mode.PREVIEW, editor.seen.mode());
        assertEquals(editor.point, editor.seen.anchor().getLocation());
        assertEquals(TEXT, editor.seen.content().text());
        assertEquals(0, editor.area.getCaretPosition());
        assertFalse(keys[0].press(editor.area, KeyEvent.VK_X, 'x'));
        assertNull(editor.seen);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        editor.hover.dismiss();
        keys[0].close();
      });
    }
  }

  @Test
  void detailsReplaceThePreviewAndKeepTheOriginatingCaret() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      editor.area.setCaretPosition(ELEMENT);
      editor.preview();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Mode.PREVIEW, editor.seen.mode());
      editor.previousDismiss = editor.seen.dismiss();
      editor.details();
      assertNull(editor.seen);
      var details = editor.reply;
      editor.moveToMember();
      editor.hover.pointerSettled();
      assertSame(details, editor.reply, "a pointer move cannot replace the command");
      assertEquals(ELEMENT, editor.requestOffset);
      details.complete(REPLY);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Mode.DETAILS, editor.seen.mode());
      assertFalse(editor.previousDismiss.getAsBoolean(), "a late dismissal belongs to the preview");
      assertEquals(bounds(editor.area, ELEMENT), editor.seen.anchor());
      editor.hover.mouseExited(editor.mouse(MouseEvent.MOUSE_EXITED));
      assertNotNull(editor.seen, "crossing from the editor to the popup keeps it open");
      editor.area.append("\n");
      assertNull(editor.seen, "an edit invalidates displayed help");
    });
  }

  @Test
  void aCompletedReplyCannotShowAfterTheCaretOrDocumentChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      editor.details();
      editor.reply.complete(REPLY);
      editor.area.setCaretPosition(ELEMENT);
      editor.area.setCaretPosition(0);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertNull(editor.seen, "returning to the same offset cannot revive the reply");
      editor.details();
      editor.reply.complete(REPLY);
      editor.area.setDocument(new RSyntaxDocument(AeTokenMaker.STYLE));
    });
    SwingUtilities.invokeAndWait(() -> assertNull(editor.seen));
  }

  @Test
  void onlyTheCurrentReaderCanDismissAndCaretMovementEndsItsLifetime() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      editor.hover.showDetails(REPLY, editor.point);
      var first = editor.seen.dismiss();
      assertTrue(first.getAsBoolean());
      assertNull(editor.seen);

      editor.hover.showDetails(REPLY, editor.point);
      var second = editor.seen;
      assertFalse(first.getAsBoolean(), "a queued close belongs to the previous reader");
      assertSame(second, editor.seen);
      editor.area.setCaretPosition(ELEMENT);
      assertNull(editor.seen);
      assertFalse(second.dismiss().getAsBoolean());
    });
  }

  @Test
  void movementAndConnectionChangesInvalidatePointerReplies() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      editor.moveToMember();
      editor.hover.pointerSettled();
      var pending = editor.reply;
      editor.moveToMember();
      assertTrue(pending.isCancelled());
      editor.hover.pointerSettled();
      editor.reply.complete(REPLY);
      editor.generation++;
    });
    SwingUtilities.invokeAndWait(() -> assertNull(editor.seen));
  }

  @Test
  void viewportMenuAndDisposalEndTheInteraction() throws Exception {
    SwingUtilities.invokeAndWait(editor::preview);
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(editor.seen);
      editor.viewport.setViewPosition(new Point(0, 1));
      assertNull(editor.seen);
      editor.details();
      var selection = MenuSelectionManager.defaultManager();
      try {
        selection.setSelectedPath(new MenuElement[] {new JMenuItem("Menu item")});
        assertTrue(editor.reply.isCancelled());
      } finally {
        selection.clearSelectedPath();
      }
      editor.details();
      editor.hover.dispose();
      assertTrue(editor.reply.isCancelled());
      editor.hover.showDetails(REPLY, editor.point);
      assertNull(editor.seen);
    });
  }

  @Test
  void hidingTheSourceCancelsAQueuedReply() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      editor.details();
      editor.reply.complete(REPLY);
      editor.area.dispatchEvent(
          new HierarchyEvent(
              editor.area,
              HierarchyEvent.HIERARCHY_CHANGED,
              editor.area,
              editor.viewport,
              HierarchyEvent.SHOWING_CHANGED));
    });
    SwingUtilities.invokeAndWait(() -> assertNull(editor.seen));
  }

  private static Rectangle bounds(InlineSourceArea area, int offset) {
    try {
      var bounds = area.modelToView2D(offset).getBounds();
      bounds.width = Math.max(1, bounds.width);
      return bounds;
    } catch (BadLocationException failure) {
      throw new AssertionError(failure);
    }
  }

  private record Seen(
      LanguageDocumentation content, Rectangle anchor, Mode mode, BooleanSupplier dismiss) {}

  private static final class Fixture {
    final InlineSourceArea area;
    final JViewport viewport = new JViewport();
    final DocumentationHover hover;
    final Point point;
    long generation;
    int requestOffset = -1;
    CompletableFuture<Object> reply;
    Seen seen;
    BooleanSupplier previousDismiss;

    Fixture() {
      StudioTheme.install(Theme.DARK);
      area = new InlineSourceArea(SOURCE);
      AeEditor.style(area);
      area.setSyntaxEditingStyle(AeTokenMaker.STYLE);
      viewport.setView(area);
      viewport.setSize(568, 150);
      viewport.setViewSize(new Dimension(568, 230));
      area.doLayout();
      area.setCaretPosition(0);
      var member = bounds(area, MEMBER);
      point = new Point(member.x + 1, (int) member.getCenterY());
      hover =
          new DocumentationHover(
              area,
              viewport,
              () -> generation,
              (content, anchor, mode, dismiss) -> {
                seen = new Seen(content, anchor, mode, dismiss);
                return () -> seen = null;
              });
      hover.requests(position -> {
        requestOffset = position;
        return reply = new CompletableFuture<>();
      });
    }

    void moveToMember() {
      hover.mouseMoved(mouse(MouseEvent.MOUSE_MOVED));
    }

    void preview() {
      moveToMember();
      hover.pointerSettled();
      reply.complete(REPLY);
    }

    void details() {
      hover.askDetails(area.getCaretPosition(), null);
    }

    MouseEvent mouse(int id) {
      return new MouseEvent(area, id, 0, 0, point.x, point.y, 0, false);
    }
  }

  private static final class Keys extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager previous =
        KeyboardFocusManager.getCurrentKeyboardFocusManager();

    Keys() {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(this);
    }

    boolean press(InlineSourceArea area, int code, char character) {
      var event = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, code, character);
      return getKeyEventDispatchers().stream()
          .anyMatch(dispatcher -> dispatcher.dispatchKeyEvent(event));
    }

    @Override
    public void close() {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
    }
  }
}
