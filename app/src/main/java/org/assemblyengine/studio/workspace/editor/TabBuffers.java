package org.assemblyengine.studio.workspace.editor;

import static org.assemblyengine.studio.workspace.editor.EditorPanel.onEventThread;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.text.DefaultCaret;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.workspace.editor.EditorPanel.EditBuffer;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// The open tabs' text as workspace edits, module edits, finding fixes and block moves read and
/// change it. The applier calls these buffers from the file worker as well as the event thread;
/// every read and change of a tab hops to the event thread and waits there, and only a disk read
/// runs on the calling thread.
final class TabBuffers {
  private final Path root;
  private final DemoSite site;
  private final LanguageServer lsp;
  private final OpenFiles files;
  private final List<Tab> openTabs;
  private final EditorNavigation navigation;
  private final DesignHistory history;
  private final EditorFileOperations fileOperations;
  private final EditorGate gate;
  private final EditorEditingState editing;
  private final Consumer<Tab> refresh;

  /// @param refresh redraws a tab's banner and marks after a buffer put it back in the strip
  TabBuffers(
      DemoSite site,
      LanguageServer lsp,
      OpenFiles files,
      EditorNavigation navigation,
      DesignHistory history,
      EditorFileOperations fileOperations,
      EditorGate gate,
      EditorEditingState editing,
      Consumer<Tab> refresh) {
    this.site = site;
    this.root = site.root();
    this.lsp = lsp;
    this.files = files;
    this.openTabs = files.all();
    this.navigation = navigation;
    this.history = history;
    this.fileOperations = fileOperations;
    this.gate = gate;
    this.editing = editing;
    this.refresh = refresh;
  }

  /// Reads an open tab without depending on an engine connection or touching the disk.
  Optional<String> openDesignText(Path file) {
    return onEventThread(() -> {
      int index = files.indexOf(file);
      return index < 0
          ? Optional.empty()
          : Optional.of(openTabs.get(index).editor.area().getText());
    });
  }

  /// Captures the authoritative open text on the event thread for a module's proposed edit.
  Optional<EditBuffer> editBuffer(Path file) {
    return open(file)
        .flatMap(buffer -> {
          var version = buffer.version();
          if (version.isEmpty())
            throw new IllegalStateException(
                "The engine hasn’t checked the latest version of " + file + ".");
          // The tab can close between two reads from another thread.
          var text = buffer.text();
          return text == null
              ? Optional.<EditBuffer>empty()
              : Optional.of(new EditBuffer(text, version.getAsLong()));
        });
  }

  /// Sample the set and its text together. An unavailable version cannot stand for a closed file.
  Map<String, SolverAcceptance.Buffer> solveBuffers() {
    return onEventThread(() -> {
      var versions = lsp.fileVersions();
      var buffers = new TreeMap<String, SolverAcceptance.Buffer>();
      var assembly = site.world().map(world -> Path.of(world.assembly().name())).orElse(null);
      var documents = assembly == null ? Set.<Path>of() : Set.copyOf(site.documentFiles());
      for (var tab : openTabs) {
        if (!tab.editor.isDesignFile()) continue;
        var file = tab.editor.file().normalize();
        if (file.isAbsolute() && file.startsWith(root)) file = root.relativize(file);
        boolean design =
            assembly == null ? DesignFiles.isDesign(root, file) : documents.contains(file);
        if (!design && !DesignFiles.isKit(root, file, assembly)) continue;
        var path = SitePath.slashed(file);
        var version = versions.get(path);
        if (version == null
            || tab.kit != null && tab.kit.pending()
            || buffers.put(
                    path,
                    new SolverAcceptance.Buffer(tab.editor.area().getText(), version.longValue()))
                != null)
          throw new IllegalStateException(
              "Studio can’t check the current version of " + path + ".");
      }
      return Map.copyOf(buffers);
    });
  }

  /// The service version of an open document, as [#editBuffer] gives it, or null when the file is
  /// not open or the engine has no version of it.
  @Nullable Long openVersion(Path file) {
    var version = open(file).map(WorkspaceEditApplier.OpenBuffer::version).orElse(null);
    return version == null || version.isEmpty() ? null : version.getAsLong();
  }

  Optional<WorkspaceEditApplier.OpenBuffer> open(Path file) {
    return open(file, null);
  }

  /// An open file's buffer as an edit sees it, belonging to `group` when a drawing applies it.
  Optional<WorkspaceEditApplier.OpenBuffer> open(
      Path file, WorkspaceEditing.@Nullable Drawing group) {
    return onEventThread(() -> {
      int index = files.indexOf(file);
      return index < 0
          ? Optional.<WorkspaceEditApplier.OpenBuffer>empty()
          : Optional.of(new TabBuffer(openTabs.get(index), group));
    });
  }

  /// Puts back a tab shared history parked during a replay. It stays read-only while the replay
  /// runs.
  void reopen(Tab tab) {
    if (history.replaying()) gate.hold(tab);
    else gate.release(tab);
    if (tab.editor.isDesignFile()) lsp.openDocument(tab.editor.file(), tab.buffer.liveText());
    navigation.changeSelection(() -> files.append(tab));
    refresh.accept(tab);
  }

  /// A tab's buffer that the owner of an operation that locked the tab, such as a block move,
  /// declares writable: only while `writable` says so on the event thread.
  WorkspaceEditApplier.OpenBuffer heldBy(Tab tab, BooleanSupplier writable) {
    return new TabBuffer(tab, null) {
      @Override
      public boolean editable() {
        return onEventThread(writable::getAsBoolean);
      }
    };
  }

  /// The buffers a finding fix's edit finds: only the verified tab, while `current` still holds and
  /// the file on disk is still `disk`, until [FindingFixBuffer#finished].
  FindingFixBuffer findingFix(
      Tab tab, BooleanSupplier current, FindingFix.@Nullable SavedText disk) {
    return new FindingFixBuffer(tab, new FindingFixGuard(current, disk));
  }

  private record FindingFixGuard(BooleanSupplier current, FindingFix.@Nullable SavedText disk) {}

  /// Only the verified tab is available to the applier during the first write. Returning a buffer
  /// even if that tab closed makes the edit fail closed instead of falling back to the saved file.
  final class FindingFixBuffer {
    private final Tab tab;
    private @Nullable TabBuffer verified;

    private FindingFixBuffer(Tab tab, FindingFixGuard guard) {
      this.tab = tab;
      verified = new TabBuffer(tab, null, guard);
    }

    Optional<WorkspaceEditApplier.OpenBuffer> find(Path file) {
      return onEventThread(() -> {
        if (!file.equals(tab.editor.file()))
          throw new IllegalArgumentException("A finding fix must edit its verified design file.");
        if (verified != null) return Optional.of(verified);
        // Undo and redo can use a new tab for this file, but also stay in the editor.
        return open(file).or(() -> Optional.of(new TabBuffer(tab, null)));
      });
    }

    /// The verified write is done; undo and redo find the file's live buffer.
    void finished() {
      verified = null;
    }
  }

  /// One tab's text as a workspace edit sees it. Every call hops to the UI thread.
  private class TabBuffer implements WorkspaceEditApplier.RemovableBuffer {
    private final Tab tab;
    private final WorkspaceEditing.@Nullable Drawing group;
    private final @Nullable FindingFixGuard fixGuard;

    TabBuffer(Tab tab, WorkspaceEditing.@Nullable Drawing group) {
      this(tab, group, null);
    }

    TabBuffer(
        Tab tab, WorkspaceEditing.@Nullable Drawing group, @Nullable FindingFixGuard fixGuard) {
      this.group = group;
      this.tab = tab;
      this.fixGuard = fixGuard;
    }

    @Override
    public @Nullable String text() {
      return onEventThread(() -> openTabs.contains(tab) ? tab.editor.area().getText() : null);
    }

    @Override
    public OptionalLong version() {
      return onEventThread(() -> {
        var version = lsp.fileVersions().get(tab.editor.file().toString().replace('\\', '/'));
        return version == null ? OptionalLong.empty() : OptionalLong.of(version);
      });
    }

    @Override
    public boolean editable() {
      return onEventThread(() ->
          gate.restoreReason() == null
              && (gate.canEdit(tab)
                  || history.replaying() && !gate.busy() && !gate.closed()
                  || group != null
                      && group.active()
                      && group.holds(tab)
                      && !gate.busy()
                      && !gate.closed()));
    }

    @Override
    public WorkspaceEditApplier.DiskCheck checkDisk() {
      var document = onEventThread(() -> openTabs.contains(tab) ? tab.buffer.document() : null);
      if (document == null) return WorkspaceEditApplier.DiskCheck.SAME;
      if (fixGuard != null) return checkFindingFixDisk(document, fixGuard);
      StudioDocument.ReloadSnapshot disk;
      try {
        disk = document.readReload();
      } catch (IOException | RuntimeException unreadable) {
        // A file that cannot be read is no newer text to lose; saving reports what became of it.
        return WorkspaceEditApplier.DiskCheck.SAME;
      }
      return onEventThread(() -> fileOperations.settleDisk(tab, document, disk));
    }

    private WorkspaceEditApplier.DiskCheck checkFindingFixDisk(
        StudioDocument document, FindingFixGuard guard) {
      try {
        var disk = FindingFix.readSaved(root, tab.editor.file());
        var expected = guard.disk();
        if (expected != null && !expected.matches(disk))
          return WorkspaceEditApplier.DiskCheck.CHANGED;
        var snapshot = document.writtenSnapshot(disk.text());
        // A superseded decision cannot reload the tab or publish an external change.
        return onEventThread(() ->
            document.holds(snapshot) || tab.buffer.keptOver(disk.text())
                ? WorkspaceEditApplier.DiskCheck.SAME
                : WorkspaceEditApplier.DiskCheck.CHANGED);
      } catch (IOException unreadable) {
        return WorkspaceEditApplier.DiskCheck.CHANGED;
      }
    }

    @Override
    public boolean replace(String expected, String text) {
      return replace(expected, text, null);
    }

    @Override
    public boolean replace(String expected, String text, @Nullable List<TextPatch.Change> patch) {
      return onEventThread(() -> {
        var area = tab.editor.area();
        if (!openTabs.contains(tab)
            || !editable()
            || !area.getText().equals(expected)
            || fixGuard != null && !fixGuard.current().getAsBoolean()) return false;
        if (group != null && group.active()) group.hold(tab);
        boolean showChange = patch != null && !history.replaying();
        var caret = (DefaultCaret) area.getCaret();
        int caretPolicy = caret.getUpdatePolicy();
        if (showChange) caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        try {
          editing.replaceText(() ->
              tab.editor.withoutHistory(() -> {
                if (patch == null) EditorPanel.replaceChangedMiddle(area, expected, text);
                else
                  for (var change : patch.reversed())
                    area.replaceRange(change.text(), change.start(), change.end());
              }));
        } finally {
          if (showChange) caret.setUpdatePolicy(caretPolicy);
        }
        if (showChange && patch != null) tab.changes.mark(patch);
        return true;
      });
    }

    @Override
    public boolean detach(String expected) {
      return onEventThread(() -> {
        if (!openTabs.contains(tab) || !editable() || !tab.editor.area().getText().equals(expected))
          return false;
        navigation.changeSelection(() -> files.detach(tab));
        lsp.closeDocument(tab.editor.file());
        gate.changed();
        return true;
      });
    }

    @Override
    public boolean restore() {
      return onEventThread(() -> {
        if (gate.closed() || files.indexOf(tab.editor.file()) >= 0) return false;
        // Shared history will reopen this editor after the whole replay succeeds.
        if (history.isParked(tab.editor)) return true;
        if (!files.reattach(tab)) return false;
        if (tab.editor.isDesignFile())
          lsp.openDocument(tab.editor.file(), tab.editor.area().getText());
        refresh.accept(tab);
        gate.changed();
        return true;
      });
    }

    @Override
    public boolean detached() {
      return onEventThread(() ->
          !gate.closed()
              && (history.isParked(tab.editor) || files.isDetached(tab))
              && files.indexOf(tab.editor.file()) < 0);
    }
  }
}
