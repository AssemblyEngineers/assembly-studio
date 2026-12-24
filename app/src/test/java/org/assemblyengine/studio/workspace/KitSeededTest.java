package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Strokes, typing, undo, redo, saves, changes on disk, switches and late answers in an order drawn
/// from a seed. A model of the text, the file and the history follows each step, and wherever no
/// answer is awaited the text, the grid and the file must be what the model says.
class KitSeededTest {
  private static final String START =
      """
      # a wall
      stone=s wood=w
      [wall]
      left |s..| right
      left |..w| right
      """;
  private static final int WIDTH = 3;
  private static final int CELLS = 6;
  private static final List<String> PAINTS = List.of("stone", "wood", "");
  private static final String BROKEN = "!broken\n";
  private static final int STEPS = 120;

  @TempDir Path temporary;

  /// What waits behind the first stroke on its way.
  private sealed interface Waiting {}

  private record Stroke(int cell, String from, String to) implements Waiting {}

  private enum Step implements Waiting {
    UNDO,
    REDO,
    SAVE
  }

  private final List<String> log = new ArrayList<>();
  private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
  // The history since the file was last read into the text. Nothing is undone past that.
  private final ArrayDeque<String> undone = new ArrayDeque<>();
  private final ArrayDeque<String> redone = new ArrayDeque<>();
  private String text = START;
  private String file = START;
  // What the tab last read from the file or wrote to it.
  private String saved = START;
  // Set while the builder's version is kept over a file that changed. A save of the tab then asks
  // and writes, even when undo has taken the text back to what was last read. Save kit, which the
  // grid has, is not offered for a tab with nothing unsaved.
  private boolean kept;
  private boolean held;
  private boolean onGrid;
  private int writes;
  private KitSite site;
  private EditorPanel.Tab tab;

  @ParameterizedTest
  @ValueSource(longs = {1, 2, 3, 4, 5, 6, 25, 26, 30, 37, 65, 121})
  void theTextTheGridAndTheFileAgreeWhereverNothingIsAwaited(long seed) throws Exception {
    var random = new Random(seed);
    try (var opened = KitSite.open(temporary, START)) {
      site = opened;
      site.view.stopWatchingSiteForTest();
      site.standIns.saveConflict.set(path -> KitEditor.OVERWRITE);
      site.standIns.saveFailure.set(outcome -> {});
      site.openGrid();
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(() -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      tab = edt(site::tab);
      settle();

      for (int step = 0; step < STEPS; step++) {
        int draw = random.nextInt(100);
        if (draw < 30) stroke(random);
        else if (draw < 44) type(random);
        else if (draw < 54) history(false);
        else if (draw < 60) history(true);
        else if (draw < 68) save();
        else if (draw < 75) changeOnDisk(random);
        else if (draw < 82) switchView();
        else if (draw < 90) hold();
        else release(random);
        if (!held) settle();
      }
      release(random);
      settle();
      save();
      settle();
      assertEquals(text, Files.readString(site.root.resolve(KitSite.KIT)), history());
    }
  }

  private void stroke(Random random) throws Exception {
    int cell = random.nextInt(CELLS);
    int choice = random.nextInt(PAINTS.size() - 1);
    var made =
        edt(() -> {
          var editor = grid();
          if (editor == null) return null;
          var from = editor.kit().sections().getFirst().cells().get(cell);
          var to = PAINTS.stream().filter(paint -> !paint.equals(from)).toList().get(choice);
          editor.chooseFill(to);
          editor.moveTo(cell % WIDTH, cell / WIDTH);
          editor.paintCell();
          return new Stroke(cell, from, to);
        });
    if (made == null) return;
    log.add("paint cell " + cell + " " + made.from() + " -> " + made.to());
    waiting.add(made);
  }

  /// The grid on screen, or null while the text reads as no kit. Call it on the event thread.
  private KitEditor grid() {
    var document = site.view.editorPanel().kitDocument(tab);
    if (!(document.reading() instanceof EngineKits.Grids)) return null;
    var editors = site.view.kitPanes().editors();
    return editors.isEmpty() ? null : editors.getFirst();
  }

  private void type(Random random) throws Exception {
    var next =
        switch (random.nextInt(4)) {
          case 0 -> text.replaceFirst("(?m)^# .*$", "# typed " + ++writes);
          case 1 ->
              withCell(text, random.nextInt(CELLS), PAINTS.get(random.nextInt(PAINTS.size())));
          case 2 -> text.contains(BROKEN) ? text.replace(BROKEN, "") : text + BROKEN;
          // A comment above the rows moves every one of them.
          default -> "# added " + ++writes + "\n" + text;
        };
    if (next.equals(text)) return;
    log.add("type " + next.replace("\n", "\\n"));
    var typed = next;
    edt(() -> {
      var area = tab.editor.area();
      tab.editor.asStep(
          "Typing", () -> area.replaceRange(typed, 0, area.getDocument().getLength()));
      return null;
    });
    edit(typed);
  }

  private void edit(String next) {
    undone.push(text);
    redone.clear();
    text = next;
  }

  private void history(boolean redo) throws Exception {
    // How deep each side of the history will be once what waits has happened.
    int back = undone.size();
    int forth = redone.size();
    for (var each : waiting) {
      if (each instanceof Stroke) {
        back++;
        forth = 0;
      } else if (each == Step.UNDO) {
        back--;
        forth++;
      } else if (each == Step.REDO) {
        back++;
        forth--;
      }
    }
    if ((redo ? forth : back) == 0) return;
    log.add(redo ? "redo" : "undo");
    edt(() -> {
      if (redo) tab.editor.area().redoLastAction();
      else tab.editor.area().undoLastAction();
      return null;
    });
    if (waiting.isEmpty()) apply(redo ? Step.REDO : Step.UNDO);
    else waiting.add(redo ? Step.REDO : Step.UNDO);
  }

  private void apply(Step step) {
    switch (step) {
      case UNDO -> {
        redone.push(text);
        text = undone.pop();
      }
      case REDO -> {
        undone.push(text);
        text = redone.pop();
      }
      case SAVE -> {
        // A tab with nothing unsaved writes nothing, whatever the file holds by now.
        if (text.equals(saved) && !kept) return;
        file = text;
        saved = text;
        kept = false;
      }
    }
  }

  private void save() throws Exception {
    if (waiting.contains(Step.SAVE)) return;
    log.add("save");
    edt(() -> {
      site.view.run("file.save");
      return null;
    });
    if (waiting.isEmpty()) {
      if (!onGrid || !text.equals(saved)) apply(Step.SAVE);
      // Nothing is painted, so the save waits for no answer and only has to be written.
      awaitState(() -> !site.view.editorPanel().isBusy(), "the save" + history());
    } else waiting.add(Step.SAVE);
  }

  /// Another program writes the file. A tab with nothing unsaved follows it. Any other keeps its
  /// text and is told to keep it or to take the file's.
  private void changeOnDisk(Random random) throws Exception {
    if (waiting.contains(Step.SAVE)) return;
    var written = file.replaceFirst("(?m)^# .*$", "# disk " + ++writes);
    if (random.nextBoolean())
      written = withCell(written, random.nextInt(CELLS), PAINTS.get(random.nextInt(PAINTS.size())));
    boolean dirty = !text.equals(saved) || !waiting.isEmpty();
    boolean keep = dirty && random.nextBoolean();
    log.add("disk " + (dirty ? keep ? "kept " : "reloaded " : "followed ") + writes);
    Files.writeString(site.root.resolve(KitSite.KIT), written);
    edt(() -> {
      site.view.editorPanel().followDisk();
      return null;
    });
    file = written;
    if (dirty) {
      awaitState(() -> site.view.editorPanel().currentChangedOnDisk(), "the conflict" + history());
      edt(() -> {
        site.view.run(keep ? "file.keep-my-version" : "file.reload-from-disk");
        return null;
      });
      awaitState(() -> !site.view.editorPanel().currentChangedOnDisk(), "its end" + history());
      // A kept version is still unsaved against what was last read, so undoing back to that
      // leaves nothing to save, as in any text file.
      if (keep) {
        kept = true;
        return;
      }
      // The painted cells go with the edits that are dropped.
      waiting.clear();
    }
    var read = written;
    awaitState(() -> read.equals(tab.editor.area().getText()), "the file in the tab" + history());
    text = written;
    saved = written;
    kept = false;
    undone.clear();
    redone.clear();
  }

  private void switchView() throws Exception {
    log.add(onGrid ? "switch to the text" : "switch to the grid");
    edt(() -> {
      var editor = grid();
      if (editor == null) return null;
      Component owner = onGrid ? editor : null;
      site.view.kitPanes().focusOwnerForTest(() -> owner);
      site.view.run("kit.switch-view");
      onGrid = !onGrid;
      var next = onGrid ? editor : null;
      site.view.kitPanes().focusOwnerForTest(() -> next);
      return null;
    });
  }

  private void hold() {
    if (held) return;
    log.add("hold the answers");
    site.engine.hold();
    held = true;
  }

  private void release(Random random) {
    if (!held) return;
    boolean newestFirst = random.nextBoolean();
    log.add(newestFirst ? "answer, newest first" : "answer");
    if (newestFirst) site.engine.releaseNewestFirst();
    else site.engine.release();
    held = false;
  }

  private void take(Step step) {
    // A save waits for every cell painted by the time it would write, those painted since it was
    // asked for too, as it takes in what was typed since.
    if (step == Step.SAVE && waiting.stream().anyMatch(each -> each instanceof Stroke))
      waiting.add(step);
    // Over a kept version the save asks, and a step behind it has changed the text by the time
    // the write meets the changed file. Studio says so and writes nothing.
    else if (step != Step.SAVE || !kept || !historyNext()) apply(step);
  }

  private boolean historyNext() {
    return waiting.peek() == Step.UNDO || waiting.peek() == Step.REDO;
  }

  /// A stroke for cells the text no longer holds is given up, with all that waits behind it.
  private void take(Stroke stroke) {
    if (text.contains(BROKEN) || !cell(text, stroke.cell()).equals(stroke.from())) waiting.clear();
    else edit(withCell(text, stroke.cell(), stroke.to()));
  }

  /// Has the model take what waited, in order, and compares once the window has too.
  private void settle() throws Exception {
    while (!waiting.isEmpty()) {
      var next = waiting.removeFirst();
      if (next instanceof Step step) take(step);
      else if (next instanceof Stroke stroke) take(stroke);
    }
    awaitState(
        () -> {
          var document = document();
          return !document.pending()
              && !site.view.editorPanel().isBusy()
              && document.current()
              && text.equals(tab.editor.area().getText());
        },
        "the text to be " + text.replace("\n", "\\n") + history());
    try {
      awaitState(() -> file.equals(read()), "the file");
    } catch (AssertionError timedOut) {
      throw new AssertionError(
          "the file holds\n" + read() + "status " + site.status() + history(), timedOut);
    }
    SwingUtilities.invokeAndWait(() -> {});
    edt(() -> {
      assertEquals(text, tab.editor.area().getText(), history());
      assertEquals(
          !text.equals(saved),
          site.view.editorPanel().dirtyFiles().stream()
              .anyMatch(path -> path.endsWith(KitSite.KIT)),
          "unsaved" + history());
      if (text.contains(BROKEN)) {
        assertTrue(document().reading() instanceof EngineKits.Findings, "findings" + history());
      } else {
        var expected = new ArrayList<String>();
        for (int at = 0; at < CELLS; at++) expected.add(cell(text, at));
        assertEquals(expected, grid().kit().sections().getFirst().cells(), "the grid" + history());
      }
      return null;
    });
  }

  private KitDocument document() {
    return site.view.editorPanel().kitDocument(tab);
  }

  private String read() {
    try {
      return Files.readString(site.root.resolve(KitSite.KIT));
    } catch (IOException failure) {
      // A file caught while it is replaced. The wait looks again.
      return null;
    }
  }

  private String history() {
    return "\nafter\n  " + String.join("\n  ", log);
  }

  private static int rowStart(String text, int row) {
    int at = text.indexOf("left |");
    if (row == 1) at = text.indexOf("left |", at + 1);
    return at + "left |".length();
  }

  private static String cell(String text, int cell) {
    char letter = text.charAt(rowStart(text, cell / WIDTH) + cell % WIDTH);
    return letter == 's' ? "stone" : letter == 'w' ? "wood" : "";
  }

  private static String withCell(String text, int cell, String paint) {
    int at = rowStart(text, cell / WIDTH) + cell % WIDTH;
    var letter = paint.isEmpty() ? "." : paint.substring(0, 1);
    return text.substring(0, at) + letter + text.substring(at + 1);
  }
}
