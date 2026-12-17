package org.assemblyengine.studio.workspace.editor;

import java.util.function.Consumer;

/// The design files open for editing, as work that must start from saved files sees them: a plan,
/// or an extension's solve. The editor is the one in Studio.
public interface DesignDocuments {
  /// Whether a design file has edits that are not saved.
  boolean hasUnsavedDesignFiles();

  /// Saves every design file with edits, then gives the outcome on the event thread.
  void saveDesignFiles(Consumer<EditorPanel.SaveOutcome> done);

  /// Whether the editor is saving, reloading, formatting or opening a file now.
  boolean isBusy();

  /// Whether a save would be refused now: the editor is closed, busy or locked for formatting.
  boolean fileOperationBlocked();

  /// Counts the edits made to design files, so a request can tell whether they changed since.
  long designEditGeneration();
}
