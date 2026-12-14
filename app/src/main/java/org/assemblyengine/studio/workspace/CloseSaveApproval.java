package org.assemblyengine.studio.workspace;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.workspace.EditorPanel.Tab;

/// Freezes the buffer revisions approved by the close prompt. A reopened tab or a replacement
/// document needs its own approval even when its path and text match.
final class CloseSaveApproval {
  private final Map<Tab, Revision> revisions;

  private CloseSaveApproval(Map<Tab, Revision> revisions) {
    this.revisions = Map.copyOf(revisions);
  }

  static CloseSaveApproval capture(List<Tab> tabs) {
    var revisions = new HashMap<Tab, Revision>();
    for (var tab : tabs) {
      var buffer = tab.buffer;
      revisions.put(tab, new Revision(buffer.document(), buffer.editRevision(), buffer.liveText()));
    }
    return new CloseSaveApproval(revisions);
  }

  boolean matchesOpenTabs(List<Tab> tabs) {
    return tabs.size() == revisions.size() && tabs.stream().allMatch(this::includes);
  }

  boolean includes(Tab tab) {
    if (tab == null) return false;
    var revision = revisions.get(tab);
    return revision != null && revision.matches(tab.buffer);
  }

  private record Revision(StudioDocument document, long number, String text) {
    boolean matches(EditorBuffer buffer) {
      // A synchronous check can see updated Swing text before the document event advances revision.
      return buffer.document() == document
          && buffer.editRevision() == number
          && buffer.liveText().equals(text);
    }
  }
}
