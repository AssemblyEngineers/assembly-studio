package org.assemblyengine.studio.workspace.command;

import java.awt.Component;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.studio.ui.FilePickers;
import org.jspecify.annotations.Nullable;

/// Asks for a file or a folder. A test replaces it, since a chooser needs a person.
public interface FileBrowser {
  /// The choosers of the platform.
  FileBrowser CHOOSERS =
      new FileBrowser() {
        public Optional<Path> folder(
            Component parent, String title, String result, @Nullable Path start) {
          return FilePickers.folder(parent, title, result, start);
        }

        public Optional<Path> file(
            Component parent,
            String title,
            String result,
            @Nullable Path start,
            @Nullable String extension) {
          return extension == null
              ? FilePickers.file(parent, title, result, start)
              : FilePickers.file(parent, title, result, start, extension);
        }
      };

  Optional<Path> folder(Component parent, String title, String result, @Nullable Path start);

  Optional<Path> file(
      Component parent,
      String title,
      String result,
      @Nullable Path start,
      @Nullable String extension);

  /// Asks for the engine, which is a folder or the `ae` file in it. A test that has no engine to
  /// choose gives the folder it would.
  default Optional<Path> engine(Component parent, String title) {
    return file(parent, title, "Use this engine", null, null);
  }
}
