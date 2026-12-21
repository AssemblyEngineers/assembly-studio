package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.UndoableEditEvent;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.DefaultEditorKit;
import javax.swing.undo.AbstractUndoableEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.fife.ui.rtextarea.RTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class InlineSourceAreaTest {
  private static final int ANCHOR = 16;
  private static final String SOURCE =
      """
      # interchange.ae
      # West approach

      # Shared pad where two roads meet
      cells crossing {
        box = {
          min = [798, 69, 798]
          max = [802, 69, 802]
        }
        block = "minecraft:stone_bricks"
      }

      # West approach
      cells ew_west_1 {
        box = {
          min = [795, 69, 798]
          max = [798, 69, 802]
        }
        block = "minecraft:stone_bricks"
      }

      # Next west segment
      cells ew_west_2 {
        box = {
          min = [787, 69, 798]
          max = [794, 69, 802]
        }
        block = "minecraft:stone_bricks"
      }
      """
          + "# Further source\n".repeat(24);

  /// RTextArea shows its caret as it is built, which starts a repeating timer that the shared timer
  /// queue keeps alive with the whole workspace until focus leaves the area. A new area must not
  /// blink before it has focus, and must blink again while it has it.
  @Test
  void aNewAreaDoesNotBlinkUntilItHasFocus() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("before after");
      var caret = (DefaultCaret) area.getCaret();
      assertFalse(caret.isActive(), "A caret that is active runs a blink timer");
      assertFalse(caret.isVisible());

      caret.focusGained(new FocusEvent(area, FocusEvent.FOCUS_GAINED));
      assertTrue(caret.isActive());
      assertTrue(caret.isVisible());

      caret.focusLost(new FocusEvent(area, FocusEvent.FOCUS_LOST));
      assertFalse(caret.isActive());
    });
  }

  @Test
  void onlyTheSelectedElementsLinesAreMarked() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("sample.ae"), "one\ntwo\nthree\nfour\n");
      var marked = (InlineSourceArea) editor.area();
      assertFalse(marked.selectedLine(1));
      editor.selectedLines(1, 2);
      assertFalse(marked.selectedLine(0));
      assertTrue(marked.selectedLine(1));
      assertTrue(marked.selectedLine(2));
      assertFalse(marked.selectedLine(3));
      editor.selectedLines(-1, -1);
      assertFalse(marked.selectedLine(1));
    });
  }

  @Test
  void inputMethodCanUpdateAndCancelItsDraftWithoutUndoSteps() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new InlineSourceArea("before after");
      area.setCaretPosition("before ".length());
      area.discardAllEdits();
      inputMethodDraft(area, "x");
      assertEquals("before xafter", area.getText());
      inputMethodDraft(area, "xy");
      assertEquals("before xyafter", area.getText());
      inputMethodDraft(area, null);
      assertEquals("before after", area.getText());
      assertFalse(area.canUndo());
    });
  }

  @Test
  void undoAndRedoReplayCommittedInputMethodText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      area.setCaretPosition(2);
      inputMethodDraft(area, "x");
      inputMethodText(area, "漢字", 2);
      assertEquals("ba漢字se", area.getText());
      area.setCaretPosition(0);
      area.undoLastAction();
      assertEquals("base", area.getText());
      assertEquals(2, area.getCaretPosition());
      assertFalse(area.canUndo());
      area.redoLastAction();
      assertEquals("ba漢字se", area.getText());
      assertEquals(4, area.getCaretPosition());
    });
  }

  @Test
  void undoKeyLeavesOlderTypingInPlaceUntilCompositionEnds() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      area.setCaretPosition(4);
      area.replaceSelection("Q");
      area.setCaretPosition(2);
      inputMethodDraft(area, "xy");
      assertEquals("baxyseQ", area.getText());

      area.pressUndo();
      assertEquals("baxyseQ", area.getText());
      assertTrue(area.canUndo());
      assertFalse(area.canRedo());

      inputMethodDraft(area, null);
      assertEquals("baseQ", area.getText());
      area.pressUndo();
      assertEquals("base", area.getText());
      area.redoLastAction();
      assertEquals("baseQ", area.getText());
      assertFalse(area.canRedo());
    });
  }

  @Test
  void redoWaitsForCompositionToLeaveItsInsertionOffset() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      typeGroup(area, "Q");
      area.pressUndo();
      area.setCaretPosition(2);
      inputMethodDraft(area, "xy");

      area.redoLastAction();
      assertEquals("baxyse", area.getText());
      assertTrue(area.canRedo());
      assertFalse(area.canUndo());

      inputMethodDraft(area, null);
      area.redoLastAction();
      assertEquals("baseQ", area.getText());
      assertFalse(area.canRedo());
    });
  }

  @Test
  void sharedRedoWaitsForCompositionInTheOtherEditor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var initiating = AeEditor.plainText(Path.of("first.txt"), "first");
      var other = AeEditor.plainText(Path.of("second.txt"), "base");
      try {
        var step = new Object();
        Consumer<Boolean> replay =
            redo -> {
              if (other.linkedEdit(redo) != step) return;
              initiating.completeLinkedEdit(redo);
              other.completeLinkedEdit(redo);
            };
        initiating.appendHistoryStep(step, "Shared edit", replay);
        other.appendHistoryStep(step, "Shared edit", replay);
        initiating.completeLinkedEdit(false);
        other.completeLinkedEdit(false);
        assertSame(step, other.linkedEdit(true));

        var target = (InlineSourceArea) other.area();
        target.setCaretPosition(2);
        inputMethodDraft(target, "xy");
        assertNull(other.linkedEdit(true));
        initiating.area().redoLastAction();
        assertSame(step, initiating.linkedEdit(true));
        assertEquals("baxyse", target.getText());

        inputMethodDraft(target, null);
        assertSame(step, other.linkedEdit(true));
        assertFalse(other.tryCompleteTyping(true));
        assertSame(step, other.linkedEdit(true));
        initiating.area().redoLastAction();
        assertSame(step, initiating.linkedEdit(false));
        assertSame(step, other.linkedEdit(false));
        assertFalse(target.canRedo());

        assertEquals(0, other.typingAboveHistoryStep(step));
        inputMethodDraft(target, "z");
        assertEquals(-1, other.typingAboveHistoryStep(step));
        inputMethodDraft(target, null);
        assertEquals(0, other.typingAboveHistoryStep(step));
      } finally {
        initiating.dispose();
        other.dispose();
      }
    });
  }

  @Test
  void publishingAnAlreadyReplayedLinkDuringCompositionKeepsTheFollowingRedo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("source.txt"), "base");
      try {
        var area = (InlineSourceArea) editor.area();
        var step = new Object();
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        typeGroup(area, "Q");
        area.undoLastAction();
        editor.completeLinkedEdit(false);
        assertSame(step, editor.linkedEdit(true));

        area.setCaretPosition(2);
        inputMethodDraft(area, "xy");
        assertNull(editor.linkedEdit(true));
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        assertSame(step, editor.linkedEdit(false));

        inputMethodDraft(area, null);
        area.redoLastAction();
        assertEquals("baseQ", area.getText());
        assertFalse(area.canRedo());
      } finally {
        editor.dispose();
      }
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"x", "xy"})
  void undoKeyRestoresComposedTextThatDeleteRemoved(String draft) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      typeGroup(area, "Q");
      area.setCaretPosition(2);
      inputMethodDraft(area, draft);
      press(area, KeyEvent.VK_DELETE, 0);
      assertEquals("ba" + draft.substring(1) + "seQ", area.getText());

      area.pressUndo();
      assertEquals("ba" + draft + "seQ", area.getText());
      assertEquals(5, area.getInputMethodRequests().getCommittedTextLength());
      area.redoLastAction();
      assertEquals("ba" + draft.substring(1) + "seQ", area.getText());
      area.pressUndo();
      inputMethodDraft(area, null);
      assertEquals("baseQ", area.getText());
      assertFalse(area.canRedo());
      area.pressUndo();
      assertEquals("base", area.getText());
      area.redoLastAction();
      assertEquals("baseQ", area.getText());
    });
  }

  @Test
  void aDeletionOfDraftAndSourceKeepsOnlyTheSourceInHistoryAfterCancellation() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      area.setCaretPosition(2);
      inputMethodDraft(area, "xy");
      area.replaceRange("", 2, 5);
      assertEquals("bae", area.getText());

      inputMethodDraft(area, null);
      area.pressUndo();
      assertEquals("base", area.getText());
      area.redoLastAction();
      assertEquals("bae", area.getText());
    });
  }

  @Test
  void aMismatchRefusesTheWholeGroupBeforeChangingTextOrHistory() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var undo = area.linkedUndo();
      area.beginAtomicEdit();
      try {
        area.append("A");
        area.append("B");
      } finally {
        area.endAtomicEdit();
      }
      typeGroup(area, "C");
      area.undoLastAction();
      undo.withoutRecording(() -> area.replaceRange("X", 4, 5));
      area.select(1, 3);

      area.pressUndo();
      assertEquals("baseXB", area.getText());
      assertEquals("as", area.getSelectedText());
      assertTrue(area.canUndo());
      assertTrue(area.canRedo());

      undo.withoutRecording(() -> area.replaceRange("A", 4, 5));
      area.pressUndo();
      assertEquals("base", area.getText());
      area.redoLastAction();
      assertEquals("baseAB", area.getText());
      area.redoLastAction();
      assertEquals("baseABC", area.getText());
      assertFalse(area.canRedo());
    });
  }

  @Test
  void refusingAStaleTailKeepsItsAppliedGroupsAndPreexistingRedo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("source.txt"), "base");
      try {
        var area = (InlineSourceArea) editor.area();
        var step = new Object();
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        typeGroup(area, "A");
        typeGroup(area, "B");
        typeGroup(area, "C");
        area.undoLastAction();
        editor.withoutHistory(() -> area.replaceRange("X", 4, 5));
        area.select(1, 3);

        int count = editor.typingAboveHistoryStep(step);
        assertEquals(2, count);
        assertFalse(editor.canRewindTyping(step, count));
        assertEquals("baseXB", area.getText());
        assertEquals("as", area.getSelectedText());
        assertEquals(2, editor.typingAboveHistoryStep(step));

        // If replay stops after one successful undo, only that group needs to be redone.
        assertTrue(editor.tryCompleteTyping(false));
        assertEquals("baseX", area.getText());
        int caret = area.getCaretPosition();
        assertFalse(editor.tryCompleteTyping(false));
        assertEquals("baseX", area.getText());
        assertEquals(caret, area.getCaretPosition());
        assertEquals(1, editor.typingAboveHistoryStep(step));
        assertTrue(editor.tryCompleteTyping(true));
        assertEquals("baseXB", area.getText());
        assertEquals(2, editor.typingAboveHistoryStep(step));
        assertTrue(editor.tryCompleteTyping(true));
        assertEquals("baseXBC", area.getText());
        assertFalse(editor.tryCompleteTyping(true));
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void tailPreflightUsesTheSourceProducedByEachNewerGroup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("source.txt"), "base");
      try {
        var area = (InlineSourceArea) editor.area();
        var earlier = new Object();
        var step = new Object();
        editor.appendHistoryStep(earlier, "Earlier edit", editor::completeLinkedEdit);
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        typeGroup(area, "A");
        area.beginAtomicEdit();
        try {
          area.replaceRange("", 0, 2);
          area.append("B");
        } finally {
          area.endAtomicEdit();
        }
        typeGroup(area, "C");
        assertTrue(editor.tryCompleteTyping(false));

        assertEquals("seAB", area.getText());
        assertFalse(editor.canRewindTyping(earlier, 2));
        assertFalse(editor.canRewindTyping(step, -1));
        assertFalse(editor.canRewindTyping(step, 1));
        assertFalse(editor.canRewindTyping(step, 3));
        assertTrue(editor.canRewindTyping(step, 2));
        assertEquals("seAB", area.getText());

        assertTrue(editor.tryCompleteTyping(false));
        assertEquals("baseA", area.getText());
        assertTrue(editor.tryCompleteTyping(false));
        assertEquals("base", area.getText());
        assertTrue(editor.canRewindTyping(step, 0));
        assertFalse(editor.tryCompleteTyping(false));
        assertSame(step, editor.linkedEdit(false));

        assertTrue(editor.tryCompleteTyping(true));
        assertEquals("baseA", area.getText());
        editor.withoutHistory(() -> area.replaceRange("X", 0, 1));
        assertFalse(editor.tryCompleteTyping(true));
        assertEquals("XaseA", area.getText());
        assertEquals(1, editor.typingAboveHistoryStep(step));
        editor.withoutHistory(() -> area.replaceRange("b", 0, 1));
        assertTrue(editor.tryCompleteTyping(true));
        assertEquals("seAB", area.getText());
        area.redoLastAction();
        assertEquals("seABC", area.getText());
        assertFalse(area.canRedo());
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void workspaceTypingReplayWaitsForCompositionAndAtomicEdits() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("source.txt"), "base");
      try {
        var area = (InlineSourceArea) editor.area();
        var step = new Object();
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        typeGroup(area, "A");
        typeGroup(area, "B");
        assertTrue(editor.tryCompleteTyping(false));

        area.setCaretPosition(2);
        inputMethodDraft(area, "xy");
        assertFalse(editor.canRewindTyping(step, 1));
        assertFalse(editor.tryCompleteTyping(false));
        assertFalse(editor.tryCompleteTyping(true));
        assertEquals("baxyseA", area.getText());
        inputMethodDraft(area, null);
        assertEquals("baseA", area.getText());

        area.beginAtomicEdit();
        try {
          assertFalse(editor.canRewindTyping(step, 1));
          assertFalse(editor.tryCompleteTyping(false));
          assertFalse(editor.tryCompleteTyping(true));
        } finally {
          area.endAtomicEdit();
        }
        assertTrue(editor.canRewindTyping(step, 1));
        assertTrue(editor.tryCompleteTyping(true));
        assertEquals("baseAB", area.getText());
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void workspaceTypingReplayRefusesToSkipAnInsignificantEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("source.txt"), "base");
      try {
        var area = (InlineSourceArea) editor.area();
        var step = new Object();
        editor.appendHistoryStep(step, "Shared edit", editor::completeLinkedEdit);
        typeGroup(area, "A");
        var insignificant =
            new AbstractUndoableEdit() {
              @Override
              public boolean isSignificant() {
                return false;
              }
            };
        area.linkedUndo().addEdit(insignificant);
        typeGroup(area, "B");

        assertFalse(editor.canRewindTyping(step, 2));
        assertTrue(editor.tryCompleteTyping(false));
        assertFalse(editor.tryCompleteTyping(false));
        assertEquals("baseA", area.getText());
        assertTrue(insignificant.canUndo());

        area.undoLastAction();
        assertTrue(insignificant.canRedo());
        assertTrue(editor.tryCompleteTyping(true));
        assertFalse(editor.tryCompleteTyping(true));
        assertEquals("baseA", area.getText());
        assertTrue(insignificant.canRedo());
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void atomicEditsAndTheirCaretLocationsSurviveRewrittenLines() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      area.setText("first\nold\nlast\n");
      area.discardAllEdits();
      var undo = area.linkedUndo();
      area.beginAtomicEdit();
      try {
        area.replaceRange("new\nextra\n", 6, 10);
        area.append("end\n");
      } finally {
        area.endAtomicEdit();
      }
      var edited = "first\nnew\nextra\nlast\nend\n";
      assertEquals(edited, area.getText());
      undo.withoutRecording(() -> {
        area.replaceRange("different\n", 0, area.getDocument().getLength());
        area.replaceRange(edited, 0, area.getDocument().getLength());
      });

      area.select(0, 3);
      area.undoLastAction();
      assertEquals("first\nold\nlast\n", area.getText());
      assertEquals(10, area.getCaretPosition());
      assertNull(area.getSelectedText());
      assertFalse(area.canUndo());
      area.redoLastAction();
      assertEquals(edited, area.getText());
      assertEquals(edited.length(), area.getCaretPosition());

      ((DefaultCaret) area.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
      area.setCaretPosition(1);
      area.undoLastAction();
      assertEquals("first\nold\nlast\n", area.getText());
      assertEquals(1, area.getCaretPosition());
    });
  }

  @Test
  void nonTextEventsRetainTheirOriginalUndoEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var document = (AbstractDocument) area.getDocument();
      var change = document.new DefaultDocumentEvent(0, 0, DocumentEvent.EventType.CHANGE);
      change.end();
      area.linkedUndo().undoableEditHappened(new UndoableEditEvent(document, change));
      area.undoLastAction();
      assertTrue(change.canRedo());
      assertEquals("base", area.getText());
      area.redoLastAction();
      assertTrue(change.canUndo());
    });
  }

  @Test
  void singleNewlinesKeepTheirOwnUndoGroup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var document = area.getDocument();
      area.setCaretPosition(document.getLength());
      try {
        document.insertString(document.getLength(), "a", null);
        document.insertString(document.getLength(), "b", null);
        document.insertString(document.getLength(), "\n", null);
      } catch (BadLocationException invalid) {
        throw new AssertionError(invalid);
      }
      area.undoLastAction();
      assertEquals("baseab", area.getText());
      area.undoLastAction();
      assertEquals("base", area.getText());
      assertFalse(area.canUndo());
    });
  }

  @Test
  void publishingKeepPreservesAppliedAndUndoneLateTypingAfterHistoryEviction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var undo = area.linkedUndo();
      undo.setLimit(3);
      var draft = undo.boundary();
      typeGroup(area, " A");
      typeGroup(area, " B");
      var admission = undo.admitAcceptance();
      typeGroup(area, " C");
      typeGroup(area, " D");
      area.undoLastAction();

      var keep = new Object();
      undo.publishAcceptance(keep, "Keep", undo::complete, draft, admission);
      assertEquals("base A B C", area.getText());
      assertEquals("Typing", undo.name(false));
      assertEquals("Typing", undo.name(true));
      area.undoLastAction();
      assertEquals("base A B", area.getText());
      assertSame(keep, undo.linkedEdit(false));
      area.undoLastAction();
      assertSame(keep, undo.linkedEdit(true));
      area.redoLastAction();
      area.redoLastAction();
      area.redoLastAction();
      assertEquals("base A B C D", area.getText());
    });
  }

  @Test
  void publishingKeepRetiresAcceptedTypingAfterEvictingTheCheckpointGroup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var undo = area.linkedUndo();
      undo.setLimit(2);
      typeGroup(area, "!");
      assertEquals("Typing", undo.name(false));
      var checkpoint = area.getText();
      var draft = undo.boundary();
      typeGroup(area, " A");
      area.replaceRange("", 0, 1);
      assertEquals("ase! A", area.getText());
      var admission = undo.admitAcceptance();

      var keep = new Object();
      undo.publishAcceptance(
          keep,
          "Keep",
          redo -> {
            assertFalse(redo);
            undo.withoutRecording(
                () -> area.replaceRange(checkpoint, 0, area.getDocument().getLength()));
            undo.complete(false);
          },
          draft,
          admission);
      assertSame(keep, undo.linkedEdit(false));
      area.undoLastAction();
      assertEquals(checkpoint, area.getText());
      area.undoLastAction();
      assertEquals(checkpoint, area.getText());
      assertFalse(area.canUndo());
    });
  }

  @Test
  void onlySuccessfulPublicationDropsRedoThatExistedAtAdmission() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = historyArea();
      var undo = area.linkedUndo();
      typeGroup(area, " draft");
      area.undoLastAction();
      undo.admitAcceptance();
      assertEquals("Typing", undo.name(true));
      area.redoLastAction();
      assertEquals("base draft", area.getText());
      area.undoLastAction();

      var admitted = undo.admitAcceptance();
      undo.publishAcceptance(new Object(), "Keep", undo::complete, null, admitted);
      assertFalse(area.canRedo());
      assertEquals("Keep", undo.name(false));
      assertEquals("base", area.getText());

      typeGroup(area, "A");
      typeGroup(area, "B");
      area.undoLastAction();
      var keep = new Object();
      var afterA = undo.admitAcceptance();
      area.undoLastAction();
      undo.publishAcceptance(keep, "Keep", undo::complete, null, afterA);

      assertSame(keep, undo.linkedEdit(false));
      area.redoLastAction();
      assertEquals("baseA", area.getText());
      assertFalse(area.canRedo());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aTabOpenedAfterAdmissionPlacesItsTypingAboveKeep(boolean replacesAdmittedTab)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var original = historyArea();
      var admission = replacesAdmittedTab ? original.linkedUndo().admitAcceptance() : null;
      var area = historyArea();
      var undo = area.linkedUndo();
      undo.append(new Object(), "Earlier operation", undo::complete);
      typeGroup(area, " late");

      var keep = new Object();
      undo.publishAcceptance(keep, "Keep", undo::complete, null, admission);
      assertEquals("Typing", undo.name(false));
      area.undoLastAction();
      assertEquals("base", area.getText());
      assertSame(keep, undo.linkedEdit(false));
      area.undoLastAction();
      assertEquals("Earlier operation", undo.name(false));
      assertSame(keep, undo.linkedEdit(true));
      area.redoLastAction();
      area.redoLastAction();
      assertEquals("base late", area.getText());
      assertNull(undo.name(true));
    });
  }

  private static HistoryArea historyArea() {
    StudioTheme.install(Theme.DARK);
    var area = new HistoryArea();
    area.discardAllEdits();
    return area;
  }

  private static void typeGroup(InlineSourceArea area, String text) {
    area.beginAtomicEdit();
    try {
      area.append(text);
    } finally {
      area.endAtomicEdit();
    }
  }

  private static void inputMethodDraft(InlineSourceArea area, String draft) {
    inputMethodText(area, draft, 0);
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

  @ParameterizedTest
  @EnumSource(Theme.class)
  void gapKeepsSourceGeometryAndPaintingInSync(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> assertDoesNotThrow(() -> proveGeometry(theme)));
  }

  private static void proveGeometry(Theme theme) throws Exception {
    var fixture = new Fixture(theme);
    var area = fixture.area;
    int before = area.getLineStartOffset(ANCHOR) + 7;
    int after = area.getLineStartOffset(ANCHOR + 1);
    var matches = new SearchContext("minecraft:stone_bricks");
    assertEquals(3, SearchEngine.markAll(area, matches).getMarkedCount());
    area.setCaretPosition(before);
    area.moveCaretPosition(after + 3);
    area.getCaret().setSelectionVisible(true);
    var closed = fixture.paint();
    int closedHeight = area.getPreferredSize().height;
    int closedBeforeY = area.yForLine(ANCHOR);
    int closedAfterY = area.yForLine(ANCHOR + 1);

    var close = Buttons.secondary("Close", Buttons.Height.COMPACT);
    close.addActionListener(event -> area.closeCard());
    var card = card(close);
    area.showAfter(ANCHOR, card);
    fixture.layout();
    int openAfterY = area.yForLine(ANCHOR + 1);
    int delta = openAfterY - closedAfterY;
    assertEquals(closedBeforeY, area.yForLine(ANCHOR));
    assertEquals(closedHeight + delta, area.getPreferredSize().height);
    assertTrue(card.getY() > closedBeforeY);
    assertTrue(card.getY() + card.getHeight() < openAfterY);
    assertTrue(close.isFocusable());
    var closeCenter =
        SwingUtilities.convertPoint(close, close.getWidth() / 2, close.getHeight() / 2, area);
    assertSame(close, SwingUtilities.getDeepestComponentAt(area, closeCenter.x, closeCenter.y));
    assertSame(area, card.getParent());

    for (int offset : new int[] {before, after, after + 3, area.getDocument().getLength()}) {
      var location = area.modelToView2D(offset);
      assertEquals(area.yForLine(area.getLineOfOffset(offset)), (int) location.getY());
      assertEquals(offset, area.viewToModel2D(location.getBounds().getLocation()));
    }
    assertEquals(after - 1, area.viewToModel2D(new Point(card.getX(), card.getY())));
    assertEquals(SOURCE.substring(before, after + 3), area.getSelectedText());
    assertEquals(SOURCE, area.getText());

    var open = fixture.paint();
    fixture.assertSameRow(closed, closedBeforeY, open, closedBeforeY);
    fixture.assertSameRow(closed, closedAfterY, open, openAfterY);
    // A Find match below the card must also move, not just the syntax glyphs.
    fixture.assertSameRow(
        closed, closedAfterY + area.getLineHeight(), open, openAfterY + area.getLineHeight());

    var viewport = fixture.scroll.getViewport();
    viewport.setViewPosition(new Point(0, openAfterY));
    assertEquals(openAfterY, viewport.getViewPosition().y);
    assertEquals(openAfterY, fixture.scroll.getRowHeader().getViewPosition().y);
    var scrolled = fixture.paint();
    fixture.assertSameRow(open, openAfterY, scrolled, 0);
    fixture.assertSameRow(open, openAfterY + area.getLineHeight(), scrolled, area.getLineHeight());
    viewport.setViewPosition(new Point());

    int sameColumnAbove = area.getLineStartOffset(ANCHOR);
    area.setCaretPosition(sameColumnAbove);
    area.getCaret().setMagicCaretPosition(null);
    invoke(area, DefaultEditorKit.downAction);
    assertEquals(after, area.getCaretPosition());
    invoke(area, DefaultEditorKit.upAction);
    assertEquals(sameColumnAbove, area.getCaretPosition());
    invoke(area, DefaultEditorKit.selectionDownAction);
    assertEquals(SOURCE.substring(sameColumnAbove, after), area.getSelectedText());

    var escape = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
    var action = area.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(escape);
    invoke(area, action);
    fixture.layout();
    assertEquals(closedAfterY, area.yForLine(ANCHOR + 1));
    assertEquals(closedHeight, area.getPreferredSize().height);
    assertEquals(0, area.getComponentCount());
    assertFalse(area.getActionMap().get(action).isEnabled());
    assertEquals(SOURCE, area.getText());
  }

  /// On macOS the library maps Home and End to the document boundaries. Editing needs line
  /// boundaries.
  @Test
  void homeAndEndMoveAlongTheLineAndCommandWithTheArrowsKeepsItsMacMeaning() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      String text = "cells platform {\n  box = 1\n  block = \"x\"\n}\n";
      var area = new InlineSourceArea(text);
      int line = text.indexOf("  block");
      int indent = line + 2;
      int end = text.indexOf('\n', line);
      area.setCaretPosition(indent + 4);

      press(area, KeyEvent.VK_END, 0);
      assertEquals(end, area.getCaretPosition(), "End goes to the end of the line");
      press(area, KeyEvent.VK_HOME, 0);
      assertEquals(indent, area.getCaretPosition(), "Home goes to the first non-blank");
      press(area, KeyEvent.VK_HOME, 0);
      assertEquals(line, area.getCaretPosition(), "Home again goes to column 0");
      press(area, KeyEvent.VK_END, KeyEvent.SHIFT_DOWN_MASK);
      assertEquals(text.substring(line, end), area.getSelectedText());
      area.setCaretPosition(end);
      press(area, KeyEvent.VK_HOME, KeyEvent.SHIFT_DOWN_MASK);
      assertEquals("block = \"x\"", area.getSelectedText());

      if (!org.fife.ui.rtextarea.RTextArea.isOSX()) return;
      int command = KeyEvent.META_DOWN_MASK;
      area.setCaretPosition(indent + 4);
      press(area, KeyEvent.VK_RIGHT, command);
      assertEquals(end, area.getCaretPosition(), "Command-Right goes to the end of the line");
      press(area, KeyEvent.VK_LEFT, command);
      assertEquals(indent, area.getCaretPosition(), "Command-Left goes to the first non-blank");
      press(area, KeyEvent.VK_RIGHT, command | KeyEvent.SHIFT_DOWN_MASK);
      assertEquals("block = \"x\"", area.getSelectedText());
      press(area, KeyEvent.VK_DOWN, command);
      assertEquals(text.length(), area.getCaretPosition(), "Command-Down ends the document");
      press(area, KeyEvent.VK_UP, command);
      assertEquals(0, area.getCaretPosition(), "Command-Up starts the document");
    });
  }

  /// Runs what the focused area's key bindings, the library's included, give the key.
  private static void press(InlineSourceArea area, int key, int modifiers) {
    var name =
        area.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(key, modifiers));
    invoke(area, name);
  }

  @Test
  void openingTheContextMenuKeepsOnlyASelectionThatContainsTheClick() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertDoesNotThrow(() -> {
          var fixture = new Fixture(Theme.DARK);
          var area = fixture.area;
          var clicked = new java.util.concurrent.atomic.AtomicInteger(-1);
          var menu = new JPopupMenu();
          area.contextMenu((offset, point) -> {
            clicked.set(offset);
            return menu;
          });
          int line = area.getLineStartOffset(ANCHOR);
          area.select(line, line + 5);
          var inside = area.modelToView2D(line + 1);
          assertSame(
              menu,
              area.prepareContextMenu(
                  new Point((int) inside.getX() + 1, (int) inside.getCenterY())));
          assertEquals(line + 1, clicked.get());
          assertEquals(line + 5, area.getCaretPosition());
          assertEquals(line, area.getSelectionStart());
          var outside = area.modelToView2D(line + 8);
          assertSame(
              menu,
              area.prepareContextMenu(
                  new Point((int) outside.getX() + 1, (int) outside.getCenterY())));
          assertEquals(line + 8, clicked.get());
          assertEquals(line + 8, area.getCaretPosition());
          assertEquals(line + 8, area.getSelectionStart());
        }));
  }

  /// The card stays at the visible left edge however the editor scrolls. It followed a scroll to
  /// the right only when something else relaid the editor, and never came back on the way left.
  @Test
  void theCardFollowsAHorizontalScrollBothWays() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertDoesNotThrow(() -> {
          var f = new Fixture(Theme.DARK);
          var a = f.area;
          a.insert("stone ".repeat(100), a.getLineStartOffset(ANCHOR));
          f.layout();
          var card = card(Buttons.quiet("Close"));
          a.showAfter(ANCHOR, card);
          f.layout();
          int home = card.getX();
          var viewport = f.scroll.getViewport();
          viewport.setViewPosition(new Point(200, 0));
          assertEquals(home + 200, card.getX());
          viewport.setViewPosition(new Point(80, 0));
          assertEquals(home + 80, card.getX());
          viewport.setViewPosition(new Point());
          assertEquals(home, card.getX());
        }));
  }

  @Test
  void wrappedAnchorReservesSpaceAfterItsLastVisualRow() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertDoesNotThrow(() -> {
          var f = new Fixture(Theme.DARK);
          var a = f.area;
          a.insert("stone ".repeat(100), a.getLineStartOffset(ANCHOR));
          a.setLineWrap(true);
          a.setWrapStyleWord(true);
          f.layout();
          int after = a.getLineStartOffset(ANCHOR + 1);
          int y = a.yForLine(ANCHOR + 1);
          assertTrue(y - a.yForLine(ANCHOR) > a.getLineHeight());
          f.scroll.getViewport().setViewPosition(new Point(0, y));
          var closed = f.paint();
          f.scroll.getViewport().setViewPosition(new Point());
          var card = card(Buttons.quiet("Close"));
          a.showAfter(ANCHOR, card);
          f.layout();
          assertTrue(card.isVisible());
          assertTrue(card.getY() >= y);
          int newY = a.yForLine(ANCHOR + 1);
          assertTrue(newY >= card.getY() + card.getHeight());
          assertEquals(after, a.viewToModel2D(a.modelToView2D(after).getBounds().getLocation()));
          assertEquals(after - 1, a.viewToModel2D(new Point(card.getX(), card.getY())));
          f.scroll.getViewport().setViewPosition(new Point(0, newY));
          f.assertSameRow(closed, 0, f.paint(), 0);
        }));
  }

  @Test
  void secondCardReplacesFirstAndAnchorTracksInsertedLines() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertDoesNotThrow(() -> {
          var fixture = new Fixture(Theme.DARK);
          var area = fixture.area;
          var first = new JLabel("First finding");
          var second = new JLabel("Second finding");
          area.showAfter(ANCHOR, first);
          area.showAfter(ANCHOR + 1, second);
          fixture.layout();
          assertEquals(1, area.getComponentCount());
          assertSame(second, area.getComponent(0));
          int before = second.getY();
          area.insert("# Before the anchor\n", 0);
          fixture.layout();
          assertEquals(before + area.getLineHeight(), second.getY());
          area.setLineWrap(true);
          fixture.layout();
          assertTrue(second.isVisible());
          area.setLineWrap(false);
          fixture.layout();
          assertTrue(second.isVisible());
          area.setCodeFoldingEnabled(true);
          fixture.layout();
          assertFalse(second.isVisible());
        }));
  }

  @Test
  void gutterIconSurvivesClippedRepaintBelowTheCard() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertDoesNotThrow(() -> {
          var fixture = new Fixture(Theme.DARK);
          var area = fixture.area;
          var gutter = fixture.scroll.getGutter();
          fixture.scroll.setIconRowHeaderEnabled(true);
          var icon = new CountingIcon();
          gutter.addLineTrackingIcon(ANCHOR + 1, icon);
          area.showAfter(ANCHOR, card(Buttons.secondary("Close", Buttons.Height.COMPACT)));
          fixture.layout();
          fixture.paint();
          assertTrue(icon.paints > 0);
          icon.paints = 0;
          fixture.scroll.getViewport().setViewPosition(new Point(0, area.yForLine(ANCHOR + 1)));
          fixture.paint();
          assertTrue(icon.paints > 0);
        }));
  }

  private static void invoke(InlineSourceArea area, Object key) {
    var action = area.getActionMap().get(key);
    assertTrue(action.isEnabled());
    action.actionPerformed(new ActionEvent(area, ActionEvent.ACTION_PERFORMED, key.toString()));
  }

  private static JPanel card(JComponent closeButton) {
    int spacing = StudioTheme.px("space-8");
    var panel = StudioTheme.bg(new JPanel(new BorderLayout(0, spacing)), "surface-panel");
    panel.setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(
                StudioTheme.color("danger-text"), StudioTheme.px("stroke-hairline")),
            BorderFactory.createEmptyBorder(spacing, spacing, spacing, spacing)));
    var title = StudioTheme.fg(new JLabel("AE3004  Overlapping cells"), "danger-text");
    title.setFont(StudioTheme.font("ui-title"));
    panel.add(title, BorderLayout.NORTH);
    panel.add(
        StudioTheme.fg(
            new JLabel("The west approach and the crossing set the same cell."), "text-primary"),
        BorderLayout.CENTER);
    var buttons = new JPanel(new BorderLayout());
    buttons.setOpaque(false);
    buttons.add(closeButton, BorderLayout.WEST);
    panel.add(buttons, BorderLayout.SOUTH);
    return panel;
  }

  private static final class HistoryArea extends InlineSourceArea {
    HistoryArea() {
      super("base");
    }

    void pressUndo() {
      int shortcut = RTextArea.isOSX() ? KeyEvent.META_DOWN_MASK : KeyEvent.CTRL_DOWN_MASK;
      var stroke = KeyStroke.getKeyStroke(KeyEvent.VK_Z, shortcut);
      var event = new KeyEvent(this, KeyEvent.KEY_PRESSED, 0, shortcut, KeyEvent.VK_Z, 'z');
      assertTrue(processKeyBinding(stroke, event, WHEN_FOCUSED, true));
    }
  }

  private static final class Fixture {
    final InlineSourceArea area;
    final RTextScrollPane scroll;

    Fixture(Theme theme) {
      StudioTheme.install(theme);
      area =
          new InlineSourceArea(SOURCE) {
            private final BufferedImage scratch =
                new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

            @Override
            public Graphics getGraphics() {
              var graphics = super.getGraphics();
              return graphics != null || scratch == null ? graphics : scratch.createGraphics();
            }
          };
      AeEditor.style(area);
      area.setSyntaxEditingStyle(AeTokenMaker.STYLE);
      area.setAntiAliasingEnabled(true);
      scroll = new RTextScrollPane(area);
      var gutter = scroll.getGutter();
      gutter.setBackground(StudioTheme.color("surface-editor"));
      gutter.setBorderColor(StudioTheme.color("surface-editor"));
      gutter.setLineNumberColor(StudioTheme.color("text-muted"));
      gutter.setLineNumberFont(StudioTheme.font("code"));
      scroll.setSize(StudioTheme.px("dialog-width-wide"), 27 * area.getLineHeight());
      layout();
    }

    void layout() {
      layout(scroll);
    }

    private static void layout(Container parent) {
      parent.doLayout();
      for (var component : parent.getComponents()) {
        if (component instanceof Container container) layout(container);
      }
    }

    BufferedImage paint() {
      var image =
          new BufferedImage(scroll.getWidth(), scroll.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      try {
        graphics.setClip(0, 0, image.getWidth(), image.getHeight());
        scroll.paint(graphics);
      } finally {
        graphics.dispose();
      }
      return image;
    }

    void assertSameRow(BufferedImage a, int aY, BufferedImage b, int bY) {
      int top = scroll.getViewport().getY();
      int left = scroll.getRowHeader().getX();
      int width = scroll.getViewport().getX() + scroll.getViewport().getWidth() - left;
      int height = area.getLineHeight();
      assertArrayEquals(
          a.getRGB(left, aY + top, width, height, null, 0, width),
          b.getRGB(left, bY + top, width, height, null, 0, width));
    }
  }

  private static final class CountingIcon implements Icon {
    int paints;

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
      paints++;
    }

    @Override
    public int getIconWidth() {
      return StudioTheme.px("icon-sm");
    }

    @Override
    public int getIconHeight() {
      return StudioTheme.px("icon-sm");
    }
  }
}
