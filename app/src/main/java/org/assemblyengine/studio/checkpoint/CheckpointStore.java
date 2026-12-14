package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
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
///   state.json               which checkpoint is current and which is previous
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
/// between is finished by [#open] the next time the site is opened.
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
  }

  /// The exact accepted versions, and only the paths changed by the acceptance.
  public record Replay(Checkpoint before, Checkpoint after, List<FileChange> changes) {
    public Replay {
      changes = List.copyOf(changes);
    }
  }

  /// Only the one file the builder has agreed to discard may differ from the accepted checkpoint.
  public record Discard(String file, String laterText, List<String> stepFiles) {
    public Discard {
      stepFiles = List.copyOf(stepFiles);
    }
  }

  private static final String STATE = "state.json";
  private static final String RECORD = "restore.json";
  private static final String MANIFEST = "manifest.json";
  private static final int LEGACY_FORMAT = 1;
  private static final int FORMAT = 2;

  private final Path site;
  private final Path folder;
  private final Path checkpoints;
  private final FileWrites writes;
  private volatile List<String> storePaths = List.of();
  private Checkpoint current;
  private Checkpoint previous;
  private Checkpoint retainedCurrent;
  private Checkpoint retainedPrevious;
  private boolean tentative;
  private long next = 1;
  private Optional<AppliedRestore> recovered = Optional.empty();
  private final java.util.Map<Long, Integer> historyPins = new java.util.HashMap<>();
  private boolean recoveredHistory;
  private boolean staleRestore;

  private CheckpointStore(Path site, Path folder, FileWrites writes) {
    this.site = site;
    this.folder = folder;
    this.checkpoints = folder.resolve("checkpoints");
    this.writes = writes;
  }

  /// Opens the store of `site` under `root`, and finishes a restore that a crash cut short. The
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

  /// The checkpoint a restore goes back to, or empty before the first.
  public synchronized Optional<Checkpoint> current() {
    return Optional.ofNullable(current);
  }

  /// The checkpoint before the current one, which undoing an accept goes back to, or empty.
  public synchronized Optional<Checkpoint> previous() {
    return Optional.ofNullable(previous);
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
  /// @throws IOException if a file cannot be read or copied, or the cells are not a valid design
  ///   cells file
  public synchronized Checkpoint create(Optional<String> designCells) throws IOException {
    var taken = snapshot(designCells);
    commit(taken, null);
    return taken;
  }

  /// Takes a turn checkpoint without forgetting the history of the preceding accept. A turn that
  /// changes nothing can discard this checkpoint without touching the site's files.
  public synchronized Checkpoint createTentative(Optional<String> designCells) throws IOException {
    if (tentative) throw new IllegalStateException("A tentative checkpoint is already open.");
    var taken = snapshot(designCells);
    long following = Math.max(next, taken.id() + 1);
    replace(folder.resolve("site.txt"), site + "\n");
    replace(folder.resolve(STATE), stateText(taken.id(), null, following, true, current, previous));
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
    if (tentative) commit(current, previous);
  }

  /// Drops the tentative checkpoint and restores only the store's preceding history. The state
  /// stops naming the unused copy before its storage is deleted; no site file is restored.
  public synchronized void discardTentative() throws IOException {
    if (!tentative) throw new IllegalStateException("There is no tentative checkpoint.");
    if (Files.exists(folder.resolve(RECORD)))
      throw new IOException(
          "Finish the pending checkpoint restore before discarding its checkpoint.");
    var unused = current;
    replace(
        folder.resolve(STATE),
        stateText(
            retainedCurrent == null ? null : retainedCurrent.id(),
            retainedPrevious,
            next,
            false,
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
    var taken = snapshot(designCells);
    commit(taken, current);
    return taken;
  }

  /// Goes back to the checkpoint before the last accept: it becomes current again and the accepted
  /// one is forgotten. No site file changes, so the changes the accept took in show again as
  /// changes since the checkpoint.
  ///
  /// @throws IllegalStateException if there is no previous checkpoint
  /// @throws IOException if the state cannot be written
  public synchronized Checkpoint undoAccept() throws IOException {
    if (previous == null) throw new IllegalStateException("There is no accept to undo.");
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
  /// @throws IOException if a file cannot be written or deleted; the record stays, and the next
  ///   open finishes the restore
  public synchronized Restoration restore() throws IOException {
    var plan = plan();
    check(current, plan);

    Files.createDirectories(folder);
    replace(folder.resolve(RECORD), recordText(current.id(), plan));
    apply(current, plan);
    return plan;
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
  public synchronized Restoration reject(Recovery confirmed) throws IOException {
    requireCurrent(confirmed);
    var scope = confirmed.plan();
    saveProposed(scope);
    var record = recordText(confirmed.id(), scope);
    requireCurrent(confirmed);
    replace(folder.resolve(RECORD), record);
    apply(current, scope);
    return scope;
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
    var digests = new java.util.TreeMap<String, String>();
    var paths = new ArrayList<>(plan.written());
    paths.addAll(plan.deleted());
    for (var path : paths)
      digests.put(
          path,
          SiteFiles.regularFile(site, SiteFiles.inside(site, path))
              ? SiteFiles.digest(site, Path.of(path))
              : "missing");
    return digests;
  }

  /// Puts saved copy `id` back after keeping the site's files as they are now as a new saved copy,
  /// so a recovery can itself be recovered. Nothing in the site changes unless that copy is
  /// complete, and nothing changes if the files differ from `expected`, the recovery the builder
  /// saw.
  ///
  /// A recovery writes no restore record: the copy of the files before it is the way back from a
  /// recovery cut short, and the record's replay would put back the current checkpoint instead.
  ///
  /// @return the number of the copy of the files from before the recovery
  /// @throws IOException if the files changed since `expected`, or a file cannot be copied, written
  ///   or deleted
  public synchronized long recover(Recovery expected) throws IOException {
    if (current == null) throw new IllegalStateException("There is no checkpoint to recover to.");
    var from = readSaved(expected.id());
    var plan = plan(from);
    if (!from.equals(expected.source())
        || !plan.equals(expected.plan())
        || !found(plan).equals(expected.found()))
      throw new IOException("The files changed since you looked. Review the recovery again.");
    check(from, plan);
    var backup = snapshot(Optional.empty());
    long following = backup.id() + 1;
    replace(
        folder.resolve(STATE),
        stateText(current.id(), previous, following, tentative, retainedCurrent, retainedPrevious));
    next = following;
    var destination = savedVersions(backup.id()).getParent();
    Files.createDirectories(destination.getParent());
    Files.move(backup.directory(), destination, StandardCopyOption.ATOMIC_MOVE);
    // The site remains editable outside Studio while the backup is being made.
    if (!plan(from).equals(plan) || !found(plan).equals(expected.found()))
      throw new IOException("The files changed while saving a copy. Review the recovery again.");
    apply(from, plan, false);
    return backup.id();
  }

  public synchronized Path savedVersions(long number) {
    return folder.resolve("saved-checkpoints").resolve(Long.toString(number)).resolve("files");
  }

  public synchronized long saveProposed(Restoration scope) throws IOException {
    check(current, scope);
    var copy = snapshot(Optional.empty());
    // A proposal can remove the last reference to a data file while also changing its bytes.
    for (var path : scope.written()) {
      var target = SiteFiles.inside(site, path);
      if (!copy.contains(path) && SiteFiles.regularFile(site, target)) {
        var saved = SiteFiles.inside(copy.directory().resolve("files"), path);
        Files.createDirectories(saved.getParent());
        SiteFiles.required(site, Path.of(path)).read(input -> Files.copy(input, saved));
      }
    }
    long following = copy.id() + 1;
    replace(
        folder.resolve(STATE),
        stateText(current.id(), previous, following, tentative, retainedCurrent, retainedPrevious));
    next = following;
    var destination = savedVersions(copy.id()).getParent();
    Files.createDirectories(destination.getParent());
    Files.move(copy.directory(), destination, StandardCopyOption.ATOMIC_MOVE);
    return copy.id();
  }

  /// A single file is replaced atomically. The multi-file journal is used only for the final
  /// decision, so recovering it never closes a partially decided proposal.
  public synchronized Restoration restoreReviewed(Restoration scope, boolean finalDecision)
      throws IOException {
    if (!finalDecision && scope.written().size() + scope.deleted().size() != 1)
      throw new IOException("Choose one file to restore.");
    var paths = new ArrayList<>(scope.written());
    paths.addAll(scope.deleted());
    for (var path : paths)
      if (path.startsWith(".ae/"))
        throw new IOException("An extension store must be restored with its checkpoint.");
    var pending = plan();
    if (!pending.written().containsAll(scope.written())
        || !pending.deleted().containsAll(scope.deleted()))
      throw new IOException("The files to restore have changed. Review them again.");
    check(current, scope);
    if (finalDecision) replace(folder.resolve(RECORD), recordText(current.id(), scope));
    apply(current, scope);
    return scope;
  }

  /// Undo just the accepted solve. Later design edits and files from other solves stay in place.
  public synchronized void restorePreviousSolve(List<String> paths) throws IOException {
    if (previous == null || current == null)
      throw new IOException("There is no solve checkpoint to restore.");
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
    replace(folder.resolve(RECORD), recordText(previous.id(), scope));
    apply(previous, scope);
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
    var changes = new ArrayList<FileChange>();
    for (var path : selected) {
      String before = previous.digests().get(path);
      String after = current.digests().get(path);
      if (java.util.Objects.equals(before, after)) continue;
      var kind =
          before == null
              ? FileChange.Kind.ADDED
              : after == null ? FileChange.Kind.DELETED : FileChange.Kind.CHANGED;
      changes.add(new FileChange(path, kind, SiteFiles.dataLike(path)));
    }
    historyPins.merge(previous.id(), 1, Integer::sum);
    historyPins.merge(current.id(), 1, Integer::sum);
    return new Replay(previous, current, changes);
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
    if (Files.isRegularFile(folder.resolve(RECORD)))
      throw new IOException("An earlier restore is still pending. Nothing changed.");
    decisionScope(decision, false, discard);
  }

  public synchronized Restoration replayDecision(Replay decision, boolean redo, Discard discard)
      throws IOException {
    if (discard != null && Files.isRegularFile(folder.resolve(RECORD)))
      throw new IOException("An earlier restore is still pending. Nothing changed.");
    if (Files.isRegularFile(folder.resolve(RECORD))) finishRestore();
    var scope = decisionScope(decision, redo, discard);
    var from = redo ? decision.before() : decision.after();
    var to = redo ? decision.after() : decision.before();
    replace(folder.resolve(RECORD), recordText(to.id(), scope, redo ? from.id() : 0L));
    apply(to, scope, false);
    commit(to, redo ? from : null);
    Files.deleteIfExists(folder.resolve(RECORD));
    return scope;
  }

  private Restoration decisionScope(Replay decision, boolean redo, Discard discard)
      throws IOException {
    var from = redo ? decision.before() : decision.after();
    var to = redo ? decision.after() : decision.before();
    if (current == null
        || !current.directory().equals(from.directory())
        || !to.directory().equals(checkpoints.resolve(Long.toString(to.id()))))
      throw new IOException("The checkpoint changed. This acceptance cannot be replayed.");
    var changed = new LinkedHashSet<String>();
    for (var change : decision.changes()) changed.add(change.path());
    if (discard != null) {
      checkDiscardScope(from, to, redo, discard, changed);
      changed.add(discard.file());
    }

    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    for (String path : changed) {
      if (discard != null && path.equals(discard.file())) checkDiscardedText(discard);
      else checkDecisionFile(path, from.digests().get(path));
      (to.contains(path) ? written : deleted).add(path);
    }
    var scope = directoryPlan(to, written, deleted, solveParents(changed)::contains);
    check(to, scope);
    return scope;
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
          "Studio doesn't have both saved versions of " + file + ". Nothing changed.");
    // Even an unchanged companion of the editor step must agree with the saved checkpoint.
    for (String path : discard.stepFiles()) {
      if (!changed.contains(path) && !path.equals(file))
        checkDecisionFile(path, from.digests().get(path));
    }
  }

  private void checkDiscardedText(Discard discard) throws IOException {
    var file = SiteFiles.required(site, Path.of(discard.file()));
    file.read(input -> {
      if (!Arrays.equals(
          input.readAllBytes(), discard.laterText().getBytes(StandardCharsets.UTF_8)))
        throw new IOException(discard.file() + " changed after it was closed. Nothing changed.");
      return null;
    });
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
    if (!java.util.Objects.equals(present(path), expected))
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
    var plan = plan();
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
    for (var path : SiteFiles.namedData(site, design, data))
      if (!current.contains(path) && !current.knownData().contains(path)) delete.add(path);
    for (var path : stored) if (!current.contains(path)) delete.add(path);
    return directoryPlan(current, write, delete, path -> true);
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

  private void apply(Checkpoint from, Restoration plan) throws IOException {
    apply(from, plan, true);
  }

  private void apply(Checkpoint from, Restoration plan, boolean retireRecord) throws IOException {
    var folders = new LinkedHashSet<Path>();
    for (var path : plan.createFolders()) Files.createDirectories(site.resolve(path));
    for (var path : plan.written()) {
      var target = site.resolve(path);
      var copy = from.stored(path);
      writes.put(SiteFiles.required(folder, folder.relativize(copy)), target);
      folders.add(target.getParent());
    }
    var data = site.resolve("data");
    for (var path : plan.deleted()) {
      var target = site.resolve(path);
      writes.delete(target);
      var store = SiteFiles.coveringStore(from.storePaths(), path);
      if (!SiteFiles.solveDirectory(site.relativize(target.getParent()).toString()))
        prune(target.getParent(), store == null ? data : site.resolve(store));
    }
    for (var path : plan.removeFolders()) Files.deleteIfExists(site.resolve(path));
    removeTemporaries(from, folders);
    if (retireRecord) Files.deleteIfExists(folder.resolve(RECORD));
  }

  /// Removes folders left empty, without removing the site, `data`, or a declared store root.
  private void prune(Path from, Path boundary) {
    for (var at = from; !at.equals(site) && !at.equals(boundary); at = at.getParent()) {
      try {
        Files.delete(at);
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
    var directories = storePaths;
    var id = next;
    var directory = checkpoints.resolve(Long.toString(id));
    deleteTree(directory);
    try {
      var files = directory.resolve("files");
      Files.createDirectories(files);
      var design = SiteFiles.designFiles(site);
      var present = SiteFiles.dataFiles(site);
      var data = SiteFiles.namedData(site, design, present);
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

  /// Makes `now` the current checkpoint and `before` the previous one, in the one write that
  /// decides it.
  private void commit(Checkpoint now, Checkpoint before) throws IOException {
    long following = Math.max(next, now.id() + 1);
    replace(folder.resolve("site.txt"), site + "\n");
    replace(folder.resolve(STATE), stateText(now.id(), before, following, false, null, null));
    current = now;
    previous = before;
    next = following;
    retainedCurrent = null;
    retainedPrevious = null;
    tentative = false;
    sweep();
  }

  /// Removes every checkpoint folder the state does not name, left by an undone accept, a forgotten
  /// checkpoint or a crash before the state was written.
  private void sweep() {
    if (!Files.isDirectory(checkpoints)) return;
    try (Stream<Path> children = Files.list(checkpoints)) {
      for (var child : children.toList()) {
        var name = child.getFileName().toString();
        boolean named =
            historyPins.containsKey(parseCheckpointId(name))
                || (current != null && name.equals(Long.toString(current.id())))
                || (previous != null && name.equals(Long.toString(previous.id())))
                || (retainedCurrent != null && name.equals(Long.toString(retainedCurrent.id())))
                || (retainedPrevious != null && name.equals(Long.toString(retainedPrevious.id())));
        if (!named) deleteTree(child);
      }
    } catch (IOException unreadable) {
      // What is left is wasted space and nothing else; the next sweep tries again.
    }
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
      } catch (RuntimeException unreadable) {
        throw new IOException("The checkpoint state is unreadable: " + state, unreadable);
      }
    }
    try (Stream<Path> children = Files.list(folder)) {
      for (var child : children.toList())
        if (child.getFileName().toString().endsWith(".tmp")) Files.deleteIfExists(child);
    }
    finishRestore();
    sweep();
  }

  private void finishRestore() throws IOException {
    var record = folder.resolve(RECORD);
    if (!Files.isRegularFile(record)) return;
    Checkpoint from;
    Restoration plan;
    Long previousAfter;
    java.util.Map<?, ?> was;
    try {
      var json = Json.object(Json.read(record));
      long id = (Long) json.get("checkpoint");
      previousAfter = (Long) json.get("previous_after");
      from = current != null && current.id() == id ? current : read(id);
      plan =
          new Restoration(
              strings(json.get("write")),
              strings(json.get("delete")),
              strings(json.getOrDefault("mkdir", List.of())),
              strings(json.getOrDefault("rmdir", List.of())));
      was = json.get("was") instanceof java.util.Map<?, ?> digests ? digests : null;
    } catch (RuntimeException unreadable) {
      throw new IOException("The restore record is unreadable: " + record, unreadable);
    }
    // The record is a file a person could have edited, so it is checked like a new plan.
    check(from, plan);
    if (!sameSite(from, plan, was)) {
      // The site is not the one this restore began on, so what it remembers is not written into
      // it. The checkpoints stay; only the unfinished decision is dropped.
      Files.deleteIfExists(record);
      staleRestore = true;
      return;
    }
    if (previousAfter == null) apply(from, plan);
    else {
      apply(from, plan, false);
      var before = previousAfter == 0 ? null : read(previousAfter);
      commit(from, before);
      Files.deleteIfExists(record);
      recoveredHistory = true;
    }
    recovered = Optional.of(new AppliedRestore(from, plan));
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
      Checkpoint retainedPrevious) {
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
        + "}\n";
  }

  private String recordText(long checkpoint, Restoration plan) throws IOException {
    return recordText(checkpoint, plan, null);
  }

  /// The record of a restore about to start. It holds each file's digest as it is now, so that
  /// finishing the restore later can tell the site it was started on from a different one.
  private String recordText(long checkpoint, Restoration plan, Long previousAfter)
      throws IOException {
    var was = new StringBuilder("{");
    for (var path : plan.written())
      was.append(was.length() > 1 ? "," : "").append(quote(path)).append(':').append(now(path));
    for (var path : plan.deleted())
      was.append(was.length() > 1 ? "," : "").append(quote(path)).append(':').append(now(path));
    was.append('}');
    return "{\"checkpoint\":"
        + checkpoint
        + (previousAfter == null ? "" : ",\"previous_after\":" + previousAfter)
        + ",\"write\":"
        + list(plan.written())
        + ",\"delete\":"
        + list(plan.deleted())
        + ",\"mkdir\":"
        + list(plan.createFolders())
        + ",\"rmdir\":"
        + list(plan.removeFolders())
        + ",\"was\":"
        + was
        + "}\n";
  }

  /// The quoted digest of a site file, or an empty string when the file is absent.
  private String now(String path) throws IOException {
    var present = present(path);
    return quote(present == null ? "" : present);
  }

  /// Whether every file a recovered restore would touch is still as the restore found it, or
  /// already as the restore leaves it. A site whose files are anything else was changed since the
  /// restore began, and the remembered files are not written into it.
  private boolean sameSite(Checkpoint to, Restoration plan, java.util.Map<?, ?> was)
      throws IOException {
    if (was == null) return false;
    for (var path : plan.written()) {
      var present = present(path);
      if (!java.util.Objects.equals(present, emptyToNull(was.get(path)))
          && !java.util.Objects.equals(present, to.digests().get(path))) return false;
    }
    for (var path : plan.deleted()) {
      var present = present(path);
      if (present != null && !present.equals(emptyToNull(was.get(path)))) return false;
    }
    return true;
  }

  private String present(String path) throws IOException {
    var file = SiteFiles.inside(site, path);
    return SiteFiles.regularFile(site, file) ? SiteFiles.digest(site, Path.of(path)) : null;
  }

  private static String emptyToNull(Object digest) {
    return digest instanceof String text && !text.isEmpty() ? text : null;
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
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
    try {
      var digest =
          MessageDigest.getInstance("SHA-256")
              .digest(real.toString().getBytes(StandardCharsets.UTF_8));
      return (name.isEmpty() ? "site" : name) + "-" + HexFormat.of().formatHex(digest, 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
    }
  }

  @Override
  public String toString() {
    return "CheckpointStore[" + site + "]";
  }
}
