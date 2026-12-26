package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;

/// What the open tabs made of restored files that the builder has to hear of.
///
/// @param deleted the files a restore deleted whose tabs stayed open, because its approval did not
///   cover them
/// @param unreadable each file whose tab could not be reloaded, with why
public record RestoredTabs(List<Path> deleted, List<String> unreadable) {
  public RestoredTabs {
    deleted = List.copyOf(deleted);
    unreadable = List.copyOf(unreadable);
  }

  /// `outcome`, the account of the restore, with what became of the tabs after it.
  public String addedTo(String outcome) {
    var text = new StringBuilder(outcome);
    for (var file : deleted)
      text.append(' ').append(file.getFileName()).append(TabKits.WAS_DELETED + TabKits.EDITS_KEPT);
    if (!unreadable.isEmpty())
      text.append(" Studio couldn’t reload ").append(String.join(", ", unreadable));
    return text.toString();
  }
}
