package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.BackedUpRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Discard;
import org.assemblyengine.studio.checkpoint.CheckpointStore.PendingReplay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.ReplayKind;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.CheckpointStore.StaleReview;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.SavedKits;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.proposal.ProposalState.Decision;
import org.assemblyengine.studio.proposal.ProposalState.Prior;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.MalformedReply;
import org.jspecify.annotations.Nullable;

/// The proposal of one site: the file changes since a checkpoint, reviewed as one unit.
///
/// A turn starts with [#start], which takes a checkpoint of the site as it is. The agent, or the
/// person, then changes the files in the site itself, and every save counts as a change. [#review]
/// lists what differs. A turn ends one of three ways: [#accept] moves the checkpoint forward and
/// keeps the old one for [#undoAccept], [#reject] puts the checkpoint's files back, and [#sendBack]
/// keeps the checkpoint and the proposal open, so the next review covers everything since.
///
/// Whether a proposal is open outlives the window: it is kept in `proposal.json`, beside the
/// checkpoints of the site, so a proposal still open when Studio quit is open when the site is
/// opened again. An interrupted reject closes Review only after all approved changes have finished.
/// Undo keeps the accepted files available for another decision after a restart.
///
/// This class touches the site's checkpointed files only through [CheckpointStore#restore], and the
/// annotations file only through [Annotations]. It never runs an `ae` command. Disk operations are
/// serialized on this instance and belong off the event dispatch thread. Presentation queries read
/// an immutable snapshot published by those operations.
public final class Proposal {
  /// What a reviewer wrote about one place.
  ///
  /// @param element the element it is about, or empty
  /// @param file the design file it is about, or empty
  /// @param line the 1-based line of the file, or empty
  /// @param text the comment
  public record Comment(
      Optional<String> element, Optional<String> file, Optional<Integer> line, String text) {
    public Comment {
      Objects.requireNonNull(text);
    }

    /// A comment on the proposal as a whole.
    public static Comment general(String text) {
      return new Comment(Optional.empty(), Optional.empty(), Optional.empty(), text);
    }
  }

  /// The name an extension gives to the changes it wants reviewed, kept with the checkpoint.
  public record NamedSource(String title, String extension) {
    public NamedSource {
      Objects.requireNonNull(title);
      Objects.requireNonNull(extension);
    }
  }

  private static final String STATE = "proposal.json";

  private final Path site;
  private final @Nullable WorldFormat world;
  private final Annotations annotations;
  private final CheckpointStore store;
  private final Path state;
  private final AtomicBoolean staleReview = new AtomicBoolean();
  // Null only while open() recovers the site. It publishes one before it hands this object out.
  private volatile @Nullable ProposalView view;
  private boolean open;
  private boolean undoable;
  private Prior prior = Prior.NONE;
  private List<String> acceptedSolve = List.of();
  private @Nullable NamedSource namedSource;
  private @Nullable Acceptance reopenedAcceptance;
  private volatile Map<String, String> respelled = Map.of();
  private volatile List<String> closedWithout = List.of();

  /// The exact local checkpoint decision retained by the editor's shared history.
  ///
  /// @param agent whether the changes came from an agent turn, so a reopened review is the agent's
  public record Acceptance(
      CheckpointStore.Replay files,
      List<String> solveFiles,
      @Nullable NamedSource source,
      boolean agent) {
    public Acceptance {
      solveFiles = List.copyOf(solveFiles);
    }

    public boolean solve() {
      return !solveFiles.isEmpty();
    }

    public AcceptanceKind kind() {
      if (!solve()) return AcceptanceKind.review(agent, source);
      return solvedPath(Path.of(solveFiles.getFirst()))
          ? AcceptanceKind.SOLVE
          : AcceptanceKind.SURVEY;
    }
  }

  /// The kind of decision recorded by an acceptance, independent of its presentation.
  public enum AcceptanceKind {
    CHECKPOINT,
    AGENT,
    EXTENSION,
    SOLVE,
    SURVEY;

    private static AcceptanceKind review(boolean agent, @Nullable NamedSource source) {
      if (agent) return AGENT;
      return source == null ? CHECKPOINT : EXTENSION;
    }
  }

  private final Map<String, Decision> decisions = new LinkedHashMap<>();
  private boolean manualCheckpoint;
  // Whether the last accept took in an agent turn, which a Command Z that reopens it must say.
  private boolean acceptedAgent;
  private AgentHandoff handoff = AgentHandoff.NONE;

  private Proposal(Path site, CheckpointStore store, @Nullable WorldFormat world) {
    this.site = site;
    this.world = world;
    this.annotations = new Annotations(site, world);
    this.store = store;
    this.state = store.directory().resolve(STATE);
  }

  /// Opens the proposal of `site`, with the checkpoints under `root`. Completes any interrupted
  /// restore before deciding which review to open.
  ///
  /// @param root the folder that holds every site's checkpoints, such as
  ///   [org.assemblyengine.studio.settings.StudioPreferences#checkpointsDirectory]
  /// @throws IOException if the store or the state cannot be read
  public static Proposal open(Path root, Path site) throws IOException {
    return open(root, site, FileWrites.ATOMIC);
  }

  static Proposal open(Path root, Path site, FileWrites writes) throws IOException {
    return open(root, site, writes, null);
  }

  public static Proposal open(Path root, WorldFormat world) throws IOException {
    return open(root, world.root(), FileWrites.ATOMIC, world);
  }

  private static Proposal open(Path root, Path site, FileWrites writes, @Nullable WorldFormat world)
      throws IOException {
    var acceptance = world == null ? new SolverAcceptance(site) : new SolverAcceptance(world);
    var rollback =
        (SolverAcceptance.Rollback)
            before -> {
              var recovered = readProposal(root, site, writes, world);
              if (recovered.hasGuardedCheckpoint()) recovered.checkpointRolledBack(before);
              else {
                recovered.load();
                recovered.checkpointRolledBack(before);
              }
            };
    try {
      return acceptance.opening(
          rollback, () -> readProposal(root, site, writes, world).finishOpen());
    } catch (SiteWriteLock.Busy busy) {
      // A pending restore permits a read-only view. An accept in flight cannot be reconciled.
      var waiting = readProposal(root, site, writes, world);
      if (waiting.store.waitingForRestore().isEmpty()) throw busy;
      return waiting.finishOpen();
    }
  }

  private Proposal finishOpen() throws IOException {
    if (store.waitingForRestore().isPresent()) {
      publishView();
      return this;
    }
    return store.finishOpening(this::reconcileOpen);
  }

  private Proposal reconcileOpen() throws IOException {
    if (hasGuardedCheckpoint()) {
      if (WorldFiles.notExists(site.resolve(SolverAcceptance.LOCK)))
        throw new IOException("The solver acceptance lock is missing. Keep the pending files.");
      if (store.previous().isPresent()) keepGuardedCheckpoint();
      else discardGuardedCheckpoint();
    }
    load();
    publishView();
    return this;
  }

  /// A waiting restore permits reading only. The opener retries before enabling any changes.
  public synchronized Optional<String> waitingForRestore() {
    return store.waitingForRestore();
  }

  public synchronized boolean retryPendingRestore() throws IOException {
    if (store.waitingForRestore().isEmpty()) return true;
    try {
      return solverAcceptance()
          .opening(
              this::checkpointRolledBack,
              () -> {
                if (!store.retryPendingRestore()) return false;
                finishOpen();
                return true;
              });
    } catch (SiteWriteLock.Busy busy) {
      return false;
    }
  }

  private static Proposal readProposal(
      Path root, Path site, FileWrites writes, @Nullable WorldFormat world) throws IOException {
    var store =
        world == null
            ? CheckpointStore.open(root, site, writes)
            : CheckpointStore.open(root, world, writes);
    return new Proposal(store.site(), store, world);
  }

  boolean covers(WorldFormat expected) throws IOException {
    if (world == null) return false;
    store.requireWritable();
    world.checkCurrent();
    return world.sameScope(expected);
  }

  synchronized void verifySolveCheckpoint(Map<String, String> versions) throws IOException {
    var checkpoint = store.current().orElseThrow();
    for (var entry : versions.entrySet()) {
      var digest = checkpoint.digests().getOrDefault(entry.getKey(), CheckpointStore.MISSING_FILE);
      if (!entry.getValue().equals(digest) && !entry.getValue().equals("sha256:" + digest))
        throw new IOException("The checkpoint does not match " + entry.getKey() + ". Solve again.");
    }
  }

  private SolverAcceptance solverAcceptance() throws IOException {
    return world == null ? new SolverAcceptance(site) : new SolverAcceptance(world);
  }

  /// Identifies this host and its before checkpoint in the shared solver journal. A rollback must
  /// not discard another host's checkpoint or a later acceptance's history.
  private String solveCheckpointId(Checkpoint checkpoint) {
    return StoreDisk.hash(
        (store.directory().toAbsolutePath().normalize() + ":" + checkpoint.id())
            .getBytes(StandardCharsets.UTF_8));
  }

  public synchronized String checkpointBeforeSolve() throws IOException {
    store.requireWritable();
    saveCheckpoint(Optional.empty());
    return solveCheckpointId(store.current().orElseThrow());
  }

  private Checkpoint guardedBefore() {
    return store.previous().orElseGet(() -> store.current().orElseThrow());
  }

  private Path priorSolveState() {
    return state.resolveSibling("proposal-before-guard-" + guardedBefore().id() + ".json");
  }

  private boolean hasGuardedCheckpoint() {
    return store.isTentative() && WorldFiles.isRegularFile(priorSolveState());
  }

  /// A guard can still fail after the checkpoint is taken. Keep both the previous checkpoint pair
  /// and the proposal metadata that identifies the exact files its undo restores.
  public synchronized String checkpointBeforeGuardedSolve() throws IOException {
    if (open || store.isTentative())
      throw new IllegalStateException("Decide the open proposal first.");
    var previous = recordOf(decisions);
    var taken = store.createTentative(Optional.empty());
    try {
      previous.write(priorSolveState());
      return solveCheckpointId(taken);
    } catch (IOException failure) {
      store.discardTentative();
      throw failure;
    }
  }

  public synchronized void keepGuardedCheckpoint() throws IOException {
    if (!hasGuardedCheckpoint()) return;
    var marker = priorSolveState();
    store.keepTentative();
    WorldFiles.deleteIfExists(marker);
  }

  private void discardGuardedCheckpoint() throws IOException {
    var marker = priorSolveState();
    var previous = ProposalState.read(marker, world);
    previous.write(state);
    store.discardTentative();
    WorldFiles.deleteIfExists(marker);
    decisions.clear();
    resumeState(previous);
    publishView();
  }

  public synchronized void checkpointRolledBack(String before) throws IOException {
    if (hasGuardedCheckpoint()) {
      if (before.equals(solveCheckpointId(guardedBefore()))) discardGuardedCheckpoint();
      return;
    }
    if (store.previous().map(this::solveCheckpointId).filter(before::equals).isEmpty()) return;
    store.undoAccept();
    acceptedSolve = List.of();
    manualCheckpoint = true;
    undoable = false;
    saveState();
  }

  public synchronized void checkpointAcceptedSolve(SolverOffer offer) throws IOException {
    checkpointAcceptedSolve(List.of(offer));
  }

  /// Records the checkpoint after one acceptance, of one solve or of a whole review set, so one
  /// undo restores every file it replaced. The first path is the first file of the first offer.
  public synchronized void checkpointAcceptedSolve(List<SolverOffer> offers) throws IOException {
    var paths = new LinkedHashSet<String>();
    var data = new ArrayList<String>();
    for (var offer : offers) {
      offer.destinations().forEach(file -> paths.add(SitePath.slashed(file)));
      offer.data().forEach(file -> data.add(SitePath.slashed(file.to())));
    }
    if (hasGuardedCheckpoint()) store.acceptTentativeSolve(data);
    else store.accept(Optional.empty(), data);
    acceptedSolve = List.copyOf(paths);
    manualCheckpoint = true;
    undoable = true;
    saveState();
  }

  public boolean canUndoSolve() {
    return view().lastAcceptedSolve().isPresent();
  }

  public record AcceptedSolve(Path file, boolean replaced, Instant time) {
    /// The solved element, or the file's name when the result solved none.
    public String element() {
      String name = file.getFileName().toString();
      var solved = SolverOffer.DATA.matcher(localResult(file));
      return solved.matches() ? solved.group(1) : name;
    }

    /// Whether a survey wrote it. A solve's first file is its solved file, and a survey has none.
    public boolean survey() {
      return !solvedPath(file);
    }
  }

  private static String localResult(Path file) {
    if (file.getNameCount() == 4
        && SolverOffer.ELEMENT.matcher(file.getName(0).toString()).matches())
      return SitePath.slashed(file.subpath(1, 4));
    return SitePath.slashed(file);
  }

  private static boolean solvedPath(Path file) {
    return SolverOffer.DATA.matcher(localResult(file)).matches();
  }

  /// Receipt for the decision that can still be undone, including after reopening the site.
  public Optional<AcceptedSolve> lastAcceptedSolve() {
    return view().lastAcceptedSolve();
  }

  private Optional<AcceptedSolve> acceptedSolveReceipt() {
    if (!undoable || acceptedSolve.isEmpty()) return Optional.empty();
    String file = acceptedSolve.getFirst();
    return store
        .previous()
        .flatMap(before ->
            store
                .current()
                .map(after ->
                    new AcceptedSolve(Path.of(file), before.contains(file), after.created())));
  }

  public synchronized void undoSolve() throws IOException {
    if (!canUndoSolve()) throw new IOException("There is no accepted solve to undo.");
    try {
      solverAcceptance()
          .withRecoveredLock(
              this::checkpointRolledBack, () -> store.restorePreviousSolve(acceptedSolve));
      acceptedSolve = List.of();
      undoable = false;
      writeState(decisions);
    } finally {
      publishView();
    }
  }

  public void setCheckpointStores(List<String> directories) {
    store.setStorePaths(directories);
  }

  /// Whether opening the site closed the earlier review because its files were not the ones the
  /// review was recorded on. It says so once: asking again says no.
  public boolean closedStaleReview() {
    return staleReview.getAndSet(false);
  }

  private void load() throws IOException {
    var held = store.heldReview();
    if (held.isPresent()) {
      resumeHeldReview(held.orElseThrow());
      return;
    }
    boolean stale =
        store.staleRestore() && !store.staleHistory() && !store.reopenedWithSavedRecovery();
    boolean finished =
        !store.reopenedWithSavedRecovery()
            && store.recovered().isPresent()
            && !store.recoveredHistory();
    // Neither way of closing the review here may forget the only copy of a kit.
    if ((stale || finished) && closable(!stale)) {
      if (stale) {
        staleReview.set(true);
        if (store.isTentative()) store.discardTentative();
      } else store.keepTentative();
      if (WorldFiles.isRegularFile(state)) writeState(decisions);
      return;
    }
    loadReviewState();
  }

  /// Whether the review a restore was cut short in may close. A restore that has now been finished
  /// has to have left each kit no decision kept as the checkpoint holds it.
  private boolean closable(boolean finished) {
    var recorded = recordedReview();
    // With no review recorded as open there is none to keep.
    if (store.current().isEmpty() || !recorded.map(it -> it.reviews(currentId())).orElse(false))
      return true;
    // A close that stopped before it was published leaves the review for the builder.
    if (recorded.orElseThrow().closing() != null) return false;
    var answered = recorded.orElseThrow().decisions();
    return accounted(
        answered, path -> finished && !(answered.containsKey(path) && answered.get(path).kept()));
  }

  private Optional<ProposalState> recordedReview() {
    try {
      return WorldFiles.isRegularFile(state)
          ? Optional.of(ProposalState.read(state, world))
          : Optional.empty();
    } catch (IOException unreadable) {
      return Optional.empty();
    }
  }

  private void loadReviewState() throws IOException {
    if (!WorldFiles.isRegularFile(state)) {
      if (store.isTentative()) store.discardTentative();
      return;
    }
    var recorded = ProposalState.read(state, world);
    // An interrupted start may have taken a checkpoint without publishing its review.
    if (store.isTentative() && !recorded.reviews(currentId())) store.discardTentative();
    resumeState(recorded.resume(currentId(), store.previous().isPresent()));
    var conflict = store.interruptedRestore();
    if (conflict.isPresent()) reconcileFileDecisions(conflict.get());
  }

  private void resumeState(ProposalState resumed) {
    open = resumed.open();
    undoable = resumed.undoable();
    prior = resumed.prior();
    acceptedSolve = resumed.acceptedSolve();
    namedSource = resumed.source();
    manualCheckpoint = resumed.manual();
    acceptedAgent = resumed.agent();
    decisions.putAll(resumed.decisions());
  }

  private void resumeHeldReview(Replay held) throws IOException {
    var recorded = ProposalState.read(state, world);
    if (!recorded.describes(held))
      throw new IOException("The held review does not match its saved proposal.");
    open = true;
    namedSource = recorded.source();
    acceptedAgent = recorded.agent();
    reopenedAcceptance = new Acceptance(held, List.of(), namedSource, acceptedAgent);
  }

  private long currentId() {
    return store.current().map(Checkpoint::id).orElse(0L);
  }

  /// The site's real path.
  public Path site() {
    return site;
  }

  /// The source and paths of a restore that finished while this site opened.
  public Optional<CheckpointStore.AppliedRestore> recovered() {
    return store.recovered();
  }

  /// The completed paths and saved copy from a restore that stopped at a conflicting file.
  public Optional<RestoreConflict> interruptedRestore() {
    return view().interruptedRestore();
  }

  /// The copies Studio saved before putting files back, newest first, which can be recovered.
  public synchronized List<CheckpointStore.Saved> savedCheckpoints() throws IOException {
    return store.savedCheckpoints();
  }

  /// What recovering saved copy `id` would change now.
  public synchronized CheckpointStore.Recovery pendingRecovery(long id) throws IOException {
    return store.pendingRecovery(id);
  }

  /// Recovers a saved copy as the builder saw it, keeping today's files as a new saved copy first.
  ///
  /// @return the number of the copy of the files from before
  /// @throws IllegalStateException while a proposal is open, whose review covers the same files
  public synchronized long recover(CheckpointStore.Recovery seen) throws IOException {
    if (open) throw new IllegalStateException("Decide the open review before recovering.");
    try {
      return store.recover(seen);
    } finally {
      publishView();
    }
  }

  /// Reads one publication so a comparison can use the checkpoint, held review and decisions
  /// together even while the proposal worker publishes a new state.
  public ProposalView view() {
    return Objects.requireNonNull(view);
  }

  /// Whether a proposal is open: started, and not accepted or rejected since.
  public boolean isOpen() {
    return view().isOpen();
  }

  /// Whether [#undoAccept] has an accept to undo.
  public boolean canUndoAccept() {
    return view().canUndoAccept();
  }

  /// The checkpoint the open proposal is measured against, or empty when none is open.
  public Optional<Checkpoint> checkpoint() {
    return view().checkpoint();
  }

  public Optional<NamedSource> namedSource() {
    return view().namedSource();
  }

  /// Sets where the comments of a send back go. The default goes nowhere.
  public synchronized void handoff(AgentHandoff next) {
    handoff = Objects.requireNonNull(next);
  }

  public boolean agentProposal() {
    return view().agentProposal();
  }

  private boolean isTentativeAgentReview() {
    return open && store.isTentative() && namedSource == null;
  }

  /// Whether the open review is of an agent's changes: the turn's own proposal, or the same changes
  /// reopened by undoing their accept. The reviewer meets one screen for either.
  public boolean agentReview() {
    return view().agentReview();
  }

  /// Whether the open review is an accept that was undone: the files are as they were before the
  /// changes, and the changes are held to be kept again or let go. It cannot be decided file by
  /// file.
  public boolean reopened() {
    return view().reopened();
  }

  public boolean manualCheckpoint() {
    return view().manualCheckpoint();
  }

  public synchronized void saveCheckpoint(Optional<String> cells) throws IOException {
    if (open) throw new IllegalStateException("Decide the open proposal first.");
    store.create(cells);
    acceptedSolve = List.of();
    manualCheckpoint = true;
    undoable = false;
    prior = Prior.NONE;
    namedSource = null;
    saveState();
  }

  public synchronized void compareCheckpoint() throws IOException {
    if (open || !manualCheckpoint) throw new IllegalStateException("Save a checkpoint first.");
    open = true;
    manualCheckpoint = false;
    decisions.clear();
    saveState();
  }

  public long nextNumber() {
    return view().nextNumber();
  }

  public synchronized Path savedVersions(long id) {
    return store.savedVersions(id);
  }

  /// A partial decision still applies only while the saved file has its reviewed bytes.
  public enum FileDecision {
    KEPT,
    UNDONE
  }

  public Map<String, FileDecision> decidedFiles() {
    return view().decidedFiles();
  }

  /// One reversible Keep decision, issued only after its removal has been saved. It belongs to the
  /// publication after Undo, so any intervening decision makes this token stale.
  public static final class RedoKeep {
    private final ProposalView afterUndo;
    private final FileDiff file;
    private final Decision kept;

    private RedoKeep(ProposalView afterUndo, FileDiff file, Decision kept) {
      this.afterUndo = afterUndo;
      this.file = file;
      this.kept = kept;
    }

    public boolean matches(ProposalView shown, FileDiff selected) {
      return afterUndo == shown && file.equals(selected);
    }

    public String path() {
      return file.path();
    }
  }

  /// Starts a proposal by taking a checkpoint of the site as it is now.
  ///
  /// @param designCells the path of the design cells file `ae/scene/designCells` just gave,
  ///   relative to the site, or empty when the site has no retained compile to ask
  /// @throws IllegalStateException if a proposal is already open
  /// @throws IOException if the checkpoint cannot be taken or the state cannot be written
  public synchronized Checkpoint start(Optional<String> designCells) throws IOException {

    if (open) throw new IllegalStateException("A proposal is already open.");
    var taken = store.create(designCells);
    manualCheckpoint = false;
    decisions.clear();
    open = true;
    undoable = false;
    prior = Prior.NONE;
    acceptedSolve = List.of();
    namedSource = null;
    saveState();
    return taken;
  }

  /// The extension's draft is provisional until its guarded transaction publishes changes. A
  /// refused draft must leave the previous acceptance or manual checkpoint available.
  public synchronized Checkpoint startNamed(Optional<String> designCells, NamedSource source)
      throws IOException {
    return startTentative(designCells, Objects.requireNonNull(source));
  }

  /// Starts an agent turn, keeping the preceding accept history until the new proposal is used. A
  /// turn with no design file changes can end with [#discardUnchanged] instead of a restore.
  public synchronized Checkpoint startAgentTurn(Optional<String> designCells) throws IOException {
    return startTentative(designCells, null);
  }

  private Checkpoint startTentative(Optional<String> designCells, @Nullable NamedSource source)
      throws IOException {
    if (open) throw new IllegalStateException("A proposal is already open.");
    var retained = new Prior(currentId(), undoable, namedSource);
    var taken = store.createTentative(designCells);
    prior = retained;
    namedSource = source;
    decisions.clear();
    open = true;
    undoable = false;
    try {
      writeState(decisions);
    } catch (IOException | RuntimeException failed) {
      try {
        store.discardTentative();
      } catch (IOException cleanup) {
        failed.addSuppressed(cleanup);
      }
      open = false;
      undoable = prior.undoable();
      namedSource = prior.source();
      prior = Prior.NONE;
      throw failed;
    } finally {
      publishView();
    }
    return taken;
  }

  /// The kits Review cannot show and Undo leaves as they are, for the files as they are now.
  public synchronized List<LeftAlone> leftAlone() throws IOException {
    requireOpen();
    return reopenedAcceptance != null ? List.of() : store.compare().leftAlone();
  }

  /// Whether tracked files differ on disk, or the checkpoint holds a kit that cannot be put back.
  /// Uses the same checkpoint comparison as review and reject, without reading text diffs or
  /// requesting today's design cells.
  public synchronized boolean hasChanges() throws IOException {
    requireOpen();
    if (reopenedAcceptance != null) return true;
    var compared = store.compare();
    return !compared.changes().isEmpty() || !compared.unrestored().isEmpty();
  }

  /// The kits the checkpoint holds that are not back on the site and keep the review open, so that
  /// the checkpoint with its bytes stays until each is back or the builder accepts the files as
  /// they are.
  public synchronized List<LeftAlone> unrestored() throws IOException {
    requireOpen();
    return reopenedAcceptance == null
        ? store.compare().unrestored()
        : unaccounted(Map.of(), leftByUndo(reopenedAcceptance.files()));
  }

  /// The kits the review's checkpoint holds that the disk does not account for. This is the one
  /// answer for every way of closing a review short of Keep, asked after any restore and from the
  /// disk rather than from what the restore planned.
  ///
  /// @param answered the decisions that still stand: a removal one of them kept needs no file
  /// @param asHeld the kits whose file must also have the bytes the checkpoint holds
  private List<LeftAlone> unaccounted(Map<String, Decision> answered, Predicate<String> asHeld)
      throws IOException {
    return store.unaccounted(keptRemovals(answered), asHeld);
  }

  private static Set<String> keptRemovals(Map<String, Decision> answered) {
    var removed = new HashSet<String>();
    answered.forEach((path, decision) -> {
      if (decision.kept() && decision.kind() == FileChange.Kind.DELETED) removed.add(path);
    });
    return removed;
  }

  private boolean accounted(Map<String, Decision> answered, Predicate<String> asHeld) {
    try {
      return unaccounted(answered, asHeld).isEmpty();
    } catch (IOException unreadable) {
      // Keeping a checkpoint that is not needed costs only its space.
      return false;
    }
  }

  /// A kit the undone Keep left alone has to hold the checkpoint's bytes again. The others were put
  /// back by it, and what became of them since is the builder's doing.
  private static Predicate<String> leftByUndo(Replay held) {
    var left = held.leftAlone().stream().map(LeftAlone::path).collect(Collectors.toSet());
    return left::contains;
  }

  /// Closes an unused agent proposal and deletes only its checkpoint storage. It never restores
  /// files, and refuses a changed proposal so a completed turn cannot silently lose its review.
  public synchronized void discardUnchanged() throws IOException {
    if (!discardIfUnchanged())
      throw new IllegalStateException("The proposal has changes to review.");
  }

  /// Closes the exact agent review offered for an explicit close. Rechecks the saved files even if
  /// the publication did not change while the worker was waiting. Leaves the site's files
  /// untouched.
  ///
  /// @throws StaleReview if the review or its saved files changed
  /// @throws IOException if the files cannot be checked or the checkpoint cannot be discarded
  public synchronized void discardUnchanged(@Nullable ProposalView shown) throws IOException {
    requireActiveAgentReview(shown);
    if (decisions.values().stream().anyMatch(Decision::kept))
      throw new StaleReview("This review still has kept changes. Review the saved files again.");
    if (!discardIfUnchanged())
      throw new StaleReview("The saved files changed. Review the changes before closing.");
  }

  private boolean discardIfUnchanged() throws IOException {
    var checkpoint = requireOpen();
    if (hasChanges()) return false;
    discardTentative(checkpoint);
    return true;
  }

  private void requireActiveAgentReview(@Nullable ProposalView shown) throws StaleReview {
    // A stopped restore is a report. The store still refuses a replayable journal at commit.
    if (view != shown || !isTentativeAgentReview() || reopenedAcceptance != null)
      throw new StaleReview("This agent review changed. Open Review again.");
  }

  /// Once any draft bytes remain on disk, the checkpoint is the active review. An old callback can
  /// no longer discard it, even if the extension unloads.
  public synchronized void publishDraft(long expected) throws IOException {
    requireDraft(expected);
    store.keepTentative();
    prior = Prior.NONE;
    acceptedSolve = List.of();
    manualCheckpoint = false;
    saveState();
  }

  /// Used only after an extension transaction reports no outstanding writes. A concurrent edit to
  /// the site can still differ from this checkpoint. It belongs to its writer and stays on disk.
  public synchronized void abandonDraft(long expected) throws IOException {
    discardTentative(requireDraft(expected));
  }

  private Checkpoint requireDraft(long expected) {
    var checkpoint = requireOpen();
    if (!store.isTentative() || namedSource == null || checkpoint.id() != expected)
      throw new IllegalStateException("The extension draft is no longer current.");
    return checkpoint;
  }

  private void discardTentative(Checkpoint checkpoint) throws IOException {
    try {
      store.discardTentative();
    } finally {
      // A cleanup failure can happen after the store has already committed the preceding history.
      if (store.current().map(Checkpoint::id).orElse(0L) != checkpoint.id()) {
        open = false;
        undoable = prior.undoable() && store.previous().isPresent();
        namedSource = prior.source();
        prior = Prior.NONE;
        saveState();
      }
    }
  }

  /// What differs now from the checkpoint of the open proposal. Use [#compare] when the caller also
  /// needs to settle decisions superseded by the files it reads.
  ///
  /// @param now today's design cells, or empty when they are not known
  /// @param note what to say about the design changes: why there are none when `now` is empty, or a
  ///   caution about the cells they are made from, or the empty string
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be read
  public Review review(Optional<DesignCellsFile> now, String note) throws IOException {
    return compare(now, note).review();
  }

  /// Review evidence and the ledger entries a comparison found to be obsolete.
  public record Comparison(Review review, DecisionInvalidations invalidations) {}

  /// Reads the current comparison with the inputs of [#review]. A caller that owns a site write can
  /// commit the returned invalidations with [#applyInvalidations].
  public synchronized Comparison compare(Optional<DesignCellsFile> now, String note)
      throws IOException {
    var checkpoint = requireOpen();
    var files = new ArrayList<Review.FileDiff>();
    var after = new CellEvidence(now, Optional.empty());
    Map<String, String> inputs;
    List<LeftAlone> left;
    List<LeftAlone> unrestored = List.of();
    Set<String> unnamed = Set.of();
    if (reopenedAcceptance == null) {
      var compared = store.compare();
      inputs = compared.referencedData();
      left = compared.leftAlone();
      unrestored = compared.unrestored();
      unnamed = compared.unnamedKits();
      for (var change : compared.changes()) files.add(diff(checkpoint, change));
    } else {
      var accepted = reopenedAcceptance.files();
      inputs = accepted.referencedData();
      left = leftByKeep(accepted);
      unrestored = unrestored();
      for (var change : accepted.changes())
        files.add(diff(checkpoint, change, accepted.after().directory().resolve("files")));
      after = savedCells(accepted.after(), "The cells file saved with these changes");
    }
    var invalidations =
        new DecisionInvalidations(
            checkpoint.id(),
            isTentativeAgentReview() ? compareDecisions(checkpoint, files) : Map.of());
    var before = savedCells(checkpoint, "The checkpoint’s cells file");
    var design = after.cells().map(cells -> DesignChanges.compare(before.cells(), cells));
    var review =
        new Review(
                checkpoint.id(),
                checkpoint.created(),
                new Review.ComparedFiles(files, inputs, left, unnamed, unrestored),
                design,
                note,
                before.cells(),
                after.cells(),
                annotations.read().stream()
                    .filter(annotation ->
                        annotation.proposal().orElse(checkpoint.id()) == checkpoint.id())
                    .toList())
            .withUnread(before.unread(), after.unread());
    return new Comparison(review, invalidations);
  }

  /// The files Keep would leave as they are. An accepted kit with nothing at its path is not one of
  /// them, since Keep writes it, which a held review an earlier version saved may still list.
  private List<LeftAlone> leftByKeep(Replay accepted) throws IOException {
    var left = new ArrayList<LeftAlone>();
    for (var file : accepted.leftAlone())
      if (!accepted.after().contains(file.path()) || !store.free(file.path())) left.add(file);
    return left;
  }

  private record CellEvidence(Optional<DesignCellsFile> cells, Optional<Review.Unread> unread) {}

  /// Geometry is optional evidence. An invalid copy must not hide the file changes or substitute a
  /// live check for what was saved. File and restore errors still propagate to the caller.
  private static CellEvidence savedCells(Checkpoint checkpoint, String file) {
    try {
      return new CellEvidence(checkpoint.designCells(), Optional.empty());
    } catch (IOException failure) {
      String reason =
          file
              + (failure instanceof MalformedReply
                  ? " isn’t in a form Studio can read."
                  : " is missing or unreadable.")
              + " Review the file changes.";
      return new CellEvidence(
          Optional.empty(), Optional.of(new Review.Unread(reason, failure.toString())));
    }
  }

  private Map<String, Decision> compareDecisions(Checkpoint checkpoint, List<Review.FileDiff> files)
      throws IOException {
    var changed = new HashMap<String, Review.FileDiff>();
    for (var file : files) changed.put(file.path(), file);
    var invalidated = new LinkedHashMap<String, Decision>();
    for (var entry : decisions.entrySet()) {
      var path = entry.getKey();
      var decision = entry.getValue();
      var live = changed.get(path);
      if (decision.kept()) {
        if (live == null || !live.digest().equals(decision.digest()))
          invalidated.put(path, decision);
      } else if (live != null) invalidated.put(path, decision);
      else files.add(archivedDiff(checkpoint, path, decision));
    }
    files.sort(Comparator.comparing(Review.FileDiff::path));
    return invalidated;
  }

  private Review.FileDiff archivedDiff(Checkpoint checkpoint, String path, Decision decision)
      throws IOException {
    var archive = store.savedVersions(decision.saved());
    if (!archive.resolve(path).normalize().startsWith(archive))
      throw new IOException("Invalid saved file path.");
    return diff(checkpoint, new FileChange(path, decision.kind(), store.dataLike(path)), archive);
  }

  /// Persists only the obsolete decisions that still belong to the compared proposal. A failed
  /// state write leaves the in-memory ledger available for a retry.
  public synchronized void applyInvalidations(DecisionInvalidations invalidations)
      throws IOException {
    if (invalidations.isEmpty() || !isTentativeAgentReview()) return;
    var remaining = invalidations.remaining(currentId(), decisions);
    if (remaining.size() == decisions.size()) return;
    replaceDecisions(remaining);
    publishView();
  }

  /// Applies a comparison's invalidations only while its original proposal view is current. The
  /// returned publication can be shown with that comparison.
  public synchronized Optional<ProposalView> applyInvalidations(
      ProposalView compared, DecisionInvalidations invalidations) throws IOException {
    if (view != compared) return Optional.empty();
    applyInvalidations(invalidations);
    return Optional.of(view());
  }

  private Review.FileDiff diff(Checkpoint checkpoint, FileChange change) throws IOException {
    return diff(checkpoint, change, site);
  }

  private Review.FileDiff diff(Checkpoint checkpoint, FileChange change, Path from)
      throws IOException {
    var path = change.path();
    @Nullable String before = null;
    @Nullable String after = null;
    String digest = "deleted";
    boolean text = true;
    boolean lost = false;
    if (change.kind() != FileChange.Kind.ADDED) {
      try {
        before = decode(WorldFiles.readAllBytes(checkpoint.stored(path)));
      } catch (NoSuchFileException gone) {
        // The other files still have to be shown, or nothing in the window can end the review.
        lost = true;
      }
      text = before != null;
    }
    if (change.kind() != FileChange.Kind.DELETED) {
      var bytes = WorldFiles.readAllBytes(from.resolve(path));
      digest = digest(bytes);
      after = decode(bytes);
      text &= after != null;
    }
    // A side that is not text leaves the other with nothing to be compared with.
    if (!text) {
      before = null;
      after = null;
    }
    return new Review.FileDiff(
        path,
        change.kind(),
        change.data(),
        text,
        before,
        after,
        digest,
        lost,
        store.requiresWholeCheckpoint(path));
  }

  static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /// Compare the exact bytes shown to the builder, including a missing file. Never widen a bulk
  /// decision to files that arrived after the confirmation opened.
  public synchronized Restoration decide(List<Review.FileDiff> expected, boolean keep, boolean all)
      throws IOException {
    if (keep) {
      var shown =
          new Review.ComparedFiles(
              List.of(), Map.of(), store.compare().leftAlone(), Set.of(), List.of());
      keepReviewedFiles(currentId(), shown, expected, all);
      return new Restoration(List.of(), List.of());
    }
    return undoFiles(requireOpen(), expected, all).restoration();
  }

  /// Restores the selected files only while the checkpoint and their saved bytes still match the
  /// comparison approved by the reviewer.
  public synchronized BackedUpRestore undoReviewedFiles(
      Review reviewed, List<Review.FileDiff> selected, boolean all) throws IOException {
    requireReviewedFiles(reviewed, selected);
    return undoFiles(requireReviewCheckpoint(reviewed.checkpoint()), selected, all);
  }

  private BackedUpRestore undoFiles(
      Checkpoint checkpoint, List<Review.FileDiff> expected, boolean all) throws IOException {
    boolean last = checkReviewSelection(expected, all);
    var scope = Review.restorationFor(expected);
    try {
      long backup = restoreFileDecisions(expected, scope, last);
      if (last) closeAfterFileDecisions(checkpoint);
      return new BackedUpRestore(scope, backup);
    } finally {
      publishView();
    }
  }

  /// A final file decision can advance the checkpoint only over the selected versions and the
  /// versions already kept. An undone file still shown from the archive stays at its baseline.
  public synchronized void keepReviewedFiles(
      Review reviewed, List<Review.FileDiff> selected, boolean all) throws IOException {
    requireReviewedFiles(reviewed, selected);
    keepReviewedFiles(reviewed.checkpoint(), reviewed.compared(), selected, all);
  }

  private static void requireReviewedFiles(Review reviewed, List<Review.FileDiff> selected)
      throws StaleReview {
    if (!reviewed.files().containsAll(selected))
      throw new StaleReview("The selected files are missing from this comparison.");
  }

  /// Removes one partial Keep from the ledger. The caller retains the returned token only for the
  /// current agent review. The checkpoint and the reviewed files are untouched.
  public synchronized RedoKeep undoKeep(ProposalView shown, FileDiff file) throws IOException {
    // Only a Redo answers without a token.
    return Objects.requireNonNull(prepareUndoKeep(shown, file).replaceDecision());
  }

  /// Prepares to remove one Keep. The saved files are verified when the change commits.
  public synchronized KeepChange prepareUndoKeep(ProposalView shown, FileDiff file)
      throws StaleReview {
    requireKeepReview(shown, file);
    var kept = decisions.get(file.path());
    if (kept == null
        || !kept.kept()
        || kept.kind() != file.kind()
        || !kept.digest().equals(file.digest())) throw keepChanged(file);
    return new KeepChange(shown, file, kept, false);
  }

  /// Reinstates the saved Keep only while a separate file still needs review. Keeping the final
  /// file must go through normal acceptance, which validates and advances the checkpoint.
  public synchronized void redoKeep(RedoKeep redo) throws IOException {
    prepareRedoKeep(redo).replaceDecision();
  }

  /// Prepares to reinstate a Keep from the exact ledger that issued it.
  public synchronized KeepChange prepareRedoKeep(RedoKeep redo) throws StaleReview {
    requireKeepReview(redo.afterUndo, redo.file);
    if (decisions.containsKey(redo.file.path())) throw keepChanged(redo.file);
    return new KeepChange(redo.afterUndo, redo.file, redo.kept, true);
  }

  @FunctionalInterface
  public interface KeepApproval {
    /// Reserves the reviewed editor revisions through final validation and replacement, or throws
    /// if they changed.
    void reserve() throws IOException;
  }

  /// A pending metadata-only change to a single file's decision. Callers that coordinate with an
  /// editor serialize this commit with its saves and reserve the editor revision before reading
  /// disk.
  public final class KeepChange {
    private final ProposalView shown;
    private final FileDiff file;
    private final Decision kept;
    private final boolean redo;

    private KeepChange(ProposalView shown, FileDiff file, Decision kept, boolean redo) {
      this.shown = shown;
      this.file = file;
      this.kept = kept;
      this.redo = redo;
    }

    /// Returns the new Redo token after Undo, or null after Redo. Approval may consult the editor
    /// on another thread, so the proposal monitor must be free during that handoff.
    public @Nullable RedoKeep commit(KeepApproval approval) throws IOException {
      approval.reserve();
      return replaceDecision();
    }

    private @Nullable RedoKeep replaceDecision() throws IOException {
      synchronized (Proposal.this) {
        requireKeepReview(shown, file);
        // Approval can yield to the editor while either the reviewed bytes or the other changes
        // disappear. Read both here, under the same proposal lock as the ledger replacement.
        var live = requireKeepVersion(file);
        if (redo && live.stream().noneMatch(change -> needsOtherDecision(change, file)))
          throw new StaleReview(
              "Only " + file.path() + " needs review. Use Keep to finish Review.");
        var recorded = new LinkedHashMap<>(decisions);
        if (redo) recorded.put(file.path(), kept);
        else recorded.remove(file.path());
        replaceDecisions(recorded);
        publishView();
        return redo ? null : new RedoKeep(view(), file, kept);
      }
    }
  }

  private boolean needsOtherDecision(FileChange change, FileDiff file) {
    return !change.path().equals(file.path()) && !decisions.containsKey(change.path());
  }

  private void requireKeepReview(ProposalView shown, FileDiff file) throws StaleReview {
    if (view != shown || !isTentativeAgentReview() || reopenedAcceptance != null)
      throw new StaleReview("The review changed. Review " + file.path() + " again.");
  }

  private List<FileChange> requireKeepVersion(FileDiff file) throws IOException {
    var live = store.changes();
    if (live.stream().anyMatch(change -> store.requiresWholeCheckpoint(change.path())))
      throw new StaleReview("Review the extension store with the whole checkpoint.");
    if (live.stream()
            .noneMatch(change -> change.path().equals(file.path()) && change.kind() == file.kind())
        || !savedDigest(site, file.path()).equals(file.digest())) throw keepChanged(file);
    // Invalidation is a separate refresh write. Both directions commit exactly one ledger entry.
    return live;
  }

  private static StaleReview keepChanged(FileDiff file) {
    return new StaleReview(
        file.path() + " changed since this review. Review the saved file again.");
  }

  private void keepReviewedFiles(
      long reviewedCheckpoint,
      Review.ComparedFiles shown,
      List<Review.FileDiff> selected,
      boolean all)
      throws IOException {
    var checkpoint = requireReviewCheckpoint(reviewedCheckpoint);
    // Preserve approved digests before the live comparison retires decisions for changed files.
    var priorDecisions = Map.copyOf(decisions);
    boolean last = checkReviewSelection(selected, all);
    if (!last) {
      rememberFileDecisions(selected, true, 0);
      publishView();
      return;
    }
    var expected = new LinkedHashMap<>(checkpoint.digests());
    expected.putAll(shown.referencedData());
    priorDecisions.forEach((path, decision) -> {
      if (decision.kept()) applyReviewedDigest(expected, path, decision.kind(), decision.digest());
    });
    for (var file : selected)
      applyReviewedDigest(expected, file.path(), file.kind(), file.digest());
    acceptReviewed(checkpoint, expected, shown.leftAlone(), Optional.empty());
  }

  private boolean checkReviewSelection(List<Review.FileDiff> expected, boolean all)
      throws IOException {
    if (!isTentativeAgentReview() || expected.isEmpty())
      throw new IllegalStateException("No agent file selected.");
    var compared = compare(Optional.empty(), "");
    if (compared.review().files().stream().anyMatch(Review.FileDiff::requiresWholeCheckpoint))
      throw new IOException("Review the extension store with the whole checkpoint.");
    applyInvalidations(compared.invalidations());
    var live =
        compared.review().files().stream()
            .filter(file -> !decisions.containsKey(file.path()))
            .toList();
    if (!live.containsAll(expected) || (all && live.size() != expected.size()))
      throw new StaleReview("The proposed files changed. Refresh the review and decide again.");
    return expected.size() == live.size();
  }

  private long archiveReviewedFiles(List<Review.FileDiff> expected, Restoration scope)
      throws IOException {
    long saved = store.saveProposed(scope);
    var savedFiles = store.savedVersions(saved);
    // An external editor can change either the bytes we copied or the bytes still on disk.
    // Both must agree with what the reviewer saw before the restore can run.
    for (var file : expected) {
      String actual = savedDigest(site, file.path());
      String archived = savedDigest(savedFiles, file.path());
      if (!actual.equals(file.digest()) || !archived.equals(file.digest()))
        throw new IOException("The file changed before restore: " + file.path());
    }
    return saved;
  }

  /// The digest of the file at `path` under `root`, or "deleted". A file the disk finds under
  /// another name is not that file.
  static String savedDigest(Path root, String path) throws IOException {
    var file = root.resolve(path);
    // A folder there, or a file in place of one of its folders, is no version of the file either.
    return !WorldFiles.isRegularFile(file) || !SiteFiles.spelled(root, path)
        ? "deleted"
        : digest(WorldFiles.readAllBytes(file));
  }

  private void rememberFileDecisions(List<Review.FileDiff> expected, boolean keep, long saved)
      throws IOException {
    var recorded = new LinkedHashMap<>(decisions);
    for (var file : expected)
      recorded.put(file.path(), new Decision(keep, file.digest(), file.kind(), saved));
    replaceDecisions(recorded);
  }

  private void replaceDecisions(Map<String, Decision> recorded) throws IOException {
    writeState(recorded);
    decisions.clear();
    decisions.putAll(recorded);
  }

  /// @return the number of the saved copy of the files before they were restored
  private long restoreFileDecisions(List<Review.FileDiff> expected, Restoration scope, boolean last)
      throws IOException {
    long saved = archiveReviewedFiles(expected, scope);
    var digests = new LinkedHashMap<String, String>();
    for (var file : expected)
      digests.put(
          file.path(),
          file.kind() == FileChange.Kind.DELETED ? CheckpointStore.MISSING_FILE : file.digest());
    // A restart can reconcile the intended decisions against the completed paths in the journal.
    var before = new LinkedHashMap<>(decisions);
    rememberFileDecisions(expected, false, saved);
    try {
      store.restoreReviewed(scope, last, digests, saved);
      return saved;
    } catch (RestoreConflict conflict) {
      try {
        reconcileFileDecisions(conflict);
      } catch (IOException failed) {
        conflict.addSuppressed(failed);
      }
      throw conflict;
    } catch (IOException refused) {
      // A file that is still as it was reviewed was not undone, so no decision stands for it.
      if (!store.restorePending() && unchanged(expected)) replaceDecisions(before);
      throw refused;
    }
  }

  private boolean unchanged(List<Review.FileDiff> expected) throws IOException {
    for (var file : expected)
      if (!savedDigest(site, file.path()).equals(file.digest())) return false;
    return true;
  }

  private void reconcileFileDecisions(RestoreConflict conflict) throws IOException {
    if (conflict.backup().isEmpty()) return;
    long saved = conflict.backup().getAsLong();
    var completed = new HashSet<>(conflict.completed().written());
    completed.addAll(conflict.completed().deleted());
    boolean removed =
        decisions
            .entrySet()
            .removeIf(
                entry -> entry.getValue().saved() == saved && !completed.contains(entry.getKey()));
    if (removed) writeState(decisions);
  }

  private void closeAfterFileDecisions(Checkpoint checkpoint) throws IOException {
    if (!accounted(decisions, path -> false)) return;
    respelled = spellings(keptRemovals(decisions));
    manualCheckpoint = false;
    store.keepRejected();
    open = false;
    undoable = false;
    prior = Prior.NONE;
    writeState(decisions);
    annotations.removeProposal(checkpoint.id());
  }

  private static @Nullable String decode(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException notText) {
      return null;
    }
  }

  /// Accepts the changes: takes a checkpoint of the site as it is and makes it current, keeping the
  /// old one for [#undoAccept], and closes the proposal. No site file changes.
  ///
  /// @param designCells as for [#start]
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if the checkpoint cannot be taken or the state cannot be written
  public synchronized Checkpoint accept(Optional<String> designCells) throws IOException {
    var checkpoint = requireOpen();
    if (reopenedAcceptance != null) {
      var held = reopenedAcceptance;
      replayAcceptance(held, true);
      return held.files().after();
    }
    boolean agent = isTentativeAgentReview();
    var taken = store.accept(designCells);
    finishAcceptance(checkpoint, agent);
    return taken;
  }

  private void finishAcceptance(Checkpoint checkpoint, boolean agent) throws IOException {
    acceptedAgent = agent;
    if (agent) namedSource = null;
    open = false;
    manualCheckpoint = false;
    undoable = true;
    prior = Prior.NONE;
    acceptedSolve = List.of();
    try {
      writeState(decisions);
      annotations.removeProposal(checkpoint.id());
    } finally {
      publishView();
    }
  }

  /// Applies the published file comparison to its checkpoint to get the only snapshot Accept may
  /// keep. Files already restored by a partial undo stay at their baseline.
  public synchronized Acceptance acceptForHistory(Review reviewed, Optional<String> designCells)
      throws IOException {
    var checkpoint = requireReviewCheckpoint(reviewed.checkpoint());
    var expected = new LinkedHashMap<>(checkpoint.digests());
    expected.putAll(reviewed.compared().referencedData());
    for (var file : reviewed.files()) {
      var decision = decisions.get(file.path());
      if (decision == null || decision.kept() || !decision.digest().equals(file.digest()))
        applyReviewedDigest(expected, file.path(), file.kind(), file.digest());
    }
    var source = namedSource;
    acceptReviewed(checkpoint, expected, reviewed.compared().leftAlone(), designCells);
    return new Acceptance(store.retainAcceptance(List.of()), List.of(), source, acceptedAgent);
  }

  /// Finishes a review whose only saved changes have already been kept. The ledger must still match
  /// every row, and the accepted snapshot must contain exactly the approved file versions. Reserve
  /// all kept editor revisions before taking the proposal lock so approval can consult the editor.
  ///
  /// @param shown the settled proposal publication containing the displayed decisions
  /// @param reviewed the file comparison displayed with those decisions
  /// @param approval reserves the kept editor revisions through acceptance
  /// @throws StaleReview if the review, its decisions or the saved files changed
  /// @throws IOException if the editor approval fails or the accepted checkpoint cannot be saved
  public Acceptance finishKeptReview(ProposalView shown, Review reviewed, KeepApproval approval)
      throws IOException {
    approval.reserve();
    synchronized (this) {
      requireActiveAgentReview(shown);
      var files = reviewed.files();
      if (files.size() != decisions.size()
          || files.stream().map(FileDiff::path).distinct().count() != decisions.size()
          || decisions.values().stream().noneMatch(Decision::kept)
          || !files.stream().allMatch(this::matchesFileDecision))
        throw new StaleReview("The saved file decisions changed. Review the files again.");
      return acceptForHistory(reviewed, Optional.empty());
    }
  }

  private boolean matchesFileDecision(FileDiff file) {
    var decision = decisions.get(file.path());
    return decision != null
        && decision.digest().equals(file.digest())
        && decision.kind() == file.kind();
  }

  private Checkpoint requireReviewCheckpoint(long reviewed) throws StaleReview {
    if (!open || reopenedAcceptance != null || currentId() != reviewed)
      throw new StaleReview("The checkpoint for this comparison changed.");
    return requireOpen();
  }

  private static void applyReviewedDigest(
      Map<String, String> expected, String path, FileChange.Kind kind, String digest) {
    if (kind == FileChange.Kind.DELETED) expected.remove(path);
    else expected.put(path, digest);
  }

  private void acceptReviewed(
      Checkpoint checkpoint,
      Map<String, String> expected,
      List<LeftAlone> shownAsLeft,
      Optional<String> designCells)
      throws IOException {
    boolean agent = isTentativeAgentReview();
    store.acceptReviewed(checkpoint.id(), expected, shownAsLeft, designCells);
    finishAcceptance(checkpoint, agent);
  }

  public synchronized Acceptance keepAcceptedProposal() {
    return new Acceptance(store.retainAcceptance(List.of()), List.of(), namedSource, acceptedAgent);
  }

  public synchronized Acceptance keepAcceptedSolve() {
    if (!canUndoSolve()) throw new IllegalStateException("There is no accepted solve.");
    return new Acceptance(store.retainAcceptance(acceptedSolve), acceptedSolve, null, false);
  }

  /// Lets a new editor window adopt the held Review as an already undone history step.
  public synchronized Optional<Acceptance> keepReopenedAcceptance() {
    if (reopenedAcceptance == null) return Optional.empty();
    store.pinHeldReview(reopenedAcceptance.files());
    return Optional.of(reopenedAcceptance);
  }

  public synchronized void releaseAcceptance(Acceptance decision) {
    store.releaseAcceptance(decision.files());
  }

  public boolean reviewingAcceptance(Acceptance decision) {
    return view().held() == decision;
  }

  /// The ordinary decision returns to Review on undo. Neither solve direction uses the old staged
  /// job; it uses the exact accepted checkpoint under the same site-wide solver lock.
  public synchronized Restoration replayAcceptance(Acceptance decision, boolean redo)
      throws IOException {
    return replayAcceptance(decision, redo, null);
  }

  public synchronized void checkAcceptanceDiscard(
      Acceptance decision, CheckpointStore.@Nullable Discard discard) throws IOException {
    if (open) throw new IOException("Finish the open proposal before undoing the acceptance.");
    store.checkDiscard(decision.files(), discard);
  }

  public synchronized Restoration replayAcceptance(
      Acceptance decision, boolean redo, @Nullable Discard discard) throws IOException {
    return replayAcceptance(
        decision,
        redo,
        null,
        () ->
            decision.solve()
                ? store.replayDecision(decision.files(), redo, discard)
                : store.replayReview(decision.files(), redo, discard));
  }

  /// Editor history can continue a pending acceptance after reconciling the visible drafts.
  public synchronized Restoration replayAcceptanceForHistory(
      Acceptance decision, boolean redo, @Nullable Discard discard, @Nullable PendingReplay retry)
      throws IOException {
    var kind = decision.solve() ? ReplayKind.CHECKPOINT : ReplayKind.REVIEW;
    return replayAcceptance(
        decision,
        redo,
        retry,
        () -> store.replayHistory(decision.files(), redo, discard, kind, retry));
  }

  @FunctionalInterface
  private interface ReplayFiles {
    Restoration restore() throws IOException;
  }

  private Restoration replayAcceptance(
      Acceptance decision, boolean redo, @Nullable PendingReplay retry, ReplayFiles files)
      throws IOException {
    if (open && (!redo || reopenedAcceptance != decision))
      throw new IOException("Finish the open proposal before replaying the acceptance.");
    if (!decision.solve() && redo && !open)
      throw new IOException("This acceptance is no longer open for review.");
    try {
      var restored = replayFiles(decision, redo, retry, files);
      if (redo && !decision.solve()) respelled = spellings(Set.of());
      open = !decision.solve() && !redo;
      reopenedAcceptance = open ? decision : null;
      namedSource = decision.source();
      acceptedAgent = decision.agent();
      acceptedSolve = redo ? decision.solveFiles() : List.of();
      undoable = redo;
      prior = Prior.NONE;
      manualCheckpoint = decision.solve();
      decisions.clear();
      return restored;
    } finally {
      publishView();
    }
  }

  private Restoration replayFiles(
      Acceptance decision, boolean redo, @Nullable PendingReplay retry, ReplayFiles files)
      throws IOException {
    if (!decision.solve()) {
      // The original attempt saved the source before it issued the journal.
      if (retry == null && !redo && store.heldReview().isEmpty()) saveReplaySource(decision, false);
      return files.restore();
    }
    var result = new AtomicReference<Restoration>();
    solverAcceptance()
        .withRecoveredLock(
            this::checkpointRolledBack,
            () -> {
              if (retry == null) saveReplaySource(decision, redo);
              result.set(files.restore());
            });
    return result.get();
  }

  private void saveReplaySource(Acceptance decision, boolean redo) throws IOException {
    var from = redo ? decision.files().before() : decision.files().after();
    if (store.current().filter(from::equals).isEmpty())
      throw new IOException("The checkpoint changed. This acceptance cannot be replayed.");
    ProposalState.forReplay(decision).write(state);
  }

  /// Goes back to the checkpoint before the last accept, and opens the proposal again: the changes
  /// the accept took in show again as changes since the checkpoint. No site file changes.
  ///
  /// @throws IllegalStateException if there is no accept to undo, or a proposal is open
  /// @throws IOException if the state cannot be written
  public synchronized Checkpoint undoAccept() throws IOException {
    if (!undoable || open) throw new IllegalStateException("There is no accept to undo.");
    var back = store.undoAccept();
    open = true;
    undoable = false;
    prior = Prior.NONE;
    acceptedSolve = List.of();
    saveState();
    return back;
  }

  /// What a reject would write and delete now, for the confirmation that comes before it.
  ///
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be read
  public synchronized CheckpointStore.Recovery pendingReject() throws IOException {
    var checkpoint = requireOpen();
    if (reopenedAcceptance != null)
      return new CheckpointStore.Recovery(
          checkpoint, new Restoration(List.of(), List.of()), Map.of(), List.of());
    return store.pendingRestore();
  }

  /// Rejects the changes: puts the checkpoint's files back, deletes covered files created since,
  /// and closes the proposal, unless a kit the checkpoint holds is not back as it was (see
  /// [#unrestored]). The restore writes its record first, so a crash partway is finished when the
  /// site is opened again.
  ///
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be written or deleted
  public synchronized BackedUpRestore reject() throws IOException {
    return reject(pendingReject());
  }

  /// Rejects only the bytes and checkpoint shown in the confirmation.
  public synchronized BackedUpRestore reject(CheckpointStore.Recovery confirmed)
      throws IOException {
    var checkpoint = requireOpen();
    if (reopenedAcceptance != null) return rejectReopened();
    try {
      var done = store.reject(confirmed);
      if (!accounted(Map.of(), path -> true)) {
        writeState(decisions);
        return done;
      }
      store.keepRejected();
      respelled = spellings(Set.of());
      closeUndone(checkpoint);
      return done;
    } finally {
      publishView();
    }
  }

  private void closeUndone(Checkpoint checkpoint) throws IOException {
    open = false;
    manualCheckpoint = false;
    undoable = false;
    prior = Prior.NONE;
    acceptedSolve = List.of();
    namedSource = null;
    writeState(decisions);
    annotations.removeProposal(checkpoint.id());
  }

  /// What closing a held review by way of copies did.
  ///
  /// @param copies the kits copied into the site, and those no copy could be made of
  /// @param accepted the accept that closed the review, which undoing brings back
  public record ClosedByCopies(SavedKits copies, Acceptance accepted) {}

  /// Ends a review that is held for a kit, whatever holds it. Saves a copy of each kit that only
  /// Studio's store would hold, then accepts the files as they are, as Keep does, so that undoing
  /// that accept brings the review back with every file of its checkpoint. No file the site has is
  /// written over or removed.
  ///
  /// @param designCells as for [#start]
  /// @throws StaleReview if no kit holds the review any more
  /// @throws IOException if a copy cannot be written or the files cannot be accepted, which leaves
  ///   the review open and no copy behind
  public synchronized ClosedByCopies saveCopiesAndClose(Optional<String> designCells)
      throws IOException {
    var checkpoint = requireOpen();
    if (unrestored().isEmpty())
      throw new StaleReview("No kit holds this review open now. Review the files again.");
    var held = reopenedAcceptance;
    boolean agent = held == null ? isTentativeAgentReview() : held.agent();
    var removed = keptRemovals(decisions);
    var spelled = spellings(removed);
    var record = held == null ? recordOf(decisions) : ProposalState.forReplay(held);
    SavedKits copies;
    try {
      copies =
          store.closeWithCopies(
              removed, designCells, next -> record.closingAt(next, agent).write(state));
    } catch (IOException | RuntimeException failed) {
      try {
        record.write(state);
      } catch (IOException unwritten) {
        // The mark names a checkpoint that was never published, so it closes nothing.
        failed.addSuppressed(unwritten);
      }
      throw failed;
    }
    reopenedAcceptance = null;
    respelled = spelled;
    finishAcceptance(checkpoint, agent);
    return new ClosedByCopies(copies, keepAcceptedProposal());
  }

  /// The kits the site has only under another spelling of their name, each with that spelling, as
  /// of the step that last closed a review.
  public Map<String, String> closedRespelled() {
    return respelled;
  }

  private Map<String, String> spellings(Set<String> removed) {
    try {
      return store.respelled(removed);
    } catch (IOException unreadable) {
      // Only the closing message goes without it.
      return Map.of();
    }
  }

  /// The kits that the last Undo changes of a held review closed it without, since no copy of
  /// theirs could be read.
  public List<String> closedWithout() {
    return closedWithout;
  }

  private void closeHeld() throws IOException {
    reopenedAcceptance = null;
    open = false;
    namedSource = null;
    saveState();
  }

  /// Undo changes on a held review puts back the kits that are missing, and closes it once every
  /// kit is accounted for or has no copy left to put back, which waiting would not change. It
  /// writes over nothing, so no copy is saved first.
  private BackedUpRestore rejectReopened() throws IOException {
    try {
      var done = store.putBackMissingKits();
      // The caller has seen that there is a held review.
      var held = Objects.requireNonNull(reopenedAcceptance);
      var missing = unaccounted(Map.of(), leftByUndo(held.files()));
      if (missing.stream().allMatch(LeftAlone::lost)) {
        closedWithout = missing.stream().map(LeftAlone::path).toList();
        respelled = spellings(Set.of());
        store.dropHeldReview();
        closeHeld();
      }
      return new BackedUpRestore(done, 0);
    } finally {
      publishView();
    }
  }

  /// Sends the proposal back: keeps the comments in the annotations file, hands them to the agent,
  /// and leaves the proposal open against the same checkpoint. This is the one method the agent's
  /// side of a send back is called through.
  ///
  /// @return the comments as kept, with their ids
  /// @throws IllegalStateException if no proposal is open
  /// @throws IllegalArgumentException if there is no comment, or one has no text
  /// @throws IOException if the annotations file cannot be written
  public synchronized List<Annotation> sendBack(List<Comment> comments) throws IOException {
    var checkpoint = requireOpen();
    if (comments.isEmpty()) throw new IllegalArgumentException("A send back needs a comment.");
    for (var comment : comments)
      if (comment.text().isBlank())
        throw new IllegalArgumentException("A comment needs some text.");
    var kept = new ArrayList<Annotation>();
    for (var comment : comments)
      kept.add(
          annotations.append(
              checkpoint.id(),
              comment.element(),
              comment.file(),
              comment.line(),
              comment.text().strip()));
    handoff.handOff(checkpoint.id(), List.copyOf(kept));
    return List.copyOf(kept);
  }

  private Checkpoint requireOpen() {
    if (!open) throw new IllegalStateException("No proposal is open.");
    return store.current().orElseThrow();
  }

  private Optional<AcceptanceKind> undoableAcceptanceKind(Optional<AcceptedSolve> solve) {
    if (open || !undoable) return Optional.empty();
    if (solve.isPresent())
      return Optional.of(solve.get().survey() ? AcceptanceKind.SURVEY : AcceptanceKind.SOLVE);
    return store.acceptedFilesChanged()
        ? Optional.of(AcceptanceKind.review(acceptedAgent, namedSource))
        : Optional.empty();
  }

  private void publishView() {
    var fileDecisions = new LinkedHashMap<String, FileDecision>();
    decisions.forEach((path, decision) ->
        fileDecisions.put(path, decision.kept() ? FileDecision.KEPT : FileDecision.UNDONE));
    var solve = acceptedSolveReceipt();
    view =
        new ProposalView(
            open ? store.current() : Optional.empty(),
            isTentativeAgentReview(),
            open ? reopenedAcceptance : null,
            manualCheckpoint && !open,
            undoable,
            open ? Optional.ofNullable(namedSource) : Optional.empty(),
            solve,
            undoableAcceptanceKind(solve),
            fileDecisions,
            store.nextNumber(),
            restoreReport());
  }

  private Optional<RestoreConflict> restoreReport() {
    var report = store.interruptedRestore();
    if (!isTentativeAgentReview()) return report;
    long checkpoint = currentId();
    // Review restores save a backup from the same sequence after taking their checkpoint.
    // Every later agent checkpoint follows that backup, even after reopening the site.
    return report.filter(stopped ->
        stopped
            .applied()
            .map(restore -> restore.source().id() == checkpoint)
            .orElseGet(() -> stopped.backup().orElse(0) > checkpoint));
  }

  /// Most transitions follow a committed checkpoint change. Even when its metadata write fails, the
  /// existing proposal still has to report the checkpoint the store has moved to.
  private void saveState() throws IOException {
    try {
      writeState(decisions);
    } finally {
      publishView();
    }
  }

  private void writeState(Map<String, Decision> toSave) throws IOException {
    store.requireWritable();
    recordOf(toSave).write(state);
  }

  private ProposalState recordOf(Map<String, Decision> toSave) {
    return new ProposalState(
        currentId(),
        open,
        undoable,
        manualCheckpoint,
        acceptedAgent,
        namedSource,
        acceptedSolve,
        store.isTentative() ? prior : Prior.NONE,
        toSave,
        0,
        null);
  }
}
