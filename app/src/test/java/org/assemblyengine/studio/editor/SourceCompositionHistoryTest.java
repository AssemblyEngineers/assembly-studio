package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.InputMethodEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rtextarea.RTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourceCompositionHistoryTest {
  @ParameterizedTest
  @ValueSource(strings = {"x", "xy"})
  void deleteAndCancelCompositionPreserveSharedKeepRedo(String draft) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var source = AeEditor.plainText(Path.of("source.txt"), "base");
      var peer = AeEditor.plainText(Path.of("peer.txt"), "peer");
      try {
        var keep = new Object();
        publishKeep(keep, source, peer);
        var area = (InlineSourceArea) source.area();
        undoKey(area);
        assertSame(keep, source.linkedEdit(true));
        assertSame(keep, peer.linkedEdit(true));

        area.setCaretPosition(2);
        inputMethodText(area, draft, 0);
        press(area, KeyEvent.VK_DELETE, 0);
        assertEquals("ba" + draft.substring(1) + "se", area.getText());
        assertEquals(4, area.getInputMethodRequests().getCommittedTextLength());
        assertNull(source.linkedEdit(true));
        assertSame(keep, peer.linkedEdit(true));

        undoKey(area);
        assertEquals("ba" + draft + "se", area.getText());
        area.redoLastAction();
        assertEquals("ba" + draft.substring(1) + "se", area.getText());
        inputMethodText(area, null, 0);
        assertEquals("base", area.getText());
        assertFalse(area.canUndo());
        assertSame(keep, source.linkedEdit(true));
        assertSame(keep, peer.linkedEdit(true));

        peer.area().redoLastAction();
        assertEquals("base!", area.getText());
        assertEquals("peer!", peer.area().getText());
        assertSame(keep, source.linkedEdit(false));
        assertSame(keep, peer.linkedEdit(false));
      } finally {
        source.dispose();
        peer.dispose();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deletingDraftAndCommittedTextRetiresSharedRedo(boolean undoBeforeCancel) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var source = AeEditor.plainText(Path.of("source.txt"), "base");
      var peer = AeEditor.plainText(Path.of("peer.txt"), "peer");
      try {
        var keep = new Object();
        publishKeep(keep, source, peer);
        var area = (InlineSourceArea) source.area();
        undoKey(area);
        area.setCaretPosition(2);
        inputMethodText(area, "xy", 0);
        press(area, KeyEvent.VK_DELETE, 0);
        assertEquals("bayse", area.getText());
        assertSame(keep, peer.linkedEdit(true));
        area.select(2, 4);
        press(area, KeyEvent.VK_DELETE, 0);
        assertEquals("bae", area.getText());
        assertNull(peer.linkedEdit(true));
        if (undoBeforeCancel) {
          undoKey(area);
          assertEquals("baxyse", area.getText());
        }

        inputMethodText(area, null, 0);
        assertEquals(undoBeforeCancel ? "base" : "bae", area.getText());
        if (!undoBeforeCancel) undoKey(area);
        assertEquals("base", area.getText());
        assertFalse(area.canUndo());
        area.redoLastAction();
        assertEquals("bae", area.getText());
        assertFalse(area.canRedo());
      } finally {
        source.dispose();
        peer.dispose();
      }
    });
  }

  @Test
  void nativeUndoKeepsDraftAndMixedGroupsInOrder() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("base");
      area.discardAllEdits();
      area.setCaretPosition(2);
      inputMethodText(area, "wxyz", 0);
      press(area, KeyEvent.VK_DELETE, 0);
      press(area, KeyEvent.VK_DELETE, 0);
      assertEquals("bayzse", area.getText());
      deleteGroup(area, 3, 5);
      assertEquals("baye", area.getText());

      undoKey(area);
      assertEquals("bayzse", area.getText());
      undoKey(area);
      assertEquals("bawxyzse", area.getText());
      area.redoLastAction();
      assertEquals("bayzse", area.getText());
      area.redoLastAction();
      assertEquals("baye", area.getText());

      inputMethodText(area, null, 0);
      assertEquals("bae", area.getText());
      undoKey(area);
      assertEquals("base", area.getText());
      assertFalse(area.canUndo());
      area.redoLastAction();
      assertEquals("bae", area.getText());
    });
  }

  @Test
  void draftUndoStopsAtAnEvictedCommittedGroup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("base");
      area.discardAllEdits();
      area.getUndoManager().setLimit(1);
      area.setCaretPosition(2);
      inputMethodText(area, "wxyz", 0);
      press(area, KeyEvent.VK_DELETE, 0);
      assertEquals("baxyzse", area.getText());
      deleteGroup(area, 4, 6);
      assertEquals("baxye", area.getText());
      for (int i = 0; i < 128; i++) area.replaceRange(i % 2 == 0 ? "B" : "b", 0, 1);
      assertEquals("baxye", area.getText());
      assertEquals(1, retainedDraftGroups(area));
      deleteGroup(area, 3, 5);
      assertEquals("bax", area.getText());

      undoKey(area);
      assertEquals("baxye", area.getText());
      assertFalse(area.canUndo());
      inputMethodText(area, null, 0);
      assertEquals("bae", area.getText());
      area.redoLastAction();
      assertEquals("ba", area.getText());
    });
  }

  @Test
  void draftRedoKeepsOnlyDeletionsBeforeAnEvictedRedoGroup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("base");
      area.discardAllEdits();
      area.setCaretPosition(2);
      inputMethodText(area, "wxyzuv", 0);
      deleteGroup(area, 2, 3);
      deleteGroup(area, 6, 8);
      deleteGroup(area, 2, 3);
      deleteGroup(area, 4, 6);
      deleteGroup(area, 3, 4);
      assertEquals("bay", area.getText());

      for (int i = 0; i < 4; i++) undoKey(area);
      assertEquals("baxyzuvse", area.getText());
      area.getUndoManager().setLimit(1);
      assertEquals(3, retainedDraftGroups(area));

      area.redoLastAction();
      assertEquals("baxyzue", area.getText());
      area.redoLastAction();
      assertEquals("bayzue", area.getText());
      assertFalse(area.canRedo());
      for (int i = 0; i < 3; i++) undoKey(area);
      assertEquals("bawxyzuvse", area.getText());
      assertFalse(area.canUndo());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void installingOrRestoringDraftKeepsItsDeletionIndependentlyUndoable(boolean restore)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("base");
      area.discardAllEdits();
      area.setCaretPosition(2);
      if (restore) {
        inputMethodText(area, "xy", 0);
        area.replaceSelection("甲");
        area.setCaretPosition(3);
      } else {
        inputMethodText(area, "甲xy", 1);
      }
      assertEquals("ba甲xyse", area.getText());
      press(area, KeyEvent.VK_DELETE, 0);
      assertEquals("ba甲yse", area.getText());

      undoKey(area);
      assertEquals("ba甲xyse", area.getText());
      inputMethodText(area, null, 0);
      assertEquals("ba甲se", area.getText());
      undoKey(area);
      assertEquals("base", area.getText());
      assertFalse(area.canUndo());
    });
  }

  @Test
  void successiveDraftsLeaveOnlyTheirCommitsInHistory() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("base");
      area.discardAllEdits();
      area.setCaretPosition(2);
      inputMethodText(area, "xy", 0);
      press(area, KeyEvent.VK_DELETE, 0);
      inputMethodText(area, "甲mn", 1);
      assertEquals("ba甲mnse", area.getText());
      press(area, KeyEvent.VK_DELETE, 0);
      inputMethodText(area, "乙p", 1);
      assertEquals("ba甲乙pse", area.getText());
      press(area, KeyEvent.VK_DELETE, 0);
      inputMethodText(area, null, 0);
      assertEquals("ba甲乙se", area.getText());

      undoKey(area);
      assertEquals("ba甲se", area.getText());
      undoKey(area);
      assertEquals("base", area.getText());
      assertFalse(area.canUndo());
      area.redoLastAction();
      assertEquals("ba甲se", area.getText());
      area.redoLastAction();
      assertEquals("ba甲乙se", area.getText());
      assertFalse(area.canRedo());
    });
  }

  private static int retainedDraftGroups(InlineSourceArea area) {
    // The Undo barrier behaves the same if history still holds dead groups.
    return assertDoesNotThrow(() -> {
      var draftField = LinkedUndo.class.getDeclaredField("draftHistory");
      draftField.setAccessible(true);
      var history = draftField.get(area.linkedUndo());
      var groupsField = history.getClass().getDeclaredField("groups");
      groupsField.setAccessible(true);
      return ((List<?>) groupsField.get(history)).size();
    });
  }

  private static void deleteGroup(InlineSourceArea area, int from, int to) {
    area.select(from, to);
    area.beginAtomicEdit();
    try {
      press(area, KeyEvent.VK_DELETE, 0);
    } finally {
      area.endAtomicEdit();
    }
  }

  private static void publishKeep(Object keep, AeEditor source, AeEditor peer) {
    Consumer<Boolean> replay =
        redo -> {
          assertSame(keep, source.linkedEdit(redo));
          assertSame(keep, peer.linkedEdit(redo));
          replayKeep(source, "base", redo);
          replayKeep(peer, "peer", redo);
        };
    for (var editor : List.of(source, peer)) {
      var draft = editor.historyBoundary();
      var admission = editor.admitHistoryAcceptance();
      editor.withoutHistory(() -> editor.area().append("!"));
      assertTrue(
          editor
              .publishHistoryAcceptance(keep, "Keep changes", replay, draft, admission)
              .isEmpty());
      editor.onTypingRecorded(() -> {
        source.forgetHistoryStep(keep);
        peer.forgetHistoryStep(keep);
      });
    }
  }

  private static void replayKeep(AeEditor editor, String text, boolean redo) {
    editor.withoutHistory(() -> editor.area().setText(redo ? text + "!" : text));
    editor.completeLinkedEdit(redo);
  }

  private static void inputMethodText(InlineSourceArea area, String text, int committed) {
    area.processInputMethodEvent(
        new InputMethodEvent(
            area,
            InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
            text == null ? null : new AttributedString(text).getIterator(),
            committed,
            null,
            null));
  }

  private static void undoKey(InlineSourceArea area) {
    int shortcut = RTextArea.isOSX() ? KeyEvent.META_DOWN_MASK : KeyEvent.CTRL_DOWN_MASK;
    press(area, KeyEvent.VK_Z, shortcut);
  }

  private static void press(InlineSourceArea area, int key, int modifiers) {
    var stroke = KeyStroke.getKeyStroke(key, modifiers);
    var binding = area.getInputMap(JComponent.WHEN_FOCUSED).get(stroke);
    var action = area.getActionMap().get(binding);
    var event =
        new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, modifiers, key, KeyEvent.CHAR_UNDEFINED);
    assertTrue(SwingUtilities.notifyAction(action, stroke, event, area, modifiers));
  }
}
