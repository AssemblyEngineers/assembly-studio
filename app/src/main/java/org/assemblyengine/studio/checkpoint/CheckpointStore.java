package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.DesignCellsFile;

/// The checkpoints of one site: Studio's copy of the design from before a turn, the one before that
/// for undoing an accept, and the restore that puts a copy back.
///
/// A checkpoint holds the design files, the data files they name, the declared component stores and
/// the design cells of that moment (see [SiteFiles]). Other files under `.ae/`, including
/// `.ae/components/`, are not part of a checkpoint.
///
/// Everything lives in a folder of the store root named for the site and keyed by its real path,
/// never in the site:
///
/// ```text
/// <root>/<site name>-<key>/
///   site.txt                 the site's real path, for a person looking in the folder
///   state.json               the current, previous and held review checkpoints
///   restore.json             only while a restore is under way: what it will write and delete
///   checkpoints/<id>/
///     manifest.json          written last, so a folder without one is not a checkpoint
///     files/<path>           the copy of each design, data and component store file
///     design-cells.json      the design cells of that moment, when given
/// ```
///
/// A checkpoint is complete before `state.json` names it, and `state.json` is replaced whole, so a
/// crash leaves the state as it was and a folder nothing names, which the next open removes. A
/// restore writes `restore.json` before it changes the site and removes it after, so a crash in
/// between can be finished by [#open] when the target versions can still be verified. The journal
/// owns the restore and any pending history transition until completion. A recorded conflict keeps
/// the journal as a report and stops that decision.
///
/// This class writes only inside the store folder and, in a restore, the checkpoint's covered site
/// files. It never runs an `ae` command and never touches a world. Calls block on disk: make them
/// off the event dispatch thread. One store per site is assumed: two windows on the same site do
/// not coordinate.
public final class CheckpointStore {
  /// What a restore did, in the order it did it: design, named data, then extension store files.
  ///
  /// @param written the files put back, because they were missing or had changed
  /// @param deleted the files removed because they were created after the checkpoint
  public record Restoration(
      List<String> written,
      List<String> deleted,
      List<String> createFolders,
      List<String> removeFolders) {
    public Restoration(List<String> written, List<String> deleted) {
      this(written, deleted, List.of(), List.of());
    }

    public boolean empty() {
      return written.isEmpty()
          && deleted.isEmpty()
          && createFolders.isEmpty()
          && removeFolders.isEmpty();
    }

    public Restoration {
      written = List.copyOf(written);
      deleted = List.copyOf(deleted);
      createFolders = List.copyOf(createFolders);
      removeFolders = List.copyOf(removeFolders);
    }

    List<String> filePaths() {
      return Stream.concat(written.stream(), deleted.stream()).toList();
    }
  }

  /// The exact accepted versions, and only the paths changed by the acceptance.
  public record Replay(Checkpoint before, Checkpoint after, List<FileChange> changes) {
    public Replay {
      changes = List.copyOf(changes);
    }

    /// Inputs that were already on disk but first named by the accepted design.
    public Map<String, String> referencedData() {
      var known = Set.copyOf(before.knownData());
      var inputs = new TreeMap<String, String>();
      for (var path : after.dataFiles())
        if (known.contains(path) && !before.contains(path))
          inputs.put(path, after.digests().get(path));
      return Map.copyOf(inputs);
    }
  }

  /// Only the one file the builder has agreed to discard may differ from the accepted checkpoint.
  public record Discard(String file, String laterText, List<String> stepFiles) {
    public Discard {
      stepFiles = List.copyOf(stepFiles);
    }
  }

  public enum ReplayKind {
    CHECKPOINT,
    REVIEW
  }

  /// Carries the exact approval and confirmed output after an I/O failure. The on-disk record must
  /// still match the last published record before a continuation can use the confirmed output.
  public static final class PendingReplay extends IOException {
    private final transient Replay decision;
    private final transient ReplayKind kind;
    private final transient RestoreJournal journal;
    private final transient RestoreJournal progress;

    private PendingReplay(
        Replay decision, ReplayKind kind, RestoreAttempt attempt, IOException failure) {
      super(failure.getMessage(), failure);
      this.decision = decision;
      this.kind = kind;
      this.journal = attempt.recorded;
      this.progress = attempt.progress;
    }

    public IOException failure() {
      return (IOException) getCause();
    }
  }

  private static final String STATE = "state.json";
  private static final String RECORD = "restore.json";
  private static final String MANIFEST = "manifest.json";
  private static final int LEGACY_FORMAT = 1;
  private static final int FORMAT = 2;
  private static final Restoration NO_STEPS = new Restoration(List.of(), List.of());

  /// The approved version of a path that had no file when it was reviewed.
  public static final String MISSING_FILE = "missing";

  private final Path site;
  private final Path folder;
  private final Path checkpoints;
  private final FileWrites writes;
  private volatile List<String> storePaths = List.of();
  private Checkpoint current;
  private Checkpoint previous;
  private Checkpoint retainedCurrent;
  private Checkpoint retainedPrevious;
  // The before side of a held review is always current. Only the accepted side needs another root.
  private Replay heldReview;
  private boolean tentative;
  private long next = 1;
  private Optional<AppliedRestore> recovered = Optional.empty();
  private final java.util.Map<Long, Integer> historyPins = new java.util.HashMap<>();
  private boolean recoveredHistory;
  private boolean reopenedWithSavedRecovery;
  private boolean staleRestore;
  private RestoreConflict interruptedRestore;
  private boolean staleHistory;
  private PendingReplay pendingHistoryReplay;

  private CheckpointStore(Path site, Path folder, FileWrites writes) {
    this.site = site;
    this.folder = folder;
    this.checkpoints = folder.resolve("checkpoints");
    this.writes = writes;
  }

  /// Opens the store of `site` under `root` and checks any restore that a crash cut short. The
  /// store is keyed by the site's real path, so two routes to one folder share it. Nothing is
  /// created until a checkpoint is taken.
  ///
  /// @param root the folder that holds every site's store, such as
  ///   [org.assemblyengine.studio.settings.StudioPreferences#checkpointsDirectory]
  /// @throws IOException if the site cannot be resolved, the stored state is unreadable, or the
  ///   unfinished restore cannot be finished; the record stays, so the next open tries again
  public static CheckpointStore open(Path root, Path site) throws IOException {
    return open(root, site, FileWrites.ATOMIC);
  }

  /// [#open(Path, Path)] with another way to change the site's files, which a test uses to fail
  /// partway.
  public static CheckpointStore open(Path root, Path site, FileWrites writes) throws IOException {
    var real = site.toRealPath();
    var store = new CheckpointStore(real, root.resolve(stem(real)), writes);
    store.load();
    return store;
  }

  /// The real path of the site this store is for.
  public Path site() {
    return site;
  }

  /// The folder this site's store lives in under the root, which need not exist yet.
  public Path directory() {
    return folder;
  }

  /// What the restore a crash cut short did when this store was opened, or empty when there was
  /// none.
  public Optional<AppliedRestore> recovered() {
    return recovered;
  }

  /// Whether opening dropped a restore a crash had cut short, because the site's files were not the
  /// ones it began on. Nothing was written to the site.
  public boolean staleRestore() {
    return staleRestore;
  }

  public boolean recoveredHistory() {
    return recoveredHistory;
  }

  /// Whether reopening found a recovery from a saved copy. It did not decide a proposal.
  public boolean reopenedWithSavedRecovery() {
    return reopenedWithSavedRecovery;
  }

  /// The last journaled conflict, until a fresh confirmed restore supersedes it.
  public synchronized Optional<RestoreConflict> interruptedRestore() {
    return Optional.ofNullable(interruptedRestore);
  }

  /// Whether a stale restore belonged to editor history rather than an ordinary review.
  public boolean staleHistory() {
    return staleHistory;
  }

  /// The checkpoint a restore goes back to, or empty before the first.
  public synchronized Optional<Checkpoint> current() {
    return Optional.ofNullable(current);
  }

  /// The checkpoint before the current one, which undoing an accept goes back to, or empty.
  public synchronized Optional<Checkpoint> previous() {
    return Optional.ofNullable(previous);
  }

  /// The accepted copy kept for a reopened Review, including its exact replay scope.
  public synchronized Optional<Replay> heldReview() {
    return Optional.ofNullable(heldReview);
  }

  /// Releases a reopened Review without changing any site files.
  public synchronized void dropHeldReview() throws IOException {
    if (heldReview == null) throw new IllegalStateException("There is no held review.");
    requireNoUnfinishedRestore();
    var journal = readJournal();
    if (journal != null && journal.publishes(heldReview.after(), current.id(), null)) {
      // Letting go settles the stopped Keep. There are no remaining writes to attempt.
      Files.deleteIfExists(folder.resolve(RECORD));
      interruptedRestore = null;
    }
    commit(current, null);
  }

  /// Replaces the component store declarations for future snapshots. Existing checkpoints keep the
  /// declarations they were taken with. This does not read the site's filesystem.
  ///
  /// @throws IllegalArgumentException if a directory is not a canonical store path
  public void setStorePaths(List<String> directories) {
    storePaths =
        SiteFiles.storePaths(directories).stream()
            .filter(path -> !path.startsWith("data/stores/"))
            .toList();
  }

  /// Takes a checkpoint of the site as it is now and makes it the current one, forgetting the
  /// checkpoints before it: this is a new start, not a step that can be undone.
  ///
  /// @param designCells the path of the design cells file the Engine just wrote, relative to the
  ///   site, from an `ae/scene/designCells` reply; it is checked against the schema, and empty when
  ///   the site has no retained compile to ask
  /// @throws IOException if a restore is still pending, a file cannot be read or copied, or the
  ///   cells are not a valid design cells file
  public synchronized Checkpoint create(Optional<String> designCells) throws IOException {
    requireNoUnfinishedRestore();
    var taken = snapshot(designCells);
    commit(taken, null);
    return taken;
  }

  /// Takes a turn checkpoint without forgetting the history of the preceding accept. A turn that
  /// changes nothing can discard this checkpoint without touching the site's files.
  public synchronized Checkpoint createTentative(Optional<String> designCells) throws IOException {
    if (tentative) throw new IllegalStateException("A tentative checkpoint is already open.");
    if (heldReview != null) throw new IllegalStateException("Decide the held review first.");
    requireNoUnfinishedRestore();
    var taken = snapshot(designCells);
    long following = Math.max(next, taken.id() + 1);
    replace(folder.resolve("site.txt"), site + "\n");
    replace(
        folder.resolve(STATE),
        stateText(taken.id(), null, following, true, current, previous, null));
    retainedCurrent = current;
    retainedPrevious = previous;
    tentative = true;
    current = taken;
    previous = null;
    next = following;
    sweep();
    return taken;
  }

  /// Whether the current checkpoint still holds the preceding history for a possible discard.
  public synchronized boolean isTentative() {
    return tentative;
  }

  /// Keeps a used turn checkpoint and forgets the older accept history it held for a discard.
  public synchronized void keepTentative() throws IOException {
    if (!tentative) return;
    requireNoUnfinishedRestore();
    commit(current, previous);
  }

  /// Drops the tentative checkpoint and restores only the store's preceding history. The state
  /// stops naming the unused copy before its storage is deleted; no site file is restored.
  public synchronized void discardTentative() throws IOException {
    if (!tentative) throw new IllegalStateException("There is no tentative checkpoint.");
    requireNoUnfinishedRestore();
    var unused = current;
    replace(
        folder.resolve(STATE),
        stateText(
            retainedCurrent == null ? null : retainedCurrent.id(),
            retainedPrevious,
            next,
            false,
            null,
            null,
            null));
    current = retainedCurrent;
    previous = retainedPrevious;
    retainedCurrent = null;
    retainedPrevious = null;
    tentative = false;
    deleteTree(checkpoints.resolve(Long.toString(unused.id())));
  }

  /// Accepts the changes since the current checkpoint: takes a checkpoint of the site as it is now
  /// and makes it current, keeping the old current one as the previous one for [#undoAccept]. The
  /// checkpoint before that is forgotten. No site file changes.
  ///
  /// @param designCells as for [#create]
  /// @throws IllegalStateException if there is no checkpoint
  /// @throws IOException as for [#create]
  public synchronized Checkpoint accept(Optional<String> designCells) throws IOException {
    if (current == null) throw new IllegalStateException("There is no checkpoint to accept from.");
    requireNoUnfinishedRestore();
    var taken = snapshot(designCells);
    commit(taken, current);
    return taken;
  }

  /// The comparison's checkpoint or file versions no longer describe what Accept would keep.
  public static final class StaleReview extends IOException {
    public StaleReview(String message) {
      super(message);
    }
  }

  /// Advances the checkpoint only if the copied bytes and paths match the reviewed outcome.
  /// Comparing live files before copying them would leave external saves free to enter history.
  ///
  /// @throws StaleReview if the checkpoint or the copied file versions differ from the review
  /// @throws IOException as for [#create]
  public synchronized Checkpoint acceptReviewed(
      long checkpoint, Map<String, String> expectedDigests, Optional<String> designCells)
      throws IOException {
    if (current == null || current.id() != checkpoint)
      throw new StaleReview("The checkpoint for this comparison changed.");
    requireNoUnfinishedRestore();
    var taken =
        snapshot(
            designCells, storePaths, current.dataFiles(), Optional.of(Map.copyOf(expectedDigests)));
    commit(taken, current);
    return taken;
  }

  private static void checkReviewedDigests(Map<String, String> expected, Map<String, String> copied)
      throws StaleReview {
    if (expected.equals(copied)) return;
    var paths = new TreeSet<>(expected.keySet());
    paths.addAll(copied.keySet());
    for (var path : paths) {
      if (!Objects.equals(expected.get(path), copied.get(path)))
        throw new StaleReview("The comparison did not show the saved version of " + path + ".");
    }
  }

  /// Goes back to the checkpoint before the last accept: it becomes current again and the accepted
  /// one is forgotten. No site file changes, so the changes the accept took in show again as
  /// changes since the checkpoint.
  ///
  /// @throws IllegalStateException if there is no previous checkpoint
  /// @throws IOException if a restore is still pending or the state cannot be written
  public synchronized Checkpoint undoAccept() throws IOException {
    if (previous == null) throw new IllegalStateException("There is no accept to undo.");
    requireNoUnfinishedRestore();
    var back = previous;
    commit(back, null);
    return back;
  }

  /// Puts the site's covered files back as the current checkpoint has them: writes each file that
  /// is missing or differs, then deletes each covered file created since. A record of both lists is
  /// written first, so a crash partway is finished by the next [#open]. The checkpoint stays, so a
  /// restore can be repeated.
  ///
  /// @throws IllegalStateException if there is no checkpoint
  /// @throws IOException if the restore stops; the record stays for the next open to check
  public synchronized Restoration restore() throws IOException {
    requireNoUnfinishedRestore();
    var approved = pendingRestore();
    check(current, approved.plan());
    return restoreRecorded(
        current,
        new RestoreJournal(current.id(), false, null, 0, approved.plan(), approved.found()));
  }

  /// Rejected versions are outside the rotating accept/undo pair. Keep them until the builder
  /// removes them, even after another proposal starts.
  public synchronized long nextNumber() {
    return next;
  }

  /// A copy Studio kept of the site's files before it replaced them, which recovery puts back.
  ///
  /// @param id its number, from the same sequence as checkpoints
  /// @param created when it was taken
  /// @param files how many design, data and store files it holds
  public record Saved(long id, Instant created, int files) {}

  /// The saved copies that can be recovered, newest first. A folder without a readable manifest is
  /// skipped, as it would be by a restore.
  public synchronized List<Saved> savedCheckpoints() throws IOException {
    var root = folder.resolve("saved-checkpoints");
    if (!Files.isDirectory(root)) return List.of();
    var found = new ArrayList<Saved>();
    try (var entries = Files.newDirectoryStream(root)) {
      for (var entry : entries) {
        long id;
        try {
          id = Long.parseLong(entry.getFileName().toString());
        } catch (NumberFormatException other) {
          continue;
        }
        try {
          var saved = readSaved(id);
          found.add(new Saved(id, saved.created(), saved.digests().size()));
        } catch (IOException unreadable) {
          // Not offered; the copy stays on disk for a person to look at.
        }
      }
    }
    found.sort(java.util.Comparator.comparingLong(Saved::id).reversed());
    return List.copyOf(found);
  }

  private Checkpoint readSaved(long id) throws IOException {
    return read(id, folder.resolve("saved-checkpoints").resolve(Long.toString(id)));
  }

  /// The source that supplied the restored bytes. The site itself may already have changed again.
  public record AppliedRestore(Checkpoint source, Restoration plan) {}

  /// A restore and the saved copy it made first of the files it replaced.
  ///
  /// @param backup the number of that saved copy, or 0 when the restore needed none
  public record BackedUpRestore(Restoration restoration, long backup) {}

  /// Pins a proposed restore to a checkpoint and the exact site bytes it would replace. The same
  /// file names with different contents require a new decision.
  public record Recovery(Checkpoint source, Restoration plan, Map<String, String> found) {
    public long id() {
      return source.id();
    }

    public Recovery {
      found = Map.copyOf(found);
    }
  }

  /// Captures a reject for confirmation. Only the current checkpoint can be rejected.
  public synchronized Recovery pendingRestore() throws IOException {
    var pending = plan();
    return new Recovery(current, pending, found(pending));
  }

  /// Keep the proposed bytes before restoring. Copying may take time, so verify the reviewed inputs
  /// again before publishing the restore record. Never expand the scope after confirmation.
  public synchronized BackedUpRestore reject(Recovery confirmed) throws IOException {
    requireNoUnfinishedRestore();
    requireCurrent(confirmed);
    var scope = confirmed.plan();
    check(current, scope);
    var backup = saveBackup(current, scope);
    requireCurrent(confirmed);
    checkBackup(backup, confirmed.found());
    var restored =
        restoreRecorded(
            current,
            new RestoreJournal(confirmed.id(), false, null, backup.id(), scope, confirmed.found()));
    return new BackedUpRestore(restored, backup.id());
  }

  private void requireCurrent(Recovery confirmed) throws IOException {
    if (!pendingRestore().equals(confirmed))
      throw new IOException("The files to restore have changed. Review them again.");
  }

  /// What recovering saved copy `id` would write and delete now, without changing anything.
  public synchronized Recovery pendingRecovery(long id) throws IOException {
    var source = readSaved(id);
    var plan = plan(source);
    return new Recovery(source, plan, found(plan));
  }

  private Map<String, String> found(Restoration plan) throws IOException {
    var digests = new TreeMap<String, String>();
    for (var path : plan.filePaths()) digests.put(path, present(path));
    return digests;
  }

  /// Puts saved copy `id` back after keeping the site's files as they are now as a new saved copy,
  /// so a recovery can itself be recovered. Nothing in the site changes unless that copy is
  /// complete. The journal names the saved copy as its source, so a restart can recover the same
  /// versions while keeping the current checkpoint and the backup.
  ///
  /// @return the number of the copy of the files from before the recovery
  /// @throws IOException if the files changed since `expected`, or a file cannot be copied, written
  ///   or deleted
  public synchronized long recover(Recovery expected) throws IOException {
    if (current == null) throw new IllegalStateException("There is no checkpoint to recover to.");
    requireNoUnfinishedRestore();
    var from = readSaved(expected.id());
    var plan = plan(from);
    if (!from.equals(expected.source())
        || !plan.equals(expected.plan())
        || !found(plan).equals(expected.found()))
      throw new IOException("The files changed since you looked. Review the recovery again.");
    check(from, plan);
    var backup = saveBackup(from, plan);
    // The site remains editable outside Studio while the backup is being made.
    if (!plan(from).equals(plan) || !found(plan).equals(expected.found()))
      throw new IOException("The files changed while saving a copy. Review the recovery again.");
    checkBackup(backup, expected.found());
    restoreRecorded(
        from, new RestoreJournal(from.id(), true, null, backup.id(), plan, expected.found()));
    return backup.id();
  }

  public synchronized Path savedVersions(long number) {
    return folder.resolve("saved-checkpoints").resolve(Long.toString(number)).resolve("files");
  }

  public synchronized long saveProposed(Restoration scope) throws IOException {
    requireNoUnfinishedRestore();
    check(current, scope);
    return saveBackup(current, scope).id();
  }

  /// The pre-restore copy could not be published. This restore has made no site writes.
  public static final class BackupFailed extends IOException {
    private BackupFailed(IOException cause) {
      super("Studio couldn’t save a copy before restoring.", cause);
    }
  }

  private Checkpoint saveBackup(Checkpoint from, Restoration scope) throws IOException {
    var paths = scope.filePaths();
    var directories = new TreeSet<>(storePaths);
    // Capture the whole store if the restore still covers a declaration removed since the snapshot.
    for (var path : paths) {
      var directory = SiteFiles.coveringStore(from.storePaths(), path);
      if (directory != null) directories.add(directory);
    }
    var copy = snapshot(Optional.empty(), List.copyOf(directories), paths, Optional.empty());
    long following = copy.id() + 1;
    advanceNext(following);
    var destination = savedVersions(copy.id()).getParent();
    try {
      // The restore replaces the site's files with forced bytes, so the only copy of what they
      // held must be named on disk before the restore is recorded. Its contents already are.
      var saved = destination.getParent();
      if (!Files.isDirectory(saved, LinkOption.NOFOLLOW_LINKS)) {
        Files.createDirectories(saved);
        DurableFiles.forceFolder(saved.getParent());
      }
      DurableFiles.publishFolder(copy.directory(), destination);
    } catch (IOException failed) {
      // Only the private staging copy is disposable. The reserved number is never reused.
      var unpublished = new BackupFailed(failed);
      try {
        deleteTree(copy.directory());
      } catch (IOException leftover) {
        unpublished.addSuppressed(leftover);
      }
      throw unpublished;
    }
    return readSaved(copy.id());
  }

  /// Forces every file under `directory`, then every folder from the deepest up, so a folder is
  /// forced after the names in it.
  private static void forceTree(Path directory) throws IOException {
    List<Path> all;
    try (Stream<Path> walk = Files.walk(directory)) {
      all = walk.sorted(Comparator.reverseOrder()).toList();
    }
    for (var path : all)
      if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) DurableFiles.force(path);
    for (var path : all)
      if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) DurableFiles.forceFolder(path);
  }

  private static void checkBackup(Checkpoint backup, Map<String, String> approved)
      throws IOException {
    for (var entry : approved.entrySet())
      if (!versionIn(backup, entry.getKey()).equals(entry.getValue()))
        throw new IOException("The file changed while saving a copy: " + entry.getKey());
  }

  /// A single file is replaced atomically. The multi-file journal is used only for the final
  /// decision, so recovering it never closes a partially decided proposal.
  public synchronized Restoration restoreReviewed(Restoration scope, boolean finalDecision)
      throws IOException {
    checkReviewedScope(scope, finalDecision);
    return restoreReviewedFiles(scope, finalDecision, found(scope), 0);
  }

  /// Applies a file decision with the digests shown in review and the number of its saved copy.
  public synchronized Restoration restoreReviewed(
      Restoration scope, boolean finalDecision, Map<String, String> approved, long backup)
      throws IOException {
    var versions = Map.copyOf(approved);
    checkReviewedScope(scope, finalDecision);
    if (!found(scope).equals(versions))
      throw new IOException("The files to restore have changed. Review them again.");
    checkBackup(readSaved(backup), versions);
    return restoreReviewedFiles(scope, finalDecision, versions, backup);
  }

  private void checkReviewedScope(Restoration scope, boolean finalDecision) throws IOException {
    requireNoUnfinishedRestore();
    var paths = scope.filePaths();
    if (!finalDecision && paths.size() != 1) throw new IOException("Choose one file to restore.");
    for (var path : paths)
      if (path.startsWith(".ae/"))
        throw new IOException("An extension store must be restored with its checkpoint.");
    var pending = plan();
    if (!pending.written().containsAll(scope.written())
        || !pending.deleted().containsAll(scope.deleted()))
      throw new IOException("The files to restore have changed. Review them again.");
    check(current, scope);
  }

  private Restoration restoreReviewedFiles(
      Restoration scope, boolean finalDecision, Map<String, String> approved, long backup)
      throws IOException {
    if (finalDecision)
      return restoreRecorded(
          current, new RestoreJournal(current.id(), false, null, backup, scope, approved));
    apply(current, scope, approved, backup, false);
    return scope;
  }

  /// Undo just the accepted solve. Later design edits and files from other solves stay in place.
  public synchronized void restorePreviousSolve(List<String> paths) throws IOException {
    if (previous == null || current == null)
      throw new IOException("There is no solve checkpoint to restore.");
    requireNoUnfinishedRestore();
    var write = new ArrayList<String>();
    var delete = new ArrayList<String>();
    for (var path : paths) {
      if (!SiteFiles.solveData(path) || !current.contains(path))
        throw new IOException("Not a saved solve result: " + path);
      var file = SiteFiles.inside(site, path);
      if (!SiteFiles.regularFile(site, file)
          || !SiteFiles.digest(site, Path.of(path)).equals(current.digests().get(path)))
        throw new IOException(
            path + " changed after the solve was accepted. Nothing was restored.");
      if (!previous.contains(path)) delete.add(path);
      else if (!previous.digests().get(path).equals(current.digests().get(path))) write.add(path);
    }
    var scope = directoryPlan(previous, write, delete, solveParents(paths)::contains);
    check(previous, scope);
    var approved = new LinkedHashMap<String, String>();
    for (var path : scope.filePaths()) approved.put(path, versionIn(current, path));
    restoreRecorded(previous, new RestoreJournal(previous.id(), false, null, 0, scope, approved));
  }

  /// Whether the current acceptance has any files for editor history to replay. The checkpoint
  /// manifests already hold the digests, so this requires no disk reads or history lease.
  public synchronized boolean acceptedFilesChanged() {
    if (previous == null || current == null) return false;
    var before = previous.digests();
    var after = current.digests();
    for (var file : before.entrySet())
      if (replayKind(file.getValue(), after.get(file.getKey()), false) != null) return true;
    if (after.size() == before.size()) return false;
    var known = Set.copyOf(previous.knownData());
    for (var file : after.entrySet())
      if (!before.containsKey(file.getKey())
          && replayKind(null, file.getValue(), known.contains(file.getKey())) != null) return true;
    return false;
  }

  /// Retains the versions represented by an acceptance while it remains in Studio's history. A
  /// solve supplies its exact artifact paths; a proposal uses its changed checkpoint files.
  public synchronized Replay retainAcceptance(List<String> paths) {
    if (current == null || previous == null)
      throw new IllegalStateException("There is no accepted checkpoint to keep.");
    var selected = new java.util.TreeSet<String>();
    if (paths.isEmpty()) {
      selected.addAll(previous.digests().keySet());
      selected.addAll(current.digests().keySet());
    } else selected.addAll(paths);
    var replay = replayBetween(previous, current, selected);
    pin(replay);
    return replay;
  }

  /// Gives editor history its own lease on the held review. Closing the editor releases just that
  /// lease. The store keeps the review until its decision is settled.
  public synchronized void pinHeldReview(Replay replay) {
    if (!replay.equals(heldReview))
      throw new IllegalStateException("This review is no longer held.");
    pin(replay);
  }

  private void pin(Replay replay) {
    historyPins.merge(replay.before().id(), 1, Integer::sum);
    historyPins.merge(replay.after().id(), 1, Integer::sum);
  }

  private static Replay replayBetween(Checkpoint before, Checkpoint after, Iterable<String> paths) {
    var changes = new ArrayList<FileChange>();
    var existing = Set.copyOf(before.knownData());
    for (var path : paths) {
      String prior = before.digests().get(path);
      String accepted = after.digests().get(path);
      var kind = replayKind(prior, accepted, prior == null && existing.contains(path));
      if (kind != null) changes.add(new FileChange(path, kind, SiteFiles.dataLike(path)));
    }
    return new Replay(before, after, changes);
  }

  private static FileChange.Kind replayKind(String prior, String accepted, boolean knownBefore) {
    // A file first named by the accepted design may predate the edit. Undo can remove
    // that reference while keeping the original file.
    if (Objects.equals(prior, accepted) || prior == null && knownBefore) return null;
    if (prior == null) return FileChange.Kind.ADDED;
    return accepted == null ? FileChange.Kind.DELETED : FileChange.Kind.CHANGED;
  }

  public synchronized void releaseAcceptance(Replay replay) {
    for (long id : new long[] {replay.before().id(), replay.after().id()}) {
      historyPins.computeIfPresent(id, (_, count) -> count == 1 ? null : count - 1);
    }
  }

  /// Replays the accepted bytes and moves the checkpoint pointers under the restore journal. If
  /// interrupted after publishing the record, opening the store finishes the exact decision.
  public synchronized Restoration replayDecision(Replay decision, boolean redo) throws IOException {
    return replayDecision(decision, redo, null);
  }

  public synchronized void checkDiscard(Replay decision, Discard discard) throws IOException {
    requireNoUnfinishedRestore();
    replayJournal(decision, false, discard);
  }

  public synchronized Restoration replayDecision(Replay decision, boolean redo, Discard discard)
      throws IOException {
    return replayDecision(decision, redo, discard, ReplayKind.CHECKPOINT);
  }

  /// An undone proposal keeps its exact accepted copy for Review. The journal publishes that
  /// reference in the same state replacement as the checkpoint restored by Undo.
  public synchronized Restoration replayReview(Replay decision, boolean redo, Discard discard)
      throws IOException {
    return replayDecision(decision, redo, discard, ReplayKind.REVIEW);
  }

  private Restoration replayDecision(
      Replay decision, boolean redo, Discard discard, ReplayKind kind) throws IOException {
    try {
      var pending = readJournal();
      if (pending != null && pending.conflict() == null) {
        if (pendingHistoryReplay != null
            || discard != null
            || !matchesReplay(pending, decision, redo, kind))
          throw new IOException("An earlier restore is still pending. Nothing changed.");
        if (finishRestore(pending) != null) return pending.plan();
        throw new IOException("The files changed during the earlier restore. Review them again.");
      }
      return startReplay(decision, redo, discard, kind);
    } catch (PendingReplay stopped) {
      throw stopped.failure();
    }
  }

  /// Starts a history replay or continues the exact approval returned by an earlier attempt. The
  /// continuation never issues a new journal, even if its original record is missing.
  public synchronized Restoration replayHistory(
      Replay decision, boolean redo, Discard discard, ReplayKind kind, PendingReplay retry)
      throws IOException {
    if (retry == null) requireNoUnfinishedRestore();
    else requirePendingReplay(decision, redo, kind, retry);
    // The handle is single use even when the next failure leaves the same journal on disk.
    pendingHistoryReplay = null;
    try {
      return retry == null ? startReplay(decision, redo, discard, kind) : resumeReplay(redo, retry);
    } catch (PendingReplay pending) {
      pendingHistoryReplay = pending;
      throw pending;
    }
  }

  private void requirePendingReplay(
      Replay decision, boolean redo, ReplayKind kind, PendingReplay retry) throws IOException {
    if (retry != pendingHistoryReplay
        || !retry.decision.equals(decision)
        || retry.kind != kind
        || !matchesReplay(retry.journal, decision, redo, kind)
        || interruptedRestore != null)
      throw new IOException("The pending restore changed. Review the saved files.");
  }

  private Restoration resumeReplay(boolean redo, PendingReplay retry) throws IOException {
    var attempt = new RestoreAttempt(retry.journal, retry.progress);
    var decision = retry.decision;
    var target = redo ? decision.after() : decision.before();
    preflightReplay(retry, attempt, target, redo);
    try {
      // The retained checkpoint supplies the approved digests even if its manifest was edited.
      if (finishRestore(attempt, target) != null) return retry.journal.plan();
    } catch (RestoreConflict stopped) {
      throw stopped;
    } catch (IOException failure) {
      throw new PendingReplay(decision, retry.kind, attempt, failure);
    }
    throw new IOException("The files changed during the earlier restore. Review them again.");
  }

  private void preflightReplay(
      PendingReplay retry, RestoreAttempt attempt, Checkpoint target, boolean redo)
      throws IOException {
    var expected = retry.journal;
    var recorded = readReplayApproval(retry, attempt);
    var sameRecord = expected.equals(recorded);
    if (!sameRecord && (recorded == null || !expected.matchesExceptApproval(recorded)))
      throw new IOException("The pending restore changed. Review the saved files.");
    var stopped = attempt.progress.conflict();
    if (stopped != null) throw stopReplay(retry, attempt, target, recorded, stopped.path());
    if (!sameRecord) throw refuseReplacementApproval(retry, attempt, target, recorded);
    if (published(expected)) return;

    var from = redo ? retry.decision.before() : retry.decision.after();
    if (!from.equals(current)) {
      retireReplay(retry, attempt, recorded);
      throw new IOException("The checkpoint changed. This acceptance cannot be replayed.");
    }
    if (!redo) return;
    Optional<String> changed;
    try {
      changed = changedReplayInput(retry.decision);
    } catch (IOException failure) {
      throw pendingReplayFailure(retry, attempt, failure);
    }
    if (changed.isPresent()) throw stopReplay(retry, attempt, target, recorded, changed.get());
  }

  private RestoreJournal readReplayApproval(PendingReplay retry, RestoreAttempt attempt)
      throws PendingReplay {
    var record = folder.resolve(RECORD);
    if (Files.notExists(record, LinkOption.NOFOLLOW_LINKS)) return null;
    try {
      var journal = readJournal();
      if (journal == null) throw new IOException("Studio couldn’t read the pending restore.");
      return journal;
    } catch (IOException failure) {
      throw pendingReplayFailure(retry, attempt, failure);
    }
  }

  private IOException refuseReplacementApproval(
      PendingReplay retry, RestoreAttempt attempt, Checkpoint target, RestoreJournal recorded)
      throws IOException {
    var replacement = Objects.requireNonNullElse(recorded.approved(), Map.<String, String>of());
    for (var path : retry.journal.plan().filePaths())
      if (!Objects.equals(replacement.get(path), retry.journal.approved().get(path)))
        return stopReplay(retry, attempt, target, recorded, path);
    retireReplay(retry, attempt, recorded);
    return new IOException("The pending restore changed. Review the saved files.");
  }

  private void retireReplay(PendingReplay retry, RestoreAttempt attempt, RestoreJournal recorded)
      throws PendingReplay {
    try {
      attempt.retire(recorded);
    } catch (IOException failure) {
      throw pendingReplayFailure(retry, attempt, failure);
    }
  }

  private RestoreConflict stopReplay(
      PendingReplay retry,
      RestoreAttempt attempt,
      Checkpoint target,
      RestoreJournal recorded,
      String path)
      throws PendingReplay {
    try {
      var confirmed = inspectConfirmedOutput(target, attempt.progress).verified();
      return attempt.stop(recorded, target, path, confirmed, null);
    } catch (IOException failure) {
      throw new PendingReplay(retry.decision, retry.kind, attempt, failure);
    }
  }

  private PendingReplay pendingReplayFailure(
      PendingReplay retry, RestoreAttempt attempt, IOException failure) {
    if (retry.failure() instanceof RestoreInterrupted stopped)
      failure =
          new RestoreInterrupted(
              stopped.applied().source(), stopped.completed(), retry.journal.backup(), failure);
    return new PendingReplay(retry.decision, retry.kind, attempt, failure);
  }

  private static boolean matchesReplay(
      RestoreJournal journal, Replay decision, boolean redo, ReplayKind kind) {
    var to = redo ? decision.after() : decision.before();
    long previousAfter = redo ? decision.before().id() : 0;
    var held = kind == ReplayKind.REVIEW && !redo ? decision : null;
    return journal.publishes(to, previousAfter, held);
  }

  private Restoration startReplay(Replay decision, boolean redo, Discard discard, ReplayKind kind)
      throws IOException {
    var expectedHold = kind == ReplayKind.REVIEW && redo ? decision : null;
    if (!Objects.equals(heldReview, expectedHold))
      throw new IOException("The held review changed. This acceptance cannot be replayed.");
    var to = redo ? decision.after() : decision.before();
    var held = kind == ReplayKind.REVIEW && !redo ? decision : null;
    var journal = replayJournal(decision, redo, discard).holding(held);
    recordRestore(journal);
    var attempt = new RestoreAttempt(journal, journal);
    try {
      applyRecorded(to, attempt, journal.approved(), false);
      return journal.plan();
    } catch (RestoreConflict stopped) {
      throw stopped;
    } catch (IOException failure) {
      throw new PendingReplay(decision, kind, attempt, failure);
    }
  }

  private RestoreJournal replayJournal(Replay decision, boolean redo, Discard discard)
      throws IOException {
    var from = redo ? decision.before() : decision.after();
    var to = redo ? decision.after() : decision.before();
    if (current == null
        || !current.directory().equals(from.directory())
        || !to.directory().equals(checkpoints.resolve(Long.toString(to.id()))))
      throw new IOException("The checkpoint changed. This acceptance cannot be replayed.");
    if (redo) checkReplayInputs(decision);
    var changed = new LinkedHashSet<String>();
    for (var change : decision.changes()) changed.add(change.path());
    if (discard != null) {
      checkDiscardScope(from, to, redo, discard, changed);
      changed.add(discard.file());
    }

    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    var approved = new LinkedHashMap<String, String>();
    for (String path : changed) {
      String digest = versionIn(from, path);
      if (discard != null && path.equals(discard.file())) digest = checkDiscardedText(discard);
      else checkDecisionFile(path, digest);
      approved.put(path, digest);
      (to.contains(path) ? written : deleted).add(path);
    }
    var scope = directoryPlan(to, written, deleted, solveParents(changed)::contains);
    check(to, scope);
    return new RestoreJournal(to.id(), false, redo ? from.id() : 0L, 0, scope, approved);
  }

  private void checkReplayInputs(Replay decision) throws IOException {
    var changed = changedReplayInput(decision);
    if (changed.isPresent())
      throw new IOException(changed.get() + " changed since this decision. No files changed.");
  }

  private Optional<String> changedReplayInput(Replay decision) throws IOException {
    for (var dependency : decision.referencedData().entrySet()) {
      var path = SiteFiles.inside(site, dependency.getKey());
      var file = SitePath.observe(site, site.relativize(path));
      if (file == null
          || !file.attributes().isRegularFile()
          || !file.read(SiteFiles::digest).equals(dependency.getValue()))
        return Optional.of(dependency.getKey());
    }
    return Optional.empty();
  }

  private void checkDiscardScope(
      Checkpoint from, Checkpoint to, boolean redo, Discard discard, Set<String> changed)
      throws IOException {
    String file = discard.file();
    if (redo
        || !file.endsWith(".ae")
        || !discard.stepFiles().contains(file)
        || !from.contains(file)
        || !to.contains(file))
      throw new IOException(
          "Studio doesn’t have both saved versions of " + file + ". Nothing changed.");
    // Even an unchanged companion of the editor step must agree with the saved checkpoint.
    for (String path : discard.stepFiles()) {
      if (!changed.contains(path) && !path.equals(file))
        checkDecisionFile(path, versionIn(from, path));
    }
  }

  private String checkDiscardedText(Discard discard) throws IOException {
    var expected = discard.laterText().getBytes(StandardCharsets.UTF_8);
    var file = SiteFiles.required(site, Path.of(discard.file()));
    file.read(input -> {
      if (!Arrays.equals(input.readAllBytes(), expected))
        throw new IOException(discard.file() + " changed after it was closed. Nothing changed.");
      return null;
    });
    return HexFormat.of().formatHex(sha256(expected));
  }

  /// For a scoped undo or redo, only folders of the affected solves may be restored.
  private static Set<String> solveParents(Iterable<String> paths) {
    var parents = new HashSet<String>();
    for (var path : paths) {
      for (var parent = Path.of(path).getParent();
          parent != null && SiteFiles.solveDirectory(parent.toString());
          parent = parent.getParent()) parents.add(parent.toString());
    }
    return parents;
  }

  private void checkDecisionFile(String path, String expected) throws IOException {
    if (!present(path).equals(expected))
      throw new IOException(path + " changed since this decision. No files changed.");
  }

  /// What a [#restore] would write and delete now, without changing anything, so a person can see
  /// what a reject will do before it does it.
  ///
  /// @throws IllegalStateException if there is no checkpoint
  /// @throws IOException if a file cannot be read
  public synchronized Restoration pending() throws IOException {
    return plan();
  }

  /// The covered files that were changed, created or deleted since the current checkpoint, sorted
  /// by path. It is the list a restore works from, told by what happened to each file instead of
  /// what the restore does about it.
  ///
  /// @throws IllegalStateException if there is no checkpoint
  /// @throws IOException if a file cannot be read
  public synchronized List<FileChange> changes() throws IOException {
    return changedFiles(plan());
  }

  /// Previously unnamed inputs are dependencies of Accept, never targets of Reject.
  public record Comparison(List<FileChange> changes, Map<String, String> referencedData) {
    public Comparison {
      changes = List.copyOf(changes);
      referencedData = Map.copyOf(referencedData);
    }
  }

  public synchronized Comparison compare() throws IOException {
    if (current == null) throw new IllegalStateException("There is no checkpoint to compare.");
    var scope = inspect(current);
    var inputs = new TreeMap<String, String>();
    for (var path : scope.referencedData()) inputs.put(path, SiteFiles.digest(site, Path.of(path)));
    return new Comparison(changedFiles(scope.plan()), inputs);
  }

  private List<FileChange> changedFiles(Restoration plan) throws IOException {
    var all = new ArrayList<FileChange>();
    for (var path : plan.written()) {
      var kind =
          SiteFiles.regularFile(site, site.resolve(path))
              ? FileChange.Kind.CHANGED
              : FileChange.Kind.DELETED;
      all.add(new FileChange(path, kind, SiteFiles.dataLike(path)));
    }
    for (var path : plan.deleted())
      all.add(new FileChange(path, FileChange.Kind.ADDED, SiteFiles.dataLike(path)));
    all.sort(Comparator.comparing(FileChange::path));
    return all;
  }

  private Restoration plan() throws IOException {
    if (current == null) throw new IllegalStateException("There is no checkpoint to restore.");
    return plan(current);
  }

  private Restoration plan(Checkpoint current) throws IOException {
    return inspect(current).plan();
  }

  private record Scope(Restoration plan, List<String> referencedData) {}

  private Scope inspect(Checkpoint current) throws IOException {
    var write = new ArrayList<String>();
    var stored = SiteFiles.storeFiles(site, current.storePaths());
    for (var group : List.of(current.designFiles(), current.dataFiles(), current.storeFiles())) {
      for (var path : group) {
        var target = SiteFiles.inside(site, path);
        if (!SiteFiles.regularFile(site, target)
            || !SiteFiles.digest(site, Path.of(path)).equals(current.digests().get(path)))
          write.add(path);
      }
    }
    var delete = new ArrayList<String>();
    var design = SiteFiles.designFiles(site);
    for (var path : design) if (!current.contains(path)) delete.add(path);
    var data = SiteFiles.dataFiles(site);
    var known = Set.copyOf(current.knownData());
    var inputs = new ArrayList<String>();
    for (var path : SiteFiles.namedData(site, design, data)) {
      if (current.contains(path)) continue;
      if (known.contains(path)) inputs.add(path);
      else delete.add(path);
    }
    for (var path : stored) if (!current.contains(path)) delete.add(path);
    return new Scope(directoryPlan(current, write, delete, path -> true), inputs);
  }

  private Restoration directoryPlan(
      Checkpoint from, List<String> write, List<String> delete, Predicate<String> included)
      throws IOException {
    // Older manifests did not record which empty folders existed. Do not invent that information.
    if (from.solveDirectories().isEmpty()) return new Restoration(write, delete);
    var before = new java.util.TreeSet<>(from.solveDirectories().get());
    var live = new java.util.TreeSet<>(SiteFiles.solveDirectories(site));
    return new Restoration(
        write,
        delete,
        before.stream().filter(included).filter(path -> !live.contains(path)).toList(),
        live.descendingSet().stream()
            .filter(included)
            .filter(path -> !before.contains(path))
            .toList());
  }

  /// Checks every path of `plan` before any is changed, so a bad one stops a restore, or the
  /// finishing of one, before it has written anything.
  private void check(Checkpoint from, Restoration plan) throws IOException {
    var removed = new HashSet<>(plan.deleted());
    removed.addAll(plan.removeFolders());
    for (var dir : plan.createFolders()) checkFolderCreation(from, dir);
    for (var dir : plan.removeFolders()) checkFolderRemoval(from, dir, removed);
    for (var path : plan.written()) checkWrite(from, path);
    for (var path : plan.deleted()) checkDelete(from, path);
  }

  private void checkFolderCreation(Checkpoint from, String dir) throws IOException {
    if (!SiteFiles.solveDirectory(dir) || !from.solveDirectories().orElse(List.of()).contains(dir))
      throw new IOException("Not a checkpoint folder: " + dir);
    SitePath.requireWritable(site, Path.of(dir));
    SiteFiles.directoryExists(site, dir);
  }

  private void checkFolderRemoval(Checkpoint from, String dir, Set<String> removed)
      throws IOException {
    if (!SiteFiles.solveDirectory(dir)
        || from.solveDirectories().isEmpty()
        || from.solveDirectories().get().contains(dir))
      throw new IOException("Cannot remove this checkpoint folder: " + dir);
    if (!SiteFiles.directoryExists(site, dir)) return;
    try (var children = Files.newDirectoryStream(site.resolve(dir))) {
      for (var child : children)
        if (!removed.contains(site.relativize(child).toString()))
          throw new IOException(
              "The folder contains another file or folder: " + dir + ". Nothing was restored.");
    }
  }

  private void checkWrite(Checkpoint from, String path) throws IOException {
    if (!from.contains(path))
      throw new IOException("The restore names a file the checkpoint lacks: " + path);
    SitePath.requireWritable(site, Path.of(path));
    SiteFiles.regularFile(site, SiteFiles.inside(site, path));
    var copy = from.stored(path);
    if (!SiteFiles.digest(folder, folder.relativize(copy)).equals(from.digests().get(path)))
      throw new IOException("The checkpoint copy has changed: " + path);
  }

  private void checkDelete(Checkpoint from, String path) throws IOException {
    var target = SiteFiles.inside(site, path);
    // Replaying an interrupted restore may no longer see the design that named new data.
    boolean covered =
        SiteFiles.designPath(path)
            || (SiteFiles.namedDataPath(path) && !from.knownData().contains(path))
            || SiteFiles.coveringStore(from.storePaths(), path) != null;
    if (!covered || from.contains(path))
      throw new IOException("The restore cannot delete a file outside its changes: " + path);
    SitePath.requireWritable(site, Path.of(path));
    SiteFiles.regularFile(site, target);
  }

  /// On retry, a matching target permits a no-op. Only a mutation that returns successfully
  /// supplies new confirmation evidence for the journal.
  private Restoration apply(
      Checkpoint from, Restoration plan, Map<String, String> approved, long backup, boolean resumed)
      throws IOException {
    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    var created = new ArrayList<String>();
    var removed = new ArrayList<String>();
    var folders = new LinkedHashSet<Path>();
    try {
      for (var path : plan.createFolders()) {
        checkFolderTarget(path);
        Files.createDirectories(site.resolve(path));
        created.add(path);
      }
      for (var path : plan.written()) {
        if (put(from, path, approved.get(path), resumed)) written.add(path);
        folders.add(site.resolve(path).getParent());
      }
      for (var path : plan.deleted()) {
        if (delete(from, path, approved.get(path), resumed)) deleted.add(path);
      }
      for (var path : plan.removeFolders()) {
        if (checkFolderTarget(path)) removeFolder(path);
        removed.add(path);
      }
      // Before the journal that records this restore is cleared, so the restore is redone after
      // a power cut that lost a rename.
      writes.forceFolders(folders);
    } catch (IOException failure) {
      var completed = new Restoration(written, deleted, created, removed);
      if (failure instanceof TargetChanged conflict)
        throw new RestoreConflict(conflict.path, from, completed, backup, conflict);
      if (completed.empty()) throw failure;
      throw new RestoreInterrupted(from, completed, backup, failure);
    }
    removeTemporaries(from, folders);
    return new Restoration(written, deleted, created, removed);
  }

  private boolean put(Checkpoint from, String path, String approved, boolean resumed)
      throws IOException {
    if (resumed && versionIn(from, path).equals(approved)) {
      requireApproved(path, approved);
      return false;
    }
    // Staging also uses the target's parent. Check its path before creating anything there.
    try {
      SitePath.requireWritable(site, Path.of(path));
      SiteFiles.regularFile(site, site.resolve(path));
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
    var copy = from.stored(path);
    writes.put(
        SiteFiles.required(folder, folder.relativize(copy)),
        site.resolve(path),
        () -> requireApproved(path, approved));
    return true;
  }

  private boolean delete(Checkpoint from, String path, String approved, boolean resumed)
      throws IOException {
    var target = site.resolve(path);
    boolean mutate = !resumed || !MISSING_FILE.equals(approved);
    if (mutate) writes.delete(target, () -> requireApproved(path, approved));
    else requireApproved(path, approved);
    var store = SiteFiles.coveringStore(from.storePaths(), path);
    if (!SiteFiles.solveDirectory(SiteFiles.relative(site, target.getParent())))
      prune(target.getParent(), site.resolve(store == null ? "data" : store));
    return mutate;
  }

  private void requireApproved(String path, String approved) throws TargetChanged {
    try {
      SitePath.requireWritable(site, Path.of(path));
      if (present(path).equals(approved)) return;
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
    throw new TargetChanged(path, null);
  }

  private boolean checkFolderTarget(String path) throws TargetChanged {
    try {
      SitePath.requireWritable(site, Path.of(path));
      return SiteFiles.directoryExists(site, path);
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
  }

  private void removeFolder(String path) throws IOException {
    try {
      Files.deleteIfExists(site.resolve(path));
    } catch (DirectoryNotEmptyException changed) {
      throw new TargetChanged(path, changed);
    }
  }

  private static final class TargetChanged extends IOException {
    private final String path;

    private TargetChanged(String path, IOException cause) {
      super(path, cause);
      this.path = path;
    }
  }

  /// Removes folders left empty, without removing the site, `data`, or a declared store root.
  private void prune(Path from, Path boundary) {
    for (var at = from; !at.equals(site) && !at.equals(boundary); at = at.getParent()) {
      try {
        if (SiteFiles.directoryExists(site, SiteFiles.relative(site, at))) Files.delete(at);
      } catch (NoSuchFileException gone) {
        // Already removed, so the next one up may be empty too.
      } catch (DirectoryNotEmptyException full) {
        return;
      } catch (IOException unremovable) {
        // A leftover empty folder is harmless; the restore is done without it.
        return;
      }
    }
  }

  /// A crash can leave the temporary file of an atomic write beside its target.
  private void removeTemporaries(Checkpoint from, Set<Path> folders) {
    for (var directory : folders) {
      try (Stream<Path> children = Files.list(directory)) {
        for (var child : children.toList()) {
          var name = child.getFileName().toString();
          if (name.startsWith(FileWrites.TEMPORARY_PREFIX)
              && name.endsWith(".tmp")
              && !from.contains(SiteFiles.relative(site, child))) Files.deleteIfExists(child);
        }
      } catch (IOException unreadable) {
        // The folder is gone or unreadable, and so holds nothing to clean.
      }
    }
  }

  private Checkpoint snapshot(Optional<String> designCells) throws IOException {
    return snapshot(designCells, storePaths, List.of(), Optional.empty());
  }

  private Checkpoint snapshot(
      Optional<String> designCells,
      List<String> directories,
      List<String> scopedPaths,
      Optional<Map<String, String>> reviewedDigests)
      throws IOException {
    var id = next;
    var directory = checkpoints.resolve(Long.toString(id));
    deleteTree(directory);
    try {
      var files = directory.resolve("files");
      Files.createDirectories(files);
      var design = SiteFiles.designFiles(site);
      var present = SiteFiles.dataFiles(site);
      var data = snapshotData(design, present, scopedPaths);
      var stored = SiteFiles.storeFiles(site, directories);
      var digests = new LinkedHashMap<String, String>();
      var paths = new ArrayList<String>(design.size() + data.size() + stored.size());
      paths.addAll(design);
      paths.addAll(data);
      paths.addAll(stored);
      for (var path : paths) {
        var copy = SiteFiles.inside(files, path);
        Files.createDirectories(copy.getParent());
        SiteFiles.required(site, Path.of(path)).read(input -> Files.copy(input, copy));
        digests.put(path, SiteFiles.digest(files, Path.of(path)));
      }
      if (reviewedDigests.isPresent()) checkReviewedDigests(reviewedDigests.get(), digests);
      boolean cells = designCells.isPresent();
      if (cells) {
        // Reading it checks the path and the schema before anything is kept.
        DesignCellsFile.read(site, designCells.get());
        Files.copy(site.resolve(designCells.get()), directory.resolve(Checkpoint.CELLS));
      }
      var taken =
          new Checkpoint(
              id,
              Instant.now(),
              design,
              data,
              present,
              directories,
              stored,
              Optional.of(SiteFiles.solveDirectories(site)),
              digests,
              cells,
              directory);
      replace(directory.resolve(MANIFEST), manifestText(taken));
      // A checkpoint can become the only copy of the site's earlier files as soon as the site
      // changes, so it is on disk before anything names it.
      forceTree(directory);
      DurableFiles.forceFolder(checkpoints);
      return taken;
    } catch (IOException | RuntimeException failed) {
      try {
        deleteTree(directory);
      } catch (IOException leftover) {
        failed.addSuppressed(leftover);
      }
      throw failed;
    }
  }

  private List<String> snapshotData(List<String> design, List<String> present, List<String> scope)
      throws IOException {
    var data = new TreeSet<>(SiteFiles.namedData(site, design, present));
    // A reviewed edit can change a data file and remove its last reference in the same decision.
    var existing = Set.copyOf(present);
    for (var path : scope)
      if (SiteFiles.namedDataPath(path) && existing.contains(path)) data.add(path);
    return List.copyOf(data);
  }

  /// Makes `now` the current checkpoint and `before` the previous one, in the one write that
  /// decides it.
  private void commit(Checkpoint now, Checkpoint before) throws IOException {
    commit(now, before, null);
  }

  private void commit(Checkpoint now, Checkpoint before, Replay held) throws IOException {
    long following = Math.max(next, now.id() + 1);
    replace(folder.resolve("site.txt"), site + "\n");
    replace(folder.resolve(STATE), stateText(now.id(), before, following, false, null, null, held));
    current = now;
    previous = before;
    next = following;
    retainedCurrent = null;
    retainedPrevious = null;
    tentative = false;
    heldReview = held;
    sweep();
  }

  private void advanceNext(long following) throws IOException {
    replace(
        folder.resolve(STATE),
        stateText(
            current.id(),
            previous,
            following,
            tentative,
            retainedCurrent,
            retainedPrevious,
            heldReview));
    next = following;
  }

  /// Removes every checkpoint folder the state does not name, left by an undone accept, a forgotten
  /// checkpoint or a crash before the state was written.
  private void sweep() {
    if (!Files.isDirectory(checkpoints)) return;
    try (Stream<Path> children = Files.list(checkpoints)) {
      var journal = readJournal();
      for (var child : children.toList()) {
        var name = child.getFileName().toString();
        long id = parseCheckpointId(name);
        boolean named =
            historyPins.containsKey(id)
                || (journal != null && journal.retains(id))
                || namesCheckpoint(current, name)
                || namesCheckpoint(previous, name)
                || namesCheckpoint(retainedCurrent, name)
                || namesCheckpoint(retainedPrevious, name)
                || (heldReview != null && namesCheckpoint(heldReview.after(), name));
        if (!named) deleteTree(child);
      }
    } catch (IOException unreadable) {
      // What is left is wasted space and nothing else; the next sweep tries again.
    }
  }

  private static boolean namesCheckpoint(Checkpoint checkpoint, String name) {
    return checkpoint != null && name.equals(Long.toString(checkpoint.id()));
  }

  private static long parseCheckpointId(String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      return -1;
    }
  }

  private void load() throws IOException {
    if (!Files.isDirectory(folder)) return;
    var state = folder.resolve(STATE);
    if (Files.isRegularFile(state)) {
      try {
        var json = Json.object(Json.read(state));
        next = (Long) json.get("next");
        current = json.get("current") == null ? null : read((Long) json.get("current"));
        previous = json.get("previous") == null ? null : read((Long) json.get("previous"));
        tentative = Boolean.TRUE.equals(json.get("tentative"));
        retainedCurrent =
            json.get("retained_current") == null ? null : read((Long) json.get("retained_current"));
        retainedPrevious =
            json.get("retained_previous") == null
                ? null
                : read((Long) json.get("retained_previous"));
        heldReview =
            readHeldReview(RestoreJournal.HeldReview.read(json.get("held_review")), current);
        if (heldReview != null && (previous != null || tentative))
          throw new IOException("A held review requires a committed before checkpoint.");
      } catch (RuntimeException unreadable) {
        throw new IOException("The checkpoint state is unreadable: " + state, unreadable);
      }
    }
    try (Stream<Path> children = Files.list(folder)) {
      for (var child : children.toList())
        if (child.getFileName().toString().endsWith(".tmp")) Files.deleteIfExists(child);
    }
    try {
      finishRestore();
    } catch (RestoreConflict conflict) {
      // Opening the site remains possible after an external save interrupted the restore.
      interruptedRestore = conflict;
    }
    sweep();
  }

  private RestoreJournal readJournal() throws IOException {
    var record = folder.resolve(RECORD);
    return Files.isRegularFile(record) ? RestoreJournal.read(record) : null;
  }

  private void requireNoUnfinishedRestore() throws IOException {
    var record = folder.resolve(RECORD);
    if (Files.notExists(record, LinkOption.NOFOLLOW_LINKS)) return;
    var journal = readJournal();
    if (journal == null || journal.conflict() == null)
      throw new IOException("An earlier restore is still pending. Nothing changed.");
  }

  private Restoration restoreRecorded(Checkpoint from, RestoreJournal journal) throws IOException {
    recordRestore(journal);
    applyRecorded(from, new RestoreAttempt(journal, journal), journal.approved(), false);
    return journal.plan();
  }

  private void recordRestore(RestoreJournal journal) throws IOException {
    replace(folder.resolve(RECORD), journal.text());
    pendingHistoryReplay = null;
    interruptedRestore = null;
  }

  private RestoreJournal finishRestore() throws IOException {
    var journal = readJournal();
    return journal == null ? null : finishRestore(journal);
  }

  private boolean published(RestoreJournal journal) {
    return journal.publishes(current, previous == null ? 0 : previous.id(), heldReview);
  }

  private RestoreJournal finishRestore(RestoreJournal journal) throws IOException {
    return finishRestore(new RestoreAttempt(journal, journal), null);
  }

  private RestoreJournal finishRestore(RestoreAttempt attempt, Checkpoint approvedSource)
      throws IOException {
    var journal = attempt.progress;
    reopenedWithSavedRecovery = journal.fromSaved();
    if (journal.conflict() != null) {
      interruptedRestore = journal.conflict();
      return null;
    }
    if (published(journal)) {
      // A crash after publishing history can leave the journal behind. Later edits are independent.
      attempt.retire(attempt.recorded);
      return journal;
    }
    var from = approvedSource == null ? restoreSource(journal) : approvedSource;
    var plan = journal.plan();
    var output = inspectConfirmedOutput(from, journal);
    if (output.change() != null)
      throw attempt.stop(
          attempt.recorded, from, output.change().path, output.verified(), output.change());
    // The record is a file a person could have edited, so it is checked like a new plan.
    check(from, plan);
    var observed = observePendingFiles(journal);
    var approved = journal.approved();
    if (approved == null || !approved.keySet().equals(observed.keySet())) {
      dropStaleRestore(attempt);
      return null;
    }
    var conflict = changedSinceRestore(from, journal, observed);
    if (conflict.isPresent()) {
      var completed =
          journal.confirmed() == null
              ? legacyCompletedOutput(from, journal, observed)
              : output.verified();
      if (completed.empty() && !journal.applying()) dropStaleRestore(attempt);
      else throw attempt.stop(attempt.recorded, from, conflict.get(), completed, null);
      return null;
    }
    var previousAfter = journal.previousAfter();
    // Only Redo publishes a positive previous checkpoint. Its inputs are outside the restore plan.
    if (approvedSource == null && previousAfter != null && previousAfter > 0) {
      var decision = replayBetween(read(previousAfter), from, plan.filePaths());
      var changedInput = changedReplayInput(decision);
      if (changedInput.isPresent())
        throw attempt.stop(attempt.recorded, from, changedInput.get(), output.verified(), null);
    }
    verifyJournalBackup(journal);
    applyRecorded(from, attempt, observed, true);
    recoveredHistory = journal.previousAfter() != null;
    recovered = Optional.of(new AppliedRestore(from, plan));
    return journal;
  }

  private record ConfirmedOutput(Restoration verified, TargetChanged change) {}

  private ConfirmedOutput inspectConfirmedOutput(Checkpoint source, RestoreJournal journal)
      throws IOException {
    var verified = new LinkedHashSet<String>();
    TargetChanged firstChange = null;
    var confirmed = journal.confirmedFiles();
    if (confirmed.isEmpty()) return new ConfirmedOutput(NO_STEPS, null);
    for (var path : journal.plan().filePaths()) {
      var version = confirmed.get(path);
      if (version == null) continue;
      if (!version.equals(versionIn(source, path)))
        throw new IOException(
            "The restore record has an invalid confirmed version of " + path + ".");
      try {
        requireApproved(path, version);
        verified.add(path);
      } catch (TargetChanged changed) {
        if (firstChange == null) firstChange = changed;
      }
    }
    // A recreated file must not be published to the editor as a deletion.
    return new ConfirmedOutput(selectFiles(journal.plan(), verified::contains), firstChange);
  }

  private Map<String, String> observePendingFiles(RestoreJournal journal) throws IOException {
    var observed = new TreeMap<>(journal.confirmedFiles());
    for (var path : journal.plan().filePaths())
      if (!observed.containsKey(path)) observed.put(path, present(path));
    return observed;
  }

  private void dropStaleRestore(RestoreAttempt attempt) throws IOException {
    attempt.retire(attempt.recorded);
    staleRestore = true;
    staleHistory = attempt.progress.previousAfter() != null;
  }

  private Checkpoint restoreSource(RestoreJournal journal) throws IOException {
    long id = journal.checkpoint();
    if (journal.fromSaved()) return readSaved(id);
    return current != null && current.id() == id ? current : read(id);
  }

  private void verifyJournalBackup(RestoreJournal journal) throws IOException {
    if (journal.backup() == 0) return;
    var backup = readSaved(journal.backup());
    checkBackup(backup, journal.approved());
    // The backup lived on disk between sessions. Confirm its bytes before relying on it again.
    for (var entry : journal.approved().entrySet()) {
      if (MISSING_FILE.equals(entry.getValue())) continue;
      var copy = backup.stored(entry.getKey());
      if (!SiteFiles.digest(folder, folder.relativize(copy)).equals(entry.getValue()))
        throw new IOException("The saved copy has changed: " + entry.getKey());
    }
  }

  private void applyRecorded(
      Checkpoint from, RestoreAttempt attempt, Map<String, String> observed, boolean resumed)
      throws IOException {
    var journal = attempt.progress;
    var previousAfter = journal.previousAfter();
    var before = previousAfter == null || previousAfter == 0 ? null : read(previousAfter);
    var held = readHeldReview(journal.held(), from);
    if (held != null && !journal.plan().filePaths().containsAll(journal.held().paths()))
      throw new IOException("The restore omits a file held for Review.");
    var completed = applyAttempt(from, attempt, observed, resumed);
    try {
      if (previousAfter != null) commit(from, before, held);
      attempt.retire(attempt.recorded);
    } catch (IOException failure) {
      // Site files have already been applied. Publishing state or retiring the journal can fail
      // independently, and finishRestore still owns the retry.
      throw interrupted(from, journal, completed, failure);
    }
    if (previousAfter != null) sweep();
  }

  private Restoration applyAttempt(
      Checkpoint source, RestoreAttempt attempt, Map<String, String> observed, boolean resumed)
      throws IOException {
    var journal = attempt.progress;
    attempt.publish(attempt.recorded, journal.beginning());
    Restoration completed;
    try {
      completed = apply(source, journal.plan(), observed, journal.backup(), resumed);
    } catch (RestoreConflict conflict) {
      throw attempt.stopAfterApply(source, conflict);
    } catch (IOException failure) {
      var steps = failure instanceof RestoreInterrupted stopped ? stopped.completed() : NO_STEPS;
      attempt.confirm(source, steps);
      try {
        attempt.publish(attempt.recorded, attempt.progress);
      } catch (IOException unrecorded) {
        failure.addSuppressed(unrecorded);
      }
      throw failure;
    }
    attempt.confirm(source, completed);
    try {
      attempt.publish(attempt.recorded, attempt.progress);
    } catch (IOException unrecorded) {
      throw interrupted(source, journal, completed, unrecorded);
    }
    return completed;
  }

  private static IOException interrupted(
      Checkpoint source, RestoreJournal journal, Restoration completed, IOException failure) {
    return completed.empty()
        ? failure
        : new RestoreInterrupted(source, completed, journal.backup(), failure);
  }

  /// Publish the in-flight marker before touching the site. If writing progress fails, an opener
  /// can still tell that an original version may be an outside save after a completed mutation. The
  /// live continuation also carries the confirmed output that could not be published.
  private final class RestoreAttempt {
    private RestoreJournal recorded;
    private RestoreJournal progress;

    private RestoreAttempt(RestoreJournal recorded, RestoreJournal progress) {
      this.recorded = recorded;
      this.progress = progress;
    }

    private void requireRecord(RestoreJournal expected) throws IOException {
      if (!expected.equals(readJournal()))
        throw new IOException("The pending restore changed before Studio could record progress.");
    }

    private void publish(RestoreJournal expected, RestoreJournal next) throws IOException {
      requireRecord(expected);
      if (expected.equals(next)) return;
      replace(folder.resolve(RECORD), next.text());
      recorded = next;
    }

    private void retire(RestoreJournal expected) throws IOException {
      requireRecord(expected);
      Files.delete(folder.resolve(RECORD));
    }

    private void confirm(Checkpoint source, Restoration completed) {
      progress = progress.confirming(source, completed);
    }

    private RestoreConflict stopAfterApply(Checkpoint source, RestoreConflict conflict)
        throws IOException {
      var steps = conflict.completed();
      confirm(source, steps);
      // Any confirmation can be superseded while the restore runs. The journal carries file
      // confirmations across attempts, while folder steps come from this attempt.
      var verified = inspectConfirmedOutput(source, progress).verified();
      var completed =
          new Restoration(
              verified.written(), verified.deleted(), steps.createFolders(), steps.removeFolders());
      return stop(recorded, source, conflict.path(), completed, (IOException) conflict.getCause());
    }

    private RestoreConflict stop(
        RestoreJournal expected,
        Checkpoint source,
        String path,
        Restoration completed,
        IOException cause)
        throws IOException {
      var conflict = new RestoreConflict(path, source, completed, progress.backup(), cause);
      // Keep the stopped outcome in the live continuation if it cannot reach disk yet.
      progress = progress.stoppedAt(conflict);
      try {
        publish(expected, progress);
      } catch (IOException unrecorded) {
        throw interrupted(source, progress, completed, unrecorded);
      }
      interruptedRestore = conflict;
      return conflict;
    }
  }

  /// An unsettled attempt may have replaced any of its pending files. Only a target already at the
  /// restore version can be left in place without risking an outside save of the original bytes.
  private static Optional<String> changedSinceRestore(
      Checkpoint to, RestoreJournal journal, Map<String, String> observed) {
    return journal.plan().filePaths().stream()
        .filter(
            path -> journal.applying() || !observed.get(path).equals(journal.approved().get(path)))
        .filter(path -> !observed.get(path).equals(versionIn(to, path)))
        .findFirst();
  }

  private static Restoration legacyCompletedOutput(
      Checkpoint to, RestoreJournal journal, Map<String, String> observed) {
    // Old reports used the versions visible on disk because old journals had no confirmed output.
    return selectFiles(
        journal.plan(),
        path ->
            !observed.get(path).equals(journal.approved().get(path))
                && observed.get(path).equals(versionIn(to, path)));
  }

  private static Restoration selectFiles(Restoration plan, Predicate<String> selected) {
    return new Restoration(
        plan.written().stream().filter(selected).toList(),
        plan.deleted().stream().filter(selected).toList());
  }

  private Replay readHeldReview(RestoreJournal.HeldReview held, Checkpoint before)
      throws IOException {
    if (held == null) return null;
    if (before == null || before.id() >= held.accepted())
      throw new IOException("The held review has invalid checkpoint ids.");
    var replay = replayBetween(before, read(held.accepted()), new LinkedHashSet<>(held.paths()));
    if (replay.changes().size() != held.paths().size())
      throw new IOException("The held review has an invalid replay scope.");
    return replay;
  }

  private static List<String> strings(Object json) {
    var all = new ArrayList<String>();
    for (var item : Json.array(json)) all.add((String) item);
    return all;
  }

  private Checkpoint read(long id) throws IOException {
    return read(id, checkpoints.resolve(Long.toString(id)));
  }

  private Checkpoint read(long id, Path directory) throws IOException {
    var manifest = directory.resolve(MANIFEST);
    try {
      var json = Json.object(Json.read(manifest));
      var format = json.get("format");
      boolean legacy = Long.valueOf(LEGACY_FORMAT).equals(format);
      if (!legacy && !Long.valueOf(FORMAT).equals(format))
        throw new IOException("Unknown checkpoint format in " + manifest);
      var digests = new LinkedHashMap<String, String>();
      var design = readEntries(json.get("design"), digests, SiteFiles::designPath);
      var data = readEntries(json.get("data"), digests, SiteFiles::namedDataPath);
      var directories =
          legacy ? List.<String>of() : SiteFiles.storePaths(strings(json.get("store_paths")));
      var stored =
          legacy
              ? List.<String>of()
              : readEntries(
                  json.get("store"),
                  digests,
                  path -> SiteFiles.coveringStore(directories, path) != null);
      return new Checkpoint(
          id,
          Instant.parse((String) json.get("created")),
          design,
          data,
          strings(json.get("known_data")),
          directories,
          stored,
          json.containsKey("solve_directories")
              ? Optional.of(readSolveDirectories(json.get("solve_directories")))
              : Optional.empty(),
          digests,
          (Boolean) json.get("design_cells"),
          directory);
    } catch (RuntimeException unreadable) {
      throw new IOException("The checkpoint " + id + " is unreadable: " + manifest, unreadable);
    }
  }

  private static List<String> readSolveDirectories(Object values) throws IOException {
    var directories = strings(values);
    for (var path : directories)
      if (!SiteFiles.solveDirectory(path))
        throw new IOException("Invalid checkpoint folder: " + path);
    return directories;
  }

  private List<String> readEntries(
      Object json, LinkedHashMap<String, String> digests, Predicate<String> covered)
      throws IOException {
    var paths = new ArrayList<String>();
    for (var item : Json.array(json)) {
      var entry = Json.object(item);
      var path = (String) entry.get("path");
      SiteFiles.inside(site, path);
      if (!covered.test(path) || digests.containsKey(path))
        throw new IOException("Invalid checkpoint file: " + path);
      paths.add(path);
      digests.put(path, (String) entry.get("sha256"));
    }
    paths.sort(Comparator.naturalOrder());
    return paths;
  }

  private static String manifestText(Checkpoint checkpoint) {
    var out = new StringBuilder("{\"format\":").append(FORMAT);
    out.append(",\"id\":").append(checkpoint.id());
    out.append(",\"created\":").append(quote(checkpoint.created().toString()));
    out.append(",\"design\":").append(entries(checkpoint, checkpoint.designFiles()));
    out.append(",\"data\":").append(entries(checkpoint, checkpoint.dataFiles()));
    out.append(",\"known_data\":").append(list(checkpoint.knownData()));
    out.append(",\"store_paths\":").append(list(checkpoint.storePaths()));
    out.append(",\"store\":").append(entries(checkpoint, checkpoint.storeFiles()));
    checkpoint
        .solveDirectories()
        .ifPresent(dirs -> out.append(",\"solve_directories\":").append(list(dirs)));
    out.append(",\"design_cells\":").append(checkpoint.hasDesignCells());
    return out.append("}\n").toString();
  }

  private static String entries(Checkpoint checkpoint, List<String> paths) {
    var out = new StringBuilder("[");
    for (var path : paths) {
      if (out.length() > 1) out.append(',');
      out.append("{\"path\":")
          .append(quote(path))
          .append(",\"sha256\":")
          .append(quote(checkpoint.digests().get(path)))
          .append('}');
    }
    return out.append(']').toString();
  }

  private static String stateText(
      Long current,
      Checkpoint previous,
      long next,
      boolean tentative,
      Checkpoint retainedCurrent,
      Checkpoint retainedPrevious,
      Replay held) {
    return "{\"current\":"
        + current
        + ",\"previous\":"
        + (previous == null ? "null" : Long.toString(previous.id()))
        + ",\"next\":"
        + next
        + ",\"tentative\":"
        + tentative
        + ",\"retained_current\":"
        + (retainedCurrent == null ? "null" : Long.toString(retainedCurrent.id()))
        + ",\"retained_previous\":"
        + (retainedPrevious == null ? "null" : Long.toString(retainedPrevious.id()))
        + heldReviewText(held)
        + "}\n";
  }

  private static String heldReviewText(Replay held) {
    if (held == null) return "";
    return ",\"held_review\":" + Json.encode(RestoreJournal.HeldReview.from(held).describe());
  }

  private String present(String path) throws IOException {
    var file = SiteFiles.inside(site, path);
    return SiteFiles.regularFile(site, file) ? SiteFiles.digest(site, Path.of(path)) : MISSING_FILE;
  }

  private static String versionIn(Checkpoint checkpoint, String path) {
    return checkpoint.digests().getOrDefault(path, MISSING_FILE);
  }

  private static String list(List<String> items) {
    var out = new StringBuilder("[");
    for (var item : items) {
      if (out.length() > 1) out.append(',');
      out.append(quote(item));
    }
    return out.append(']').toString();
  }

  private static String quote(String text) {
    var out = new StringBuilder("\"");
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        default -> {
          if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    return out.append('"').toString();
  }

  /// Replaces `file` whole, so a crash leaves the old text or the new and never part of either.
  private static void replace(Path file, String text) throws IOException {
    var parent = file.getParent();
    Files.createDirectories(parent);
    var temporary = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DurableFiles.force(temporary);
      DurableFiles.replace(temporary, file);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static void deleteTree(Path directory) throws IOException {
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (Stream<Path> all = Files.walk(directory)) {
      for (var path : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
    }
  }

  /// The folder name for a site: its name, so a person can tell the folders apart, and a key from
  /// its real path, so two sites with the same name do not meet.
  private static String stem(Path real) {
    var last = real.getFileName();
    var name =
        (last == null ? "site" : last.toString())
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-|-$", "");
    var digest = sha256(real.toString().getBytes(StandardCharsets.UTF_8));
    return (name.isEmpty() ? "site" : name) + "-" + HexFormat.of().formatHex(digest, 0, 16);
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
    }
  }

  @Override
  public String toString() {
    return "CheckpointStore[" + site + "]";
  }
}
