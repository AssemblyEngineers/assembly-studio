package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.extensions.ExtensionRecovery;

/// Editor-wide state derived from buffer edits. Only the immutable recovery list crosses threads,
/// so a recovery request can read it without waiting for the event thread.
final class EditorEditingState {
  private final Path root;
  private final Map<Path, ExtensionRecovery.Copy> unsaved = new LinkedHashMap<>();
  private volatile List<ExtensionRecovery.Copy> recovery = List.of();
  private long designRevision;
  private int replacements;

  EditorEditingState(Path root) {
    this.root = root;
  }

  long designRevision() {
    return designRevision;
  }

  void designEdited() {
    designRevision++;
  }

  void updateRecovery(Path file, String text, boolean dirty) {
    if (!dirty) {
      removeRecovery(file);
      return;
    }
    var previous = unsaved.get(file);
    // Strings are cached per edit revision. An ordinary refresh has the same instance.
    if (previous != null && previous.text() == text) return;
    unsaved.put(file, new ExtensionRecovery.Copy(root.resolve(file).normalize(), text));
    recovery = List.copyOf(unsaved.values());
  }

  void removeRecovery(Path file) {
    if (unsaved.remove(file) != null) recovery = List.copyOf(unsaved.values());
  }

  List<ExtensionRecovery.Copy> recoverySnapshots() {
    return recovery;
  }

  void clearRecovery() {
    unsaved.clear();
    recovery = List.of();
  }

  /// A programmatic replacement may move the caret while the document is between two versions. It
  /// can update status, but it must not select an element until the replacement has finished.
  void replaceText(Runnable change) {
    replacements++;
    try {
      change.run();
    } finally {
      replacements--;
    }
  }

  boolean replacingText() {
    return replacements != 0;
  }
}
