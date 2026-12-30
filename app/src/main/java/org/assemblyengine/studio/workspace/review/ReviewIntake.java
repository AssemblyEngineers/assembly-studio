package org.assemblyengine.studio.workspace.review;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;

/// Review as the window's extensions hand work to it: their jobs' results to preview and offer,
/// their edits to review as a named checkpoint, and the checkpoint folders they keep. Every method
/// runs on the event thread.
public interface ReviewIntake {
  /// The previews of the extensions' job results, which their jobs publish data to.
  JobPreviews previews();

  /// Offers the result of the job `jobId` for review, now or once Review is free.
  void offerJob(String jobId);

  /// Registers the extension's checkpoint folder `directory` with the site's proposal until the
  /// returned registration is closed. Folders may not overlap.
  Registration registerCheckpointStore(String directory);

  /// Why the command with this id cannot run now, or null when it can.
  @Nullable String unavailableReason(String id);

  /// Opens an extension's edit for review as a named checkpoint, answering `done` with why it was
  /// refused, if it was.
  void reviewExtension(
      Proposal.NamedSource source,
      WorkspaceEdit edit,
      BooleanSupplier active,
      Consumer<Optional<WorkspaceEditApplier.Refused>> done);
}
