package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DesignHistoryTest {
  private AeEditor first;
  private AeEditor second;
  private DesignHistory history;
  private DesignHistory.Step step;
  private String firstSaved = "base";
  private List<Path> confirmedFiles = List.of();
  private int replays;
  private Runnable onConfirm = () -> {};

  @BeforeEach
  void openEditors() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      first = AeEditor.plainText(Path.of("first.ae"), "base");
      second = AeEditor.plainText(Path.of("second.ae"), "base");
      var editors = Map.of(first.file(), first, second.file(), second);
      history =
          new DesignHistory(
              editors::get,
              () -> {},
              () -> null,
              ignored -> {},
              file -> file.equals(first.file()) ? firstSaved : "base",
              (name, files, check, decision) -> {
                confirmedFiles = files;
                onConfirm.run();
                decision.accept(null);
              },
              (name, discard, check, decision) -> fail("Unexpected saved text"));
      step =
          new DesignHistory.Step(
              "Keep changes",
              List.of(first.file(), second.file()),
              (redo, discard, done) -> {
                replays++;
                done.accept("The checkpoint could not be restored.");
              },
              () -> {},
              false,
              null);
      history.remember(step);
    });
  }

  @AfterEach
  void closeEditors() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      history.close();
      first.dispose();
      second.dispose();
    });
  }

  @Test
  void aStaleTypingGroupRefusesAllTailsBeforeEitherCursorMoves() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      typeGroup(first, "1");
      leaveThirdGroupOnRedo(second);
      second.withoutHistory(() -> second.area().replaceRange("X", 4, 5));
      first.area().setCaretPosition(1);
      second.area().setCaretPosition(2);
      var firstRemovals = new AtomicInteger();
      onRemoval(first, firstRemovals::incrementAndGet);

      assertTrue(history.replay(step, false).join().isPresent());

      assertEquals("baseXB", second.area().getText());
      assertEquals(2, second.area().getCaretPosition());
      assertEquals(2, second.typingAboveHistoryStep(step));
      assertEquals("base1", first.area().getText());
      assertEquals(1, first.area().getCaretPosition());
      assertEquals(1, first.typingAboveHistoryStep(step));
      assertEquals(0, firstRemovals.get(), "Every tail must pass before either editor changes");
      assertFalse(first.area().canRedo());

      second.area().undoLastAction();
      assertEquals("baseX", second.area().getText());
      second.area().redoLastAction();
      assertEquals("baseXB", second.area().getText());
      second.area().redoLastAction();
      assertEquals("baseXBC", second.area().getText());
      assertFalse(second.area().canRedo());
      assertEquals(0, replays, "The checkpoint must never see a refused rewind");
    });
  }

  @Test
  void aRefusalDuringRewindRestoresOnlyTheGroupsThatMoved() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      leaveThirdGroupOnRedo(first);
      typeGroup(second, "2");
      var beganAtomicEdit = new AtomicBoolean();
      // A document listener can change another editor after all tails have passed preflight.
      onRemoval(
          first,
          () -> {
            if (beganAtomicEdit.compareAndSet(false, true)) second.area().beginAtomicEdit();
          });
      try {
        assertTrue(history.replay(step, false).join().isPresent());
      } finally {
        if (beganAtomicEdit.get()) second.area().endAtomicEdit();
      }

      assertTrue(beganAtomicEdit.get());
      assertEquals("baseAB", first.area().getText());
      assertEquals(2, first.typingAboveHistoryStep(step));
      assertEquals("base2", second.area().getText());
      assertEquals(1, second.typingAboveHistoryStep(step));
      first.area().redoLastAction();
      assertEquals("baseABC", first.area().getText());
      assertFalse(first.area().canRedo());
      assertFalse(second.area().canRedo());
      assertEquals(0, replays, "The checkpoint must never see a refused rewind");
    });
  }

  @Test
  void successfulUndoBothLeavesAlreadyUndoneTypingOnSourceRedo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var keep =
          new DesignHistory.Step(
              "Keep changes",
              List.of(first.file()),
              (redo, discard, done) -> {
                firstSaved = redo ? "base" : "before";
                first.withoutHistory(() ->
                    first.area().replaceRange(firstSaved, 0, first.area().getText().length()));
                history.replayedRevision(first.file(), firstSaved);
                done.accept(null);
              },
              () -> {},
              false,
              null);
      history.remember(keep);
      typeGroup(first, "A");
      typeGroup(first, "B");
      var area = first.area();
      area.undoLastAction();
      assertEquals("baseA", area.getText());

      assertTrue(history.replay(history.latest(false), false).join().isEmpty());
      assertEquals(List.of(first.file()), confirmedFiles);
      assertEquals("before", area.getText());
      assertEquals("Keep changes", first.historyName(true));

      assertTrue(history.replay(history.latest(true), true).join().isEmpty());
      assertEquals("baseA", area.getText());
      assertEquals("Keep changes", first.historyName(false));
      assertEquals("Typing", first.historyName(true));
      area.redoLastAction();
      assertEquals("baseAB", area.getText());
      assertFalse(area.canRedo());
    });
  }

  @Test
  void aDecisionRefusedAfterOneFileChangedNamesThatFile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      typeGroup(first, "1");
      typeGroup(second, "2");
      onConfirm = () -> typeGroup(second, "3");

      var told = history.replay(step, false).join().orElseThrow();

      assertEquals("second.ae changed after Studio asked. Nothing was undone.", told);
      assertEquals(0, replays);
    });
  }

  // Plant: the step takes the text its tab still holds, and then takes the write for a later save.
  @Test
  void aStepRecordedForAWriteExpectsTheWrittenTextWhateverItsTabHoldsThen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var accept =
          new DesignHistory.Step(
              "Accept solve",
              List.of(first.file()),
              (redo, discard, done) -> done.accept(null),
              () -> {},
              false,
              null);
      history.recordingWritten(Map.of(first.file(), "written"), () -> history.remember(accept));

      // The tab takes the write after the step is recorded.
      first.withoutHistory(() -> first.area().setText("written"));
      firstSaved = "written";

      assertNull(history.blocked(accept, false));
    });
  }

  // Plant: a tab closed while the files were written left the text from before them, and the new
  // step takes Studio's own write for a later save.
  @Test
  void aTabClosedWhileTheFilesWereWrittenDoesNotStopTheUndo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var file = Path.of("third.ae");
      history.remember(acceptance(file));
      history.tabClosed(file, "base");
      var later = acceptance(file);

      history.recordingWritten(Map.of(file, "written"), () -> history.remember(later));

      assertNull(history.blocked(later, false));
    });
  }

  private static DesignHistory.Step acceptance(Path file) {
    return new DesignHistory.Step(
        "Accept solve",
        List.of(file),
        (redo, discard, done) -> done.accept(null),
        () -> {},
        false,
        null);
  }

  private static void leaveThirdGroupOnRedo(AeEditor editor) {
    typeGroup(editor, "A");
    typeGroup(editor, "B");
    typeGroup(editor, "C");
    editor.area().undoLastAction();
  }

  private static void typeGroup(AeEditor editor, String text) {
    var area = editor.area();
    area.beginAtomicEdit();
    try {
      area.append(text);
    } finally {
      area.endAtomicEdit();
    }
  }

  private static void onRemoval(AeEditor editor, Runnable action) {
    editor
        .area()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {}

              @Override
              public void removeUpdate(DocumentEvent event) {
                action.run();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {}
            });
  }
}
