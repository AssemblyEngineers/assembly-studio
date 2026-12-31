package org.assemblyengine.studio.documents;

import static org.assemblyengine.studio.documents.EditTransaction.run;
import static org.assemblyengine.studio.documents.LocalDocumentWrite.confined;
import static org.assemblyengine.studio.documents.LocalDocumentWrite.diskText;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SourceLines;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.documents.EditTransaction.DiskWrites;
import org.assemblyengine.studio.documents.EditTransaction.Write;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;

/// Applies local document changes as one undo step. Solve results use a separate file transaction.
///
/// An open file's text changes in its editor buffer, which is left unsaved as any edit there is. A
/// closed file is written through [StudioDocument]. Everything is checked before anything changes,
/// and a step that fails partway puts back the steps already made.
///
/// An engine text edit targets an existing file outside any locked library. It carries the open
/// buffer's version, or null for a closed file. Host-local [WorkspaceEdit.LocalFile] operations
/// also create and delete complete documents; the Engine wire parser never admits those variants.
/// Run this off the UI thread: open buffers answer on it, while disk work stays on the calling
/// thread.
public final class WorkspaceEditApplier {
  /// The files open in editors, by site-relative path.
  public interface OpenBuffers {
    /// The buffer of an open file, or empty when the file is not open.
    Optional<OpenBuffer> find(Path file);
  }

  /// An open editor buffer. Its methods may be called from any thread.
  public interface OpenBuffer {
    /// The buffer's text now, or null when the file has been closed since.
    @Nullable String text();

    /// The version of the buffer the language service counts, which is the version a workspace edit
    /// names when it is for this buffer.
    OptionalLong version();

    /// Whether the buffer can be edited now, which it cannot while it saves or reloads.
    boolean editable();

    /// Replaces the whole text as one undo step of the editor, only while the buffer still holds
    /// `expected`, and says whether it did.
    boolean replace(String expected, String text);

    /// Uses disjoint changes so positions in the untouched text stay intact.
    default boolean replace(String expected, String text, List<TextPatch.Change> patch) {
      return replace(expected, text);
    }

    /// Compares the buffer with its file just before an edit is planned on it, so an edit never
    /// lands on text the file no longer holds. A buffer without edits follows the file at once.
    /// Disk work stays on the calling thread.
    default DiskCheck checkDisk() {
      return DiskCheck.SAME;
    }
  }

  /// What an open buffer's file held just before an edit.
  public enum DiskCheck {
    /// The file holds what the buffer was loaded from or last saved, or the builder already chose
    /// what to do about a change.
    SAME,
    /// The file changed and the buffer had no edits, so it now shows the file.
    RELOADED,
    /// The file changed under edits the buffer still holds.
    CHANGED
  }

  /// An editor that can retain a removed document for restoration by the same transaction.
  public interface RemovableBuffer extends OpenBuffer {
    /// Removes the tab only if its text still matches; retains its unsaved text and undo history.
    boolean detach(String expected);

    /// Restores the retained tab if no other tab has taken its path.
    boolean restore();

    /// Whether the retained tab is still absent and may safely be restored.
    boolean detached();
  }

  /// What applying an edit came to.
  public sealed interface Outcome permits Applied, Refused {}

  /// The edit was not applied and nothing is changed, or whatever it had changed is put back.
  ///
  /// @param message says what was wrong, and what could not be put back if anything
  ///
  /// @param command an `ae` command that gets past the refusal, which the interface shows and the
  ///   builder runs, or null
  public record Refused(String message, @Nullable String details, @Nullable String command)
      implements Outcome {
    public Refused(String message, @Nullable String details) {
      this(message, details, null);
    }

    public Refused(String message) {
      this(message, null, null);
    }
  }

  /// The outcome of a history replay, with the disk paths changed on success.
  public record Replay(Optional<String> refusal, List<Path> diskWrites) {
    public Replay {
      diskWrites = List.copyOf(diskWrites);
    }

    private static Replay refused(String reason) {
      return new Replay(Optional.of(reason), List.of());
    }

    private static Replay from(EditTransaction.Result result) {
      return new Replay(result.refusal().map(Refused::message), result.diskWrites());
    }
  }

  /// The edit is applied.
  public static final class Applied implements Outcome {
    private final List<Path> files;
    private final List<Step> steps;
    private final List<Path> diskWrites;
    private boolean undone;

    private Applied(List<Path> files, List<Step> steps, List<Path> diskWrites) {
      this.files = List.copyOf(files);
      this.steps = steps;
      this.diskWrites = List.copyOf(diskWrites);
    }

    /// The site-relative paths the edit changed.
    public List<Path> files() {
      return files;
    }

    /// The site-relative paths written, created or removed on disk by the original edit.
    public List<Path> diskWrites() {
      return diskWrites;
    }

    /// Joins edits already applied in order, including successive edits of the same buffer.
    public Applied followedBy(Applied next) {
      var joined = new ArrayList<>(steps);
      joined.addAll(next.steps);
      var paths = joinedPaths(files, next.files);
      var writes = joinedPaths(diskWrites, next.diskWrites);
      if (textOnly() && next.textOnly()) {
        var combined = new LinkedHashMap<Path, TextStep>();
        for (Step step : joined) {
          var text = (TextStep) step;
          var first = combined.putIfAbsent(text.file, text);
          if (first == null) continue;
          if (!first.after.equals(text.before)) return new Applied(paths, joined, writes);
          combined.put(text.file, first.joinedWith(text));
        }
        return new Applied(paths, new ArrayList<>(combined.values()), writes);
      }
      return new Applied(paths, joined, writes);
    }

    private static List<Path> joinedPaths(List<Path> first, List<Path> next) {
      var paths = new LinkedHashSet<>(first);
      paths.addAll(next);
      return List.copyOf(paths);
    }

    /// Reverts every document in the edit. Nothing is reverted when a file has changed since, and a
    /// step that fails partway is put back, as when applying.
    ///
    /// @return empty when the edit is reverted, or why it was not
    public synchronized Optional<String> undo() {
      return undoEdit().refusal();
    }

    private Replay undoEdit() {
      var scope = scopeRefusal();
      if (scope != null) return Replay.refused(scope);
      if (undone) return Replay.refused("The edit has been undone already.");
      var blocked = diskRefusal();
      if (blocked.isPresent()) return Replay.refused(blocked.orElseThrow());
      var checked = new HashSet<Path>();
      for (Step step : steps.reversed()) {
        // Earlier edits of this path have intermediate postconditions. Each guarded revert
        // checks those as it goes, with rollback if any intermediate state doesn't match.
        if (!checked.add(step.file())) continue;
        var blocker = step.revertBlocker();
        if (blocker != null) return Replay.refused(blocker + " The edit was not undone.");
      }
      var result = run(steps.reversed(), false);
      if (result.refusal().isEmpty()) undone = true;
      return Replay.from(result);
    }

    /// Reapplies an undone edit only while every file still matches what undo left behind.
    public synchronized Optional<String> redo() {
      return redoEdit().refusal();
    }

    private Replay redoEdit() {
      var scope = scopeRefusal();
      if (scope != null) return Replay.refused(scope);
      if (!undone) return Replay.refused("Undo the design edit before redoing it.");
      var changedOnDisk = diskRefusal();
      if (changedOnDisk.isPresent()) return Replay.refused(changedOnDisk.orElseThrow());
      var blocker = redoBlocker();
      if (blocker.isPresent()) return Replay.refused(blocker.orElseThrow());
      var result = run(steps, true);
      if (result.refusal().isEmpty()) undone = false;
      return Replay.from(result);
    }

    public synchronized Optional<String> redoBlocker() {
      var checked = new HashSet<Path>();
      for (Step step : steps) {
        if (!checked.add(step.file())) continue;
        if (!step.matchesBefore())
          return Optional.of(step.name() + " changed after undo. The edit was not redone.");
      }
      return Optional.empty();
    }

    /// Only edits of existing text can be replayed across later typing.
    public boolean textOnly() {
      return steps.size() == files.size() && steps.stream().allMatch(TextStep.class::isInstance);
    }

    /// Replays an editor history entry. A file can switch between an open tab and disk between
    /// runs, so the replay reports its own writes.
    public synchronized Replay replay(boolean redo, String title) {
      if (textOnly()) return replayTextEdit(redo, title);
      return redo ? redoEdit() : undoEdit();
    }

    /// Replays a text change across later edits of an open buffer. A closed file still has to match
    /// what Studio last left there, and all files are checked before any is changed.
    public synchronized Optional<String> replayText(boolean redo, String title) {
      return replayTextEdit(redo, title).refusal();
    }

    private Replay replayTextEdit(boolean redo, String title) {
      if (!textOnly()) throw new IllegalStateException("This edit is not a text edit.");
      var scope = scopeRefusal();
      if (scope != null) return Replay.refused(scope);
      if (redo != undone)
        return Replay.refused(
            redo ? "Undo the design edit before redoing it." : "The edit has been undone already.");
      var changedOnDisk = diskRefusal();
      if (changedOnDisk.isPresent()) return Replay.refused(changedOnDisk.orElseThrow());
      var plan = new ArrayList<TextReplay>(steps.size());
      for (var change : redo ? steps : steps.reversed()) {
        var step = (TextStep) change;
        try {
          var replay = step.planReplay(redo);
          if (replay.isEmpty()) return Replay.refused(blockedMessage(redo, title, step.name()));
          plan.add(replay.get());
        } catch (IOException failure) {
          return Replay.refused(
              step.name()
                  + (redo
                      ? " changed after undo. The edit was not redone."
                      : " changed after the edit was applied. The edit was not undone."));
        }
      }
      var result = run(plan, true);
      if (result.refusal().isEmpty()) {
        for (var replay : plan) replay.step().rememberReplay(redo, replay);
        undone = !redo;
      }
      return Replay.from(result);
    }

    /// Undo and redo write the design files as the edit did, so each open file is checked against
    /// its disk first in the same way.
    private @Nullable String scopeRefusal() {
      for (var step : steps) {
        var designs = step.designs();
        if (designs == null) {
          if (NewerWorld.at(step.root())) return NewerWorld.SENTENCE;
        } else {
          try {
            if (step instanceof TextStep text && text.header()) {
              if (!undone && text.closed())
                return "Reopen " + text.name() + " before undoing the move.";
              text.checkTextPath();
            } else designs.checkLocal(step.file());
          } catch (IOException e) {
            return "The world or its design files changed. Reopen the world before replaying the edit.";
          }
        }
      }
      return null;
    }

    private Optional<String> diskRefusal() {
      var checked = new HashSet<Path>();
      for (Step step : steps) {
        if (!checked.add(step.file())) continue;
        var refusal = WorkspaceEditApplier.diskRefusal(step.name(), step.checkDisk());
        if (refusal != null) return Optional.of(refusal);
      }
      return Optional.empty();
    }
  }

  private final Path siteRoot;
  private final @Nullable WorldDesigns designs;
  private final OpenBuffers open;
  private final Set<Path> created;

  /// @param siteRoot the site's directory, which every file of an edit must be in
  public WorkspaceEditApplier(Path siteRoot, OpenBuffers open) {
    this(siteRoot, open, new HashSet<>());
  }

  /// @param created the settings files this site's edits have created, shared by every applier the
  ///   site makes, so an edit that empties one of them can remove it again
  public WorkspaceEditApplier(Path siteRoot, OpenBuffers open, Set<Path> created) {
    this(siteRoot, open, created, null);
  }

  /// Only an inspected session can authorize writes to physical world designs.
  public WorkspaceEditApplier(StudioDocument.WorldSite site, OpenBuffers open, Set<Path> created) {
    this(site.root(), open, created, site.world().isPresent() ? new WorldDesigns(site) : null);
  }

  private WorkspaceEditApplier(
      Path siteRoot, OpenBuffers open, Set<Path> created, @Nullable WorldDesigns designs) {
    this.designs = designs;
    this.siteRoot = siteRoot;
    this.open = open;
    this.created = created;
  }

  /// Checks the whole edit and then applies it. An edit refused by the checks changes nothing.
  public synchronized Outcome apply(WorkspaceEdit edit) {
    return apply(edit, false);
  }

  /// An approved source snapshot and its physical destination. The block scanner alone can select a
  /// removal, so a workspace edit cannot supply arbitrary offsets into a header.
  public record HeaderMove(
      Path source, Path destination, @Nullable Long version, MovedBlock block) {}

  /// Before the destination changes, check the exact source, the entire repaired header and the
  /// current world scope. Repeat these checks after the destination has been saved.
  public synchronized @Nullable Refused preflightHeaderMove(HeaderMove move) {
    try {
      prepareHeaderMove(move);
      return null;
    } catch (IOException | Refusal failure) {
      return new Refused("Studio couldn’t verify the header for this move.", failure.toString());
    }
  }

  private TextStep prepareHeaderMove(HeaderMove move) throws IOException, Refusal {
    var scope = designs;
    if (scope == null) throw new Refusal("Open the world before moving the block.");
    var block = move.block();
    scope.checkMoveHeader(move.source(), block.after());
    scope.check(move.destination());
    var root = realSiteRoot();
    var working = load(root, move.source(), true);
    checkVersion(working, move.version());
    if (!block.before().equals(working.text))
      throw new Refusal("The source changed before the move.");
    return new TextStep(root, move.source(), move.version(), block.before(), block.after(), false);
  }

  public synchronized Outcome removeMovedBlock(HeaderMove move) {
    try {
      var step = prepareHeaderMove(move);
      var saved = Objects.requireNonNull(designs).open(move.destination());
      if (!MovedBlock.holds(saved.text(), move.block().text()))
        return new Refused("The destination no longer holds the block.");
      var result = run(List.of(step), true);
      if (result.refusal().isPresent()) return result.refusal().orElseThrow();
      return new Applied(List.of(move.source()), List.of(step), result.diskWrites());
    } catch (IOException | Refusal failure) {
      return new Refused("Studio couldn’t verify the header for this move.", failure.toString());
    }
  }

  /// The print and tool contracts return a canonical block, not instructions to format the
  /// builder's source. Project its changed values onto the original text before recording history.
  public synchronized Outcome applyPrinted(WorkspaceEdit edit) {
    return apply(edit, true);
  }

  /// Publishes a local proposal to disk as one guarded edit. The editor reconciles open tabs from
  /// the saved files only after all writes succeed.
  public synchronized ReviewDraft saveDraft(WorkspaceEdit edit, BooleanSupplier active) {
    if (designs == null && NewerWorld.at(siteRoot))
      return ReviewDraft.refused(new Refused(NewerWorld.SENTENCE));
    try {
      var root = realSiteRoot();
      var files = new LinkedHashMap<Path, WorkspaceEdit.LocalFile>();
      for (var change : edit.changes()) {
        if (!(change instanceof WorkspaceEdit.LocalFile local))
          throw new Refusal("Only complete local documents can be saved for review.");
        var file = relative(root, local.uri(), true);
        if (files.putIfAbsent(file, local) != null)
          throw new Refusal(name(file) + " is named twice by the edit.");
      }
      checkSet(files.keySet());
      return ReviewDraft.save(root, designs, files, open, active);
    } catch (Refusal refusal) {
      // Every Refusal is made with a message.
      var message = Objects.requireNonNull(refusal.getMessage());
      return ReviewDraft.refused(new Refused(message, refusal.details));
    }
  }

  private Outcome apply(WorkspaceEdit edit, boolean printed) {
    // Said before planning, which would miss the files the conversion took away.
    if (designs == null && NewerWorld.at(siteRoot)) return new Refused(NewerWorld.SENTENCE);
    try {
      var plan = plan(edit, printed);
      var result = run(plan.steps(), true);
      if (result.refusal().isPresent()) return result.refusal().orElseThrow();
      created.addAll(plan.created());
      created.removeAll(plan.removed());
      return new Applied(
          plan.steps().stream().map(Step::file).toList(), plan.steps(), result.diskWrites());
    } catch (Refusal refusal) {
      // Every Refusal is made with a message.
      return new Refused(Objects.requireNonNull(refusal.getMessage()), refusal.details);
    }
  }

  /// "Area 1 was changed after the move; undo that first." The edit's title is a verb and then the
  /// thing it was done to; a title that is not shaped that way names the file instead.
  private static String blockedMessage(boolean redo, String title, String file) {
    int space = title.indexOf(' ');
    String subject = space < 0 ? "" : title.substring(space + 1).strip();
    String done = redo ? " was undone" : "";
    String tail = "; undo that first. Your changes are kept.";
    if (!subject.isEmpty() && Character.isUpperCase(subject.charAt(0)))
      return subject
          + " was changed after the "
          + title.substring(0, space).toLowerCase(Locale.ROOT)
          + done
          + tail;
    return "Text in " + file + " was changed after \"" + title + "\"" + done + tail;
  }

  private static final Pattern EMPTY_SETTINGS =
      Pattern.compile("(?s)\\s*(settings\\s+[^\\s{}]+\\s*\\{\\s*\\}\\s*)+");

  /// Whether a document holds only empty settings blocks, which says nothing a missing file does
  /// not, and keeps no comment of the builder's.
  private static boolean emptySettings(String text) {
    return EMPTY_SETTINGS.matcher(text).matches();
  }

  // The checks

  private static final class Refusal extends Exception {
    private final @Nullable String details;

    Refusal(String message) {
      this(message, null);
    }

    Refusal(String message, @Nullable String details) {
      super(message);
      this.details = details;
    }
  }

  private record Plan(List<Step> steps, List<Path> created, List<Path> removed) {}

  private sealed interface PendingDocument permits Working, PlannedLocal {}

  private record PlannedLocal(LocalStep step, boolean creating) implements PendingDocument {}

  /// One file's text across the edits that name it, taken from where it is open or from disk.
  private static final class Working implements PendingDocument {
    final Path file;
    final @Nullable OpenBuffer buffer;
    final String before;
    String text;
    @Nullable String uri;
    @Nullable Long version;

    Working(Path file, @Nullable OpenBuffer buffer, String before) {
      this.file = file;
      this.buffer = buffer;
      this.before = before;
      this.text = before;
    }
  }

  private Plan plan(WorkspaceEdit edit, boolean printed) throws Refusal {
    var root = realSiteRoot();
    var planner = new EditPlanner(root, printed, localFiles(root, edit, printed));
    for (var change : edit.changes()) planner.collect(change);
    return planner.finish();
  }

  private Path realSiteRoot() throws Refusal {
    try {
      var root = siteRoot.toRealPath();
      if (designs != null && !root.equals(siteRoot))
        throw new IOException("The world folder moved.");
      return root;
    } catch (IOException e) {
      throw new Refusal(
          "Studio couldn’t apply the edit because the site folder is unavailable.", e.toString());
    }
  }

  private Set<Path> localFiles(Path root, WorkspaceEdit edit, boolean printed) throws Refusal {
    var local = new HashSet<Path>();
    var named = new LinkedHashSet<Path>();
    for (var change : edit.changes()) {
      if (change instanceof WorkspaceEdit.LocalFile file) {
        var path = relative(root, file.uri(), !printed);
        if (!local.add(path)) throw new Refusal(name(path) + " is named twice by the edit.");
        named.add(path);
      } else if (designs != null && change instanceof WorkspaceEdit.FileEdit file) {
        named.add(relative(root, file.uri()));
      }
    }
    checkSet(named);
    return local;
  }

  private void checkSet(Collection<Path> files) throws Refusal {
    if (designs == null) return;
    try {
      WorldDesigns.checkSet(files);
    } catch (IOException conflict) {
      throw new Refusal("The edit names conflicting design paths.", conflict.getMessage());
    }
  }

  private final class EditPlanner {
    private final Path root;
    private final boolean printed;
    private final Set<Path> localFiles;
    // Each file contributes at most one step, in the order in which the edit first names it.
    private final Map<Path, PendingDocument> documents = new LinkedHashMap<>();

    EditPlanner(Path root, boolean printed, Set<Path> localFiles) {
      this.root = root;
      this.printed = printed;
      this.localFiles = localFiles;
    }

    void collect(WorkspaceEdit.Change change) throws Refusal {
      switch (change) {
        case WorkspaceEdit.SolvedFile ignored ->
            throw new Refusal("The solve result must be reviewed before its files can be saved.");
        case WorkspaceEdit.SolutionBindings ignored ->
            throw new Refusal("The solution bindings must be reviewed with the full solve result.");
        case WorkspaceEdit.SurveyGuard ignored ->
            throw new Refusal("The full survey must be reviewed before its files can be saved.");
        case WorkspaceEdit.SolveGuard ignored ->
            throw new Refusal(
                "The full solve result must be reviewed before its files can be saved.");
        case WorkspaceEdit.SolverStore ignored ->
            throw new Refusal(
                "The full solve result must be reviewed before its files can be saved.");
        case WorkspaceEdit.DesignFile design ->
            throw new Refusal(
                WorkspaceEdit.refusal(
                    List.of(new WorkspaceEdit.Unsupported("designFile", design.uri()))));
        case WorkspaceEdit.DataFile data ->
            throw new Refusal(
                WorkspaceEdit.refusal(
                    List.of(new WorkspaceEdit.Unsupported("dataFile", data.newUri()))));
        case WorkspaceEdit.LocalFile file -> collectLocal(file);
        case WorkspaceEdit.FileEdit file -> collectText(file);
        case WorkspaceEdit.Unsupported entry ->
            throw new Refusal(WorkspaceEdit.refusal(List.of(entry)));
      }
    }

    private void collectLocal(WorkspaceEdit.LocalFile change) throws Refusal {
      var file = relative(root, change.uri(), true);
      boolean creating = change.expectedText() == null && change.text() != null;
      // An empty settings block can be omitted when its file is absent.
      if (creating
          && (designs == null || !designs.rawData(file))
          && emptySettings(Objects.requireNonNull(change.text()))) return;
      documents.put(file, new PlannedLocal(localStep(root, file, change), creating));
    }

    private void collectText(WorkspaceEdit.FileEdit change) throws Refusal {
      var file = relative(root, change.uri());
      if (localFiles.contains(file)) throw new Refusal("A file has both local and Engine edits.");
      // Preflight reserves all local paths, including those that appear later in the edit.
      var working = (Working) documents.get(file);
      if (working == null) {
        working = load(root, file);
        documents.put(file, working);
      }
      checkVersion(working, change.version());
      working.uri = change.uri();
      working.version = change.version();
      working.text = edited(file, working.text, change.edits(), printed);
    }

    Plan finish() {
      var steps = new ArrayList<Step>();
      var made = new ArrayList<Path>();
      var removed = new ArrayList<Path>();
      for (var document : documents.values()) {
        switch (document) {
          case PlannedLocal local -> {
            steps.add(local.step());
            if (local.creating()) made.add(local.step().file());
          }
          case Working working -> {
            if (working.before.equals(working.text)) continue;
            var removal = emptySettingsRemoval(working);
            if (removal != null) {
              steps.add(removal);
              removed.add(working.file);
            } else {
              steps.add(
                  new TextStep(
                      root, working.file, working.version, working.before, working.text, printed));
            }
          }
        }
      }
      return new Plan(steps, made, removed);
    }

    private @Nullable LocalStep emptySettingsRemoval(Working working) {
      if (!created.contains(working.file) || !emptySettings(working.text)) return null;
      // A removal must be reversible from the same snapshot. If it cannot be prepared safely,
      // leave the file in place and let the guarded text replacement handle the edit.
      try {
        return localStep(
            root,
            working.file,
            new WorkspaceEdit.LocalFile(
                // A text edit, which names the file, put this document in the plan.
                Objects.requireNonNull(working.uri),
                working.version,
                working.before,
                diskText(root.resolve(working.file)),
                null));
      } catch (IOException | Refusal keep) {
        return null;
      }
    }
  }

  private LocalStep localStep(Path root, Path file, WorkspaceEdit.LocalFile change) throws Refusal {
    try {
      var step = new LocalStep(root, file, change);
      step.diskWrite.checkChange(change.expectedText(), change.text());
      var disk = diskText(root.resolve(file));
      if (!Objects.equals(disk, change.diskText()))
        throw new IOException("the saved file changed after the proposal was captured");
      var buffer = open.find(file).orElse(null);
      if (buffer == null) {
        if (change.version() != null || !Objects.equals(disk, change.expectedText()))
          throw new IOException("the original document changed or was closed");
      } else {
        var working = load(root, file);
        checkVersion(working, change.version());
        if (!Objects.equals(working.before, change.expectedText()))
          throw new IOException("the open text changed after the proposal was captured");
        if (change.text() == null && !(buffer instanceof RemovableBuffer))
          throw new IOException("the open document cannot be removed by this editor");
      }
      if (change.expectedText() == null && (buffer != null || disk != null))
        throw new IOException("the document to create already exists");
      step.initiallyOpen = buffer != null;
      return step;
    } catch (IOException e) {
      throw new Refusal("Studio couldn’t prepare the change to " + name(file) + ".", e.toString());
    }
  }

  /// The site-relative path of a `file:` URI, which must be a file inside the site.
  private Path relative(Path root, String uri) throws Refusal {
    return relative(root, uri, false);
  }

  private Path relative(Path root, String uri, boolean local) throws Refusal {
    Path absolute;
    try {
      var parsed = URI.create(uri);
      if (!"file".equals(parsed.getScheme()))
        throw new Refusal("The edit doesn’t point to a design file.", uri);
      var path = Path.of(parsed).toAbsolutePath();
      absolute = path.normalize();
      if (designs != null
          && (!absolute.equals(path)
              || !absolute.equals(Path.of(absolute.toUri()))
              || !parsed.getPath().equals(absolute.toUri().getPath())))
        throw new Refusal("The edit uses an ambiguous world path.", uri);
    } catch (IllegalArgumentException | FileSystemNotFoundException e) {
      throw new Refusal("The edit points to a file Studio couldn’t reach.", uri + "\n" + e);
    }
    var lexical = siteRoot.toAbsolutePath().normalize();
    var base = absolute.startsWith(root) ? root : absolute.startsWith(lexical) ? lexical : null;
    if (base == null || absolute.equals(base))
      throw new Refusal(absolute + " is not inside the site, so the edit was not applied.");
    var relative = base.relativize(absolute);
    if (designs != null) {
      try {
        if (local) designs.checkLocal(relative);
        else designs.check(relative);
      } catch (IOException e) {
        throw new Refusal(
            "Studio couldn’t verify the design " + name(relative) + ".", e.toString());
      }
    } else requireNotInLibrary(root, relative);
    return relative;
  }

  /// Refuses a file under `.ae/libraries/`: a locked library's files are fixed by its fingerprint,
  /// so an edit to one would never plan.
  private void requireNotInLibrary(Path root, Path file) throws Refusal {
    if (file.getNameCount() < 2
        || !file.getName(0).toString().equals(".ae")
        || !file.getName(1).toString().equals("libraries")) return;
    String library = null;
    if (file.getNameCount() > 2) {
      var digest = file.getName(2).toString();
      try {
        // A null here is caught below, as the failure to read the member would be.
        var lock =
            Json.object(
                Objects.requireNonNull(Json.parse(Files.readString(root.resolve("ae.lock")))));
        for (var entry : Json.object(Objects.requireNonNull(lock.get("libraries"))).entrySet())
          if (("sha256:" + digest).equals(entry.getValue())) library = entry.getKey();
      } catch (IOException | RuntimeException e) {
        // A missing or unreadable lock names no library; the folder is still not Studio's to edit.
      }
    }
    throw new Refusal(
        name(file)
            + (library != null
                ? " is in the locked library " + library + ", which is never edited"
                : " is under .ae/libraries, which holds the locked libraries and is never edited")
            + ", so the edit was not applied.");
  }

  private Working load(Path root, Path file) throws Refusal {
    return load(root, file, false);
  }

  private Working load(Path root, Path file, boolean header) throws Refusal {
    var buffer = open.find(file);
    if (buffer.isPresent()) {
      if (!buffer.get().editable())
        throw new Refusal(
            "Studio can’t edit " + name(file) + " while another file operation is in progress.");
      var changedOnDisk = diskRefusal(name(file), buffer.get().checkDisk());
      if (changedOnDisk != null) throw new Refusal(changedOnDisk);
      var text = buffer.get().text();
      if (text == null) throw new Refusal(name(file) + " was closed, so the edit was not applied.");
      return new Working(file, buffer.get(), text);
    }
    try {
      var document =
          designs == null
              ? StudioDocument.openInSite(root, file)
              : header ? designs.openMoveHeader(file) : designs.open(file);
      if (designs == null) requireNotInLibrary(root, root.relativize(document.path()));
      return new Working(file, null, document.text());
    } catch (IOException e) {
      throw new Refusal("Studio couldn’t open " + name(file) + " to apply the edit.", e.toString());
    }
  }

  /// The version a text edit names must be that of the buffer it was made for: a null version for a
  /// file that is not open, and for an open one the version the language service counts, so an edit
  /// made for other text never lands on this.
  private static void checkVersion(Working working, @Nullable Long version) throws Refusal {
    var file = name(working.file);
    if (working.buffer == null) {
      if (version != null)
        throw new Refusal(
            file + " is no longer open, so the edit made for its open text was not applied.");
      return;
    }
    if (version == null)
      throw new Refusal(
          file + " is open, but the edit was made for the text on disk. Ask for the edit again.");
    if (!matchesVersion(working.buffer, version))
      throw new Refusal(
          file
              + " changed after the edit was made, so it was not applied. Ask for the edit again.");
    if (!working.before.equals(working.buffer.text()))
      throw new Refusal(file + " changed while the edit was checked. Ask for the edit again.");
  }

  private static boolean matchesVersion(OpenBuffer buffer, @Nullable Long expected) {
    var current = buffer.version();
    return expected != null && current.isPresent() && current.getAsLong() == expected;
  }

  private record Span(int start, int end, String text) {}

  /// Computes the text of an edit without changing the document.
  public static String proposedText(Path file, String text, List<WorkspaceEdit.TextEdit> edits)
      throws IOException {
    try {
      return edited(file, text, edits, false);
    } catch (Refusal e) {
      throw new IOException(e.getMessage(), e);
    }
  }

  private static String edited(
      Path file, String text, List<WorkspaceEdit.TextEdit> edits, boolean printed) throws Refusal {
    var spans = new ArrayList<Span>();
    for (var edit : edits) {
      var from = edit.range().start();
      var to = edit.range().end();
      int start = SourceLines.offset(text, from.line(), from.character());
      int end = SourceLines.offset(text, to.line(), to.character());
      if (start < 0 || end < start)
        throw new Refusal(
            "A range of the edit does not fit " + name(file) + ", so the edit was not applied.");
      var replacement = edit.newText();
      if (printed && end > start)
        replacement = DesignText.rewrite(text.substring(start, end), replacement);
      spans.add(new Span(start, end, replacement));
    }
    spans.sort(Comparator.comparingInt(Span::start).thenComparingInt(Span::end));
    var result = new StringBuilder();
    int at = 0;
    for (var span : spans) {
      if (span.start() < at)
        throw new Refusal("Two edits overlap in " + name(file) + ", so the edit was not applied.");
      result.append(text, at, span.start()).append(span.text());
      at = span.end();
    }
    return result.append(text, at, text.length()).toString();
  }

  private static String name(Path file) {
    return file.toString().replace('\\', '/');
  }

  /// What an edit, an undo or a redo says when the open file it would write changed on disk, or
  /// null when it did not.
  private static @Nullable String diskRefusal(String file, DiskCheck check) {
    return switch (check) {
      case SAME -> null;
      case RELOADED -> file + " changed on disk, so Studio reloaded it. Try again.";
      case CHANGED -> file + " changed on disk. Reload it, then try again.";
    };
  }

  // The steps

  private interface Step extends Write {
    Path file();

    /// The site's directory.
    Path root();

    @Nullable WorldDesigns designs();

    @Override
    default String name() {
      return WorkspaceEditApplier.name(file());
    }

    /// Why the step cannot be reverted now because its file changed since, or null.
    @Nullable String revertBlocker();

    /// Whether the first change to this file can be replayed.
    boolean matchesBefore();

    /// Compares the file's open buffer, if any, with the file on disk before history writes it.
    DiskCheck checkDisk();
  }

  private final class LocalStep implements Step {
    private final Path root;
    private final Path file;
    private final WorkspaceEdit.LocalFile change;
    private boolean initiallyOpen;
    private @Nullable RemovableBuffer detached;
    private final LocalDocumentWrite diskWrite;
    private boolean appliedBefore;

    LocalStep(Path root, Path file, WorkspaceEdit.LocalFile change) {
      this.root = root;
      diskWrite = new LocalDocumentWrite(root, file, designs);
      this.file = file;
      this.change = change;
    }

    @Override
    public @Nullable WorldDesigns dataScope() {
      return diskWrite.dataScope();
    }

    @Override
    public void collectLocal(Map<Path, WorkspaceEdit.LocalFile> files) {
      files.put(file, change);
    }

    @Override
    public void apply(DiskWrites diskWrites) throws IOException {
      if (designs != null) diskWrite.check();
      var buffer = liveBuffer();
      if (!appliedBefore) {
        diskWrite.check();
        if ((buffer != null) != initiallyOpen
            || !Objects.equals(diskText(root.resolve(file)), change.diskText()))
          throw new IOException("the saved document or its open buffer changed");
        if (buffer != null && !matchesVersion(buffer, change.version()))
          throw new IOException("the open document version changed");
      }
      var original = change.expectedText();
      var text = change.text();
      if (original != null && text != null) replace(buffer, original, text, diskWrites);
      else if (text == null) remove(buffer, original, change.diskText(), diskWrites);
      else restore(buffer, text, diskWrites);
      appliedBefore = true;
    }

    @Override
    public void revert(DiskWrites diskWrites) throws IOException {
      if (designs != null) diskWrite.check();
      var buffer = liveBuffer();
      var original = change.expectedText();
      var text = change.text();
      if (original != null && text != null) replace(buffer, text, original, diskWrites);
      else if (text == null) restore(buffer, change.diskText(), diskWrites);
      else remove(buffer, text, text, diskWrites);
      diskWrite.removeMade(diskWrites);
    }

    private @Nullable OpenBuffer liveBuffer() {
      var buffer = open.find(file).orElse(null);
      return buffer instanceof RemovableBuffer retained && retained.detached() ? null : buffer;
    }

    private boolean replacement() {
      return change.expectedText() != null && change.text() != null;
    }

    private void replace(
        @Nullable OpenBuffer live, String expected, String next, DiskWrites diskWrites)
        throws IOException {
      if (live == null) diskWrite.write(expected, next, diskWrites);
      else if (!live.replace(expected, next)) throw new IOException("the open document changed");
    }

    private void remove(
        @Nullable OpenBuffer live,
        @Nullable String expected,
        @Nullable String disk,
        DiskWrites diskWrites)
        throws IOException {
      // An open file is only removed by a change that carries its text: the plan refuses to
      // create over an open buffer.
      if (live != null
          && (!(live instanceof RemovableBuffer tab)
              || !tab.detach(Objects.requireNonNull(expected))))
        throw new IOException("the open document changed or cannot be removed");
      var removed = (RemovableBuffer) live;
      try {
        diskWrite.write(disk, null, diskWrites);
        detached = removed;
      } catch (IOException | RuntimeException failure) {
        if (removed != null && !removed.restore())
          failure.addSuppressed(new IOException("the removed editor could not be restored"));
        throw failure;
      }
    }

    private void restore(@Nullable OpenBuffer live, @Nullable String text, DiskWrites diskWrites)
        throws IOException {
      if (live != null) throw new IOException("the document is open");
      diskWrite.write(null, text, diskWrites);
      if (detached == null) return;
      if (!detached.restore()) {
        diskWrite.write(text, null, diskWrites);
        throw new IOException("the removed editor could not be restored");
      }
      detached = null;
    }

    @Override
    public @Nullable String revertBlocker() {
      return matches(change.text(), false) ? null : name() + " changed after the edit.";
    }

    @Override
    public boolean matchesBefore() {
      return matches(change.expectedText(), true);
    }

    @Override
    public DiskCheck checkDisk() {
      var live = liveBuffer();
      return live == null ? DiskCheck.SAME : live.checkDisk();
    }

    private boolean matches(@Nullable String expected, boolean before) {
      var live = liveBuffer();
      if (live != null && !Objects.equals(expected, live.text())) return false;
      if (replacement() && live != null) return true;
      var saved = before && !replacement() ? change.diskText() : expected;
      try {
        diskWrite.check();
        return Objects.equals(saved, diskText(root.resolve(file)));
      } catch (IOException ignored) {
        return false;
      }
    }

    @Override
    public @Nullable WorldDesigns designs() {
      return designs;
    }

    @Override
    public Path root() {
      return root;
    }

    @Override
    public Path file() {
      return file;
    }
  }

  /// Resolve an editor at replay time; a file may have been opened, saved or reopened since apply.
  private final class TextStep implements Step {
    private final Path root;
    private final Path file;
    private final @Nullable Long initialVersion;
    private final String before;
    private final String after;
    private final boolean printed;
    private String replayBefore;
    private String replayAfter;
    private boolean applied;

    TextStep(
        Path root,
        Path file,
        @Nullable Long initialVersion,
        String before,
        String after,
        boolean printed) {
      this.root = root;
      this.file = file;
      this.initialVersion = initialVersion;
      this.before = before;
      this.after = after;
      this.printed = printed;
      replayBefore = before;
      replayAfter = after;
    }

    TextStep joinedWith(TextStep next) {
      var combined =
          new TextStep(root, file, initialVersion, before, next.after, printed || next.printed);
      combined.applied = true;
      return combined;
    }

    Optional<TextReplay> planReplay(boolean redo) throws IOException {
      String expected = redo ? replayBefore : replayAfter;
      String target = redo ? replayAfter : replayBefore;
      var buffer = open.find(file).orElse(null);
      if (buffer == null) {
        if (designs == null) confined(root, file);
        else checkTextPath();
        if (!expected.equals(diskText(root.resolve(file))))
          throw new IOException("the file changed on disk");
        return Optional.of(new TextReplay(this, expected, target, null));
      }
      var current = buffer.text();
      if (current == null || !buffer.editable()) throw new IOException("the open document changed");
      if (header() && !current.equals(expected)) return Optional.empty();
      if (current.equals(expected))
        return Optional.of(
            new TextReplay(this, current, target, TextPatch.between(current, target)));
      return TextPatch.rebase(redo ? before : after, redo ? after : before, current)
          .map(patch -> new TextReplay(this, current, TextPatch.apply(current, patch), patch));
    }

    void rememberReplay(boolean redo, TextReplay replay) {
      replayBefore = redo ? replay.before() : replay.after();
      replayAfter = redo ? replay.after() : replay.before();
    }

    @Override
    public void apply(DiskWrites diskWrites) throws IOException {
      var patch =
          printed && initialVersion != null && !applied ? TextPatch.between(before, after) : null;
      write(before, after, !applied, patch, diskWrites);
      applied = true;
    }

    @Override
    public void revert(DiskWrites diskWrites) throws IOException {
      write(after, before, false, null, diskWrites);
    }

    // A header TextStep can only have been created by removeMovedBlock. The repaired text
    // remains the one approved at creation. Recheck the scope on every write and replay.
    private boolean header() {
      return designs != null
          && (file.equals(Path.of("world.ae"))
              || file.equals(designs.assembly().resolve("assembly.ae")));
    }

    private boolean closed() {
      return open.find(file).isEmpty();
    }

    private void checkTextPath() throws IOException {
      if (designs == null) return;
      if (header()) designs.checkMoveHeader(file, after);
      else designs.check(file);
    }

    private void write(
        String expected,
        String text,
        boolean initial,
        @Nullable List<TextPatch.Change> patch,
        DiskWrites diskWrites)
        throws IOException {
      if (expected.equals(text)) return;
      if (designs != null) checkTextPath();
      var buffer = open.find(file);
      if (initial && buffer.isPresent() != (initialVersion != null))
        throw new IOException("the file was opened or closed before the edit");
      if (buffer.isPresent()) {
        var live = buffer.orElseThrow();
        // Planning can span several files. The first write still belongs to the requested
        // version, and replace checks the expected text at the point of mutation.
        if (initial && !matchesVersion(live, initialVersion))
          throw new IOException("the open document version changed");
        if (!(patch == null ? live.replace(expected, text) : live.replace(expected, text, patch)))
          throw new IOException("the open text changed");
        return;
      }
      writeClosed(expected, text, diskWrites);
    }

    private void writeClosed(String expected, String text, DiskWrites diskWrites)
        throws IOException {
      if (header() && text.equals(before))
        throw new IOException("Reopen " + name() + " before undoing the move.");
      confined(root, file);
      var document =
          designs == null
              ? StudioDocument.openInSite(root, file)
              : header() ? designs.openMoveHeader(file) : designs.open(file);
      if (!document.text().equals(expected)) throw new IOException("the file changed on disk");
      document.setText(text);
      if (document.save() == StudioDocument.SaveResult.CONFLICT)
        throw new IOException("the file changed on disk");
      diskWrites.changed(root.relativize(document.path()));
    }

    private boolean matches(String text) {
      var buffer = open.find(file);
      if (buffer.isPresent()) return text.equals(buffer.orElseThrow().text());
      try {
        if (designs == null) confined(root, file);
        else checkTextPath();
        return text.equals(diskText(root.resolve(file)));
      } catch (IOException ignored) {
        return false;
      }
    }

    @Override
    public @Nullable String revertBlocker() {
      return matches(after) ? null : name() + " changed after the edit was applied.";
    }

    @Override
    public boolean matchesBefore() {
      return matches(before);
    }

    @Override
    public DiskCheck checkDisk() {
      var buffer = open.find(file);
      return buffer.isPresent() ? buffer.orElseThrow().checkDisk() : DiskCheck.SAME;
    }

    @Override
    public @Nullable WorldDesigns designs() {
      return designs;
    }

    @Override
    public Path root() {
      return root;
    }

    @Override
    public Path file() {
      return file;
    }
  }

  private record TextReplay(
      TextStep step, String before, String after, @Nullable List<TextPatch.Change> patch)
      implements Write {
    @Override
    public void apply(DiskWrites diskWrites) throws IOException {
      step.write(before, after, false, patch, diskWrites);
    }

    @Override
    public void revert(DiskWrites diskWrites) throws IOException {
      step.write(
          after,
          before,
          false,
          patch == null ? null : TextPatch.between(after, before),
          diskWrites);
    }

    @Override
    public String name() {
      return step.name();
    }
  }
}
