package org.assemblyengine.studio.workspace.extension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.WorldModuleFiles;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal.NamedSource;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.ExtensionEditing;
import org.assemblyengine.studio.workspace.review.JobPreviews;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewIntake;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// One module's confined local edit requests. Disk snapshots are prepared away from Swing, then
/// rechecked by the shared applier; review always owns a checkpoint before any document changes.
public final class ExtensionEdits implements ProposedEdits, AutoCloseable {
  private final String componentId;
  private final Path siteRoot;
  private final @Nullable WorldModuleFiles world;
  private final LanguageServer lsp;
  private final ExtensionEditing editor;
  private final ReviewIntake proposals;
  private final BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> applyDesignEdit;
  private final Function<String, OptionalLong> activeToolOwnership;
  private final Consumer<Notice> notice;
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("studio-extension-edits").factory());
  private boolean closed;
  private boolean pending;
  private EditorPanel.@Nullable DrawingEdit joining;

  /// Tool ownership is scoped to this component and one local tool lifetime. Document text and
  /// versions separately establish freshness.
  public ExtensionEdits(
      String componentId,
      Path siteRoot,
      LanguageServer lsp,
      ExtensionEditing editor,
      ReviewIntake proposals,
      BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> applyDesignEdit,
      Function<String, OptionalLong> activeToolOwnership,
      Consumer<Notice> notice) {
    this(
        componentId,
        SiteScope.legacy(siteRoot),
        lsp,
        editor,
        proposals,
        applyDesignEdit,
        activeToolOwnership,
        notice);
  }

  public ExtensionEdits(
      String componentId,
      SiteScope scope,
      LanguageServer lsp,
      ExtensionEditing editor,
      ReviewIntake proposals,
      BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> applyDesignEdit,
      Function<String, OptionalLong> activeToolOwnership,
      Consumer<Notice> notice) {
    this.componentId = Objects.requireNonNull(componentId);
    this.world =
        scope.inspection() == null ? null : new WorldModuleFiles(scope.inspection(), componentId);
    this.siteRoot = scope.root().toAbsolutePath().normalize();
    this.lsp = Objects.requireNonNull(lsp);
    this.editor = Objects.requireNonNull(editor);
    this.proposals = Objects.requireNonNull(proposals);
    this.applyDesignEdit = Objects.requireNonNull(applyDesignEdit);
    this.activeToolOwnership = Objects.requireNonNull(activeToolOwnership);
    this.notice = Objects.requireNonNull(notice);
  }

  @Override
  public void review(Proposal proposal) {
    request(null, proposal);
  }

  @Override
  public void oneUndoStep(@Nullable String toolId, Proposal proposal) {
    requireEdt();
    if (toolId == null || toolId.isBlank())
      throw new IllegalArgumentException("A tool id is required.");
    request(toolId, proposal);
  }

  private void request(@Nullable String toolId, Proposal proposal) {
    requireEdt();
    if (closed) throw new IllegalStateException("The extension’s edits are closed.");
    Objects.requireNonNull(proposal);
    if (pending) {
      notice.accept(new Notice("The extension is still preparing an edit.", null));
      return;
    }
    var ownership = toolId == null ? OptionalLong.empty() : activeToolOwnership.apply(toolId);
    Notice unavailable = unavailable(toolId, ownership);
    if (unavailable != null) {
      notice.accept(unavailable);
      return;
    }
    CapturedDocuments documents;
    try {
      documents = captureDocuments(proposal);
    } catch (RuntimeException invalid) {
      refused("prepare", ExtensionCalls.details(invalid));
      return;
    }
    pending = true;
    joining = toolId == null ? null : editor.joinDrawing();
    var request = new EditRequest(proposal, toolId, ownership, joining, lsp.connectionGeneration());
    worker.execute(() -> prepareInBackground(request, documents));
  }

  private @Nullable Notice unavailable(@Nullable String toolId, OptionalLong ownership) {
    if (toolId != null) {
      return ownership.isPresent()
          ? null
          : new Notice(
              "Only the active extension tool can make this edit.",
              "Extension: " + componentId + "\nTool: " + toolId);
    }
    String reason = proposals.unavailableReason(ProposalController.SAVE_CHECKPOINT);
    return reason == null ? null : new Notice(reason, null);
  }

  private record EditRequest(
      Proposal proposal,
      @Nullable String toolId,
      OptionalLong ownership,
      EditorPanel.@Nullable DrawingEdit drawing,
      long connection) {}

  /// Paths and editor buffers are captured in proposal order on the EDT before checking the disk.
  private record CapturedDocuments(
      Map<String, Path> paths, Map<Path, EditorPanel.EditBuffer> buffers) {}

  private CapturedDocuments captureDocuments(Proposal proposal) {
    var buffers = new LinkedHashMap<Path, EditorPanel.EditBuffer>();
    var paths = new LinkedHashMap<String, Path>();
    for (var change : proposal.changes()) {
      switch (change) {
        case Replace replace -> capture(replace.file(), paths, buffers, true);
        case Create create -> capture(create.file(), paths, buffers, false);
        case Delete delete -> capture(delete.file(), paths, buffers, false);
        case Rename rename -> {
          capture(rename.from(), paths, buffers, false);
          capture(rename.to(), paths, buffers, false);
        }
      }
    }
    return new CapturedDocuments(paths, buffers);
  }

  private void prepareInBackground(EditRequest request, CapturedDocuments documents) {
    WorkspaceEdit edit;
    try {
      edit = prepare(request.proposal(), documents.paths(), documents.buffers());
    } catch (IOException | RuntimeException | LinkageError failed) {
      String problem = ExtensionCalls.details(failed);
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        finishRequest();
        refused("prepare", problem);
      });
      return;
    }
    SwingUtilities.invokeLater(() -> applyPrepared(request, edit));
  }

  private @Nullable String invalidationReason(EditRequest request) {
    if (request.connection() != lsp.connectionGeneration())
      return "The engine connection changed before Studio could apply the edit.";
    // A joined drawing can finish before preparation returns. Its reservation still owns the edit.
    if (request.toolId() != null
        && request.drawing() == null
        && !request.ownership().equals(activeToolOwnership.apply(request.toolId())))
      return "The active tool changed before Studio could apply the edit.";
    return null;
  }

  private void applyPrepared(EditRequest request, WorkspaceEdit edit) {
    if (closed) return;
    String changed = invalidationReason(request);
    if (changed != null) {
      finishRequest();
      notice.accept(new Notice(changed, null));
      return;
    }
    Consumer<WorkspaceEditApplier.Outcome> done = this::applied;
    try {
      if (request.toolId() == null) {
        proposals.reviewExtension(
            new NamedSource(request.proposal().title(), JobPreviews.name(componentId)),
            edit,
            () -> !closed && invalidationReason(request) == null,
            failure -> {
              if (closed) return;
              finishRequest();
              failure.ifPresent(reason -> refused("apply", reason.message()));
            });
      } else if (request.drawing() != null) {
        request.drawing().apply(edit, done);
      } else {
        applyDesignEdit.accept(edit, done);
      }
    } catch (RuntimeException | LinkageError failed) {
      finishRequest();
      refused("apply", ExtensionCalls.details(failed));
    }
  }

  private void applied(WorkspaceEditApplier.Outcome outcome) {
    if (closed) return;
    finishRequest();
    if (outcome instanceof WorkspaceEditApplier.Refused rejected)
      refused("apply", rejected.message());
  }

  private void finishRequest() {
    pending = false;
    releaseDrawing();
  }

  private void capture(
      String value,
      Map<String, Path> paths,
      Map<Path, EditorPanel.EditBuffer> buffers,
      boolean replacing) {
    var path = world == null ? relative(value) : world.proposalPath(value, replacing);
    paths.put(value, path);
    if (!buffers.containsKey(path))
      editor.editBuffer(path).ifPresent(buffer -> buffers.put(path, buffer));
  }

  private static Path relative(@Nullable String value) {
    if (value == null || value.isBlank() || value.indexOf('\\') >= 0)
      throw new IllegalArgumentException("Every document path must be site-relative.");
    var path = Path.of(value);
    if (path.isAbsolute())
      throw new IllegalArgumentException("Absolute document paths are refused.");
    for (var part : value.split("/", -1))
      if (part.isEmpty() || part.equals(".") || part.equals(".."))
        throw new IllegalArgumentException(
            "Document paths cannot contain empty, . or .. segments.");
    return path;
  }

  private static final class FileState {
    final @Nullable String disk;
    final @Nullable String original;
    final @Nullable Long version;
    @Nullable String text;

    FileState(@Nullable String disk, EditorPanel.@Nullable EditBuffer buffer) {
      this.disk = disk;
      this.original = buffer == null ? disk : buffer.text();
      this.version = buffer == null ? null : buffer.version();
      this.text = original;
    }
  }

  private WorkspaceEdit prepare(
      Proposal proposal, Map<String, Path> paths, Map<Path, EditorPanel.EditBuffer> buffers)
      throws IOException {
    checkWorldPaths(paths);
    var root = siteRoot.toRealPath();
    var states = new LinkedHashMap<Path, FileState>();
    for (var path : paths.values()) {
      if (states.containsKey(path)) continue;
      var target = root;
      for (var part : path) {
        target = target.resolve(part);
        if (Files.isSymbolicLink(target))
          throw new IOException("Symbolic links cannot be proposed documents: " + path);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
            && !target.toRealPath().startsWith(root))
          throw new IOException("The document is outside the site: " + path);
      }
      String disk = null;
      if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
          throw new IOException("The document is not a regular file: " + path);
        disk = Files.readString(target);
      }
      states.put(path, new FileState(disk, buffers.get(path)));
    }
    for (var change : proposal.changes()) {
      switch (change) {
        case Replace replace -> {
          var state = state(states, paths, replace.file());
          expected(replace.file(), state.text, replace.expectedText());
          state.text = Objects.requireNonNull(replace.text(), "Replacement text is required.");
        }
        case Create create -> {
          var state = state(states, paths, create.file());
          if (state.text != null) throw new IOException(create.file() + " already exists.");
          state.text = Objects.requireNonNull(create.text(), "Created text is required.");
        }
        case Delete delete -> {
          var state = state(states, paths, delete.file());
          expected(delete.file(), state.text, delete.expectedText());
          state.text = null;
        }
        case Rename rename -> {
          var source = state(states, paths, rename.from());
          var target = state(states, paths, rename.to());
          if (source.text == null) throw new IOException(rename.from() + " does not exist.");
          if (target.text != null) {
            if (!rename.ignoreIfExists()) throw new IOException(rename.to() + " already exists.");
          } else {
            target.text = source.text;
            source.text = null;
          }
        }
      }
    }
    checkCoverage(root, paths, states);
    var changes = new ArrayList<WorkspaceEdit.Change>();
    for (var entry : states.entrySet()) {
      var state = entry.getValue();
      if (!Objects.equals(state.original, state.text))
        changes.add(
            new WorkspaceEdit.LocalFile(
                root.resolve(entry.getKey()).toUri().toString(),
                state.version,
                state.original,
                state.disk,
                state.text));
    }
    if (changes.isEmpty()) throw new IOException("The proposal has no document changes.");
    return new WorkspaceEdit(changes);
  }

  private void checkWorldPaths(Map<String, Path> paths) throws IOException {
    if (world == null) return;
    for (var entry : paths.entrySet()) world.checkProposalPath(entry.getKey(), entry.getValue());
  }

  private void checkCoverage(Path root, Map<String, Path> paths, Map<Path, FileState> states)
      throws IOException {
    if (world != null) {
      checkWorldPaths(paths);
      var changes = new LinkedHashMap<Path, @Nullable String>();
      states.forEach((path, state) -> changes.put(path, state.text));
      world.checkProposalCoverage(changes);
      return;
    }
    var after = new LinkedHashMap<String, @Nullable String>();
    for (var entry : states.entrySet())
      after.put(entry.getKey().toString().replace('\\', '/'), entry.getValue().text);
    SiteFiles.requireCheckpointCoverage(root, after);
  }

  /// There is one for every path the proposal named when its documents were captured.
  private static FileState state(
      Map<Path, FileState> states, Map<String, Path> paths, String file) {
    return Objects.requireNonNull(states.get(paths.get(file)));
  }

  private static void expected(String file, @Nullable String text, @Nullable String expected)
      throws IOException {
    if (text == null || expected == null || !text.equals(expected))
      throw new IOException(file + " no longer matches the proposal’s original text.");
  }

  private void refused(String step, String details) {
    notice.accept(
        new Notice(
            "Studio couldn’t " + step + " the edits from " + JobPreviews.name(componentId) + ".",
            details));
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Extension edits must be requested on the event thread.");
  }

  private void releaseDrawing() {
    if (joining != null) {
      joining.release();
      joining = null;
    }
  }

  @Override
  public void close() {
    requireEdt();
    if (closed) return;
    closed = true;
    releaseDrawing();
    worker.shutdownNow();
  }
}
