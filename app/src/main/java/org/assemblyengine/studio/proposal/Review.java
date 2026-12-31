package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.jspecify.annotations.Nullable;

/// What a reviewer looks at: the files and the design cells that changed since the checkpoint of an
/// open proposal.
///
/// @param checkpoint the id of the checkpoint the changes are measured against
/// @param created when that checkpoint was taken
/// @param compared changed files and previously unnamed inputs used by this revision
/// @param design the changes by element and by cell, or empty when there is no cell comparison to
///   show
/// @param designNote what to say about `design`: why it is empty, or a caution about the cells it
///   is made from, or the empty string
/// @param before the checkpoint's saved cells or cells later rebuilt from its files
/// @param after the current design cells, or the saved proposed cells of a held comparison
/// @param annotations the comments already sent back with this site
/// @param beforeUnread why the checkpoint cells are absent or unreadable, when that is known
/// @param afterUnread why the current or held proposed cells are absent or unreadable
/// @param beforeReadAgain whether `before` was not kept by the checkpoint but read later from the
///   checkpoint's own files with the inputs chosen now
/// @param beforeAgain where reading the checkpoint's cells again stands, when the inputs chosen now
///   allow it: Before then says that rather than why the checkpoint kept none
public record Review(
    long checkpoint,
    Instant created,
    ComparedFiles compared,
    Optional<DesignChanges> design,
    String designNote,
    Optional<DesignCellsFile> before,
    Optional<DesignCellsFile> after,
    List<Annotation> annotations,
    Optional<Unread> beforeUnread,
    Optional<Unread> afterUnread,
    boolean beforeReadAgain,
    Optional<Again> beforeAgain) {
  /// The design note when today's cells could not be read, which Review offers to retry.
  public static final String CELLS_UNREAD = "Studio couldn’t read the cells for this comparison.";

  /// Why a set of design cells could not be read.
  ///
  /// @param reason a sentence for the reviewer that says what to change, if anything
  /// @param detail the exact answer, such as the engine's refusal, for the Details area
  public record Unread(String reason, String detail) {}

  /// Where reading a checkpoint's cells again stands.
  ///
  /// @param says the sentence Before shows
  /// @param detail the exact failure, for the Details area, or blank
  /// @param retry whether Retry can read them again
  public record Again(String says, String detail, boolean retry) {}

  /// A design can begin using an existing input without editing it. Accept checks the fingerprint
  /// shown for that input. It does not become an edit that Undo can remove.
  ///
  /// @param leftAlone the kits Review cannot show and Undo leaves as they are
  /// @param unnamedKits the changed kits no design names, which change no cell
  /// @param unrestored the kits among `leftAlone` whose bytes the checkpoint holds
  public record ComparedFiles(
      List<FileDiff> changes,
      Map<String, String> referencedData,
      List<LeftAlone> leftAlone,
      Set<String> unnamedKits,
      List<LeftAlone> unrestored) {
    public ComparedFiles {
      changes = List.copyOf(changes);
      referencedData = Map.copyOf(referencedData);
      leftAlone = List.copyOf(leftAlone);
      unnamedKits = Set.copyOf(unnamedKits);
      unrestored = List.copyOf(unrestored);
    }

    public ComparedFiles(List<FileDiff> changes, Map<String, String> referencedData) {
      this(changes, referencedData, List.of(), Set.of(), List.of());
    }
  }

  public List<FileDiff> files() {
    return compared.changes();
  }

  /// The same paths must be presented for approval and used to restore the selected changes.
  public static Restoration restorationFor(List<FileDiff> files) {
    var writes = new ArrayList<String>();
    var deletes = new ArrayList<String>();
    for (var file : files) {
      (file.kind() == FileChange.Kind.ADDED ? deletes : writes).add(file.path());
    }
    return new Restoration(writes, deletes);
  }

  public Review {
    annotations = List.copyOf(annotations);
  }

  /// A review whose cells were read, or whose reasons for missing cells are not known.
  public Review(
      long checkpoint,
      Instant created,
      List<FileDiff> files,
      Optional<DesignChanges> design,
      String designNote,
      Optional<DesignCellsFile> before,
      Optional<DesignCellsFile> after,
      List<Annotation> annotations) {
    this(
        checkpoint,
        created,
        new ComparedFiles(files, Map.of()),
        design,
        designNote,
        before,
        after,
        annotations);
  }

  public Review(
      long checkpoint,
      Instant created,
      ComparedFiles compared,
      Optional<DesignChanges> design,
      String designNote,
      Optional<DesignCellsFile> before,
      Optional<DesignCellsFile> after,
      List<Annotation> annotations) {
    this(
        checkpoint,
        created,
        compared,
        design,
        designNote,
        before,
        after,
        annotations,
        Optional.empty(),
        Optional.empty(),
        false,
        Optional.empty());
  }

  /// The same review with the reasons its cells are missing.
  public Review withUnread(Optional<Unread> before, Optional<Unread> after) {
    return new Review(
        checkpoint,
        created,
        compared,
        design,
        designNote,
        this.before,
        this.after,
        annotations,
        before,
        after,
        beforeReadAgain,
        beforeAgain);
  }

  /// The same review with other design changes and note, keeping why cells are missing.
  public Review withDesign(
      Optional<DesignChanges> design, String designNote, Optional<DesignCellsFile> after) {
    return new Review(
        checkpoint,
        created,
        compared,
        design,
        designNote,
        before,
        after,
        annotations,
        beforeUnread,
        afterUnread,
        beforeReadAgain,
        beforeAgain);
  }

  /// The same review measured against cells read later from the checkpoint's own files, for a
  /// checkpoint that kept none.
  public Review withBeforeReadAgain(DesignCellsFile cells, Optional<DesignChanges> design) {
    return new Review(
        checkpoint,
        created,
        compared,
        design,
        designNote,
        Optional.of(cells),
        after,
        annotations,
        beforeUnread,
        afterUnread,
        true,
        Optional.empty());
  }

  /// The same review with where reading the checkpoint's cells again stands.
  public Review withBeforeAgain(Optional<Again> again) {
    return new Review(
        checkpoint,
        created,
        compared,
        design,
        designNote,
        before,
        after,
        annotations,
        beforeUnread,
        afterUnread,
        beforeReadAgain,
        again);
  }

  /// One file that differs from the checkpoint, with both texts when they can be shown.
  ///
  /// @param path the file's path relative to the site
  /// @param kind what happened to it
  /// @param data whether it is a named data or extension store file, not a design file
  /// @param text whether the texts could be read as UTF-8; a data file that is not text has none
  /// @param before the text at the checkpoint, or null when the file was added or has no text
  /// @param after the text now, or null when the file was deleted or has no text
  /// @param lost whether the checkpoint's copy of the file is gone, which leaves no text to compare
  /// @param requiresWholeCheckpoint whether the scoped store requires a whole checkpoint decision
  public record FileDiff(
      String path,
      FileChange.Kind kind,
      boolean data,
      boolean text,
      @Nullable String before,
      @Nullable String after,
      String digest,
      boolean lost,
      boolean requiresWholeCheckpoint) {
    /// A row supplied without assembly scope uses site-relative paths.
    public FileDiff(
        String path,
        FileChange.Kind kind,
        boolean data,
        boolean text,
        @Nullable String before,
        @Nullable String after,
        String digest,
        boolean lost) {
      this(
          path,
          kind,
          data,
          text,
          before,
          after,
          digest,
          lost,
          SiteFiles.requiresWholeCheckpoint(path, null));
    }

    public FileDiff(
        String path,
        FileChange.Kind kind,
        boolean data,
        boolean text,
        @Nullable String before,
        @Nullable String after) {
      this(
          path,
          kind,
          data,
          text,
          before,
          after,
          after == null ? "deleted" : Proposal.digest(after.getBytes(StandardCharsets.UTF_8)),
          false);
    }

    /// Whether the site still holds the bytes this row showed. A removed file must still be absent.
    public boolean savedIn(Path site) throws IOException {
      return Proposal.savedDigest(site, path).equals(digest);
    }
  }

  /// Whether nothing differs: no file and no design cell.
  public boolean unchanged() {
    return files().isEmpty() && design.map(DesignChanges::isEmpty).orElse(true);
  }
}
