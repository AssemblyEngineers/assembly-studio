package org.assemblyengine.studio.workspace.editor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// Freezes the buffer revisions covered by a save or restore decision. A reopened tab or a
/// replacement document needs its own approval even when its path and text match.
public final class TabRevisions {
  private final Map<Tab, Revision> revisions;

  private TabRevisions(Map<Tab, Revision> revisions) {
    this.revisions = Map.copyOf(revisions);
  }

  /// Startup recovery may finish after the first tabs have opened. No one has agreed to discard any
  /// typing, including edits the builder undid and could still redo.
  static TabRevisions untouched(List<Tab> tabs) {
    return capture(
        tabs.stream()
            .filter(tab -> tab.buffer.editRevision() == 0 && !tab.buffer.dirty())
            .toList());
  }

  public static TabRevisions capture(List<Tab> tabs) {
    var revisions = new HashMap<Tab, Revision>();
    for (var tab : tabs) {
      var buffer = tab.buffer;
      revisions.put(
          tab,
          new Revision(buffer.document(), buffer.editRevision(), buffer.liveText(), strokes(tab)));
    }
    return new TabRevisions(revisions);
  }

  public boolean matchesOpenTabs(List<Tab> tabs) {
    return tabs.size() == revisions.size() && tabs.stream().allMatch(this::includes);
  }

  boolean containsTab(Tab tab) {
    return revisions.containsKey(tab);
  }

  public boolean includes(@Nullable Tab tab) {
    if (tab == null) return false;
    var revision = revisions.get(tab);
    return revision != null && revision.matches(tab.buffer) && revision.strokes() == strokes(tab);
  }

  private static long strokes(Tab tab) {
    return tab.kit == null ? 0 : tab.kit.strokes();
  }

  private record Revision(StudioDocument document, long number, String text, long strokes) {
    boolean matches(EditorBuffer buffer) {
      // A synchronous check can see updated Swing text before the document event advances revision.
      return buffer.document() == document
          && buffer.editRevision() == number
          && buffer.liveText().equals(text);
    }
  }
}
