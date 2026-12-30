package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// The editor as an extension's work uses it: the saved design files a job starts from, the open
/// text a module reads and proposes edits against, and the drawing an edit joins as one undoable
/// step. The editor is the one in Studio.
public interface ExtensionEditing extends DesignDocuments {
  /// The text of an open tab, read without the engine or the disk.
  Optional<String> openDesignText(Path file);

  /// An open file's text and service version, captured on the event thread.
  Optional<EditorPanel.EditBuffer> editBuffer(Path file);

  /// A module's share of the drawing in progress, which it must release, or null when none is.
  EditorPanel.@Nullable DrawingEdit joinDrawing();
}
