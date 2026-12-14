package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;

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
/// opened again. A restore that a crash cut short is finished when the site is opened, and that
/// closes the proposal, since the restore was a reject.
///
/// This class touches the site's checkpointed files only through [CheckpointStore#restore], and the
/// annotations file only through [Annotations]. It never runs an `ae` command and never touches a
/// world. Calls block on disk: make them off the event dispatch thread. Methods are serialized, so
/// two calls never interleave.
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
  private final CheckpointStore store;
  private final Path state;
  private boolean staleReview;
  private boolean open;
  private boolean undoable;
  private boolean priorUndoable;
  private List<String> acceptedSolve = List.of();
  private NamedSource namedSource;
  private Acceptance reopenedAcceptance;

  /// The exact local checkpoint decision retained by the editor's shared history.
  ///
  /// @param agent whether the changes came from an agent turn, so a reopened review is the agent's
  public record Acceptance(
      CheckpointStore.Replay files, List<String> solveFiles, NamedSource source, boolean agent) {
    public Acceptance {
      solveFiles = List.copyOf(solveFiles);
    }

    public boolean solve() {
      return !solveFiles.isEmpty();
    }
  }

  private record Decision(boolean kept, String digest, FileChange.Kind kind, long saved) {}

  private final Map<String, Decision> decisions = new LinkedHashMap<>();
  private boolean manualCheckpoint;
  // Whether the last accept took in an agent turn, which a Command Z that reopens it must say.
  private boolean acceptedAgent;
  private AgentHandoff handoff = AgentHandoff.NONE;

  private Proposal(Path site, CheckpointStore store) {
    this.site = site;
    this.store = store;
    this.state = store.directory().resolve(STATE);
  }

  /// Opens the proposal of `site`, with the checkpoints under `root`. A restore that a crash cut
  /// short is finished first, and the proposal it belonged to is closed.
  ///
  /// @param root the folder that holds every site's checkpoints, such as
  ///   [org.assemblyengine.studio.settings.StudioPreferences#checkpointsDirectory]
  /// @throws IOException if the store or the state cannot be read
  public static Proposal open(Path root, Path site) throws IOException {
    new SolverAcceptance(site)
        .recover(before -> {
          var store = CheckpointStore.open(root, site);
          var recovered = new Proposal(store.site(), store);
          recovered.load();
          recovered.checkpointRolledBack(before);
        });
    var proposal = new Proposal(site.toRealPath(), CheckpointStore.open(root, site));
    proposal.load();
    return proposal;
  }

  /// Identifies this host and its before checkpoint in the shared solver journal. A rollback must
  /// not discard another host's checkpoint or a later acceptance's history.
  private String solveCheckpointId(Checkpoint checkpoint) {
    return StoreDisk.hash(
        (store.directory().toAbsolutePath().normalize() + ":" + checkpoint.id())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  public synchronized String checkpointBeforeSolve() throws IOException {
    saveCheckpoint(Optional.empty());
    return solveCheckpointId(store.current().orElseThrow());
  }

  public synchronized void checkpointRolledBack(String before) throws IOException {
    if (store.previous().map(this::solveCheckpointId).filter(before::equals).isEmpty()) return;
    store.undoAccept();
    acceptedSolve = List.of();
    manualCheckpoint = true;
    undoable = false;
    write();
  }

  public synchronized void checkpointAcceptedSolve(SolverOffer offer) throws IOException {
    checkpointAcceptedSolve(List.of(offer));
  }

  /// Records the checkpoint after one acceptance, of one solve or of a whole review set, so one
  /// undo restores every file it replaced. The first path is the first solved file.
  public synchronized void checkpointAcceptedSolve(List<SolverOffer> offers) throws IOException {
    store.accept(Optional.empty());
    var paths = new java.util.LinkedHashSet<String>();
    for (var offer : offers) {
      paths.add(offer.solved().to().toString());
      offer.companions().forEach(file -> paths.add(file.to().toString()));
    }
    acceptedSolve = List.copyOf(paths);
    manualCheckpoint = true;
    undoable = true;
    write();
  }

  public synchronized boolean canUndoSolve() {
    return canUndoAccept() && !acceptedSolve.isEmpty();
  }

  public record AcceptedSolve(Path file, boolean replaced, Instant time) {
    public String element() {
      String name = file.getFileName().toString();
      return name.substring(0, name.indexOf('.'));
    }
  }

  /// Receipt for the decision that can still be undone, including after reopening the site.
  public synchronized Optional<AcceptedSolve> lastAcceptedSolve() {
    if (!canUndoSolve()) return Optional.empty();
    String file = acceptedSolve.getFirst();
    return Optional.of(
        new AcceptedSolve(
            Path.of(file),
            store.previous().orElseThrow().contains(file),
            store.current().orElseThrow().created()));
  }

  public synchronized void undoSolve() throws IOException {
    if (!canUndoSolve()) throw new IOException("There is no accepted solve to undo.");
    new SolverAcceptance(site)
        .withRecoveredLock(
            this::checkpointRolledBack, () -> store.restorePreviousSolve(acceptedSolve));
    acceptedSolve = List.of();
    undoable = false;
    write();
  }

  public synchronized void setCheckpointStores(List<String> directories) {
    store.setStorePaths(directories);
  }

  /// Whether opening the site closed the earlier review because its files were not the ones the
  /// review was recorded on. It says so once: asking again says no.
  public synchronized boolean closedStaleReview() {
    boolean closed = staleReview;
    staleReview = false;
    return closed;
  }

  private void load() throws IOException {
    if (store.staleRestore()) {
      // A restore the last session left unfinished was begun on other files than these. Nothing
      // remembered is written into this site; the review it belonged to is closed.
      open = false;
      undoable = false;
      priorUndoable = false;
      acceptedSolve = List.of();
      staleReview = true;
      if (store.isTentative()) store.discardTentative();
      if (Files.isRegularFile(state)) write();
      return;
    }
    if (store.recovered().isPresent() && !store.recoveredHistory()) {
      store.keepTentative();
      open = false;
      undoable = false;
      acceptedSolve = List.of();
      if (Files.isRegularFile(state)) write();
      return;
    }
    if (!Files.isRegularFile(state)) {
      if (store.isTentative()) store.discardTentative();
      return;
    }
    var recorded = readState();
    open = recorded.open();
    undoable = recorded.undoable();
    priorUndoable = recorded.priorUndoable();
    acceptedSolve = recorded.acceptedSolve();
    namedSource = recorded.source();
    manualCheckpoint = recorded.manual();
    acceptedAgent = recorded.agent();
    decisions.putAll(recorded.decisions());
    if (!open && store.isTentative()) {
      // Discard restores the preceding checkpoint, which determines whether the saved undo is
      // usable.
      store.discardTentative();
      undoable = recorded.recordedUndo() && store.previous().isPresent();
    }
  }

  private RecordedState readState() throws IOException {
    try {
      return RecordedState.read(
          Json.object(Json.read(state)), store.current(), store.previous().isPresent());
    } catch (RuntimeException unreadable) {
      throw new IOException("The proposal state is unreadable: " + state, unreadable);
    }
  }

  /// Only a state recorded against the current checkpoint can reopen a review or name its solve
  /// artifacts. An ordinary undo can also survive a completed discard of a tentative turn.
  private record RecordedState(
      boolean open,
      boolean recordedUndo,
      boolean undoable,
      boolean priorUndoable,
      List<String> acceptedSolve,
      NamedSource source,
      boolean manual,
      boolean agent,
      Map<String, Decision> decisions) {
    static RecordedState read(
        Map<String, Object> json, Optional<Checkpoint> current, boolean hasPrevious) {
      boolean sameCheckpoint =
          current.isPresent() && Long.valueOf(current.get().id()).equals(json.get("checkpoint"));
      boolean open = Boolean.TRUE.equals(json.get("open")) && sameCheckpoint;
      boolean recordedUndo = Boolean.TRUE.equals(json.get("undo"));
      boolean priorUndoable = Boolean.TRUE.equals(json.get("prior_undo"));
      boolean undoable = (recordedUndo || (!open && priorUndoable)) && hasPrevious;
      var paths =
          sameCheckpoint && (undoable || priorUndoable)
              ? readAcceptedSolve(json.get("accepted_solve"))
              : List.<String>of();
      var source = open || undoable ? readSource(json.get("source")) : null;
      return new RecordedState(
          open,
          recordedUndo,
          undoable,
          priorUndoable,
          paths,
          source,
          Boolean.TRUE.equals(json.get("manual")),
          Boolean.TRUE.equals(json.get("agent")),
          open ? readDecisions(json.get("decisions")) : Map.of());
    }

    private static List<String> readAcceptedSolve(Object value) {
      if (!(value instanceof List<?> paths)) return List.of();
      var accepted = paths.stream().map(String.class::cast).toList();
      if (!accepted.isEmpty() && !SolverOffer.DATA.matcher(accepted.getFirst()).matches())
        throw new IllegalArgumentException("Invalid accepted solve result path");
      return accepted;
    }

    private static NamedSource readSource(Object value) {
      if (value == null) return null;
      var source = Json.object(value);
      return new NamedSource((String) source.get("title"), (String) source.get("extension"));
    }

    private static Map<String, Decision> readDecisions(Object value) {
      if (!(value instanceof Map<?, ?> rows)) return Map.of();
      var result = new LinkedHashMap<String, Decision>();
      for (var entry : rows.entrySet()) {
        var item = Json.object(entry.getValue());
        result.put(
            (String) entry.getKey(),
            new Decision(
                Boolean.TRUE.equals(item.get("kept")),
                (String) item.get("digest"),
                FileChange.Kind.valueOf((String) item.get("kind")),
                (Long) item.get("saved")));
      }
      return result;
    }
  }

  /// The site's real path.
  public Path site() {
    return site;
  }

  /// What the restore a crash cut short did when this proposal was opened, or empty when there was
  /// none. It is the reject that never reported back.
  public Optional<Restoration> recovered() {
    return store.recovered();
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
    return store.recover(seen);
  }

  /// Whether a proposal is open: started, and not accepted or rejected since.
  public synchronized boolean isOpen() {
    return open;
  }

  /// Whether [#undoAccept] has an accept to undo.
  public synchronized boolean canUndoAccept() {
    return undoable;
  }

  /// The checkpoint the open proposal is measured against, or empty when none is open.
  public synchronized Optional<Checkpoint> checkpoint() {
    return open ? store.current() : Optional.empty();
  }

  public synchronized Optional<NamedSource> namedSource() {
    return open && !agentProposal() ? Optional.ofNullable(namedSource) : Optional.empty();
  }

  /// Sets where the comments of a send back go. The default goes nowhere.
  public synchronized void handoff(AgentHandoff next) {
    handoff = Objects.requireNonNull(next);
  }

  public synchronized boolean agentProposal() {
    return open && store.isTentative();
  }

  /// Whether the open review is of an agent's changes: the turn's own proposal, or the same changes
  /// reopened by undoing their accept. The reviewer meets one screen for either.
  public synchronized boolean agentReview() {
    return agentProposal() || open && reopenedAcceptance != null && reopenedAcceptance.agent();
  }

  /// Whether the open review is an accept that was undone: the files are as they were before the
  /// changes, and the changes are held to be kept again or let go. It cannot be decided file by
  /// file.
  public synchronized boolean reopened() {
    return open && reopenedAcceptance != null;
  }

  public synchronized boolean manualCheckpoint() {
    return manualCheckpoint && !open;
  }

  public synchronized void saveCheckpoint(Optional<String> cells) throws IOException {
    if (open) throw new IllegalStateException("Decide the open proposal first.");
    store.create(cells);
    acceptedSolve = List.of();
    manualCheckpoint = true;
    undoable = false;
    priorUndoable = false;
    namedSource = null;
    write();
  }

  public synchronized void compareCheckpoint() throws IOException {
    if (!manualCheckpoint()) throw new IllegalStateException("Save a checkpoint first.");
    open = true;
    manualCheckpoint = false;
    decisions.clear();
    write();
  }

  public synchronized long nextNumber() {
    return store.nextNumber();
  }

  public synchronized Path savedVersions(long id) {
    return store.savedVersions(id);
  }

  public synchronized java.util.Map<String, String> decidedFiles() {
    var labels = new java.util.HashMap<String, String>();
    decisions.forEach((path, d) -> labels.put(path, d.kept() ? "Accepted" : "Rejected"));
    return java.util.Map.copyOf(labels);
  }

  /// Starts a proposal: takes a checkpoint of the site as it is now. The agent calls this too, at
  /// the start of a turn.
  ///
  /// @param designCells the path of the design cells file `ae/scene/designCells` just gave,
  ///   relative to the site, or empty when the site has no retained compile to ask
  /// @throws IllegalStateException if a proposal is already open
  /// @throws IOException if the checkpoint cannot be taken or the state cannot be written
  public synchronized Checkpoint start(Optional<String> designCells) throws IOException {
    return begin(designCells, null);
  }

  public synchronized Checkpoint startNamed(Optional<String> designCells, NamedSource source)
      throws IOException {
    return begin(designCells, Objects.requireNonNull(source));
  }

  private Checkpoint begin(Optional<String> designCells, NamedSource source) throws IOException {
    if (open) throw new IllegalStateException("A proposal is already open.");
    var taken = store.create(designCells);
    manualCheckpoint = false;
    decisions.clear();
    open = true;
    undoable = false;
    priorUndoable = false;
    acceptedSolve = List.of();
    namedSource = source;
    write();
    return taken;
  }

  /// Starts an agent turn, keeping the preceding accept history until the new proposal is used. A
  /// turn with no design file changes can end with [#discardUnchanged] instead of a restore.
  public synchronized Checkpoint startAgentTurn(Optional<String> designCells) throws IOException {
    if (open) throw new IllegalStateException("A proposal is already open.");
    var taken = store.createTentative(designCells);
    decisions.clear();
    priorUndoable = undoable;
    open = true;
    undoable = false;
    try {
      write();
    } catch (IOException | RuntimeException failed) {
      try {
        store.discardTentative();
      } catch (IOException cleanup) {
        failed.addSuppressed(cleanup);
      }
      open = false;
      undoable = priorUndoable;
      throw failed;
    }
    return taken;
  }

  /// Whether tracked files differ on disk. Uses the same checkpoint comparison as review and
  /// reject, without reading text diffs or requesting today's design cells.
  public synchronized boolean hasChanges() throws IOException {
    requireOpen();
    return reopenedAcceptance != null || !store.changes().isEmpty();
  }

  /// Closes an unused agent proposal and deletes only its checkpoint storage. It never restores
  /// files, and refuses a changed proposal so a completed turn cannot silently lose its review.
  public synchronized void discardUnchanged() throws IOException {
    var checkpoint = requireOpen();
    if (hasChanges()) throw new IllegalStateException("The proposal has changes to review.");
    try {
      store.discardTentative();
    } finally {
      // A cleanup failure can happen after the store has already committed the preceding history.
      if (store.current().map(Checkpoint::id).orElse(0L) != checkpoint.id()) {
        open = false;
        undoable = priorUndoable && store.previous().isPresent();
        priorUndoable = false;
        write();
      }
    }
  }

  /// What differs now from the checkpoint of the open proposal.
  ///
  /// @param now today's design cells, or empty when they are not known
  /// @param note what to say about the design changes: why there are none when `now` is empty, or a
  ///   caution about the cells they are made from, or the empty string
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be read
  public synchronized Review review(Optional<DesignCellsFile> now, String note) throws IOException {
    var checkpoint = requireOpen();
    var files = new ArrayList<Review.FileDiff>();
    if (reopenedAcceptance == null) {
      for (var change : store.changes()) files.add(diff(checkpoint, change));
    } else {
      var accepted = reopenedAcceptance.files();
      for (var change : accepted.changes())
        files.add(diff(checkpoint, change, accepted.after().directory().resolve("files")));
      now = accepted.after().designCells();
    }
    if (agentProposal() && reopenedAcceptance == null) {
      int previousDecisions = decisions.size();
      var changed = new java.util.HashMap<String, Review.FileDiff>();
      for (var file : files) changed.put(file.path(), file);
      var iter = decisions.entrySet().iterator();
      while (iter.hasNext()) {
        var entry = iter.next();
        var path = entry.getKey();
        var decision = entry.getValue();
        var live = changed.get(path);
        if (decision.kept()) {
          if (live == null || !live.digest().equals(decision.digest())) iter.remove();
        } else if (live != null) iter.remove();
        else {
          var archive = store.savedVersions(decision.saved());
          if (!archive.resolve(path).normalize().startsWith(archive))
            throw new IOException("Invalid saved file path.");
          files.add(
              diff(
                  checkpoint,
                  new FileChange(path, decision.kind(), path.startsWith("data/")),
                  archive));
        }
      }
      if (decisions.size() != previousDecisions) write();
      files.sort(java.util.Comparator.comparing(Review.FileDiff::path));
    }
    var before = checkpoint.designCells();
    var design = now.map(cells -> DesignChanges.compare(before, cells));
    return new Review(
        checkpoint.id(),
        checkpoint.created(),
        files,
        design,
        note,
        before,
        now,
        Annotations.read(site).stream()
            .filter(annotation -> annotation.proposal().orElse(checkpoint.id()) == checkpoint.id())
            .toList());
  }

  private Review.FileDiff diff(Checkpoint checkpoint, FileChange change) throws IOException {
    return diff(checkpoint, change, site);
  }

  private Review.FileDiff diff(Checkpoint checkpoint, FileChange change, Path from)
      throws IOException {
    var path = change.path();
    String before = null;
    String after = null;
    String digest = "deleted";
    boolean text = true;
    if (change.kind() != FileChange.Kind.ADDED) {
      before = decode(Files.readAllBytes(checkpoint.stored(path)));
      text &= before != null;
    }
    if (change.kind() != FileChange.Kind.DELETED) {
      var bytes = Files.readAllBytes(from.resolve(path));
      digest = digest(bytes);
      after = decode(bytes);
      text &= after != null;
    }
    // A side that is not text leaves the other with nothing to be compared with.
    if (!text) {
      before = null;
      after = null;
    }
    return new Review.FileDiff(path, change.kind(), change.data(), text, before, after, digest);
  }

  static String digest(byte[] bytes) {
    try {
      return java.util.HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /// Compare the exact bytes shown to the builder, including a missing file. Never widen a bulk
  /// decision to files that arrived after the confirmation opened.
  public synchronized Restoration decide(List<Review.FileDiff> expected, boolean keep, boolean all)
      throws IOException {
    if (!agentProposal() || expected.isEmpty())
      throw new IllegalStateException("No agent file selected.");
    var checkpoint = requireOpen();
    boolean last = checkReviewSelection(expected, all);
    var scope = restorationFor(expected);
    long saved = keep ? 0 : archiveReviewedFiles(expected, scope);
    if (last) finishFileDecisions(checkpoint, keep, scope);
    else recordPartialDecision(expected, keep, scope, saved);
    return keep ? new Restoration(List.of(), List.of()) : scope;
  }

  private boolean checkReviewSelection(List<Review.FileDiff> expected, boolean all)
      throws IOException {
    var live =
        review(Optional.empty(), "").files().stream()
            .filter(file -> !decisions.containsKey(file.path()))
            .toList();
    if (!live.containsAll(expected) || (all && live.size() != expected.size()))
      throw new IOException("The proposed files changed. Refresh the review and decide again.");
    return expected.size() == live.size();
  }

  private static Restoration restorationFor(List<Review.FileDiff> files) throws IOException {
    var writes = new ArrayList<String>();
    var deletes = new ArrayList<String>();
    for (var file : files) {
      if (file.path().startsWith(".ae/"))
        throw new IOException("Restore an extension store with the whole checkpoint.");
      (file.kind() == FileChange.Kind.ADDED ? deletes : writes).add(file.path());
    }
    return new Restoration(writes, deletes);
  }

  private long archiveReviewedFiles(List<Review.FileDiff> expected, Restoration scope)
      throws IOException {
    long saved = store.saveProposed(scope);
    var savedFiles = store.savedVersions(saved);
    // An external editor can change either the bytes we copied or the bytes still on disk.
    // Both must agree with what the reviewer saw before the restore can run.
    for (var file : expected) {
      String actual = reviewedDigest(site.resolve(file.path()));
      String archived = reviewedDigest(savedFiles.resolve(file.path()));
      if (!actual.equals(file.digest()) || !archived.equals(file.digest()))
        throw new IOException("The file changed before restore: " + file.path());
    }
    return saved;
  }

  private static String reviewedDigest(Path path) throws IOException {
    return Files.notExists(path) ? "deleted" : digest(Files.readAllBytes(path));
  }

  private void recordPartialDecision(
      List<Review.FileDiff> expected, boolean keep, Restoration scope, long saved)
      throws IOException {
    for (var file : expected)
      decisions.put(file.path(), new Decision(keep, file.digest(), file.kind(), saved));
    // Persist the decision before a partial restore can be interrupted.
    write();
    if (!keep) store.restoreReviewed(scope, false);
  }

  private void finishFileDecisions(Checkpoint checkpoint, boolean keep, Restoration scope)
      throws IOException {
    if (!keep) store.restoreReviewed(scope, true);
    manualCheckpoint = false;
    if (keep) {
      accept(Optional.empty());
      return;
    }
    store.keepTentative();
    open = false;
    undoable = false;
    priorUndoable = false;
    write();
    Annotations.removeProposal(site, checkpoint.id());
  }

  private static String decode(byte[] bytes) {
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
    boolean agent = agentProposal();
    var taken = store.accept(designCells);
    acceptedAgent = agent;
    if (agent) namedSource = null;
    open = false;
    manualCheckpoint = false;
    undoable = true;
    priorUndoable = false;
    acceptedSolve = List.of();
    write();
    Annotations.removeProposal(site, checkpoint.id());
    return taken;
  }

  public synchronized Acceptance acceptForHistory(Optional<String> designCells) throws IOException {
    var source = namedSource;
    accept(designCells);
    return new Acceptance(store.retainAcceptance(List.of()), List.of(), source, acceptedAgent);
  }

  public synchronized Acceptance keepAcceptedProposal() {
    return new Acceptance(store.retainAcceptance(List.of()), List.of(), namedSource, acceptedAgent);
  }

  public synchronized Acceptance keepAcceptedSolve() {
    if (!canUndoSolve()) throw new IllegalStateException("There is no accepted solve.");
    return new Acceptance(store.retainAcceptance(acceptedSolve), acceptedSolve, null, false);
  }

  public synchronized void releaseAcceptance(Acceptance decision) {
    store.releaseAcceptance(decision.files());
  }

  public synchronized boolean reviewingAcceptance(Acceptance decision) {
    return reopenedAcceptance == decision;
  }

  /// The ordinary decision returns to Review on undo. Neither solve direction uses the old staged
  /// job; it uses the exact accepted checkpoint under the same site-wide solver lock.
  public synchronized Restoration replayAcceptance(Acceptance decision, boolean redo)
      throws IOException {
    return replayAcceptance(decision, redo, null);
  }

  public synchronized void checkAcceptanceDiscard(
      Acceptance decision, CheckpointStore.Discard discard) throws IOException {
    if (open) throw new IOException("Finish the open proposal before undoing the acceptance.");
    store.checkDiscard(decision.files(), discard);
  }

  public synchronized Restoration replayAcceptance(
      Acceptance decision, boolean redo, CheckpointStore.Discard discard) throws IOException {
    if (open && (!redo || reopenedAcceptance != decision))
      throw new IOException("Finish the open proposal before replaying the acceptance.");
    Restoration restored;
    if (decision.solve()) {
      var result = new java.util.concurrent.atomic.AtomicReference<Restoration>();
      new SolverAcceptance(site)
          .withRecoveredLock(
              this::checkpointRolledBack,
              () -> result.set(store.replayDecision(decision.files(), redo, discard)));
      restored = result.get();
    } else restored = store.replayDecision(decision.files(), redo, discard);
    open = !decision.solve() && !redo;
    reopenedAcceptance = open ? decision : null;
    namedSource = open ? decision.source() : null;
    acceptedSolve = redo ? decision.solveFiles() : List.of();
    undoable = redo;
    priorUndoable = false;
    manualCheckpoint = decision.solve();
    decisions.clear();
    write();
    return restored;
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
    priorUndoable = false;
    acceptedSolve = List.of();
    write();
    return back;
  }

  /// What a reject would write and delete now, for the confirmation that comes before it.
  ///
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be read
  public synchronized CheckpointStore.Recovery pendingReject() throws IOException {
    requireOpen();
    return store.pendingRestore();
  }

  /// Rejects the changes: puts the checkpoint's files back, deletes covered files created since,
  /// and closes the proposal. The restore writes its record first, so a crash partway is finished
  /// when the site is opened again.
  ///
  /// @throws IllegalStateException if no proposal is open
  /// @throws IOException if a file cannot be written or deleted
  public synchronized Restoration reject() throws IOException {
    return reject(pendingReject());
  }

  /// Rejects only the bytes and checkpoint shown in the confirmation.
  public synchronized Restoration reject(CheckpointStore.Recovery confirmed) throws IOException {
    var checkpoint = requireOpen();
    if (reopenedAcceptance != null) {
      reopenedAcceptance = null;
      open = false;
      namedSource = null;
      write();
      return new Restoration(List.of(), List.of());
    }
    var done = store.reject(confirmed);
    store.keepTentative();
    open = false;
    manualCheckpoint = false;
    undoable = false;
    priorUndoable = false;
    acceptedSolve = List.of();
    namedSource = null;
    write();
    Annotations.removeProposal(site, checkpoint.id());
    return done;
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
          Annotations.append(
              site,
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

  private void write() throws IOException {
    var rows = new java.util.LinkedHashMap<String, Object>();
    if (open)
      decisions.forEach((path, d) ->
          rows.put(
              path,
              java.util.Map.of(
                  "kept",
                  d.kept(),
                  "digest",
                  d.digest(),
                  "kind",
                  d.kind().name(),
                  "saved",
                  d.saved())));
    var text =
        "{\"open\":"
            + open
            + ",\"checkpoint\":"
            + store.current().map(Checkpoint::id).orElse(0L)
            + ",\"undo\":"
            + undoable
            + ",\"prior_undo\":"
            + priorUndoable
            + ",\"accepted_solve\":"
            + Json.encode(acceptedSolve)
            + (namedSource == null
                ? ""
                : ",\"source\":"
                    + Json.encode(
                        java.util.Map.of(
                            "title", namedSource.title(), "extension", namedSource.extension())))
            + ",\"manual\":"
            + manualCheckpoint
            + ",\"agent\":"
            + acceptedAgent
            + ",\"decisions\":"
            + Json.encode(rows)
            + "}\n";
    var folder = state.getParent();
    Files.createDirectories(folder);
    var temporary = Files.createTempFile(folder, STATE, ".tmp");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      Files.move(
          temporary, state, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
