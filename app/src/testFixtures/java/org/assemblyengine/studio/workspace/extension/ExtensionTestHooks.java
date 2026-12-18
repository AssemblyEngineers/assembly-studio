package org.assemblyengine.studio.workspace.extension;

import java.util.function.Consumer;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.review.JobPreviews;
import org.assemblyengine.studio.workspace.run.RunLog;

/// Reaches the extension package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class ExtensionTestHooks {
  private ExtensionTestHooks() {}

  /// Jobs that talk to this client directly, without a language server.
  public static ExtensionJobs extensionJobs(
      String componentId,
      JobClient client,
      DesignDocuments editor,
      RunLog runs,
      JobPreviews previews,
      Consumer<String> status,
      Consumer<Notice> notice,
      Consumer<String> completedJob,
      Runnable changed) {
    return new ExtensionJobs(
        componentId, client, editor, runs, previews, status, notice, completedJob, changed);
  }

  public static DialogScaffold forgetDialog(String name, String fingerprint, Runnable forget) {
    return ExtensionManagement.forgetDialog(name, fingerprint, forget);
  }
}
