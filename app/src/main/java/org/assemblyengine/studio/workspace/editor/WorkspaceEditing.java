package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;

/// Applies workspace edits to the site's files as one step each: the open tabs through the buffers
/// the editor gives, the closed files through their documents, on the file worker.
///
/// It owns a drawing's lifetime. A drawing tool's edits, and those of a module that joins while the
/// first edit is delivered, share one history step. The tabs they changed stay read-only until the
/// last owner releases, and only then is the step recorded. It also owns the settings files its
/// edits created, which a later edit that empties one removes again.
final class WorkspaceEditing {
  /// What applying an edit asks of the editor. Calls are made on the event thread, except
  /// [#openBuffer], which the applier also calls from the file worker.
  interface Host {
    /// An open file's buffer as an edit sees it, belonging to `group` when a drawing applies it.
    Optional<WorkspaceEditApplier.OpenBuffer> openBuffer(Path file, Drawing group);

    /// Records an applied edit as one step of the design history.
    DesignHistory.Step remember(String title, WorkspaceEditApplier.Applied edit);
  }

  private static final String BUSY = "Studio couldn’t apply the edit while the editor was busy.";

  /// Why an edit cannot start while shared history replays a step.
  static final String REPLAYING = "Wait for the current file operation.";

  private final Path siteRoot;
  private final BooleanSupplier replaying;
  private final EditorFileQueue queue;
  private final DiskActivity disk;
  private final EditorGate gate;
  private final OpenFiles files;
  private final Host host;

  // The worker edit and a synchronous finish listener's requests share both the native editor
  // compound edit and the workspace undo. Hold only affected buffers while a joined request is
  // checked off the EDT, so typing can never leak into that compound edit.
  private Drawing drawing;

  // WorkspaceEditApplier writes it on the file worker.
  private final Set<Path> createdSettings = ConcurrentHashMap.newKeySet();

  WorkspaceEditing(
      Path siteRoot,
      BooleanSupplier replaying,
      EditorFileQueue queue,
      DiskActivity disk,
      EditorGate gate,
      OpenFiles files,
      Host host) {
    this.siteRoot = siteRoot;
    this.replaying = replaying;
    this.queue = queue;
    this.disk = disk;
    this.gate = gate;
    this.files = files;
    this.host = host;
  }

  /// An edit from a drawing tool that joins the editor's undo history, held open until every owner
  /// releases it.
  final class Drawing {
    private final Set<Tab> held = new HashSet<>();
    private final String title;
    private WorkspaceEditApplier.Applied result;
    private int owners = 1;
    private boolean delivering;

    private Drawing(String title) {
      this.title = title;
    }

    void apply(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      apply(edit, done, false);
    }

    private void apply(
        WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done, boolean printed) {
      WorkspaceEditing.this.apply(
          edit,
          outcome -> {
            if (outcome instanceof WorkspaceEditApplier.Applied applied
                && !applied.files().isEmpty())
              result = result == null ? applied : result.followedBy(applied);
            done.accept(outcome);
          },
          this,
          printed);
    }

    void release() {
      if (--owners != 0) return;
      for (var tab : held) gate.release(tab);
      drawing = null;
      held.clear();
      if (result != null) host.remember(title, result);
    }

    /// Whether this is the drawing still in progress.
    boolean active() {
      return drawing == this;
    }

    boolean holds(Tab tab) {
      return held.contains(tab);
    }

    /// Makes a tab this drawing changed read-only until the last owner releases.
    void hold(Tab tab) {
      if (held.add(tab)) tab.editor.area().setEditable(false);
    }
  }

  /// Whether a drawing is in progress.
  boolean drawing() {
    return drawing != null;
  }

  /// Whether a drawing in progress holds `tab` read-only.
  boolean holds(Tab tab) {
    return drawing != null && drawing.holds(tab);
  }

  /// Takes typing away from every open tab while a format or file operation holds them, or gives it
  /// back. A tab a drawing in progress holds stays read-only until the drawing releases it.
  void tabsEditable(boolean enabled) {
    for (var tab : files.all()) tab.editor.area().setEditable(enabled && !holds(tab));
  }

  /// The drawing being delivered, with one more owner who must release it, or null outside its
  /// delivery.
  Drawing join() {
    if (drawing == null || !drawing.delivering) return null;
    drawing.owners++;
    return drawing;
  }

  void applyDrawing(WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    if (drawing != null || replaying.getAsBoolean()) {
      done.accept(new WorkspaceEditApplier.Refused("Wait for the current drawing to finish."));
      return;
    }
    var group = new Drawing(title);
    drawing = group;
    group.apply(
        edit,
        outcome -> {
          group.delivering = outcome instanceof WorkspaceEditApplier.Applied;
          try {
            done.accept(outcome);
          } finally {
            group.delivering = false;
            group.release();
          }
        },
        true);
  }

  /// Applies an edit as one named history step.
  ///
  /// @param printed whether the edit's text is the engine's printed design
  void apply(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed) {
    apply(edit, title, done, printed, null);
  }

  /// Applies an edit through `applier` as one named history step. A null applier uses the open tabs
  /// and the settings files this owner created.
  void apply(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed,
      WorkspaceEditApplier applier) {
    if (replaying.getAsBoolean()) {
      done.accept(new WorkspaceEditApplier.Refused(REPLAYING));
      return;
    }
    Consumer<WorkspaceEditApplier.Outcome> remember =
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Applied applied && !applied.files().isEmpty())
            host.remember(title, applied);
          done.accept(outcome);
        };
    if (applier == null) apply(edit, remember, null, printed);
    else apply(edit, remember, null, printed, applier, false);
  }

  /// Records an edit applied elsewhere as one step of the design history.
  DesignHistory.Step remember(String title, WorkspaceEditApplier.Applied edit) {
    return host.remember(title, edit);
  }

  /// An open file's buffer as an edit outside a drawing sees it. Callable from any thread.
  Optional<WorkspaceEditApplier.OpenBuffer> openBuffer(Path file) {
    return host.openBuffer(file, null);
  }

  /// An applier over `buffers` that may remove the settings files this owner's edits created.
  WorkspaceEditApplier applier(WorkspaceEditApplier.OpenBuffers buffers) {
    return new WorkspaceEditApplier(siteRoot, buffers, createdSettings);
  }

  private void apply(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      Drawing group,
      boolean printed) {
    var applier = applier(file -> host.openBuffer(file, group));
    apply(edit, done, group, printed, applier, true);
  }

  private void apply(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      Drawing group,
      boolean printed,
      WorkspaceEditApplier applier,
      boolean publishDiskEffects) {
    if (gate.closed() || gate.busy() || drawing != group) {
      done.accept(new WorkspaceEditApplier.Refused(BUSY));
      return;
    }
    queue.submit(deliver -> {
      WorkspaceEditApplier.Outcome outcome;
      try {
        outcome = printed ? applier.applyPrinted(edit) : applier.apply(edit);
      } catch (RuntimeException e) {
        outcome =
            new WorkspaceEditApplier.Refused(
                "Studio couldn’t apply the design edit.", e.toString());
      }
      var result = outcome;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (publishDiskEffects) {
              if (result instanceof WorkspaceEditApplier.Applied applied)
                disk.written(applied.diskWrites());
              else disk.recheck();
            }
            done.accept(result);
          });
    });
  }
}
