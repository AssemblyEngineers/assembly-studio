package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.workspace.EditorPanel.Tab;

/// A restore can discard only the open revisions covered by the confirmation. Other tabs can change
/// during the dialog. Typing after approval belongs to the builder, even while the worker is
/// replacing the saved file.
final class RestoreApproval {
  private final Set<Path> affected;
  private final TabRevisions revisions;
  private final List<Path> unsaved;

  RestoreApproval(EditorPanel editor, Restoration plan) {
    affected =
        Stream.concat(plan.written().stream(), plan.deleted().stream())
            .map(Path::of)
            .collect(Collectors.toUnmodifiableSet());
    revisions = TabRevisions.capture(tabs(editor));
    unsaved = editor.dirtyFiles().stream().filter(affected::contains).toList();
  }

  private List<Tab> tabs(EditorPanel editor) {
    return editor.openTabs().stream().filter(tab -> affected.contains(tab.editor.file())).toList();
  }

  List<Path> unsaved() {
    return unsaved;
  }

  boolean current(EditorPanel editor) {
    return revisions.matchesOpenTabs(tabs(editor))
        && unsaved.equals(editor.dirtyFiles().stream().filter(affected::contains).toList());
  }

  TabRevisions revisions() {
    return revisions;
  }
}
