package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.documents.StudioDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorBufferTest {
  @TempDir Path site;

  @Test
  void completedSaveLeavesNewerTextInTheCloseSnapshot() throws IOException {
    var file = fixture();
    file.edit("first edit");
    var save = file.buffer().captureSave();
    var approved = file.buffer().snapshot();
    file.edit("newer edit");

    assertTrue(save.write(null).isEmpty());
    file.buffer().saved(save.text());

    assertEquals("first edit", Files.readString(file.path()));
    assertTrue(file.buffer().dirty());
    var current = file.buffer().snapshot();
    assertEquals("newer edit", current.text());
    assertEquals("first edit", current.savedText());
    assertNotEquals(approved, current);
  }

  @Test
  void revertingTextDoesNotMakeAStagedReloadCurrentAgain() throws IOException {
    var file = fixture();
    var buffer = file.buffer();
    var guard = buffer.guardReload(7);
    var clean = buffer.snapshot();
    Files.writeString(file.path(), "external version");
    var staged = guard.document().readReload();
    file.edit("transient edit");
    file.edit("original");

    assertFalse(buffer.dirty());
    assertFalse(guard.appliesTo(buffer, 7));
    assertFalse(buffer.stillClean(clean.revision(), clean.text(), clean.savedText()));
    assertFalse(buffer.document().holds(staged));
    assertTrue(buffer.captureSave().write(null).isPresent());
  }

  /// A kit's painted cells are work before the text holds them, so nothing may treat the tab they
  /// are headed for as the clean one it saw earlier.
  @Test
  void aBufferWithEditsOnTheirWayIsNotStillClean() throws IOException {
    var buffer = fixture().buffer();
    var clean = buffer.snapshot();
    var coming = new AtomicBoolean();
    buffer.countComing(coming::get);
    assertTrue(buffer.stillClean(clean.revision(), clean.text(), clean.savedText()));

    coming.set(true);

    assertFalse(buffer.stillClean(clean.revision(), clean.text(), clean.savedText()));
  }

  @Test
  void selectionChangesAndReplacementDocumentsInvalidateReload() throws IOException {
    var file = fixture();
    var buffer = file.buffer();
    var guard = buffer.guardReload(7);

    buffer.caretMoved();
    assertTrue(guard.appliesTo(buffer, 7));
    assertFalse(guard.appliesTo(buffer, 9));
    assertFalse(guard.appliesTo(null, 7));

    buffer.replaceDocument(StudioDocument.open(file.path()));
    assertFalse(guard.appliesTo(buffer, 7));
  }

  @Test
  void acknowledgingDiskTextSupersedesAReadEvenWithoutABanner() throws IOException {
    var buffer = fixture().buffer();
    long before = buffer.diskDecisionRevision();

    buffer.keepOver("reviewed text");
    long acknowledged = buffer.diskDecisionRevision();
    assertNotEquals(before, acknowledged);

    buffer.keepOver("reviewed text");
    assertEquals(acknowledged, buffer.diskDecisionRevision());
  }

  @Test
  void aKeptTextIsUnsavedAgainstTheLatestTextSeenOnDisk() throws IOException {
    var file = fixture();
    var buffer = file.buffer();
    buffer.keepOver("kept over");
    assertTrue(buffer.dirty(), "the text is what was saved, and the file holds another");

    buffer.showDiskChange("written since");
    file.edit("kept over");
    assertTrue(buffer.dirty(), "the file no longer holds the version kept over");

    file.edit("written since");
    var clean = buffer.snapshot();
    assertFalse(buffer.dirty());
    assertTrue(buffer.stillClean(clean.revision(), clean.text(), clean.savedText()));

    file.edit("original");
    var saved = buffer.snapshot();
    assertFalse(buffer.stillClean(saved.revision(), saved.text(), saved.savedText()));
  }

  @Test
  void undoOfDiscardRestoresThePreviousConflictBaseline() throws IOException {
    var file = fixture();
    var buffer = file.buffer();
    file.edit("my edits");
    var kept = buffer.reloadState();
    Files.writeString(file.path(), "external version");
    buffer.publishReload(buffer.document().readReload());
    file.edit("external version");
    var reloaded = buffer.reloadState();

    assertTrue(buffer.restoreReload(reloaded, kept, reloaded.savedText()));
    file.edit(kept.text());

    assertEquals("original", buffer.savedText());
    assertTrue(buffer.dirty());
    assertTrue(buffer.keptOver("external version"));
    assertFalse(buffer.keptOver("another external change"));
    assertTrue(buffer.captureSave().write(null).isPresent());
  }

  @Test
  void undoOfDiscardRestoresConfirmedAbsenceEvenWhenTheTextMatches() throws IOException {
    var file = fixture();
    var buffer = file.buffer();
    Files.delete(file.path());
    buffer.removedDuringEdit();
    var missing = buffer.reloadState();
    assertTrue(buffer.dirty());

    Files.writeString(file.path(), "original");
    var recreated = buffer.document().readReload();
    assertFalse(buffer.document().holds(recreated));
    buffer.publishReload(recreated);
    var reloaded = buffer.reloadState();
    assertFalse(buffer.dirty());

    assertTrue(buffer.restoreReload(reloaded, missing, reloaded.savedText()));
    assertTrue(buffer.dirty());
    assertTrue(buffer.captureSave().write(null).isPresent());
    assertEquals("original", Files.readString(file.path()));

    Files.delete(file.path());
    var save = buffer.captureSave();
    assertTrue(save.write(null).isEmpty());
    buffer.saved(save.text());
    assertEquals("original", Files.readString(file.path()));
    assertFalse(buffer.dirty());
  }

  private Fixture fixture() throws IOException {
    var relative = Path.of("site.ae");
    var path = Files.writeString(site.resolve(relative), "original");
    var source = new AtomicReference<>("original");
    var buffer = new EditorBuffer(StudioDocument.openInSite(site, relative), source::get);
    return new Fixture(path, source, buffer);
  }

  private record Fixture(Path path, AtomicReference<String> source, EditorBuffer buffer) {
    void edit(String text) {
      source.set(text);
      buffer.edited();
    }
  }
}
