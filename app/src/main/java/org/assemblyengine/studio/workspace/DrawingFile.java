package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.jspecify.annotations.Nullable;

/// The design file a drawing tool adds elements to.
///
/// That is the open file when it can hold elements. Otherwise it is the last such file the editor
/// showed, so opening a notes file or a snapshot keeps drawing into the design file the builder was
/// working in.
final class DrawingFile {
  private @Nullable Path assembly;
  private @Nullable Path last;

  DrawingFile(@Nullable Path assembly) {
    this.assembly = assembly;
  }

  void useAssembly(Path assembly) {
    this.assembly = assembly;
    last = null;
  }

  /// Notes the file the editor now shows, or null.
  void shown(@Nullable Path file) {
    if (file != null && DesignFiles.acceptsElements(file, assembly)) last = file;
  }

  /// The file to draw into when `open` is the editor's file, as the Engine names paths, or null.
  @Nullable String enginePath(@Nullable Path open) {
    var file = open != null && DesignFiles.acceptsElements(open, assembly) ? open : last;
    // Engine paths use forward slashes on every platform.
    return file == null ? null : file.toString().replace(file.getFileSystem().getSeparator(), "/");
  }
}
