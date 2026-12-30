package org.assemblyengine.studio.workspace.site;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.assemblyengine.studio.documents.StudioDocument;
import org.jspecify.annotations.Nullable;

/// Builds a short, actionable explanation for a failed local save.
public final class SaveFailureMessage {

  private SaveFailureMessage() {}

  public static String create(Path target, IOException error) {
    var context = reason(error);
    return "Studio couldn’t save "
        + target.getFileName()
        + ".\n"
        + "Your unsaved edits are still in the editor."
        + (context == null ? "" : "\n" + context);
  }

  private static @Nullable String reason(IOException error) {
    if (error instanceof StudioDocument.SiteFileFailure) return error.getMessage();
    if (error instanceof AccessDeniedException)
      return "Restore write permission for the file or its folder.";
    if (error instanceof NoSuchFileException)
      return "Studio couldn’t find the folder for this file.";
    return null;
  }
}
