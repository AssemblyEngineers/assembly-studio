package org.assemblyengine.studio.workspace.site;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.assemblyengine.studio.documents.StudioDocument;
import org.jspecify.annotations.Nullable;

/// Builds a short recovery message for a failed local reload.
final class ReloadFailureMessage {

  private ReloadFailureMessage() {}

  static String create(Path target, IOException error) {
    var context = reason(error);
    return "Studio couldn’t reload "
        + target.getFileName()
        + ".\n"
        + "Your unsaved edits are still in the editor."
        + (context == null ? "" : "\n" + context);
  }

  private static @Nullable String reason(IOException error) {
    if (error instanceof StudioDocument.SiteFileFailure) return error.getMessage();
    if (error instanceof NoSuchFileException || error.getCause() instanceof NoSuchFileException)
      return "Restore the file to reload it.";
    if (error instanceof AccessDeniedException) return "Restore access to the file.";
    if (error.getCause() instanceof CharacterCodingException)
      return "Save the file as UTF-8 before reloading it.";
    return null;
  }
}
