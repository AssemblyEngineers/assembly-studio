package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;

/// A restore can discard only the open revisions covered by the confirmation. Other tabs can change
/// during the dialog. Typing after approval belongs to the builder, even while the worker is
/// replacing the saved file.
public final class RestoreApproval {
  private final Optional<Long> checkpoint;
  private final Set<Path> affected;
  private final TabRevisions revisions;
  private final List<Path> unsaved;

  /// @param open the editor's open tabs, in strip order
  public RestoreApproval(List<Tab> open, Restoration plan, Optional<Checkpoint> current) {
    checkpoint = current.map(Checkpoint::id);
    affected =
        Stream.concat(plan.written().stream(), plan.deleted().stream())
            .map(Path::of)
            .collect(Collectors.toUnmodifiableSet());
    revisions = TabRevisions.capture(affected(open));
    unsaved = unsaved(open);
  }

  private List<Tab> affected(List<Tab> open) {
    return open.stream().filter(tab -> affected.contains(tab.editor.file())).toList();
  }

  private List<Path> unsaved(List<Tab> open) {
    return affected(open).stream().filter(OpenFiles::dirty).map(tab -> tab.editor.file()).toList();
  }

  public List<Path> unsaved() {
    return unsaved;
  }

  /// Whether the restore writes or deletes this file.
  boolean affects(Path file) {
    return affected.contains(file);
  }

  /// A dialog can remain open across a review decision or the start of an agent turn.
  public boolean covers(Optional<Checkpoint> current) {
    return checkpoint.equals(current.map(Checkpoint::id));
  }

  boolean current(List<Tab> open) {
    return revisions.matchesOpenTabs(affected(open)) && unsaved.equals(unsaved(open));
  }

  public TabRevisions revisions() {
    return revisions;
  }
}
