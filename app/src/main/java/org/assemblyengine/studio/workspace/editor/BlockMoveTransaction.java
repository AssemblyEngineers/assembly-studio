package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.EditorPanel.EditBuffer;
import org.assemblyengine.studio.workspace.editor.EditorPanel.MoveOffer;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SaveOutcome;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// One Move block, from reading the two files to the last save. It ends by calling `done` once,
/// except after the editor closes, when it drops its result.
///
/// The move reads without locking tabs. Once the inputs are checked, the two tabs stay read-only
/// while the block is added to the destination. The destination tab then takes typing again, and
/// the source tab stays read-only until the block is taken out of it. Each save writes only the
/// revision the move's edit produced, so typing after it stays unsaved.
///
/// The destination reaches disk before the source loses the block, so whichever save fails, one
/// file on disk still holds it. Saving the source first could leave the block's only copy in an
/// unsaved destination tab. This order at worst leaves the block in both files, which the builder
/// is told about and a second move finishes, since a move into a file that already holds the block
/// only takes it out of the source. Because the disk always holds the block, nothing about a
/// stopped move has to outlive Studio: after a restart the engine still reports the block in the
/// source, and moving it again is the safe next step.
final class BlockMoveTransaction {
  /// What every move in one editor works through.
  ///
  /// @param demo whether the site is a recorded one, whose files are never changed
  record Owners(
      Path root,
      boolean demo,
      LanguageServer lsp,
      EditorFileQueue queue,
      EditorFileOperations fileOperations,
      OpenFiles files,
      DiskActivity disk,
      WorkspaceEditing editing,
      DesignHistory history,
      EditorGate gate,
      TabBuffers buffers) {}

  private final Owners owners;
  private final EditorGate gate;
  private final Path root;
  private final LanguageServer lsp;
  private final MoveOffer offer;
  private final BlockMove.Destination destination;
  private final Supplier<@Nullable String> unavailable;
  private final Consumer<BlockMove.Outcome> done;

  @SuppressWarnings("NullAway.Init") // prepare sets it before any step that reads it.
  private BlockMove.Plan plan;

  private WorkspaceEditApplier.@Nullable HeaderMove headerMove;

  private @Nullable Tab sourceTab;

  @SuppressWarnings("NullAway.Init") // prepare sets it before any step that reads it.
  private MoveBuffers buffers;

  @SuppressWarnings("NullAway.Init") // prepare sets it before any step that reads it.
  private WorkspaceEditApplier applier;

  private WorkspaceEditApplier.@Nullable Applied addition;

  BlockMoveTransaction(
      Owners owners,
      MoveOffer offer,
      BlockMove.Destination destination,
      Supplier<@Nullable String> unavailable,
      Consumer<BlockMove.Outcome> done) {
    this.owners = owners;
    this.gate = owners.gate();
    this.root = owners.root();
    this.lsp = owners.lsp();
    this.offer = offer;
    this.destination = destination;
    this.unavailable = unavailable;
    this.done = done;
  }

  private record Inputs(
      BlockMove.@Nullable Source source, BlockMove.@Nullable Source destination) {}

  void start() {
    var problem = readiness();
    if (problem != null) {
      decline(problem);
      return;
    }
    var source = openInput(from());
    var target = openInput(to());
    if (source != null && source.version() == null || target != null && target.version() == null) {
      decline("Wait for the design check to finish, then try again.");
      return;
    }
    try {
      owners.queue().read(() -> read(source, target), this::prepare);
    } catch (RuntimeException notStarted) {
      decline("Studio couldn’t start the file operation. Try again.");
    }
  }

  private Path from() {
    return offer.finding().file();
  }

  private Path to() {
    return destination.file();
  }

  private boolean closed() {
    return gate.closing();
  }

  /// Why the editor lets no move start now, or null.
  private @Nullable String moveBlocked() {
    if (owners.demo()) return "A recorded site’s files are not changed.";
    if (gate.closing()) return "This site is closed.";
    if (gate.restoreReason() != null) return gate.restoreReason();
    if (gate.busy() || owners.editing().drawing() || owners.history().replaying())
      return "Wait for the current file operation.";
    return null;
  }

  private @Nullable String readiness() {
    var problem = unavailable.get();
    if (problem != null) return problem;
    problem = moveBlocked();
    if (problem != null) return problem;
    if (from().equals(to())
        || !Objects.equals(offer.existing(), destination.createsFile() ? null : to()))
      return "Choose a different design file.";
    if (destination.createsFile() && owners.files().tab(to()) != null)
      return to() + " is already open. Choose another name.";
    if (!sameApprovedEdits())
      return "The open files changed. Reopen Move block to review the current edits.";
    return null;
  }

  private boolean sameApprovedEdits() {
    return offer.revisions().matchesOpenTabs(owners.files().moveTabs(from(), to()))
        && offer.unsaved().equals(owners.files().unsavedMoveFiles(from(), to()));
  }

  private @Nullable EditBuffer openInput(Path file) {
    var tab = owners.files().tab(file);
    if (tab == null) return null;
    var version = lsp.fileVersions().get(SitePath.slashed(file));
    return new EditBuffer(tab.buffer.liveText(), version == null ? null : version.longValue());
  }

  private Inputs read(@Nullable EditBuffer sourceTab, @Nullable EditBuffer targetTab) {
    var source = readInput(from(), sourceTab);
    if (destination.createsFile()) {
      var path = root.resolve(to());
      return new Inputs(
          source,
          Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
              ? new BlockMove.Source(path.toUri().toString(), null, "", true)
              : null);
    }
    return new Inputs(source, readInput(to(), targetTab));
  }

  private BlockMove.@Nullable Source readInput(Path file, @Nullable EditBuffer open) {
    try {
      var uri = root.resolve(file).toUri().toString();
      return open == null
          ? new BlockMove.Source(uri, null, owners.editing().open(file).text())
          : new BlockMove.Source(uri, open.version(), open.text());
    } catch (IOException | RuntimeException unreadable) {
      return null;
    }
  }

  private void prepare(Inputs inputs) {
    var problem = readiness();
    if (problem == null) problem = inputProblem(inputs);
    if (problem != null) {
      decline(problem);
      return;
    }
    var finding = offer.finding().diagnostic();
    // inputProblem refused a missing file, and a finding whose block it couldn't find.
    var source = Objects.requireNonNull(inputs.source());
    var type = Objects.requireNonNull(BlockMove.blockType(finding));
    var block = Objects.requireNonNull(BlockMove.at(source.text(), finding.line(), type));
    var tabs = owners.files().moveTabs(from(), to());
    if (!tabs.stream().allMatch(gate::canEdit)) {
      decline("Wait for the current file operation.");
      return;
    }
    plan = BlockMove.plan(source, block, Objects.requireNonNull(inputs.destination()));
    if (owners.editing().isWorld())
      headerMove = new WorkspaceEditApplier.HeaderMove(from(), to(), source.version(), block);
    sourceTab = owners.files().tab(from());
    buffers = new MoveBuffers(tabs, offer.revisions());
    applier = owners.editing().applier(buffers::find);
    gate.setBusy(true);
    tabs.forEach(gate::hold);
    // Even when the destination already contains the block, its tab may still need a save.
    submit(this::addOnWorker, this::added, new WorkspaceEditApplier.Refused(NOT_STARTED));
  }

  private static final String NOT_STARTED = "The file operation couldn’t start. Try again.";

  /// @param notStarted the result to go on with when the queue refuses the work, so each half
  ///   reports what the files hold at that point
  private <T> void submit(Supplier<T> work, Consumer<T> next, T notStarted) {
    try {
      owners.queue().submit(work, next);
    } catch (RuntimeException refused) {
      next.accept(notStarted);
    }
  }

  private @Nullable String inputProblem(Inputs inputs) {
    if (inputs.source() == null) return "Studio couldn’t read " + from() + ".";
    if (inputs.destination() == null)
      return destination.createsFile()
          ? to() + " already exists. Choose another name."
          : "Studio couldn’t read " + to() + ".";
    var finding = offer.finding();
    return BlockMove.refusal(
        finding.stale(lsp), lsp.diagnostics(), finding.diagnostic(), inputs.source().text());
  }

  private WorkspaceEditApplier.@Nullable Outcome addOnWorker() {
    try {
      var problem =
          EditorPanel.onEventThread(() -> {
            if (closed()) return "This site is closed.";
            var blocked = unavailable.get();
            if (blocked != null) return blocked;
            if (!sameApprovedEdits()) return "The open files changed before the move.";
            var finding = offer.finding();
            return finding.stale(lsp) || !lsp.diagnostics().contains(finding.diagnostic())
                ? "The finding changed before the move. Wait for the check to finish, then try again."
                : null;
          });
      if (problem != null) return new WorkspaceEditApplier.Refused(problem);
      var move = headerMove;
      if (move != null) {
        var refused = applier.preflightHeaderMove(move);
        if (refused != null) return refused;
      }
      var edit = plan.addition();
      return edit == null ? null : applier.apply(edit);
    } catch (RuntimeException failure) {
      return new WorkspaceEditApplier.Refused("Studio couldn’t apply the design edit.");
    }
  }

  /// The first half: the block is in the destination, which is saved before the source changes.
  private void added(WorkspaceEditApplier.@Nullable Outcome outcome) {
    if (closed()) {
      buffers.release();
      return;
    }
    if (outcome instanceof WorkspaceEditApplier.Refused no) {
      buffers.release();
      owners.disk().recheck();
      done.accept(
          new BlockMove.Outcome.Declined("Studio couldn’t move the block. " + no.message()));
      return;
    }
    addition = (WorkspaceEditApplier.Applied) outcome;
    // The block is in both files until the source changes, a design that never existed: the
    // engine hears of this half with the second, or when the move stops partway.
    if (addition != null) owners.disk().writtenNotYetReported(addition.diskWrites());
    var target = buffers.unlock(to());
    gate.setBusy(false);
    if (target == null || !target.needsSave) {
      remove();
      return;
    }
    owners.fileOperations().saveApproved(List.of(target.saveTarget(null)), this::destinationSaved);
  }

  private void destinationSaved(SaveOutcome saved) {
    if (closed()) {
      buffers.release();
      return;
    }
    if (saved.result() == StudioDocument.SaveResult.SAVED) remove();
    else stop(false, partial().destinationNotSaved(saveStop(saved)));
  }

  /// The second half. The source changes only while the destination on disk holds the block.
  private void remove() {
    gate.setBusy(true);
    submit(
        this::removeOnWorker,
        this::removed,
        new Removal(new WorkspaceEditApplier.Refused(NOT_STARTED), false));
  }

  /// What the worker found when it went to take the block out of the source.
  ///
  /// @param edit the source edit's outcome, or null when it was not tried
  /// @param destinationLost whether the destination on disk no longer held the block
  private record Removal(WorkspaceEditApplier.@Nullable Outcome edit, boolean destinationLost) {}

  private Removal removeOnWorker() {
    try {
      var problem =
          EditorPanel.onEventThread(() -> {
            if (closed()) return "This site is closed.";
            return owners.files().tab(from()) == sourceTab
                    && (sourceTab == null || offer.revisions().includes(sourceTab))
                ? null
                : "The source changed.";
          });
      if (problem != null) return new Removal(new WorkspaceEditApplier.Refused(problem), false);
      if (!destinationHoldsBlock()) return new Removal(null, true);
      var move = headerMove;
      var outcome = move == null ? applier.apply(plan.removal()) : applier.removeMovedBlock(move);
      return new Removal(outcome, false);
    } catch (RuntimeException failure) {
      return new Removal(
          new WorkspaceEditApplier.Refused("Studio couldn’t apply the design edit."), false);
    }
  }

  private boolean destinationHoldsBlock() {
    try {
      return BlockMove.holds(owners.editing().open(to()).text(), plan.moved());
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }

  private void removed(Removal removal) {
    if (closed()) {
      buffers.release();
      return;
    }
    if (removal.destinationLost() || removal.edit() instanceof WorkspaceEditApplier.Refused) {
      owners.disk().recheck();
      var partial = partial();
      stop(true, removal.destinationLost() ? partial.destinationLost() : partial.sourceKept());
      return;
    }
    // Only a lost destination leaves the source edit untried.
    var removed = (WorkspaceEditApplier.Applied) Objects.requireNonNull(removal.edit());
    var edit = addition == null ? removed : addition.followedBy(removed);
    owners.disk().writtenNotYetReported(removed.diskWrites());
    owners.disk().reportToEngine(edit.diskWrites());
    DesignHistory.Step step;
    List<MoveBuffer> saves;
    try {
      step = owners.editing().remember(title(), edit);
    } finally {
      saves = buffers.release();
    }
    var source =
        saves.stream()
            .filter(buffer -> buffer.tab == sourceTab && buffer.needsSave)
            .map(buffer -> buffer.saveTarget(this::sourceHold))
            .toList();
    owners.fileOperations().saveApproved(source, saved -> sourceSaved(step, saved));
  }

  private @Nullable String sourceHold() {
    return destinationHoldsBlock() ? null : to() + " no longer has the block.";
  }

  private void sourceSaved(DesignHistory.Step step, SaveOutcome saved) {
    if (closed()) return;
    if (saved.result() == StudioDocument.SaveResult.SAVED) {
      owners.history().savedWith(step);
      done.accept(new BlockMove.Outcome.Saved());
    } else
      done.accept(new BlockMove.Outcome.MovedNotSaved(partial().sourceNotSaved(saveStop(saved))));
  }

  /// Ends a move that left the source as it was. Undo takes any copy out of the destination.
  ///
  /// @param copySaved whether the destination on disk got the copy
  private void stop(boolean copySaved, String message) {
    // The move ends with the copy wherever the first half left it, which is now the design.
    if (addition != null) owners.disk().reportToEngine(addition.diskWrites());
    DesignHistory.@Nullable Step step = null;
    try {
      if (addition != null) step = owners.editing().remember(title(), addition);
    } finally {
      buffers.release();
    }
    if (step != null && copySaved) owners.history().savedWith(step);
    done.accept(new BlockMove.Outcome.MovedNotSaved(message));
  }

  private String title() {
    return "Move block to " + to();
  }

  private BlockMove.Partial partial() {
    return new BlockMove.Partial(from(), to());
  }

  private static BlockMove.SaveStop saveStop(SaveOutcome saved) {
    return switch (saved.completion()) {
      case NEWER_EDITS -> new BlockMove.SaveStop.TabChanged();
      // A move saves no kit's painting, so it only ever sees the first.
      case NOT_STARTED, NOT_PAINTED -> new BlockMove.SaveStop.NotStarted();
      case HELD -> new BlockMove.SaveStop.DestinationLost();
      case COMPLETE ->
          saved.result() == StudioDocument.SaveResult.CONFLICT
              ? new BlockMove.SaveStop.ChangedOnDisk()
              : new BlockMove.SaveStop.Failed(
                  saved.error() == null ? null : saved.error().getMessage());
    };
  }

  private void decline(String problem) {
    done.accept(new BlockMove.Outcome.Declined("Studio didn’t move the block. " + problem));
  }

  /// The move's own edits and their rollback use the approved tab identities. History replay
  /// resolves the live buffers again, since the builder may close and reopen the files later.
  private final class MoveBuffers {
    private @Nullable List<MoveBuffer> active;

    MoveBuffers(List<Tab> tabs, TabRevisions approved) {
      active = tabs.stream().map(tab -> new MoveBuffer(tab, approved)).toList();
    }

    Optional<WorkspaceEditApplier.OpenBuffer> find(Path file) {
      return EditorPanel.onEventThread(() -> {
        if (active == null) return owners.editing().openBuffer(file);
        if (gate.closed())
          throw new IllegalStateException("The editor was closed during the move.");
        for (var buffer : active)
          if (buffer.file().equals(file))
            return Optional.<WorkspaceEditApplier.OpenBuffer>of(buffer);
        return owners.editing().openBuffer(file);
      });
    }

    /// Lets the builder type in one file's tab again while the move goes on, and gives its buffer.
    @Nullable MoveBuffer unlock(Path file) {
      // The buffers are held until they are released, once.
      for (var buffer : Objects.requireNonNull(active)) {
        if (!buffer.file().equals(file)) continue;
        unlock(buffer.tab);
        return buffer;
      }
      return null;
    }

    List<MoveBuffer> release() {
      var released = Objects.requireNonNull(active);
      active = null;
      gate.setBusy(false);
      for (var buffer : released) unlock(buffer.tab);
      return released;
    }

    /// Gives a tab the move made read-only back to the builder, unless it closed, the editor closed
    /// or a format holds the site.
    private void unlock(Tab tab) {
      if (owners.files().contains(tab)) gate.release(tab);
    }
  }

  /// One of the move's two tabs, writable only at the revision the move approved or wrote.
  private final class MoveBuffer implements WorkspaceEditApplier.OpenBuffer {
    private final Tab tab;
    private final WorkspaceEditApplier.OpenBuffer live;
    private final TabRevisions approved;
    private @Nullable TabRevisions written;
    private boolean needsSave;

    MoveBuffer(Tab tab, TabRevisions approved) {
      this.tab = tab;
      this.live = owners.buffers().heldBy(tab, this::writable);
      this.approved = approved;
      needsSave = tab.buffer.dirty();
    }

    Path file() {
      return tab.editor.file();
    }

    @Override
    public @Nullable String text() {
      return live.text();
    }

    @Override
    public OptionalLong version() {
      return live.version();
    }

    @Override
    public WorkspaceEditApplier.DiskCheck checkDisk() {
      return live.checkDisk();
    }

    @Override
    public boolean editable() {
      return live.editable();
    }

    private boolean writable() {
      return !gate.closed() && owners.files().contains(tab) && approvedToSave();
    }

    @Override
    public boolean replace(String expected, String text) {
      return replace(expected, text, null);
    }

    @Override
    public boolean replace(String expected, String text, @Nullable List<TextPatch.Change> patch) {
      return EditorPanel.onEventThread(() -> {
        if (!(patch == null ? live.replace(expected, text) : live.replace(expected, text, patch)))
          return false;
        // Capture inside the replacement's event, before any later typing can enter a save.
        if (text.equals(tab.buffer.liveText())) {
          written = TabRevisions.capture(List.of(tab));
          needsSave = tab.buffer.dirty();
        }
        return true;
      });
    }

    /// A tab the move edited saves the text the edit left. Typing after it stays unsaved.
    private boolean approvedToSave() {
      return (written == null ? approved : written).includes(tab);
    }

    /// @param hold a reason not to write, asked on the worker just before the write, or null
    EditorFileOperations.SaveTarget saveTarget(@Nullable Supplier<@Nullable String> hold) {
      return hold == null
          ? new EditorFileOperations.SaveTarget(tab, this::approvedToSave)
          : new EditorFileOperations.SaveTarget(tab, this::approvedToSave, hold);
    }
  }
}
