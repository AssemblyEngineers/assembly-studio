package org.assemblyengine.studio.workspace;

import java.util.List;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel;

/// Records what a window approved for closing while other windows can still be edited.
record WorkspaceCloseSnapshot(
    List<EditorPanel.CloseSnapshot> designFiles,
    DesignHistory.ParkedDraftSnapshot parkedDrafts,
    List<KitState> kits,
    boolean savingKit) {
  static WorkspaceCloseSnapshot capture(EditorPanel editor, KitPanes kitPanes) {
    var kits =
        kitPanes == null
            ? List.<KitState>of()
            : kitPanes.editors().stream()
                .map(kit -> new KitState(kit, kit.editRevision(), kit.changed()))
                .toList();
    return new WorkspaceCloseSnapshot(
        editor.closeSnapshot(),
        editor.parkedDraftsForClose(),
        kits,
        kitPanes != null && kitPanes.saving());
  }

  // A reopened kit is a new editor even if its file and paint revision match.
  private record KitState(KitEditor editor, long revision, boolean changed) {}
}
