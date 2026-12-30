package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.SaveConflict;
import org.jspecify.annotations.Nullable;

/// The event thread owns the live text and revision of one tab. A save can advance the saved text
/// to an earlier revision while the live text keeps moving. The disk baseline belongs to the
/// StudioDocument and follows the file version confirmed by each operation.
public final class EditorBuffer {
  private final Supplier<String> source;
  private StudioDocument document;
  private String savedText;

  // A new observation after a conflict is settled is a new decision, even for identical bytes.
  /// The text on disk that differs from a file's unsaved edits.
  public record DiskConflict(String text) {}

  private @Nullable DiskConflict conflict;
  // Suppress a banner only for the exact text acknowledged by the builder or by Review.
  private @Nullable String keptOver;
  private long editRevision;
  private long baselineRevision;
  private long diskDecisionRevision;
  private long caretRevision;
  private long textRevision = -1;
  private @Nullable String cachedText;
  private @Nullable String comparedWith;
  private boolean dirty;
  private boolean removed;
  // Whether edits are on their way into the text, which the buffer holds no part of yet.
  private BooleanSupplier coming = () -> false;

  EditorBuffer(StudioDocument document, Supplier<String> source) {
    this.document = document;
    this.source = source;
    savedText = document.text();
  }

  /// Counts `edits` that are not in the text yet as unsaved work, as a kit's painted cells are
  /// until the engine has turned them into text.
  void countComing(BooleanSupplier edits) {
    coming = Objects.requireNonNull(edits);
  }

  public StudioDocument document() {
    return document;
  }

  /// Rename replaces the checked file handle and the saved text together.
  public void replaceDocument(StudioDocument replacement) {
    document = replacement;
    saved(replacement.text());
  }

  void publishReload(StudioDocument.ReloadSnapshot staged) {
    document.publishReload(staged);
    saved(document.text());
  }

  /// Keep the text available to history after a confirmed deletion. Even undoing all typing leaves
  /// a draft to save while the disk file is absent.
  void removedDuringEdit() {
    document.publishDeletion();
    removed = true;
    baselineChanged();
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
  public String text() {
    if (textRevision != editRevision) {
      cachedText = liveText();
      textRevision = editRevision;
      comparedWith = null;
    }
    // textRevision starts behind editRevision, so the first call reads the text.
    return Objects.requireNonNull(cachedText);
  }

  /// A synchronous capture can run before Swing has delivered the document event.
  String liveText() {
    return source.get();
  }

  public boolean dirty() {
    return coming.getAsBoolean() || textDirty();
  }

  /// Whether the tab holds unsaved work of its own, a deleted file's text included.
  boolean textDirty() {
    boolean changed = differs();
    return removed || changed;
  }

  /// Whether the text holds work its file may not.
  boolean differs() {
    var text = text();
    var against = unsavedAgainst();
    if (comparedWith != against) {
      dirty = !text.equals(against);
      comparedWith = against;
    }
    return dirty;
  }

  /// What the text is unsaved against: what was last read or saved, or, where the builder kept
  /// their text over a file that changed, what the file holds now. Undo can take a kept text back
  /// to what was saved while the file holds something else.
  private String unsavedAgainst() {
    if (keptOver == null) return savedText;
    return conflict == null ? keptOver : conflict.text();
  }

  public String savedText() {
    return savedText;
  }

  void saved(String snapshot) {
    savedText = snapshot;
    removed = false;
    baselineChanged();
  }

  private void baselineChanged() {
    baselineRevision++;
    diskDecisionRevision++;
    conflict = null;
    keptOver = null;
  }

  /// A watcher read can follow typing, but it must be refreshed after a baseline or disk decision
  /// changes. An empty banner can hide a conflict that was both raised and settled during the read.
  long diskDecisionRevision() {
    return diskDecisionRevision;
  }

  public @Nullable DiskConflict conflict() {
    return conflict;
  }

  public @Nullable String diskChange() {
    return conflict == null ? null : conflict.text();
  }

  public boolean showDiskChange(@Nullable String disk) {
    if (Objects.equals(diskChange(), disk)) return false;
    conflict = disk == null ? null : new DiskConflict(disk);
    diskDecisionRevision++;
    return true;
  }

  /// @param disk the file's text that the tab's own is kept over, or null for none
  /// @return whether that changed
  boolean keepOver(@Nullable String disk) {
    if (Objects.equals(keptOver, disk)) return false;
    keptOver = disk;
    diskDecisionRevision++;
    return true;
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
        && !coming.getAsBoolean()
        && editRevision == revision
        && liveText().equals(expectedText)
        && savedText.equals(expectedSaved)
        && expectedText.equals(unsavedAgainst());
  }

  SaveSnapshot captureSave() {
    return new SaveSnapshot(document, liveText());
  }

  /// The queue serializes the write for the same document. The captured text stays fixed until the
  /// write is published, even while document events advance the live revision.
  public record SaveSnapshot(StudioDocument document, String text) {
    public Optional<SaveConflict> write(@Nullable SaveConflict approved) throws IOException {
      document.setText(text);
      // A kit's folder can be gone, as after a checkout of a branch without it.
      if (document.path().toString().endsWith(".aekit"))
        return approved == null
            ? document.trySaveRemakingFolder()
            : document.tryOverwriteRemakingFolder(approved);
      return approved == null ? document.trySave() : document.tryOverwrite(approved);
    }
  }

  /// A disk decision belongs to the draft, its saved baseline and the selection. A save can settle
  /// a conflict without changing a single character of the draft.
  public ReloadGuard guardReload(long selectionRevision) {
    return new ReloadGuard(this, document, editRevision, baselineRevision, selectionRevision);
  }

  record ReloadGuard(
      EditorBuffer owner,
      StudioDocument document,
      long editRevision,
      long baselineRevision,
      long selectionRevision) {
    boolean appliesTo(@Nullable EditorBuffer selected, long currentSelection) {
      return owner == selected
          && owner.document == document
          && owner.editRevision == editRevision
          && owner.baselineRevision == baselineRevision
          && selectionRevision == currentSelection;
    }
  }

  /// Undo also restores the published absence, which keeps even unchanged text dirty.
  record ReloadState(
      StudioDocument document,
      StudioDocument.AdoptionBaseline baseline,
      String savedText,
      String text,
      boolean removed) {}

  ReloadState reloadState() {
    return new ReloadState(document, document.adoptionBaseline(), savedText, liveText(), removed);
  }

  boolean restoreReload(ReloadState from, ReloadState to, @Nullable String acknowledgedDisk) {
    if (document != from.document()
        || removed != from.removed()
        || !savedText.equals(from.savedText())
        || !liveText().equals(from.text())) return false;
    document.restore(to.baseline());
    savedText = to.savedText();
    removed = to.removed();
    baselineChanged();
    keepOver(acknowledgedDisk);
    return true;
  }
}
