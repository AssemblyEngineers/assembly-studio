package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Typing and painting go on while a checkpoint is restored. These edit a tab after the restore was
/// approved, either before it writes the files or after it wrote them and before the editor hears.
class RestoreEditsTest {
  private enum Moment {
    BEFORE_THE_WRITE,
    AFTER_THE_WRITE
  }

  private static final Path GATE = Path.of("gate.ae");
  private static final String BEFORE = "# Original gate\n";
  private static final String CHANGED = "# Edited gate\n";
  private static final String TYPED = "# Typed during the restore\n";
  private static final String PLANNED = "Planned on the kept text.";

  @TempDir Path temporary;

  @Test
  void typingBeforeTheRestoreWritesIsNotSavedOverTheRestoredFile() throws Exception {
    assertKeptOverRestoredFile(Moment.BEFORE_THE_WRITE);
  }

  @Test
  void typingAfterTheRestoreWroteIsNotSavedOverTheRestoredFile() throws Exception {
    assertKeptOverRestoredFile(Moment.AFTER_THE_WRITE);
  }

  private void assertKeptOverRestoredFile(Moment moment) throws Exception {
    try (var site = gate()) {
      review(site);
      var panel = site.view.editorPanel();
      var tab = open(site, GATE);
      restore(site, moment, () -> tab.editor.area().append(TYPED));

      assertEquals(BEFORE, Files.readString(site.root.resolve(GATE)));
      edt(() -> {
        assertTrue(panel.hasOpenTab(tab));
        assertEquals(CHANGED + TYPED, tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        return null;
      });
      assertSaveAsks(site, tab, BEFORE);
    }
  }

  @Test
  void typingBeforeTheRestoreDeletesAFileKeepsItsTab() throws Exception {
    assertKeptOverDeletedFile(Moment.BEFORE_THE_WRITE);
  }

  @Test
  void typingAfterTheRestoreDeletedAFileKeepsItsTab() throws Exception {
    assertKeptOverDeletedFile(Moment.AFTER_THE_WRITE);
  }

  private void assertKeptOverDeletedFile(Moment moment) throws Exception {
    var added = Path.of("shed.ae");
    try (var site = gate()) {
      run(site, "checkpoint.save");
      Files.writeString(site.root.resolve(added), CHANGED);
      comparison(site);
      var panel = site.view.editorPanel();
      var tab = open(site, added);
      restore(site, moment, () -> tab.editor.area().append(TYPED));

      assertFalse(Files.exists(site.root.resolve(added)));
      edt(() -> {
        assertTrue(panel.hasOpenTab(tab));
        assertEquals(CHANGED + TYPED, tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        return null;
      });
      assertTrue(
          site.status().contains("shed.ae was deleted. Your edits are still open."), site.status());
    }
  }

  @Test
  void paintingBeforeTheRestoreWritesIsNotSavedOverTheRestoredKit() throws Exception {
    assertPaintingKeptOverRestoredKit(Moment.BEFORE_THE_WRITE);
  }

  @Test
  void paintingAfterTheRestoreWroteIsNotSavedOverTheRestoredKit() throws Exception {
    assertPaintingKeptOverRestoredKit(Moment.AFTER_THE_WRITE);
  }

  private void assertPaintingKeptOverRestoredKit(Moment moment) throws Exception {
    var changed = KitSite.TEXT.replace("# a wall", "# A wall");
    try (var site = changedKit(changed)) {
      var editor = site.openGrid();
      var panel = site.view.editorPanel();
      var tab = edt(site::tab);
      restore(site, moment, () -> paint(editor));
      site.painted();

      assertEquals(KitSite.TEXT, site.text());
      var painted = changed.replace("|s.|", "|sw|");
      edt(() -> {
        assertTrue(panel.hasOpenTab(tab));
        assertEquals(painted, tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        return null;
      });
      assertSaveAsks(site, tab, KitSite.TEXT);
    }
  }

  @Test
  void paintingBeforeTheRestoreDeletesAKitKeepsItsTab() throws Exception {
    assertPaintingKeptOverDeletedKit(Moment.BEFORE_THE_WRITE);
  }

  @Test
  void paintingAfterTheRestoreDeletedAKitKeepsItsTab() throws Exception {
    assertPaintingKeptOverDeletedKit(Moment.AFTER_THE_WRITE);
  }

  private void assertPaintingKeptOverDeletedKit(Moment moment) throws Exception {
    try (var site = addedKit()) {
      var editor = site.openGrid();
      var panel = site.view.editorPanel();
      var tab = edt(site::tab);
      restore(site, moment, () -> paint(editor));
      site.painted();

      assertFalse(Files.exists(site.root.resolve(KitSite.KIT)));
      edt(() -> {
        assertTrue(panel.hasOpenTab(tab));
        assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        return null;
      });
      assertTrue(
          site.status().contains("wall.aekit was deleted. Your edits are still open."),
          site.status());
    }
  }

  @Test
  void aPressStillPaintingWhenTheRestoreDeletesItsKitKeepsTheTab() throws Exception {
    try (var site = addedKit()) {
      var editor = site.openGrid();
      var panel = site.view.editorPanel();
      var tab = edt(site::tab);
      restore(site, Moment.BEFORE_THE_WRITE, () -> mouse(editor, MouseEvent.MOUSE_PRESSED));

      edt(() -> {
        assertTrue(panel.hasOpenTab(tab), "the press keeps its tab");
        mouse(editor, MouseEvent.MOUSE_RELEASED);
        return null;
      });
      site.painted();
      edt(() -> {
        assertEquals(KitSite.TEXT.replace("|s.|", "|sw|"), tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        assertFalse(panel.kitDocument(tab).editing(), "the press is over");
        return null;
      });
    }
  }

  @Test
  void aPressStillPaintingWhenTheRestoreRewritesItsKitIsNotSavedOverIt() throws Exception {
    var changed = KitSite.TEXT.replace("# a wall", "# A wall");
    try (var site = changedKit(changed)) {
      var editor = site.openGrid();
      var tab = edt(site::tab);
      restore(site, Moment.BEFORE_THE_WRITE, () -> mouse(editor, MouseEvent.MOUSE_PRESSED));

      edt(() -> {
        mouse(editor, MouseEvent.MOUSE_RELEASED);
        return null;
      });
      site.painted();
      edt(() -> {
        assertEquals(changed.replace("|s.|", "|sw|"), tab.editor.area().getText());
        return null;
      });
      assertSaveAsks(site, tab, KitSite.TEXT);
    }
  }

  @Test
  void aGridChangeStillReadWhenTheRestoreDeletesItsKitKeepsTheTab() throws Exception {
    try (var site = addedKit()) {
      site.openGrid();
      var panel = site.view.editorPanel();
      var tab = edt(site::tab);
      var changed = changeDuringRestore(site, tab);

      edt(() -> {
        assertTrue(panel.hasOpenTab(tab), "the change keeps its tab");
        assertTrue(tab.buffer.dirty());
        site.engine.release();
        return null;
      });
      assertEquals(Optional.of(PLANNED), changed.get(10, TimeUnit.SECONDS));
      assertFalse(edt(() -> panel.kitDocument(tab).editing()));
    }
  }

  @Test
  void aGridChangeStillReadWhenTheRestoreRewritesItsKitStaysOnTheOldText() throws Exception {
    var written = KitSite.TEXT.replace("# a wall", "# A wall");
    try (var site = changedKit(written)) {
      site.openGrid();
      var panel = site.view.editorPanel();
      var tab = edt(site::tab);
      var changed = changeDuringRestore(site, tab);

      edt(() -> {
        assertEquals(written, tab.editor.area().getText());
        assertEquals(KitSite.TEXT, tab.buffer.diskChange());
        site.engine.release();
        return null;
      });
      assertEquals(Optional.of(PLANNED), changed.get(10, TimeUnit.SECONDS));
      assertFalse(edt(() -> panel.kitDocument(tab).editing()));
    }
  }

  @Test
  void aTabWhoseTypingWasUndoneShowsTheRestoredText() throws Exception {
    try (var site = gate()) {
      review(site);
      var tab = open(site, GATE);
      restore(
          site,
          Moment.BEFORE_THE_WRITE,
          () -> {
            tab.editor.area().append(TYPED);
            tab.editor.area().undoLastAction();
          });

      edt(() -> {
        assertEquals(BEFORE, tab.editor.area().getText());
        assertFalse(tab.buffer.dirty());
        assertNull(tab.buffer.diskChange());
        return null;
      });
    }
  }

  @Test
  void undoInATabKeptOverADeletionNeverReadsAsSaved() throws Exception {
    var added = Path.of("shed.ae");
    try (var site = gate()) {
      run(site, "checkpoint.save");
      Files.writeString(site.root.resolve(added), CHANGED);
      comparison(site);
      var tab = open(site, added);
      restore(site, Moment.BEFORE_THE_WRITE, () -> tab.editor.area().append(TYPED));

      edt(() -> {
        tab.editor.area().undoLastAction();
        assertEquals(CHANGED, tab.editor.area().getText());
        assertTrue(tab.buffer.dirty());
        return null;
      });
    }
  }

  @Test
  void theAccountOfARestoreNamesATabItCouldNotReload() throws Exception {
    try (var site = gate()) {
      review(site);
      open(site, GATE);
      restore(
          site,
          Moment.AFTER_THE_WRITE,
          () -> {
            try {
              Files.write(site.root.resolve(GATE), new byte[] {(byte) 0xff});
            } catch (IOException failure) {
              throw new UncheckedIOException(failure);
            }
          });

      assertTrue(site.status().contains("Studio couldn’t reload gate.ae"), site.status());
    }
  }

  /// Asks for a change of the kit while the restore runs. The engine holds its read of the text, so
  /// the change is still under way when the restore ends.
  private static CompletableFuture<Optional<String>> changeDuringRestore(
      KitSite site, EditorPanel.Tab tab) throws Exception {
    var changed = new AtomicReference<CompletableFuture<Optional<String>>>();
    restore(
        site,
        Moment.BEFORE_THE_WRITE,
        () -> {
          site.engine.hold();
          changed.set(
              site.view
                  .editorPanel()
                  .kitDocument(tab)
                  .change(
                      "A change",
                      () -> true,
                      before -> new KitDocument.Rewrite(null, null, null, PLANNED)));
        });
    return changed.get();
  }

  private static void mouse(KitEditor editor, int event) {
    var grid = editor.grid();
    int size = StudioTheme.px("row-height-compact");
    int edge = StudioTheme.px("stroke-focus");
    if (event == MouseEvent.MOUSE_PRESSED) editor.chooseFill("wood");
    grid.dispatchEvent(
        new MouseEvent(
            grid,
            event,
            0,
            0,
            edge + size + size / 2,
            edge + size / 2,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  /// A site whose checkpoint has no kit, with one added since and the comparison of the two.
  private KitSite addedKit() throws Exception {
    var directory = Files.createDirectories(temporary.resolve("added-kit"));
    FakeKitEngine.writeSite(directory, KitSite.TEXT);
    Files.delete(directory.resolve(KitSite.KIT));
    var site = KitSite.on(temporary, directory);
    run(site, "checkpoint.save");
    Files.writeString(site.root.resolve(KitSite.KIT), KitSite.TEXT);
    comparison(site);
    return site;
  }

  private static void paint(KitEditor editor) {
    editor.chooseFill("wood");
    editor.moveTo(1, 0);
    editor.paintCell();
  }

  /// A site with a checkpoint of its kit, the kit changed to `text` since and the comparison.
  private KitSite changedKit(String text) throws Exception {
    var site = KitSite.open(temporary, KitSite.TEXT);
    run(site, "checkpoint.save");
    Files.writeString(site.root.resolve(KitSite.KIT), text);
    comparison(site);
    return site;
  }

  private KitSite gate() throws Exception {
    var directory = Files.createDirectories(temporary.resolve("gate-site"));
    FakeKitEngine.writeSite(directory, KitSite.TEXT);
    Files.writeString(directory.resolve(GATE), BEFORE);
    return KitSite.on(temporary, directory);
  }

  /// A checkpoint of the gate as it was, the gate changed since, and the comparison of the two.
  private static void review(KitSite site) throws Exception {
    run(site, "checkpoint.save");
    Files.writeString(site.root.resolve(GATE), CHANGED);
    comparison(site);
  }

  private static void comparison(KitSite site) throws Exception {
    run(site, "proposal.review");
    awaitState(() -> site.view.unavailableReason("proposal.reject") == null, "the comparison");
  }

  private static void run(KitSite site, String action) throws Exception {
    var review = proposals(site.view.proposals());
    awaitState(() -> site.view.unavailableReason(action) == null, action);
    edt(() -> {
      site.view.run(action);
      return null;
    });
    awaitState(() -> !review.busy(), action + " to finish");
  }

  private static EditorPanel.Tab open(KitSite site, Path file) throws Exception {
    var panel = site.view.editorPanel();
    edt(() -> {
      panel.open(file);
      return null;
    });
    awaitState(() -> !panel.isBusy() && panel.selectPath(file), "the editor for " + file);
    return edt(panel::current);
  }

  /// Restores the checkpoint under review, and runs `edit` on the event thread at `moment`, which
  /// is after the restore was approved and before the editor hears that it ended.
  private static void restore(KitSite site, Moment moment, Runnable edit) throws Exception {
    var review = proposals(site.view.proposals());
    var admitted = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var written = new CompletableFuture<Void>();
    try {
      edt(() -> {
        review.confirmationForTest((plan, unsaved) -> {
          review.holdWorkerForTest(release);
          admitted.complete(null);
          return true;
        });
        site.view.run(ReviewTestHooks.REJECT);
        return null;
      });
      admitted.get(10, TimeUnit.SECONDS);
      edt(() -> {
        if (moment == Moment.AFTER_THE_WRITE) {
          // The restore publishes on this thread, so it can't until this returns.
          review.afterWorkerForTest(() -> written.complete(null));
          release.complete(null);
          written.get(10, TimeUnit.SECONDS);
        }
        edit.run();
        return null;
      });
    } finally {
      release.complete(null);
    }
    var panel = site.view.editorPanel();
    awaitState(() -> !review.busy() && !panel.isBusy() && !panel.writes().pending(), "the restore");
  }

  /// Saving a text kept over a restored file asks as for a file another program changed, and
  /// cancelling leaves the restored file.
  private static void assertSaveAsks(KitSite site, EditorPanel.Tab tab, String restored)
      throws Exception {
    var file = tab.editor.file();
    var asked = new CompletableFuture<Path>();
    site.standIns.saveConflict.set(path -> {
      asked.complete(path);
      return StandIns.KEEP;
    });
    var panel = site.view.editorPanel();
    edt(() -> {
      assertEquals(restored, tab.buffer.savedText());
      assertEquals(restored, tab.buffer.diskChange());
      assertTrue(panel.selectPath(file));
      site.view.run("file.save");
      return null;
    });
    assertEquals(file, asked.get(10, TimeUnit.SECONDS));
    awaitState(() -> !panel.isBusy() && !panel.writes().pending(), "the save to end");
    assertEquals(restored, Files.readString(site.root.resolve(file)));
  }
}
