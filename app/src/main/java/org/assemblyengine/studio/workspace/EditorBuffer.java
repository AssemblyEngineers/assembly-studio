package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Supplier;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;

/// The event thread owns the live text and revision of one tab. A save can advance the saved text
/// to an earlier revision while the live text keeps moving. The disk baseline belongs to the
/// StudioDocument and follows the bytes that were actually loaded or written.
final class EditorBuffer {
  private final Supplier<String> source;
  private StudioDocument document;
  private String savedText;
  private String diskChange;
  // Suppress a banner only for the exact text acknowledged by the builder or by Review.
  private String keptOver;
  private long editRevision;
  private long caretRevision;
  private long textRevision = -1;
  private String cachedText;
  private String comparedWith;
  private boolean dirty;
  private boolean removed;

  EditorBuffer(StudioDocument document, Supplier<String> source) {
    this.document = document;
    this.source = source;
    savedText = document.text();
  }

  StudioDocument document() {
    return document;
  }

  /// Rename replaces the checked file handle and the saved text together.
  void replaceDocument(StudioDocument replacement) {
    document = replacement;
    savedText = replacement.text();
    removed = false;
  }

  void publishReload(StudioDocument.ReloadSnapshot staged) {
    document.publishReload(staged);
    saved(document.text());
  }

  // Checkpoint restore retains the banner state until the next disk reconciliation.
  void publishCheckpoint(StudioDocument.ReloadSnapshot staged) {
    document.publishReload(staged);
    savedText = document.text();
    removed = false;
  }

  /// A restore removed the file after the builder resumed editing. Even undoing that typing cannot
  /// make the old saved text clean while the disk file is absent.
  void removedDuringEdit() {
    removed = true;
    diskChange = null;
    keptOver = null;
  }

  long editRevision() {
    return editRevision;
  }

  void edited() {
    editRevision++;
  }

  long caretRevision() {
    return caretRevision;
  }

  void caretMoved() {
    caretRevision++;
  }

  /// One copy per edit revision for refreshes and language-server notifications.
  String text() {
    if (textRevision != editRevision) {
      cachedText = liveText();
      textRevision = editRevision;
      comparedWith = null;
    }
    return cachedText;
  }

  /// A synchronous capture can run before Swing has delivered the document event.
  String liveText() {
    return source.get();
  }

  boolean dirty() {
    var text = text();
    if (comparedWith != savedText) {
      dirty = !text.equals(savedText);
      comparedWith = savedText;
    }
    return removed || dirty;
  }

  String savedText() {
    return savedText;
  }

  void saved(String snapshot) {
    savedText = snapshot;
    removed = false;
    diskChange = null;
    keptOver = null;
  }

  String diskChange() {
    return diskChange;
  }

  boolean showDiskChange(String disk) {
    if (Objects.equals(diskChange, disk)) return false;
    diskChange = disk;
    return true;
  }

  void keepOver(String disk) {
    keptOver = disk;
  }

  boolean keptOver(String disk) {
    return disk.equals(keptOver);
  }

  record Snapshot(long revision, String text, String savedText) {}

  Snapshot snapshot() {
    return new Snapshot(editRevision, liveText(), savedText);
  }

  boolean stillClean(long revision, String expectedText, String expectedSaved) {
    return !removed
        && editRevision == revision
        && liveText().equals(expectedText)
        && savedText.equals(expectedSaved)
        && expectedText.equals(expectedSaved);
  }

  SaveSnapshot captureSave() {
    return new SaveSnapshot(document, liveText());
  }

  /// The queue serializes the write for the same document. The captured text stays fixed until the
  /// write is published, even while document events advance the live revision.
  record SaveSnapshot(StudioDocument document, String text) {
    SaveResult write(boolean overwrite) throws IOException {
      document.setText(text);
      if (!overwrite) return document.save();
      document.overwrite();
      return SaveResult.SAVED;
    }
  }

  /// A reload can discard only the revision and selection on which it was started.
  ReloadGuard guardReload(long selectionRevision) {
    return new ReloadGuard(this, document, editRevision, selectionRevision);
  }

  record ReloadGuard(
      EditorBuffer owner, StudioDocument document, long editRevision, long selectionRevision) {
    boolean appliesTo(EditorBuffer selected, long currentSelection) {
      return owner == selected
          && owner.document == document
          && owner.editRevision == editRevision
          && selectionRevision == currentSelection;
    }
  }

  /// Undo needs both the edited text and the disk version against which the next save will check.
  record ReloadState(
      StudioDocument document,
      StudioDocument.AdoptionBaseline baseline,
      String savedText,
      String text) {}

  ReloadState reloadState() {
    return new ReloadState(document, document.adoptionBaseline(), savedText, liveText());
  }

  boolean restoreReload(ReloadState from, ReloadState to, String acknowledgedDisk) {
    if (document != from.document()
        || !savedText.equals(from.savedText())
        || !liveText().equals(from.text())) return false;
    document.restore(to.baseline());
    saved(to.savedText());
    keepOver(acknowledgedDisk);
    return true;
  }
}
