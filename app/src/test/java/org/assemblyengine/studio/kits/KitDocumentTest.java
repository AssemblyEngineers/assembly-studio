package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// A stroke reaches the text of a kit's tab however late the engine answers, and never a text it
/// was not painted on.
class KitDocumentTest {
  private static final String KIT =
      """
      # a wall
      stone=s wood=w
      [wall]
      left |s.| right   # the top
      foot |ss|
      """;

  private final FakeKitEngine engine = new FakeKitEngine();
  private final List<String> reports = new ArrayList<>();
  private AeEditor editor;
  private KitDocument kit;
  private String locked;

  @AfterEach
  void close() throws Exception {
    onEdt(() -> {
      kit.close();
      editor.dispose();
      return null;
    });
  }

  @Test
  void aStrokeShowsAtOnceAndReachesTheTextAsOneStep() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    assertEquals(List.of("wood", "", "stone", "stone"), shown());
    assertEquals(KIT, text());
    assertTrue(pending());
    release();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
    assertFalse(pending());
    assertEquals("Painting", onEdt(() -> editor.historyName(false)));
    undo();
    assertEquals(KIT, text());
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    redo();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
  }

  @Test
  void strokesPaintedBeforeTheAnswerAreAStepEach() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> paint(1, "", "wood"));
    onEdt(() -> paint(0, "wood", ""));
    assertEquals(List.of("", "wood", "stone", "stone"), shown());
    assertEquals(1, engine.paints().size(), "one stroke is asked at a time");
    release();
    assertEquals(KIT.replace("|s.|", "|.w|"), text());
    undo();
    assertEquals(KIT.replace("|s.|", "|ww|"), text());
    undo();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
    undo();
    assertEquals(KIT, text());
  }

  @Test
  void aTypedEditBeforeTheAnswerIsKeptAndTheStrokePaintedOnIt() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(1, "", "wood"));
    onEdt(() -> type("# typed meanwhile\n", 0));
    release();
    assertEquals("# typed meanwhile\n" + KIT.replace("|s.|", "|sw|"), text());
    assertEquals(2, engine.paints().size(), "the answer for the older text is thrown away");
    assertEquals(List.of(), reports);
  }

  @Test
  void aTypedEditOfThePaintedCellsRefusesTheStrokeAndKeepsTheTyping() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> paint(1, "", "wood"));
    onEdt(() -> {
      int at = text().indexOf("|s.|") + 1;
      editor.area().replaceRange(".", at, at + 1);
      return null;
    });
    var typed = text();
    release();
    assertEquals(typed, text());
    assertEquals(
        List.of("The text changed under the painted cells. Nothing was painted."), reports);
    assertEquals(reports.getFirst(), onEdt(kit::refusal));
    assertFalse(pending());
    assertEquals(List.of("", "", "stone", "stone"), shown());
  }

  @Test
  void aStrokeOnATextThatNoLongerReadsIsRefusedAndTheGridComesBack() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> type("!broken\n", text().length()));
    release();
    assertEquals(KIT + "!broken\n", text());
    assertInstanceOf(EngineKits.Findings.class, onEdt(kit::reading));
    assertEquals(List.of("The text no longer reads as a kit. Nothing was painted."), reports);
    undo();
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    assertNull(onEdt(kit::refusal));
  }

  @Test
  void aRefusedStrokeLeavesTheGridAsTheTextSays() throws Exception {
    open(KIT);
    engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    onEdt(() -> paint(0, "stone", "wood"));
    settle();
    assertEquals(KIT, text());
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    assertEquals(1, reports.size());
    assertTrue(reports.getFirst().endsWith(" Nothing was painted."), reports.getFirst());
    assertFalse(onEdt(() -> editor.area().canUndo()));
  }

  @Test
  void aStrokeTheEngineNeverAnswersIsGivenUpAndItsLateAnswerDropped() throws Exception {
    open(KIT, 50);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    awaitReport(1);
    assertEquals("The engine didn’t answer. Nothing was painted.", reports.getFirst());
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    // The newer stroke is asked about before the older answer arrives.
    onEdt(() -> paint(1, "", "wood"));
    onEdt(() -> {
      engine.releaseNewestFirst();
      return null;
    });
    settle();
    assertEquals(KIT.replace("|s.|", "|sw|"), text());
    assertEquals(1, reports.size());
  }

  @Test
  void anEngineThatStopsBeforeTheAnswerRefusesTheStroke() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> {
      engine.state(LanguageServer.State.STOPPED);
      return null;
    });
    assertEquals(List.of("The engine stopped. Nothing was painted."), reports);
    release();
    assertEquals(KIT, text());
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    assertEquals("The engine stopped. Painting waits for it.", onEdt(kit::paintLocked));
    onEdt(() -> paint(0, "stone", "wood"));
    settle();
    assertEquals(KIT, text());
    onEdt(() -> {
      engine.state(LanguageServer.State.READY);
      return null;
    });
    settle();
    onEdt(() -> paint(0, "stone", "wood"));
    settle();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
  }

  @Test
  void aTextThatTakesNoEditTakesNoStroke() throws Exception {
    open(KIT);
    locked = "This file is in a library.";
    onEdt(() -> paint(0, "stone", "wood"));
    settle();
    assertEquals(KIT, text());
    assertEquals(List.of("This file is in a library."), reports);
    assertTrue(engine.paints().isEmpty());
  }

  @Test
  void aChangeIsAnEditUnderWayUntilItIsMadeOrRefused() throws Exception {
    open(KIT);
    engine.hold();
    var change =
        onEdt(() ->
            kit.change(
                "A change",
                () -> true,
                before -> new KitDocument.Rewrite(null, null, null, "No.")));
    assertTrue(onEdt(kit::editing));
    assertEquals(1, onEdt(kit::strokes));
    release();
    assertEquals(Optional.of("No."), change.get(10, TimeUnit.SECONDS));
    assertFalse(onEdt(kit::editing));
  }

  @Test
  void aChangeATextRefusesAtOnceIsNoEditOfIt() throws Exception {
    open(KIT);
    locked = "This file is in a library.";
    var change =
        onEdt(() ->
            kit.change(
                "A change",
                () -> true,
                before -> new KitDocument.Rewrite(null, null, null, "No.")));
    assertEquals(Optional.of(locked), change.get(10, TimeUnit.SECONDS));
    assertEquals(0, onEdt(kit::strokes));
  }

  @Test
  void anUndoBeforeTheAnswerTakesTheStrokeBack() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> paint(1, "", "wood"));
    undo();
    assertEquals(List.of("wood", "", "stone", "stone"), shown());
    release();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
    redo();
    assertEquals(KIT.replace("|s.|", "|ww|"), text());
  }

  @Test
  void anUndoAndARedoBeforeTheAnswerLeaveTheStroke() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    undo();
    assertEquals(List.of("stone", "", "stone", "stone"), shown());
    redo();
    assertEquals(List.of("wood", "", "stone", "stone"), shown());
    release();
    assertEquals(KIT.replace("|s.|", "|w.|"), text());
  }

  @Test
  void whatNeedsTheStrokeInTheTextWaitsForIt() throws Exception {
    open(KIT);
    var seen = new ArrayList<String>();
    assertFalse(onEdt(() -> kit.after(() -> seen.add("now"), seen::add)));
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    assertTrue(onEdt(() -> kit.after(() -> seen.add(text()), seen::add)));
    // Painted after the step was asked for, so the step does not see it.
    onEdt(() -> paint(1, "", "wood"));
    assertEquals(List.of(), seen);
    release();
    assertEquals(List.of(KIT.replace("|s.|", "|w.|")), seen);
  }

  @Test
  void whatWaitsForARefusedStrokeHearsWhy() throws Exception {
    open(KIT);
    var seen = new ArrayList<String>();
    engine.hold();
    engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> kit.after(() -> seen.add("ran"), seen::add));
    release();
    assertEquals(reports, seen);
  }

  @Test
  void droppedStrokesNeverReachTheText() throws Exception {
    open(KIT);
    var seen = new ArrayList<String>();
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> kit.after(() -> seen.add("ran"), seen::add));
    onEdt(() -> {
      kit.drop();
      return null;
    });
    release();
    assertEquals(KIT, text());
    assertEquals(List.of("The painted cells were discarded."), seen);
  }

  @Test
  void aClosedDocumentGivesAStrokeUpAndTellsWhoeverStillDrawsIt() throws Exception {
    open(KIT);
    var told = new ArrayList<List<String>>();
    onEdt(() -> {
      kit.onChange(
          () -> told.add(((EngineKits.Grids) kit.reading()).kit().sections().getFirst().cells()));
      kit.close();
      told.clear();
      return paint(0, "stone", "wood");
    });
    release();
    assertEquals(List.of("The kit’s tab was closed. Nothing was painted."), reports);
    assertEquals(List.of(List.of("stone", "", "stone", "stone")), told);
    assertEquals(KIT, text());
    assertFalse(pending());
  }

  @Test
  void aWaitingCallThatFailsIsReportedAndTheOthersAreStillTold() throws Exception {
    open(KIT);
    engine.hold();
    engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    var told = new ArrayList<String>();
    var reported = new ArrayList<Throwable>();
    onEdt(() -> {
      Thread.currentThread()
          .setUncaughtExceptionHandler((thread, failure) -> reported.add(failure));
      paint(0, "stone", "wood");
      kit.after(
          () -> {},
          why -> {
            throw new IllegalStateException("first");
          });
      return kit.after(() -> {}, told::add);
    });
    try {
      release();
      assertEquals(1, told.size());
      assertEquals(List.of("first"), reported.stream().map(Throwable::getMessage).toList());
    } finally {
      onEdt(() -> {
        Thread.currentThread().setUncaughtExceptionHandler(null);
        return null;
      });
    }
  }

  @Test
  void aTextLockedWhileTheEngineAnswersTakesNoStroke() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> paint(0, "stone", "wood"));
    onEdt(() -> locked = "A review holds this file.");
    release();
    assertEquals(KIT, text());
    assertEquals(List.of("A review holds this file."), reports);
    assertFalse(pending());
  }

  @Test
  void eachStrokeThatLandsGivesTheNextItsOwnTime() throws Exception {
    open(KIT, 2_000);
    engine.hold();
    onEdt(() -> {
      paint(0, "stone", "wood");
      return paint(1, "", "wood");
    });
    // More than half of the time for each, so both together are past it.
    Thread.sleep(1_200);
    // A stroke takes more than one reply. Only the first stroke's are let through.
    while (!text().contains("|w.|")) {
      onEdt(() -> {
        engine.releaseOne();
        return null;
      });
      settle();
    }
    Thread.sleep(1_200);
    assertEquals(List.of(), onEdt(() -> List.copyOf(reports)));
    release();
    assertEquals(KIT.replace("|s.|", "|ww|"), text());
  }

  @Test
  void aReadTheEngineNeverAnswersIsForgottenWhenAStrokeGivesUpOnIt() throws Exception {
    open(KIT, 200);
    engine.hold();
    onEdt(() -> type("# typed\n", 0));
    settle();
    onEdt(() -> paint(0, "stone", "wood"));
    awaitReport(1);
    onEdt(() -> {
      engine.forget();
      return type("# more\n", 0);
    });
    awaitState(() -> kit.current(), "the text to be read again");
  }

  @Test
  void aNewConnectionForgetsTheReadItReplaced() throws Exception {
    open(KIT);
    engine.hold();
    onEdt(() -> type("# typed\n", 0));
    settle();
    onEdt(() -> {
      engine.forget();
      engine.restart();
      return null;
    });
    awaitState(() -> kit.current(), "the text to be read again");
  }

  private void open(String content) throws Exception {
    open(content, 60_000);
  }

  private void open(String content, int patience) throws Exception {
    onEdt(() -> {
      editor = AeEditor.plainText(Path.of("wall.aekit"), content);
      kit =
          new KitDocument(
              new KitDocument.Text() {
                @Override
                public String text() {
                  return editor.area().getText();
                }

                @Override
                public String locked() {
                  return locked;
                }

                @Override
                public void paint(List<KitPainting.Edit> edits) {
                  editor.asStep(
                      "Painting",
                      () -> {
                        for (var edit : edits.reversed())
                          editor.area().replaceRange(edit.text(), edit.start(), edit.end());
                      });
                }
              },
              engine.server(),
              reports::add,
              patience);
      editor.deferHistory(kit::history);
      editor
          .area()
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent event) {
                  kit.textChanged();
                }

                public void removeUpdate(DocumentEvent event) {
                  kit.textChanged();
                }

                public void changedUpdate(DocumentEvent event) {
                  kit.textChanged();
                }
              });
      kit.onChange(() -> {});
      return null;
    });
    settle();
  }

  /// Paints one cell of the top row, which holds `from`.
  private Void paint(int column, String from, String to) {
    kit.paint(
        new KitDocument.Stroke("wall", 2, 2, Map.of(column, new KitDocument.Change(from, to))));
    return null;
  }

  private Void type(String typed, int at) {
    editor.area().insert(typed, at);
    return null;
  }

  private String text() {
    try {
      return SwingUtilities.isEventDispatchThread()
          ? editor.area().getText()
          : onEdt(() -> editor.area().getText());
    } catch (Exception failure) {
      throw new AssertionError(failure);
    }
  }

  private List<String> shown() throws Exception {
    var grids = (EngineKits.Grids) onEdt(kit::reading);
    return grids.kit().sections().getFirst().cells();
  }

  private boolean pending() throws Exception {
    return onEdt(kit::pending);
  }

  private void undo() throws Exception {
    onEdt(() -> {
      editor.area().undoLastAction();
      return null;
    });
    settle();
  }

  private void redo() throws Exception {
    onEdt(() -> {
      editor.area().redoLastAction();
      return null;
    });
    settle();
  }

  private void release() throws Exception {
    onEdt(() -> {
      engine.release();
      return null;
    });
    settle();
  }

  /// Lets every answer the engine has given arrive, with what each leads to.
  private static void settle() throws Exception {
    for (int turn = 0; turn < 20; turn++) SwingUtilities.invokeAndWait(() -> {});
  }

  private void awaitReport(int count) throws Exception {
    long end = System.nanoTime() + 5_000_000_000L;
    while (onEdt(reports::size) < count) {
      assertTrue(System.nanoTime() < end, "no report");
      Thread.sleep(10);
    }
  }

  private static <T> T onEdt(Callable<T> task) throws Exception {
    var future = new FutureTask<>(task);
    SwingUtilities.invokeAndWait(future);
    return future.get();
  }
}
