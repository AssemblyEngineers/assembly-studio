package org.assemblyengine.studio.checkpoint;

import static org.assemblyengine.studio.checkpoint.StoreFiles.deleteTree;
import static org.assemblyengine.studio.checkpoint.StoreFiles.replace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.jspecify.annotations.Nullable;

/// The checkpoints of one site: Studio's copy of the design from before a turn, the one before that
/// for undoing an accept, and the restore that puts a copy back.
///
/// A checkpoint holds the design files, the data files they name, every kit file under `data/`, the
/// declared component stores and the design cells of that moment (see [SiteFiles]). Other files
/// under `.ae/`, including `.ae/components/`, are not part of a checkpoint.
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
/// This class writes only inside the store folder, in a restore the checkpoint's covered site
/// files, and the copies of [#closeWithCopies] in a new folder of the site. It never runs an `ae`
/// command. Calls block on disk: make them off the event dispatch thread. One store per site is
/// assumed: two windows on the same site do not coordinate.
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
  ///
  /// @param leftAlone the files among `changes` that one of the two checkpoints cannot account for.
  ///   A replay removes and overwrites none of them, and writes one only where nothing stands
  public record Replay(
      Checkpoint before, Checkpoint after, List<FileChange> changes, List<LeftAlone> leftAlone) {
    public Replay {
      changes = List.copyOf(changes);
      leftAlone = List.copyOf(leftAlone);
    }

    /// Inputs that were already on disk but first named by the accepted design.
    public Map<String, String> referencedData() {
      var known = Set.copyOf(before.knownData());
      var inputs = new TreeMap<String, String>();
      for (var path : after.dataFiles())
        // Only a checkpoint from before Studio kept every kit can know a kit and not hold it,
        // which says nothing about whether the accepted design started to use it.
        if (known.contains(path) && !before.contains(path) && !SiteFiles.kitPath(path))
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
      return (IOException) Objects.requireNonNull(getCause());
    }
  }

  private static final String STATE = "state.json";
  private static final Restoration NO_STEPS = new Restoration(List.of(), List.of());

  /// A restore or a review's own decision that Studio turns down before it changes anything, said
  /// in words for the builder.
  public static final class Refused extends IOException {
    Refused(String message) {
      super(message);
    }
  }

  /// The approved version of a path that had no file when it was reviewed.
  public static final String MISSING_FILE = "missing";

  private final Path site;
  private final @Nullable WorldCheckpoint world;
  private final SiteWriteLock layout;
  private final Path folder;
  private final Path checkpoints;
  // Replaced only by a test that injects a failing writer into a store a proposal opened.
  private SiteRestore siteRestore;
  private final RestoreScope restoreScope;
  private final RestoreRecord restoreRecord;
  private static final String WAITING =
      "A restore is waiting for another program to finish. You can read the site now. "
          + "Retry the restore before editing, solving or accepting changes.";
  private boolean waitingForRestore;
  private final CheckpointRetention retention;
  private final SiteSnapshot snapshots;
  private volatile List<String> storePaths = List.of();
  // The before side of a held review is always current. Only the accepted side needs another root.
  private StoreState state = StoreState.EMPTY;
  // A rejected offer's copy that is no longer current. Whoever rejected the offer still reads the
  // files it put back from there.
  private @Nullable Checkpoint rejected;
  // What recovery did. Opening writes it, and so does a replay that finishes an interrupted one,
  // which changes several fields in turn under the lock. Read it only under the lock too.
  private Optional<AppliedRestore> recovered = Optional.empty();
  private boolean recoveredHistory;
  private boolean reopenedWithSavedRecovery;
  private boolean staleRestore;
  private @Nullable RestoreConflict interruptedRestore;
  private @Nullable RestoreJournal openingReport;
  private boolean staleHistory;
  // Why the last try to put a kit back could not write it, for as long as the store is open.
  private final Map<String, String> unwritten = new HashMap<>();
  private @Nullable PendingReplay pendingHistoryReplay;

  private CheckpointStore(
      Path site, Path folder, FileWrites writes, @Nullable WorldCheckpoint world) {
    this.site = site;
    this.world = world;
    this.layout = new SiteWriteLock(site, world == null ? null : world.world()).holdingFolder();
    this.folder = folder;
    this.checkpoints = folder.resolve("checkpoints");
    this.siteRestore = new SiteRestore(site, folder, writes, world);
    this.restoreScope = new RestoreScope(site, folder, world);
    this.restoreRecord = new RestoreRecord(folder);
    this.retention = new CheckpointRetention(checkpoints);
    this.snapshots = new SiteSnapshot(site, checkpoints, world);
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
    var store = new CheckpointStore(real, root.resolve(stem(real)), writes, null);
    store.load();
    return store;
  }

  /// Keep the world's assembly separate from any pre-conversion checkpoints at the same root.
  public static CheckpointStore open(Path root, WorldFormat world, FileWrites writes)
      throws IOException {
    world.checkCurrent();
    var real = world.root().toRealPath();
    var scope = new WorldCheckpoint(world);
    var key = sha256((world.world() + "/" + world.assembly()).getBytes(StandardCharsets.UTF_8));
    var folder = root.resolve(stem(real) + "-" + HexFormat.of().formatHex(key, 0, 16));
    var store = new CheckpointStore(real, folder, writes, scope);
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
  public synchronized Optional<AppliedRestore> recovered() {
    return recovered;
  }

  /// Whether opening dropped a restore a crash had cut short, because the site's files were not the
  /// ones it began on. Nothing was written to the site.
  public synchronized boolean staleRestore() {
    return staleRestore;
  }

  public synchronized boolean recoveredHistory() {
    return recoveredHistory;
  }

  /// Whether reopening found a recovery from a saved copy. It did not decide a proposal.
  public synchronized boolean reopenedWithSavedRecovery() {
    return reopenedWithSavedRecovery;
  }

  /// The last journaled conflict, until a fresh confirmed restore supersedes it.
  public synchronized Optional<RestoreConflict> interruptedRestore() {
    return Optional.ofNullable(interruptedRestore);
  }

  /// Whether a stale restore belonged to editor history rather than an ordinary review.
  public synchronized boolean staleHistory() {
    return staleHistory;
  }

  /// The checkpoint a restore goes back to, or empty before the first.
  public synchronized Optional<Checkpoint> current() {
    return Optional.ofNullable(state.current());
  }

  /// The checkpoint before the current one, which undoing an accept goes back to, or empty.
  public synchronized Optional<Checkpoint> previous() {
    return Optional.ofNullable(state.previous());
  }

  /// The accepted copy kept for a reopened Review, including its exact replay scope.
  public synchronized Optional<Replay> heldReview() {
    return Optional.ofNullable(state.held());
  }

  /// Releases a reopened Review without changing any site files.
  public synchronized void dropHeldReview() throws IOException {
    var held = state.held();
    if (held == null) throw new IllegalStateException("There is no held review.");
    requireNoUnfinishedRestore();
    var journal = readJournal();
    // A review is held only over a current checkpoint, which is its before side.
    var current = Objects.requireNonNull(state.current());
    if (journal != null && journal.publishes(held.after(), current.id(), null)) {
      // Letting go settles the stopped Keep. There are no remaining writes to attempt.
      restoreRecord.delete();
      interruptedRestore = null;
    }
    commit(priorBase(current), null);
  }

  /// A draft or a solve takes its own copy of a state an earlier accept may already hold. Work that
  /// leads back to that state has to end on the accept's copy, or editor history can't go further.
  /// Returns that copy while history retains it and it holds the same files, else `taken`.
  private Checkpoint priorBase(Checkpoint taken) {
    var base = retention.base(taken);
    if (base == null || !taken.sameFiles(base)) return taken;
    try {
      return base.equals(read(base.id())) ? base : taken;
    } catch (IOException missing) {
      // A missing older checkpoint must not prevent closing what is current.
      return taken;
    }
  }

  /// Notes which retained checkpoint `taken` repeats. Call it before `taken` becomes current, while
  /// the state still names the checkpoint it follows.
  private void rememberBase(Checkpoint taken) {
    var current = state.current();
    if (current != null) retention.rememberBase(taken, priorBase(current));
  }

  /// Records what closing over the checkpoint numbered `next` means, before anything names it.
  @FunctionalInterface
  public interface Closing {
    void record(long next) throws IOException;
  }

  /// Ends whatever holds a review open by accepting the site as it is. It first copies into a new
  /// folder of the site each kit that only this store would hold: every kit of the current
  /// checkpoint that the site does not have, and every kit of a held review's accepted side that
  /// differs from it and is not on the site either. Then, as [#accept] does, it takes a checkpoint
  /// of the site and makes it current, keeping the one that was current for [#undoAccept], and in
  /// that one step lets go of a held review and drops a restore still pending. No file the site has
  /// is written or removed.
  ///
  /// @param removed the kits whose removal the builder kept
  /// @param closing runs once the new checkpoint is complete and before it is published
  /// @throws IOException if a copy cannot be written, or the checkpoint cannot be taken and
  ///   published; then nothing is closed and the copies made are removed
  public synchronized SavedKits closeWithCopies(
      Set<String> removed, Optional<String> designCells, Closing closing) throws IOException {
    return layout.restoring(() -> closeWithCopiesLocked(removed, designCells, closing));
  }

  private SavedKits closeWithCopiesLocked(
      Set<String> removed, Optional<String> designCells, Closing closing) throws IOException {
    requireWritable();
    if (world != null) requireNoUnfinishedRestore();
    requireDataSpelled();
    var current = Objects.requireNonNull(state.current());
    var press = SavedKits.write(site, "checkpoint-" + current.id(), unsavedKits(removed), layout);
    try {
      var pending = pendingJournal();
      var taken =
          snapshots.take(
              state.next(),
              designCells,
              storePaths,
              closingData(),
              current.dataFiles(),
              Optional.empty());
      closing.record(taken.id());
      closeOver(pending, taken);
    } catch (IOException | RuntimeException failure) {
      press.discard(failure);
      throw failure;
    }
    return press.saved();
  }

  /// Studio reads no data under another spelling of `data`, so a close then would record every data
  /// file as deleted, and undoing it would refuse.
  private void requireDataSpelled() throws Refused {
    try {
      SitePath.requireWritable(
          world == null ? site : site.resolve(world.world().assembly()), Path.of("data"));
    } catch (IOException refused) {
      if (String.valueOf(refused.getMessage()).contains(" must be spelled "))
        throw new Refused(refused.getMessage() + " Rename it, then try again.");
    }
  }

  private List<SavedKits.Copy> unsavedKits(Set<String> removed) throws IOException {
    var current = Objects.requireNonNull(state.current());
    var copies = new ArrayList<SavedKits.Copy>();
    for (var path : new TreeSet<>(current.digests().keySet()))
      if (kit(path) && !removed.contains(path) && notAsHeld(current, path, true) != null)
        copies.add(new SavedKits.Copy(current, path, ""));
    var held = state.held();
    if (held != null) {
      var accepted = held.after();
      for (var path : new TreeSet<>(accepted.digests().keySet()))
        if (kit(path)
            && !Objects.equals(accepted.digests().get(path), current.digests().get(path))
            && notAsHeld(accepted, path, true) != null)
          copies.add(new SavedKits.Copy(accepted, path, SavedKits.KEPT_CHANGES));
    }
    return copies;
  }

  /// The data files a close takes in, where they are still on the site, whether or not a design
  /// names them. One the current checkpoint holds would otherwise look changed to the undo of the
  /// accept. One a review shows would otherwise be left out: a disk that ignores case finds a file
  /// renamed by case alone under both names, and the old one would be recorded as deleted.
  private List<String> closingData() throws IOException {
    var shown = compare().changes().stream().map(FileChange::path);
    var current = Objects.requireNonNull(state.current());
    return Stream.concat(current.digests().keySet().stream(), shown)
        .filter(path -> path.startsWith("data/"))
        .toList();
  }

  private @Nullable RestoreJournal pendingJournal() throws IOException {
    var journal = readJournal();
    return journal == null || journal.conflict() != null ? null : journal;
  }

  /// Publishes `taken` over the current checkpoint and any held review, and drops `pending` with
  /// it. The restore is marked first, so the new state is what drops it, and a stop before that
  /// state is written leaves the restore to be finished as before.
  private void closeOver(@Nullable RestoreJournal pending, Checkpoint taken) throws IOException {
    var marked = pending == null ? null : pending.closedBy(taken.id());
    if (marked != null) restoreRecord.replace(Objects.requireNonNull(pending), marked);
    try {
      commit(taken, state.current(), null);
    } catch (IOException unpublished) {
      try {
        if (marked != null) restoreRecord.replace(marked, Objects.requireNonNull(pending));
      } catch (IOException left) {
        // The mark names a checkpoint that was never published, so it drops nothing.
        unpublished.addSuppressed(left);
      }
      throw unpublished;
    }
    pendingHistoryReplay = null;
    dropClosedOver();
  }

  /// Removes the record of a restore that a close has dropped, which a stop or a failed delete can
  /// leave behind.
  private void dropClosedOver() {
    try {
      var journal = readJournal();
      if (journal != null && state.closedOver(journal)) restoreRecord.delete();
    } catch (IOException later) {
      // The record still says that it is dropped, so the next command or open removes it.
    }
  }

  /// The kits of the current checkpoint that count as on the site under another spelling of their
  /// name, each with the spelling on the disk. A design looks a kit up by its exact name.
  ///
  /// @param removed the kits whose removal the builder kept
  public synchronized Map<String, String> respelled(Set<String> removed) throws IOException {
    var current = state.current();
    var found = new TreeMap<String, String>();
    if (current == null) return found;
    for (var path : current.digests().keySet()) {
      if (!kit(path) || removed.contains(path)) continue;
      if (SiteFiles.blocked(site, path) != null) continue;
      var spelling = SiteFiles.spelling(site, path);
      if (spelling.isPresent()
          && !spelling.get().equals(path)
          && notAsHeld(current, path, true) == null) found.put(path, spelling.get());
    }
    return found;
  }

  /// Whether a restore was recorded and is neither finished nor stopped at a conflict.
  public synchronized boolean restorePending() {
    if (waitingForRestore) return true;
    dropClosedOver();
    if (restoreRecord.absent()) return false;
    try {
      var journal = readJournal();
      return journal == null || world != null || journal.conflict() == null;
    } catch (IOException unreadable) {
      return true;
    }
  }

  /// Whether the next replay or restore could write `path` without removing anything.
  public synchronized boolean free(String path) throws IOException {
    return restoreScope.free(path, Set.of());
  }

  /// Replaces the component store declarations for future snapshots. In a world these are physical
  /// paths from the module view. Existing checkpoints keep their declarations. This does not read
  /// the site's filesystem.
  ///
  /// @throws IllegalArgumentException if a directory is not a canonical store path
  public void setStorePaths(List<String> directories) {
    if (world != null) {
      storePaths = world.registrations(directories);
      return;
    }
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
    rememberBase(taken);
    commit(taken, null);
    return taken;
  }

  /// Takes a turn checkpoint without forgetting the history of the preceding accept. A turn that
  /// changes nothing can discard this checkpoint without touching the site's files.
  public synchronized Checkpoint createTentative(Optional<String> designCells) throws IOException {
    if (state.tentative())
      throw new IllegalStateException("A tentative checkpoint is already open.");
    if (state.held() != null) throw new IllegalStateException("Decide the held review first.");
    requireNoUnfinishedRestore();
    var taken = snapshot(designCells);
    rememberBase(taken);
    publish(state.tentative(taken));
    sweep();
    return taken;
  }

  /// Whether the current checkpoint still holds the preceding history for a possible discard.
  public synchronized boolean isTentative() {
    return state.tentative();
  }

  /// Stage both sides of a solve without releasing the preceding undo. Publication still has to
  /// verify the site before the host may keep these two checkpoints.
  public synchronized void acceptTentativeSolve(List<String> scoped) throws IOException {
    if (!state.tentative() || state.previous() != null)
      throw new IllegalStateException("There is no tentative solve to accept.");
    requireNoUnfinishedRestore();
    var taken = snapshot(Optional.empty(), scoped);
    publish(
        new StoreState(
            taken,
            state.current(),
            state.retainedCurrent(),
            state.retainedPrevious(),
            true,
            taken.id() + 1,
            null));
  }

  /// Keeps a used turn checkpoint and forgets the older accept history it held for a discard.
  public synchronized void keepTentative() throws IOException {
    if (!state.tentative()) return;
    requireNoUnfinishedRestore();
    commit(Objects.requireNonNull(state.current()), state.previous());
  }

  /// Keeps a rejected offer's copy as [#keepTentative] does, except when every file is back. Such a
  /// copy only repeats the one the offer was taken from, and editor history can go further from
  /// that one alone.
  public synchronized void keepRejected() throws IOException {
    var current = Objects.requireNonNull(state.current());
    var base = priorBase(current);
    if (base.equals(current) || !everyFileIsBack()) {
      keepTentative();
      return;
    }
    requireNoUnfinishedRestore();
    rejected = current;
    commit(base, state.previous());
  }

  private boolean everyFileIsBack() {
    try {
      return changes().isEmpty();
    } catch (IOException unreadable) {
      // The offer is already rejected. A file that can't be read only keeps history from going on.
      return false;
    }
  }

  /// Drops the tentative checkpoint and restores only the store's preceding history. The state
  /// stops naming the unused copy before its storage is deleted; no site file is restored.
  public synchronized void discardTentative() throws IOException {
    if (!state.tentative()) throw new IllegalStateException("There is no tentative checkpoint.");
    requireNoUnfinishedRestore();
    var unused = state.current();
    var before = state.previous();
    publishState(state.discarded());
    deleteTree(checkpoints.resolve(Long.toString(Objects.requireNonNull(unused).id())));
    if (before != null) deleteTree(checkpoints.resolve(Long.toString(before.id())));
  }

  /// Accepts the changes since the current checkpoint: takes a checkpoint of the site as it is now
  /// and makes it current, keeping the old current one as the previous one for [#undoAccept]. The
  /// checkpoint before that is forgotten. No site file changes.
  ///
  /// @param designCells as for [#create]
  /// @throws IllegalStateException if there is no checkpoint
  /// @throws IOException as for [#create]
  public synchronized Checkpoint accept(Optional<String> designCells) throws IOException {
    return accept(designCells, List.of());
  }

  /// [#accept], holding the data files at `scoped` too, which no design may name yet.
  public synchronized Checkpoint accept(Optional<String> designCells, List<String> scoped)
      throws IOException {
    var current = state.current();
    if (current == null) throw new IllegalStateException("There is no checkpoint to accept from.");
    requireNoUnfinishedRestore();
    var taken = snapshot(designCells, scoped);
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
      long checkpoint,
      Map<String, String> expectedDigests,
      List<LeftAlone> shownAsLeft,
      Optional<String> designCells)
      throws IOException {
    var current = state.current();
    if (current == null || current.id() != checkpoint)
      throw new StaleReview("The checkpoint for this comparison changed.");
    requireNoUnfinishedRestore();
    // What the checkpoint or the review holds stays held, whether or not a design still names it.
    var scoped =
        expectedDigests.keySet().stream().filter(path -> path.startsWith("data/")).toList();
    // Review compared the checkpoint's declarations. A module may have unregistered since,
    // but even a reviewed deletion must still be checked against the live subtree.
    var reviewedStores = world == null ? storePaths : current.storePaths();
    var taken =
        snapshots.take(
            state.next(),
            designCells,
            reviewedStores,
            scoped,
            current.dataFiles(),
            Optional.of(withKitsLeftAlone(current, expectedDigests, shownAsLeft)));
    commit(taken, current);
    return taken;
  }

  /// The review showed no versions of the kits it said it left alone, so the next checkpoint takes
  /// each of those that it can hold as it is now, and none of the others. A kit left alone only
  /// since the review has to match what the review did show.
  private Map<String, String> withKitsLeftAlone(
      Checkpoint from, Map<String, String> reviewed, List<LeftAlone> shown) throws IOException {
    var all = new HashMap<>(reviewed);
    var said = shown.stream().map(LeftAlone::path).collect(Collectors.toSet());
    var left =
        restoreScope.inspect(from).leftAlone().stream()
            .filter(kit -> said.contains(kit.path()))
            .toList();
    if (left.isEmpty()) return reviewed;
    var data = SiteFiles.data(site);
    var kept = new HashSet<>(SiteFiles.namedData(site, SiteFiles.designFiles(site), data.files()));
    kept.addAll(from.dataFiles());
    var held = new HashSet<>(data.files());
    held.removeAll(SiteFiles.unheldKits(site, data, kept).keySet());
    for (var kit : left)
      if (held.contains(kit.path())) all.putIfAbsent(kit.path(), siteRestore.present(kit.path()));
      else all.remove(kit.path());
    return all;
  }

  /// Goes back to the checkpoint before the last accept: it becomes current again and the accepted
  /// one is forgotten. No site file changes, so the changes the accept took in show again as
  /// changes since the checkpoint.
  ///
  /// @throws IllegalStateException if there is no previous checkpoint
  /// @throws IOException if a restore is still pending or the state cannot be written
  public synchronized Checkpoint undoAccept() throws IOException {
    requireWritable();
    var back = state.previous();
    if (back == null) throw new IllegalStateException("There is no accept to undo.");
    requireNoUnfinishedRestore();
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
    var current = Objects.requireNonNull(state.current());
    restoreScope.check(current, approved.plan());
    return restoreRecorded(
        current,
        new RestoreJournal(current.id(), false, null, 0, approved.plan(), approved.found()));
  }

  /// Rejected versions are outside the rotating accept/undo pair. Keep them until the builder
  /// removes them, even after another proposal starts.
  public synchronized long nextNumber() {
    return state.next();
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
    if (!WorldFiles.isDirectory(root)) return List.of();
    var found = new ArrayList<Saved>();
    try (var entries = WorldFiles.newDirectoryStream(root)) {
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
    return Checkpoint.read(
        site, id, folder.resolve("saved-checkpoints").resolve(Long.toString(id)), world);
  }

  /// The source that supplied the restored bytes. The site itself may already have changed again.
  public record AppliedRestore(Checkpoint source, Restoration plan) {}

  /// A restore and the saved copy it made first of the files it replaced.
  ///
  /// @param backup the number of that saved copy, or 0 when the restore needed none
  public record BackedUpRestore(Restoration restoration, long backup) {}

  /// Pins a proposed restore to a checkpoint and the exact site bytes it would replace. The same
  /// file names with different contents require a new decision.
  ///
  /// @param leftAlone the kits the restore will neither write nor delete
  public record Recovery(
      Checkpoint source, Restoration plan, Map<String, String> found, List<LeftAlone> leftAlone) {
    public long id() {
      return source.id();
    }

    public Recovery {
      found = Map.copyOf(found);
      leftAlone = List.copyOf(leftAlone);
    }
  }

  /// Captures a reject for confirmation. Only the current checkpoint can be rejected.
  public synchronized Recovery pendingRestore() throws IOException {
    var current = state.current();
    if (current == null) throw new IllegalStateException("There is no checkpoint to restore.");
    return pending(current);
  }

  private Recovery pending(Checkpoint source) throws IOException {
    checkTable(source);
    var scope = restoreScope.inspect(source);
    return new Recovery(source, scope.plan(), found(scope.plan()), scope.leftAlone());
  }

  private void checkTable(Checkpoint expected) throws IOException {
    layout.checkLayout();
    if (world == null) return;
    var table = world.table();
    if (!siteRestore.present(table).equals(versionIn(expected, table)))
      throw new IOException(
          "The solution bindings at " + table + " changed. Check them before continuing.");
  }

  /// Keep the proposed bytes before restoring. Copying may take time, so verify the reviewed inputs
  /// again before publishing the restore record. Never expand the scope after confirmation.
  public synchronized BackedUpRestore reject(Recovery confirmed) throws IOException {
    requireNoUnfinishedRestore();
    requireCurrent(confirmed);
    var scope = confirmed.plan();
    var current = Objects.requireNonNull(state.current());
    restoreScope.check(current, scope);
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
    return pending(readSaved(id));
  }

  private Map<String, String> found(Restoration plan) throws IOException {
    var digests = new TreeMap<String, String>();
    for (var path : plan.filePaths()) digests.put(path, siteRestore.standing(path));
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
    if (state.current() == null)
      throw new IllegalStateException("There is no checkpoint to recover to.");
    requireNoUnfinishedRestore();
    var from = readSaved(expected.id());
    if (!pending(from).equals(expected))
      throw new IOException("The files changed since you looked. Review the recovery again.");
    var plan = expected.plan();
    restoreScope.check(from, plan);
    var backup = saveBackup(from, plan);
    // The site remains editable outside Studio while the backup is being made.
    if (!restoreScope.plan(from).equals(plan) || !found(plan).equals(expected.found()))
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
    var current = Objects.requireNonNull(state.current());
    restoreScope.check(current, scope);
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
    var copy = snapshots.takeBackup(state.next(), List.copyOf(directories), paths);
    long following = copy.id() + 1;
    advanceNext(following);
    var destination = Objects.requireNonNull(savedVersions(copy.id()).getParent());
    try {
      // The restore replaces the site's files with forced bytes, so the only copy of what they
      // held must be named on disk before the restore is recorded. Its contents already are.
      var saved = Objects.requireNonNull(destination.getParent());
      if (!WorldFiles.isDirectory(saved, LinkOption.NOFOLLOW_LINKS)) {
        WorldFiles.createDirectories(saved);
        DurableFiles.forceFolder(Objects.requireNonNull(saved.getParent()));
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
    checkTable(Objects.requireNonNull(state.current()));
    var paths = scope.filePaths();
    if (world != null && !finalDecision && paths.stream().anyMatch(world::solve))
      throw new IOException("Restore the solved files and their bindings together.");
    if (!finalDecision && paths.size() != 1) throw new Refused("Choose one file to restore.");
    for (var path : paths)
      if (requiresWholeCheckpoint(path))
        throw new IOException("An extension store must be restored with its checkpoint.");
    var pending = plan();
    if (!pending.written().containsAll(scope.written())
        || !pending.deleted().containsAll(scope.deleted()))
      throw new IOException("The files to restore have changed. Review them again.");
    // plan() above refuses without a current checkpoint.
    restoreScope.check(Objects.requireNonNull(state.current()), scope);
    for (var path : scope.written()) {
      var other = otherName(path);
      if (other.isPresent() && !scope.deleted().contains(other.get()))
        throw new Refused(
            other.get() + " and " + path + " are one file on this computer. Undo both together.");
    }
  }

  /// The name the file at `path` stands under, when the disk finds it there under another.
  private Optional<String> otherName(String path) throws IOException {
    // A folder at the path, or a file in place of one of its folders, is no other name for it.
    return SiteFiles.blocked(site, path) != null || SiteFiles.spelled(site, path)
        ? Optional.empty()
        : SiteFiles.spelling(site, path);
  }

  private Restoration restoreReviewedFiles(
      Restoration scope, boolean finalDecision, Map<String, String> approved, long backup)
      throws IOException {
    var current = Objects.requireNonNull(state.current());
    if (finalDecision)
      return restoreRecorded(
          current, new RestoreJournal(current.id(), false, null, backup, scope, approved));
    return layout.restoring(() -> {
      checkTable(current);
      siteRestore.apply(current, scope, approved, backup, false);
      return scope;
    });
  }

  /// Undo just the accepted result, whose files are at `paths`. A file the result did not write
  /// stays in place, and nothing is restored if one it wrote has changed since.
  public synchronized void restorePreviousSolve(List<String> paths) throws IOException {
    var current = state.current();
    var previous = state.previous();
    if (previous == null || current == null)
      throw new IOException("There is no solve checkpoint to restore.");
    requireNoUnfinishedRestore();
    if (world != null && !paths.contains(world.table()) && paths.stream().anyMatch(world::solve))
      throw new IOException("The solve checkpoint is missing its solution bindings.");
    checkTable(current);
    var write = new ArrayList<String>();
    var delete = new ArrayList<String>();
    for (var path : paths) {
      if (!resultFile(path) || !current.contains(path))
        throw new IOException("Not a saved solve result: " + path);
      var file = SiteFiles.inside(site, path);
      if (!SiteFiles.regularFile(site, file)
          || !SiteFiles.digest(site, Path.of(path)).equals(current.digests().get(path)))
        throw new IOException(
            path + " changed after the solve was accepted. Nothing was restored.");
      if (!previous.contains(path)) delete.add(path);
      else if (!Objects.equals(previous.digests().get(path), current.digests().get(path)))
        write.add(path);
    }
    var scope =
        restoreScope.directoryPlan(
            previous, write, delete, restoreScope.solveParents(paths)::contains);
    restoreScope.check(previous, scope);
    var approved = new LinkedHashMap<String, String>();
    for (var path : scope.filePaths()) approved.put(path, versionIn(current, path));
    restoreRecorded(
        previous,
        new RestoreJournal(previous.id(), false, world == null ? null : 0L, 0, scope, approved));
  }

  private boolean resultFile(String path) {
    if (world != null) return world.solve(path) || world.design(path) || world.surveyData(path);
    return SiteFiles.solveData(path) || SiteFiles.designPath(path) || SiteFiles.namedDataPath(path);
  }

  /// Whether the current acceptance has any files for editor history to replay. The checkpoint
  /// manifests already hold the digests, so this requires no disk reads or history lease.
  public synchronized boolean acceptedFilesChanged() {
    var current = state.current();
    var previous = state.previous();
    if (previous == null || current == null) return false;
    var accepted = Accepted.between(previous, current);
    return Stream.concat(previous.digests().keySet().stream(), current.digests().keySet().stream())
        .anyMatch(path -> accepted.kind(path) != null);
  }

  /// Retains the versions represented by an acceptance while it remains in Studio's history. A
  /// solve supplies its exact artifact paths; a proposal uses its changed checkpoint files.
  public synchronized Replay retainAcceptance(List<String> paths) {
    var current = state.current();
    var previous = state.previous();
    if (current == null || previous == null)
      throw new IllegalStateException("There is no accepted checkpoint to keep.");
    // Undoing a solve has to end on the earlier accept's copy of the state before it. A proposal's
    // undo keeps its own checkpoint, whose preview the reopened review shows.
    if (!paths.isEmpty()) previous = priorBase(previous);
    var selected = new java.util.TreeSet<String>();
    if (paths.isEmpty()) {
      selected.addAll(previous.digests().keySet());
      selected.addAll(current.digests().keySet());
    } else selected.addAll(paths);
    var replay = replayBetween(previous, current, selected);
    if (!paths.isEmpty()) replay = withUnheld(replay, paths);
    retention.pin(replay);
    return replay;
  }

  /// Gives editor history its own lease on the held review. Closing the editor releases just that
  /// lease. The store keeps the review until its decision is settled.
  public synchronized void pinHeldReview(Replay replay) {
    if (!replay.equals(state.held()))
      throw new IllegalStateException("This review is no longer held.");
    retention.pin(replay);
  }

  /// A solve names every file it wrote. One that a replay finds no change for, while neither side
  /// holds it as it was written, can't be put back, so it is left alone by name and not passed
  /// over.
  private static Replay withUnheld(Replay replay, List<String> named) {
    var before = replay.before();
    var after = replay.after();
    var covered =
        Stream.concat(
                replay.changes().stream().map(FileChange::path),
                replay.leftAlone().stream().map(LeftAlone::path))
            .collect(Collectors.toSet());
    var left = new ArrayList<>(replay.leftAlone());
    for (var path : named) {
      if (covered.contains(path)) continue;
      var held = before.digests().get(path);
      if (held != null && held.equals(after.digests().get(path))) continue;
      var alike = Normalizer.normalize(path, Normalizer.Form.NFC);
      boolean respelled =
          Stream.concat(before.digests().keySet().stream(), after.digests().keySet().stream())
              .anyMatch(other ->
                  Normalizer.normalize(other, Normalizer.Form.NFC).equalsIgnoreCase(alike));
      left.add(new LeftAlone(path, respelled ? LeftAlone.RESPELLED : LeftAlone.NOT_COVERED));
    }
    return new Replay(before, after, replay.changes(), left);
  }

  private Replay replayBetween(Checkpoint before, Checkpoint after, Iterable<String> paths) {
    var changes = new ArrayList<FileChange>();
    var leftAlone = new ArrayList<LeftAlone>();
    var accepted = Accepted.between(before, after);
    for (var path : paths) {
      var kind = accepted.kind(path);
      if (kind == null) continue;
      changes.add(new FileChange(path, kind, restoreScope.dataLike(path)));
      if (accepted.leaves(path))
        leftAlone.add(
            new LeftAlone(
                path, before.behindLink(path) ? LeftAlone.WAS_LINKED : LeftAlone.NOT_COVERED));
    }
    return new Replay(before, after, changes, leftAlone);
  }

  /// What an acceptance did to each file, which is what replaying it may change.
  ///
  /// @param moved whether a kit the earlier side knew and did not hold is no longer where it was,
  ///   so that a kit first held by the later side may be that one
  private record Accepted(
      Checkpoint before,
      Checkpoint after,
      Set<String> knownBefore,
      Set<String> knownAfter,
      boolean moved) {
    static Accepted between(Checkpoint before, Checkpoint after) {
      var knownBefore = Set.copyOf(before.knownData());
      var knownAfter = Set.copyOf(after.knownData());
      var moved =
          knownBefore.stream()
              .anyMatch(path ->
                  SiteFiles.kitPath(path) && !before.contains(path) && !knownAfter.contains(path));
      return new Accepted(before, after, knownBefore, knownAfter, moved);
    }

    /// What the acceptance did to `path`, or null when it did nothing. Every earlier Studio named
    /// these same paths and no more, so a review one of them saved as held keeps its exact scope.
    FileChange.@Nullable Kind kind(String path) {
      String prior = before.digests().get(path);
      String accepted = after.digests().get(path);
      // A file first named by the accepted design may predate the edit, and stays where it is.
      if (Objects.equals(prior, accepted) || prior == null && knownBefore.contains(path))
        return null;
      if (prior == null) return FileChange.Kind.ADDED;
      return accepted == null ? FileChange.Kind.DELETED : FileChange.Kind.CHANGED;
    }

    /// Whether the change at `path` says too little to remove or overwrite a file by.
    boolean leaves(String path) {
      boolean kit = SiteFiles.kitPath(path);
      // Left out of the accepted checkpoint, which says nothing about what became of it.
      if (!after.contains(path)) return kit && knownAfter.contains(path);
      if (before.contains(path)) return false;
      // A kit the earlier side could not account for, though one renamed from a held kit is.
      return before.behindLink(path) || kit && (moved || !before.everyKit()) && !renamed(path);
    }

    /// Whether a kit held before is now under `path`, a name that differs in case or Unicode form.
    private boolean renamed(String path) {
      var name = Normalizer.normalize(path, Normalizer.Form.NFC);
      return before.digests().keySet().stream()
          .anyMatch(old ->
              !after.contains(old)
                  && Normalizer.normalize(old, Normalizer.Form.NFC).equalsIgnoreCase(name));
    }
  }

  public synchronized void releaseAcceptance(Replay replay) {
    retention.release(replay);
  }

  /// Replays the accepted bytes and moves the checkpoint pointers under the restore journal. If
  /// interrupted after publishing the record, opening the store finishes the exact decision.
  public synchronized Restoration replayDecision(Replay decision, boolean redo) throws IOException {
    return replayDecision(decision, redo, null);
  }

  public synchronized void checkDiscard(Replay decision, @Nullable Discard discard)
      throws IOException {
    requireNoUnfinishedRestore();
    replayJournal(decision, false, discard);
  }

  public synchronized Restoration replayDecision(
      Replay decision, boolean redo, @Nullable Discard discard) throws IOException {
    return replayDecision(decision, redo, discard, ReplayKind.CHECKPOINT);
  }

  /// An undone proposal keeps its exact accepted copy for Review. The journal publishes that
  /// reference in the same state replacement as the checkpoint restored by Undo.
  public synchronized Restoration replayReview(
      Replay decision, boolean redo, @Nullable Discard discard) throws IOException {
    return replayDecision(decision, redo, discard, ReplayKind.REVIEW);
  }

  private Restoration replayDecision(
      Replay decision, boolean redo, @Nullable Discard discard, ReplayKind kind)
      throws IOException {
    requireWritable();
    dropClosedOver();
    try {
      var pending = readJournal();
      if (pending != null && (world != null || pending.conflict() == null)) {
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
      Replay decision,
      boolean redo,
      @Nullable Discard discard,
      ReplayKind kind,
      @Nullable PendingReplay retry)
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
    if (recorded == null || !sameRecord && !expected.matchesExceptApproval(recorded))
      throw new IOException("The pending restore changed. Review the saved files.");
    var stopped = attempt.progress.conflict();
    if (stopped != null) throw stopReplay(retry, attempt, target, recorded, stopped.path());
    if (!sameRecord) throw refuseReplacementApproval(retry, attempt, target, recorded);
    if (published(expected)) return;

    var from = redo ? retry.decision.before() : retry.decision.after();
    if (!from.equals(state.current())) {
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

  private @Nullable RestoreJournal readReplayApproval(PendingReplay retry, RestoreAttempt attempt)
      throws PendingReplay {
    if (restoreRecord.absent()) return null;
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
      // A replay's own journal always records the approved versions.
      if (!Objects.equals(
          replacement.get(path), Objects.requireNonNull(retry.journal.approved()).get(path)))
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

  private Restoration startReplay(
      Replay decision, boolean redo, @Nullable Discard discard, ReplayKind kind)
      throws IOException {
    return layout.restoring(() -> startReplayLocked(decision, redo, discard, kind));
  }

  private Restoration startReplayLocked(
      Replay decision, boolean redo, @Nullable Discard discard, ReplayKind kind)
      throws IOException {
    var expectedHold = kind == ReplayKind.REVIEW && redo ? decision : null;
    if (!Objects.equals(state.held(), expectedHold))
      throw new IOException("The held review changed. This acceptance cannot be replayed.");
    var to = redo ? decision.after() : decision.before();
    var held = kind == ReplayKind.REVIEW && !redo ? decision : null;
    var journal = replayJournal(decision, redo, discard).holding(held);
    recordRestore(journal);
    var attempt = new RestoreAttempt(journal, journal);
    try {
      applyRecorded(to, attempt, Objects.requireNonNull(journal.approved()), false);
      return journal.plan();
    } catch (RestoreConflict stopped) {
      throw stopped;
    } catch (IOException failure) {
      throw new PendingReplay(decision, kind, attempt, failure);
    }
  }

  private RestoreJournal replayJournal(Replay decision, boolean redo, @Nullable Discard discard)
      throws IOException {
    var from = redo ? decision.before() : decision.after();
    var to = redo ? decision.after() : decision.before();
    var current = state.current();
    if (current == null
        || !current.directory().equals(from.directory())
        || !to.directory().equals(checkpoints.resolve(Long.toString(to.id()))))
      throw new IOException("The checkpoint changed. This acceptance cannot be replayed.");
    if (redo) checkReplayInputs(decision);
    checkTable(from);
    var changed = new LinkedHashSet<String>();
    for (var change : decision.changes()) changed.add(change.path());
    var left =
        decision.leftAlone().stream()
            .map(LeftAlone::path)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    if (discard != null) {
      checkDiscardScope(from, to, redo, discard, changed);
      changed.add(discard.file());
    }

    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    var approved = new LinkedHashMap<String, String>();
    if (redo) requireReachableKits(changed, left, from, to);
    addAccounted(changed, left, from, to, discard, written, deleted, approved);
    addLeftAlone(left, to, redo, written, deleted, approved);
    if (!redo) leaveUnreadableKits(to, written, approved);
    var scope =
        restoreScope.directoryPlan(
            to, written, deleted, restoreScope.solveParents(changed)::contains);
    if (redo) {
      requireNoLeftKitInTheWay(left, written, deleted);
      requireKitsWritable(written, deleted);
    }
    restoreScope.check(to, scope, redo ? from : null);
    requireNothingRenamedOver(to, written, deleted);
    return new RestoreJournal(to.id(), false, redo ? from.id() : 0L, 0, scope, approved);
  }

  /// Going back leaves out a kit whose stored copy is damaged or gone, so the other files still
  /// come back. The review it reopens is held for that kit.
  private static void leaveUnreadableKits(
      Checkpoint to, List<String> written, Map<String, String> approved) {
    for (var path : List.copyOf(written))
      if (unreadableKit(to, path)) {
        written.remove(path);
        approved.remove(path);
      }
  }

  private static boolean unreadableKit(Checkpoint held, String path) {
    return SiteFiles.kitPath(path) && held.contains(path) && !held.readable(path);
  }

  /// Refuses a redo while something stands where a kit it changes belongs, which the redo does not
  /// remove, before the kit is read through it.
  private void requireReachableKits(
      Set<String> changed, Set<String> left, Checkpoint from, Checkpoint to) throws IOException {
    for (var path : changed) {
      if (left.contains(path) || !SiteFiles.kitPath(path) || !to.contains(path)) continue;
      var why = SiteFiles.blocked(site, path);
      // A folder or a file in the way of a kit the other side lacks may be that side's to remove.
      boolean removable =
          LeftAlone.FOLDER_IN_PLACE.equals(why) || LeftAlone.FILE_IN_PLACE.equals(why);
      if (why != null && !(removable && !from.contains(path))) throw cannotKeep(path, why);
    }
  }

  /// The changes both sides account for, each only while the file is as the side being left had it.
  private void addAccounted(
      Set<String> changed,
      Set<String> left,
      Checkpoint from,
      Checkpoint to,
      @Nullable Discard discard,
      List<String> written,
      List<String> deleted,
      Map<String, String> approved)
      throws IOException {
    for (String path : changed) {
      if (left.contains(path)) continue;
      // A kit with no readable copy on the side being left may be as the other side has it
      // already, as after an undo that had to leave it out.
      if (unreadableKit(from, path) && siteRestore.standing(path).equals(versionIn(to, path)))
        continue;
      String digest = versionIn(from, path);
      if (discard != null && path.equals(discard.file())) digest = checkDiscardedText(discard);
      else checkDecisionFile(path, digest);
      approved.put(path, digest);
      (to.contains(path) ? written : deleted).add(path);
    }
  }

  /// What one side cannot account for is never removed or written over. It is written only where
  /// nothing stands, and whatever stands there otherwise stays. A redo keeps the accepted side, so
  /// it is refused unless each such kit of that side is written or is on the site already: with
  /// anything else at its path or in the way to it, the accepted kit would be nowhere on the site.
  private void addLeftAlone(
      Set<String> left,
      Checkpoint to,
      boolean redo,
      List<String> written,
      List<String> deleted,
      Map<String, String> approved)
      throws IOException {
    var removed = Set.copyOf(deleted);
    for (var path : left) {
      if (!to.contains(path)) continue;
      if (restoreScope.free(path, removed)) {
        written.add(path);
        approved.put(path, MISSING_FILE);
      } else if (redo) {
        requireOnSite(to, path);
      }
    }
  }

  private void requireOnSite(Checkpoint accepted, String path) throws IOException {
    var why = notAsHeld(accepted, path, true);
    if (why == null) return;
    if (LeftAlone.REPLACED.equals(why) || LeftAlone.RESPELLED.equals(why))
      throw new IOException(path + " changed since this decision. No files changed.");
    throw cannotKeep(path, why);
  }

  /// A kit the redo would write and cannot is refused too, so a redo does not stop partway with the
  /// kit nowhere on the site.
  private void requireKitsWritable(List<String> written, List<String> deleted) throws IOException {
    var removed = Set.copyOf(deleted);
    for (var path : written) {
      if (!SiteFiles.kitPath(path)) continue;
      var why = restoreScope.free(path, removed) ? null : SiteFiles.blocked(site, path);
      if (why == null && lockedFolder(path)) why = LeftAlone.UNWRITABLE;
      if (why != null) throw cannotKeep(path, why);
    }
  }

  private static IOException cannotKeep(String path, String why) {
    return new IOException(path + " can’t be kept: " + why + ". No files changed.");
  }

  /// Names the left kit that stands where a redo would write, or under it. The redo does not remove
  /// it, so the whole redo is refused before anything changes.
  private void requireNoLeftKitInTheWay(
      Set<String> left, List<String> written, List<String> deleted) throws IOException {
    var removed = Set.copyOf(deleted);
    for (var path : written) {
      if (restoreScope.free(path, removed)) continue;
      var wanted = path.toLowerCase(Locale.ROOT) + "/";
      for (var kit : left) {
        var other = kit.toLowerCase(Locale.ROOT) + "/";
        if ((wanted.startsWith(other) || other.startsWith(wanted))
            && !wanted.equals(other)
            && WorldFiles.exists(site.resolve(kit), LinkOption.NOFOLLOW_LINKS))
          throw new IOException(kit + " is in the way of " + path + ". No files changed.");
      }
    }
  }

  /// A file renamed since the decision, which the disk finds under the name to be written, is
  /// replaced only when nothing in it would be lost.
  private void requireNothingRenamedOver(Checkpoint to, List<String> written, List<String> deleted)
      throws IOException {
    for (var path : written) {
      var other = otherName(path);
      if (other.isPresent()
          && !deleted.contains(other.get())
          && !siteRestore.present(other.get()).equals(versionIn(to, path)))
        throw new IOException(other.get() + " changed since this decision. No files changed.");
    }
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

  private void checkDecisionFile(String path, String expected) throws IOException {
    if (!siteRestore.standing(path).equals(expected))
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
    return restoreScope.changes(plan());
  }

  /// Classify a saved decision with the same assembly scope as the live comparison.
  public boolean dataLike(String path) {
    return restoreScope.dataLike(path);
  }

  public boolean requiresWholeCheckpoint(String path) {
    return SiteFiles.requiresWholeCheckpoint(path, world == null ? null : world.world().assembly());
  }

  /// Previously unnamed inputs are dependencies of Accept, never targets of Reject.
  ///
  /// @param unrestored the kits among `leftAlone` whose bytes the checkpoint holds, so that it has
  ///   to stay until they are back
  public record Comparison(
      List<FileChange> changes,
      Map<String, String> referencedData,
      List<LeftAlone> leftAlone,
      Set<String> unnamedKits,
      List<LeftAlone> unrestored) {
    public Comparison {
      changes = List.copyOf(changes);
      referencedData = Map.copyOf(referencedData);
      leftAlone = List.copyOf(leftAlone);
      unnamedKits = Set.copyOf(unnamedKits);
      unrestored = List.copyOf(unrestored);
    }
  }

  /// The kits the current checkpoint holds that the disk does not account for, with why. A kit is
  /// accounted for when a file stands under its own name, or its removal was kept.
  ///
  /// @param removed the kits whose removal was kept
  /// @param asHeld the kits whose file must also have the bytes the checkpoint holds
  public synchronized List<LeftAlone> unaccounted(Set<String> removed, Predicate<String> asHeld)
      throws IOException {
    var current = state.current();
    if (current == null) return List.of();
    var found = new ArrayList<LeftAlone>();
    for (var path : new TreeSet<>(current.digests().keySet())) {
      if (!kit(path) || removed.contains(path)) continue;
      var why = notAsHeld(current, path, asHeld.test(path));
      if (why != null) found.add(new LeftAlone(path, current.lost(path) ? LeftAlone.LOST : why));
    }
    return found;
  }

  /// Why the site does not have the kit `held` holds at `path`, or null when it does. A file the
  /// disk finds there under another spelling of the name is that kit when it has its bytes.
  ///
  /// @param asHeld whether a file under this spelling must have those bytes too
  private @Nullable String notAsHeld(Checkpoint held, String path, boolean asHeld)
      throws IOException {
    var blocked = SiteFiles.blocked(site, path);
    if (blocked != null) return blocked;
    var file = site.resolve(path);
    if (!WorldFiles.isRegularFile(file)) return whyMissing(path);
    boolean spelled = SiteFiles.spelled(site, path);
    if (spelled && !asHeld) return null;
    // Studio and the Engine read `data` under no other name, whatever stands there.
    var misspelled = spelled ? null : wrongFolderName(path);
    if (misspelled != null) return misspelled;
    try (var in = WorldFiles.newInputStream(file)) {
      if (SiteFiles.digest(in).equals(held.digests().get(path))) return null;
    }
    return spelled ? LeftAlone.REPLACED : LeftAlone.RESPELLED;
  }

  /// What keeps a kit that is not there from being written, when Studio can tell.
  private String whyMissing(String path) {
    var misspelled = wrongFolderName(path);
    if (misspelled != null) return misspelled;
    if (lockedFolder(path)) return LeftAlone.UNWRITABLE;
    return unwritten.getOrDefault(path, LeftAlone.MISSING);
  }

  private @Nullable String wrongFolderName(String path) {
    try {
      SitePath.requireWritable(site, Path.of(path));
      return null;
    } catch (IOException refused) {
      return LeftAlone.sentenceEnd(Objects.requireNonNull(refused.getMessage()));
    }
  }

  /// Whether the nearest folder above `path` that exists cannot be written.
  private boolean lockedFolder(String path) {
    // The walk stops at the site folder, which is above every path asked about.
    var above = Objects.requireNonNull(site.resolve(path).getParent());
    while (!above.equals(site) && !WorldFiles.exists(above, LinkOption.NOFOLLOW_LINKS))
      above = Objects.requireNonNull(above.getParent());
    return WorldFiles.isDirectory(above) && !WorldFiles.isWritable(above);
  }

  /// Writes back the kits the current checkpoint holds where nothing stands at their paths. It
  /// writes over nothing, so there is nothing to copy first and no record to resume. A kit that
  /// cannot be written stays missing and does not stop the others, and [#unaccounted] says why.
  public synchronized Restoration putBackMissingKits() throws IOException {
    return layout.restoring(this::putBackMissingKitsLocked);
  }

  private Restoration putBackMissingKitsLocked() throws IOException {
    requireNoUnfinishedRestore();
    var current = Objects.requireNonNull(state.current());
    var written = new ArrayList<String>();
    unwritten.clear();
    for (var path : new TreeSet<>(current.digests().keySet())) {
      if (!kit(path) || !restoreScope.free(path, Set.of())) continue;
      try {
        var one = new Restoration(List.of(path), List.of());
        restoreScope.check(current, one);
        siteRestore.apply(current, one, Map.of(path, MISSING_FILE), 0, false);
        written.add(path);
      } catch (IOException failure) {
        unwritten.put(path, LeftAlone.writeFailure(failure));
      }
    }
    return new Restoration(written, List.of());
  }

  public synchronized Comparison compare() throws IOException {
    var current = state.current();
    if (current == null) throw new IllegalStateException("There is no checkpoint to compare.");
    var scope = restoreScope.inspect(current);
    var inputs = new TreeMap<String, String>();
    for (var path : scope.referencedData()) inputs.put(path, SiteFiles.digest(site, Path.of(path)));
    return new Comparison(
        restoreScope.changes(scope.plan()),
        inputs,
        scope.leftAlone(),
        restoreScope.unnamedKits(current, scope.plan()),
        scope.leftAlone().stream().filter(kit -> current.contains(kit.path())).toList());
  }

  private Restoration plan() throws IOException {
    var current = state.current();
    if (current == null) throw new IllegalStateException("There is no checkpoint to restore.");
    return restoreScope.plan(current);
  }

  /// Takes a checkpoint of the site under the next number, with the active store declarations.
  private Checkpoint snapshot(Optional<String> designCells) throws IOException {
    return snapshot(designCells, List.of());
  }

  private Checkpoint snapshot(Optional<String> designCells, List<String> scoped)
      throws IOException {
    var current = state.current();
    return snapshots.take(
        state.next(),
        designCells,
        storePaths,
        scoped,
        current == null ? List.of() : current.dataFiles(),
        Optional.empty());
  }

  /// Makes `now` the current checkpoint and `before` the previous one, in the one write that
  /// decides it.
  private void commit(Checkpoint now, @Nullable Checkpoint before) throws IOException {
    commit(now, before, null);
  }

  private void commit(Checkpoint now, @Nullable Checkpoint before, @Nullable Replay held)
      throws IOException {
    publish(state.committed(now, before, held));
    sweep();
  }

  private void advanceNext(long following) throws IOException {
    publishState(state.withNext(following));
  }

  /// Writes `site.txt` and `state.json`, then makes `next` the state in memory. Memory changes only
  /// after the state file is replaced, so a failed write leaves both on the old state and every
  /// checkpoint the old state names on disk.
  private void publish(StoreState next) throws IOException {
    replace(folder.resolve("site.txt"), site + "\n");
    publishState(next);
  }

  /// [#publish] without rewriting `site.txt`, for a change that keeps the store's folder as it is.
  private void publishState(StoreState next) throws IOException {
    replace(folder.resolve(STATE), next.text());
    state = next;
  }

  /// Removes every checkpoint folder the state, the restore record and history leases do not name.
  /// The record is read here because it is the store's file; while it cannot be read, nothing is
  /// removed.
  private void sweep() {
    RestoreJournal journal;
    try {
      journal = readJournal();
    } catch (IOException unreadable) {
      // What is left is wasted space and nothing else; the next sweep tries again.
      return;
    }
    retention.sweep((name, id) ->
        (journal != null && journal.retains(id))
            || state.names(name)
            || (rejected != null && rejected.id() == id));
  }

  private void load() throws IOException {
    WorldFolder.advising(
        WorldFolder.REOPEN,
        () -> {
          loadState();
          return null;
        });
  }

  private void loadState() throws IOException {
    layout.checkLayout();
    if (layout.reconciling()) {
      reconcile();
      return;
    }
    try {
      layout.opening(() -> {
        if (layout.reconciling()) reconcile();
        else if (!restoreRecord.absent())
          layout.restoring(() -> {
            reconcile();
            return null;
          });
        else {
          readState();
          layout.checkOpening();
        }
        return null;
      });
    } catch (SiteWriteLock.Busy busy) {
      if (restoreRecord.absent()) throw busy;
      readState();
      waitingForRestore = true;
    }
  }

  private void readState() throws IOException {
    state = StoreState.EMPTY;
    var stateFile = folder.resolve(STATE);
    if (WorldFiles.isRegularFile(stateFile)) {
      try {
        var ids = StoreState.parse(stateFile);
        var current = readNamed(ids.current());
        var previous = readNamed(ids.previous());
        var retainedCurrent = readNamed(ids.retainedCurrent());
        var retainedPrevious = readNamed(ids.retainedPrevious());
        var held = readHeldReview(ids.held(), current);
        if (held != null && (previous != null || ids.tentative()))
          throw new IOException("A held review requires a committed before checkpoint.");
        state =
            new StoreState(
                current,
                previous,
                retainedCurrent,
                retainedPrevious,
                ids.tentative(),
                ids.next(),
                held);
      } catch (RuntimeException unreadable) {
        throw new IOException("The checkpoint state is unreadable: " + stateFile, unreadable);
      }
    }
  }

  private void reconcile() throws IOException {
    readState();
    if (!WorldFiles.isDirectory(folder)) return;
    try (Stream<Path> children = WorldFiles.list(folder)) {
      for (var child : children.toList())
        if (child.getFileName().toString().endsWith(".tmp")) WorldFiles.deleteIfExists(child);
    }
    try {
      interruptedRestore = null;
      finishRestore();
    } catch (RestoreConflict conflict) {
      // A legacy site can show the conflict. A world must not open with a partial solve.
      interruptedRestore = conflict;
    }
    if (world != null && interruptedRestore != null) throw interruptedRestore;
    // A stopped legacy restore leaves a report. Remember its full evidence before releasing
    // the lock so that finishing the open can distinguish it from a new restore.
    openingReport = interruptedRestore == null ? null : readJournal();
    sweep();
  }

  /// The caller can show the site for reading and retry once its writer becomes available.
  public synchronized Optional<String> waitingForRestore() {
    return waitingForRestore ? Optional.of(WAITING) : Optional.empty();
  }

  public synchronized boolean retryPendingRestore() throws IOException {
    if (!waitingForRestore) return true;
    try {
      WorldFolder.advising(
          WorldFolder.REOPEN,
          () ->
              layout.restoring(() -> {
                reconcile();
                waitingForRestore = false;
                return null;
              }));
    } catch (SiteWriteLock.Busy busy) {
      return false;
    }
    return true;
  }

  public synchronized void requireWritable() throws IOException {
    if (waitingForRestore) throw new IOException(WAITING);
    if (world != null && interruptedRestore != null) throw interruptedRestore;
  }

  /// A restore from an older Studio can have a record but no lock file. If recovery created the
  /// lock, reacquire it and verify the recovered state before the proposal uses that report.
  public synchronized <T extends @Nullable Object> T finishOpening(SiteWriteLock.Action<T> action)
      throws IOException {
    if (layout.reconciling()) return action.run();
    return WorldFolder.advising(WorldFolder.REOPEN, () -> finishOpeningLocked(action));
  }

  private <T extends @Nullable Object> T finishOpeningLocked(SiteWriteLock.Action<T> action)
      throws IOException {
    return layout.opening(() -> {
      if (layout.reconciling()) {
        var opened = state;
        readState();
        var pending = world == null ? SiteWriteLock.PENDING : SiteWriteLock.WORLD_PENDING;
        if (!state.equals(opened)
            || !restoreRecord.unchanged(openingReport)
            || !WorldFiles.notExists(site.resolve(pending), LinkOption.NOFOLLOW_LINKS))
          throw new IOException("The checkpoint changed while opening. Reopen the site.");
      } else layout.checkOpening();
      return action.run();
    });
  }

  private @Nullable RestoreJournal readJournal() throws IOException {
    return restoreRecord.read();
  }

  private boolean kit(String path) {
    return world == null ? SiteFiles.kitPath(path) : world.kit(path);
  }

  private void requireNoUnfinishedRestore() throws IOException {
    requireWritable();
    if (world != null && !restoreRecord.absent())
      throw new IOException("Finish the pending restore before making changes.");
    dropClosedOver();
    restoreRecord.requireNone();
  }

  private Restoration restoreRecorded(Checkpoint from, RestoreJournal journal) throws IOException {
    return layout.restoring(() -> restoreLocked(from, journal));
  }

  private Restoration restoreLocked(Checkpoint from, RestoreJournal journal) throws IOException {
    requireWritable();
    restoreScope.check(from, journal.plan(), leaving(journal));
    checkUnchangedTable(from, journal.plan());
    recordRestore(journal);
    var approved = Objects.requireNonNull(journal.approved());
    applyRecorded(from, new RestoreAttempt(journal, journal), approved, false);
    return journal.plan();
  }

  private void recordRestore(RestoreJournal journal) throws IOException {
    // Before the record, so that a refused restore leaves none to finish.
    layout.checkLayout();
    restoreRecord.record(journal);
    pendingHistoryReplay = null;
    interruptedRestore = null;
  }

  private @Nullable RestoreJournal finishRestore() throws IOException {
    var journal = readJournal();
    return journal == null ? null : finishRestore(journal);
  }

  private boolean published(RestoreJournal journal) {
    return state.publishes(journal);
  }

  private @Nullable RestoreJournal finishRestore(RestoreJournal journal) throws IOException {
    return finishRestore(new RestoreAttempt(journal, journal), null);
  }

  private @Nullable RestoreJournal finishRestore(
      RestoreAttempt attempt, @Nullable Checkpoint approvedSource) throws IOException {
    return layout.restoring(() -> finishRestoreLocked(attempt, approvedSource));
  }

  private @Nullable RestoreJournal finishRestoreLocked(
      RestoreAttempt attempt, @Nullable Checkpoint approvedSource) throws IOException {
    var journal = attempt.progress;
    reopenedWithSavedRecovery = journal.fromSaved();
    if (journal.conflict() != null && world == null) {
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
    checkUnchangedTable(from, plan);
    var output = inspectConfirmedOutput(from, journal);
    if (output.change() != null)
      throw attempt.stop(
          attempt.recorded, from, output.change().path(), output.verified(), output.change());
    // The record is a file a person could have edited, so it is checked like a new plan.
    restoreScope.check(from, plan, leaving(journal));
    var observed = observePendingFiles(journal);
    var approved = journal.approved();
    if (approved == null || !approved.keySet().equals(observed.keySet())) {
      dropStaleRestore(attempt);
      return null;
    }
    if (stoppedDuringRecovery(attempt, from, output, observed)) return null;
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

  private boolean stoppedDuringRecovery(
      RestoreAttempt attempt, Checkpoint from, ConfirmedOutput output, Map<String, String> observed)
      throws IOException {
    var journal = attempt.progress;
    var conflict = changedSinceRestore(from, journal, observed);
    if (conflict.isPresent()) {
      var completed =
          journal.confirmed() == null
              ? legacyCompletedOutput(from, journal, observed)
              : output.verified();
      if (completed.empty() && !journal.applying() && journal.conflict() == null)
        dropStaleRestore(attempt);
      else throw attempt.stop(attempt.recorded, from, conflict.get(), completed, null);
      return true;
    }
    return false;
  }

  private void checkUnchangedTable(Checkpoint from, Restoration plan) throws IOException {
    if (world != null && !plan.filePaths().contains(world.table())) checkTable(from);
  }

  private record ConfirmedOutput(Restoration verified, @Nullable TargetChanged change) {}

  private ConfirmedOutput inspectConfirmedOutput(Checkpoint source, RestoreJournal journal)
      throws IOException {
    var verified = new LinkedHashSet<String>();
    @Nullable TargetChanged firstChange = null;
    var confirmed = journal.confirmedFiles();
    if (confirmed.isEmpty()) return new ConfirmedOutput(NO_STEPS, null);
    for (var path : journal.plan().filePaths()) {
      var version = confirmed.get(path);
      if (version == null) continue;
      if (!version.equals(versionIn(source, path)))
        throw new IOException(
            "The restore record has an invalid confirmed version of " + path + ".");
      try {
        siteRestore.requireApproved(path, version);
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
      if (!observed.containsKey(path)) observed.put(path, siteRestore.standing(path));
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
    var current = state.current();
    return current != null && current.id() == id ? current : read(id);
  }

  private void verifyJournalBackup(RestoreJournal journal) throws IOException {
    if (journal.backup() == 0) return;
    var backup = readSaved(journal.backup());
    // finishRestore drops a restore without approved versions before it gets here.
    var approved = Objects.requireNonNull(journal.approved());
    checkBackup(backup, approved);
    // The backup lived on disk between sessions. Confirm its bytes before relying on it again.
    for (var entry : approved.entrySet()) {
      if (MISSING_FILE.equals(entry.getValue())) continue;
      var copy = backup.stored(entry.getKey());
      if (!SiteFiles.digest(folder, folder.relativize(copy)).equals(entry.getValue()))
        throw new IOException("The saved copy has changed: " + entry.getKey());
    }
  }

  /// The checkpoint a redo goes forward from, or null for any other restore.
  private @Nullable Checkpoint leaving(RestoreJournal journal) throws IOException {
    var previous = journal.previousAfter();
    return previous == null || previous == 0 ? null : read(previous);
  }

  private void applyRecorded(
      Checkpoint from, RestoreAttempt attempt, Map<String, String> observed, boolean resumed)
      throws IOException {
    var journal = attempt.progress;
    var previousAfter = journal.previousAfter();
    var before = leaving(journal);
    var held = readHeldReview(journal.held(), from);
    if (held != null) requireHeld(journal.plan(), held);
    var completed = applyAttempt(from, attempt, observed, resumed);
    if (world != null) {
      var output = inspectConfirmedOutput(from, attempt.progress);
      if (output.change() != null)
        throw attempt.stop(
            attempt.recorded, from, output.change().path(), output.verified(), output.change());
      checkUnchangedTable(from, journal.plan());
    }
    try {
      // Before the history is published too, since a published restore is retired unseen.
      WorldFolder.requireInPlace();
      if (previousAfter != null) commit(from, before, held);
      attempt.retire(attempt.recorded);
    } catch (IOException failure) {
      // Site files have already been applied. Publishing state or retiring the journal can fail
      // independently, and finishRestore still owns the retry.
      throw interrupted(from, journal, completed, failure);
    }
    if (previousAfter != null) sweep();
  }

  /// An undo that leaves a file alone, or a kit it cannot read a copy of, holds it for Review
  /// without restoring it.
  private static void requireHeld(Restoration plan, Replay held) throws IOException {
    var planned = new HashSet<>(plan.filePaths());
    held.leftAlone().forEach(file -> planned.add(file.path()));
    for (var change : held.changes())
      if (!planned.contains(change.path()) && !unreadableKit(held.before(), change.path()))
        throw new IOException("The restore omits a file held for Review.");
  }

  private Restoration applyAttempt(
      Checkpoint source, RestoreAttempt attempt, Map<String, String> observed, boolean resumed)
      throws IOException {
    var journal = attempt.progress;
    attempt.publish(attempt.recorded, journal.beginning());
    Restoration completed;
    try {
      completed =
          siteRestore.apply(
              source,
              journal.plan(),
              observed,
              journal.backup(),
              resumed,
              step -> attempt.confirmStep(source, step));
    } catch (RestoreConflict conflict) {
      throw attempt.stopAfterApply(source, conflict);
    } catch (IOException failure) {
      var steps = failure instanceof RestoreInterrupted stopped ? stopped.completed() : NO_STEPS;
      // World steps were already confirmed individually after forcing their parents.
      if (world == null) attempt.confirm(source, steps);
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

    private void publish(RestoreJournal expected, RestoreJournal next) throws IOException {
      restoreRecord.replace(expected, next);
      // Publishing an equal record writes nothing, so what this attempt last wrote stays the same.
      if (!expected.equals(next)) recorded = next;
    }

    private void retire(RestoreJournal expected) throws IOException {
      restoreRecord.retire(expected);
    }

    private void confirm(Checkpoint source, Restoration completed) {
      progress = progress.confirming(source, completed);
    }

    // Only a completed, durable mutation belongs in the prefix. The next file may still
    // hold either the approved bytes or the restored bytes after a crash.
    private void confirmStep(Checkpoint source, Restoration step) throws IOException {
      if (world == null) return;
      confirm(source, step);
      publish(recorded, progress);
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
        @Nullable IOException cause)
        throws IOException {
      var changes =
          world == null ? Map.<String, String>of() : changedVersions(source, progress, path);
      var journal = progress;
      RestoreConflict.@Nullable Resolution resolution =
          changes.isEmpty()
              ? null
              : keepCopy -> resolveConflict(source, journal, path, changes, keepCopy);
      var conflict =
          new RestoreConflict(
              path,
              source,
              completed,
              progress.backup(),
              cause,
              changes.isEmpty() ? List.of(path) : List.copyOf(changes.keySet()),
              resolution);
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

  private Map<String, String> changedVersions(
      Checkpoint source, RestoreJournal journal, String path) throws IOException {
    if (!journal.plan().filePaths().contains(path)) return Map.of();
    var changes = new LinkedHashMap<String, String>();
    var approved = Objects.requireNonNull(journal.approved());
    for (var file : journal.plan().filePaths()) {
      var actual = siteRestore.standing(file);
      if (file.equals(path)
          || !actual.equals(versionIn(source, file))
              && (journal.confirmedFiles().containsKey(file) || !actual.equals(approved.get(file))))
        changes.put(file, actual);
    }
    return changes;
  }

  private synchronized Map<String, Path> resolveConflict(
      Checkpoint source,
      RestoreJournal journal,
      String path,
      Map<String, String> changes,
      boolean keepCopy)
      throws IOException {
    return layout.restoring(() -> {
      readState();
      var record = readJournal();
      if (record == null
          || record.conflict() == null
          || !record.conflict().path().equals(path)
          || !record.beginning().equals(journal.beginning())
          || !source.equals(restoreSource(record))
          || !changedVersions(source, record, path).equals(changes))
        throw new IOException("The restore changed. Reopen the assembly and review it again.");
      var retry = record.retrying(changes.keySet());
      var plan = retry.plan();
      restoreScope.check(source, plan, leaving(retry));
      checkUnchangedTable(source, plan);
      verifyJournalBackup(retry);
      var output = inspectConfirmedOutput(source, retry);
      var observed = observePendingFiles(retry);
      for (var file : changes.keySet()) observed.put(file, versionIn(source, file));
      if (output.change() != null || changedWorldRestore(source, retry, observed).isPresent())
        throw new IOException("Another file changed. Reopen the assembly and review it again.");
      var copies = keepCopy ? keepChangedFiles(source, plan, changes) : Map.<String, Path>of();
      observed.putAll(changes);
      applyRecorded(source, new RestoreAttempt(record, retry), observed, true);
      interruptedRestore = null;
      return copies;
    });
  }

  private Map<String, Path> keepChangedFiles(
      Checkpoint source, Restoration plan, Map<String, String> changes) throws IOException {
    var saved = saveBackup(source, plan);
    checkBackup(saved, changes);
    var copies = new LinkedHashMap<String, Path>();
    for (var entry : changes.entrySet())
      if (!MISSING_FILE.equals(entry.getValue()))
        copies.put(entry.getKey(), savedVersions(saved.id()).resolve(entry.getKey()));
    return Map.copyOf(copies);
  }

  /// A world restore has a durable prefix. Later steps still have their original approvals.
  private static Optional<String> changedWorldRestore(
      Checkpoint to, RestoreJournal journal, Map<String, String> observed) {
    var approved = Objects.requireNonNull(journal.approved());
    for (var path : journal.plan().filePaths()) {
      if (journal.confirmedFiles().containsKey(path)) continue;
      var actual = observed.get(path);
      if (!Objects.equals(actual, versionIn(to, path))
          && !Objects.equals(actual, approved.get(path))) return Optional.of(path);
    }
    return Optional.empty();
  }

  /// An unsettled legacy attempt may have replaced any of its pending files.
  private Optional<String> changedSinceRestore(
      Checkpoint to, RestoreJournal journal, Map<String, String> observed) {
    if (world != null) return changedWorldRestore(to, journal, observed);
    var approved = Objects.requireNonNull(journal.approved());
    return journal.plan().filePaths().stream()
        .filter(
            path -> journal.applying() || !Objects.equals(observed.get(path), approved.get(path)))
        .filter(path -> !Objects.equals(observed.get(path), versionIn(to, path)))
        .findFirst();
  }

  private static Restoration legacyCompletedOutput(
      Checkpoint to, RestoreJournal journal, Map<String, String> observed) {
    // Old reports used the versions visible on disk because old journals had no confirmed output.
    var approved = Objects.requireNonNull(journal.approved());
    return selectFiles(
        journal.plan(),
        path ->
            !Objects.equals(observed.get(path), approved.get(path))
                && Objects.equals(observed.get(path), versionIn(to, path)));
  }

  private static Restoration selectFiles(Restoration plan, Predicate<String> selected) {
    return new Restoration(
        plan.written().stream().filter(selected).toList(),
        plan.deleted().stream().filter(selected).toList());
  }

  private @Nullable Replay readHeldReview(
      RestoreJournal.@Nullable HeldReview held, @Nullable Checkpoint before) throws IOException {
    if (held == null) return null;
    if (before == null || before.id() >= held.accepted())
      throw new IOException("The held review has invalid checkpoint ids.");
    var replay = replayBetween(before, read(held.accepted()), new LinkedHashSet<>(held.paths()));
    if (replay.changes().size() != held.paths().size())
      throw new IOException("The held review has an invalid replay scope.");
    return replay;
  }

  private Checkpoint read(long id) throws IOException {
    return Checkpoint.read(site, id, checkpoints.resolve(Long.toString(id)), world);
  }

  private @Nullable Checkpoint readNamed(@Nullable Long id) throws IOException {
    return id == null ? null : read(id);
  }

  private static String versionIn(Checkpoint checkpoint, String path) {
    return checkpoint.digests().getOrDefault(path, MISSING_FILE);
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

  /// Changes the site's files through `writes` from now on, as [#open(Path, Path, FileWrites)]
  /// would have, for a test whose store was opened by code it does not control.
  synchronized void replaceWritesForTest(FileWrites writes) {
    siteRestore = new SiteRestore(site, folder, writes, world);
  }

  @Override
  public String toString() {
    return "CheckpointStore[" + site + "]";
  }
}
