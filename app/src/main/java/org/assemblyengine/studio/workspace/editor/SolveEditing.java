package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.jspecify.annotations.Nullable;

/// The editor as accepting a solve uses it: whether it can take the solve now, the open text the
/// solve must match, and the transaction that writes it. The editor is the one in Studio.
public interface SolveEditing {
  /// Counts the edits made to design files, so a solve can tell whether they changed since.
  long designEditGeneration();

  /// Whether an open design file has text that isn't saved.
  boolean hasUnsavedDesignFiles();

  /// The service version of an open document, or null when the file is not open or the engine has
  /// no version of it.
  @Nullable Long openVersion(Path file);

  /// An open file's text, or empty when it is not open. Unlike [#editBuffer] it needs no engine, so
  /// a document listener and the watcher can ask after one has stopped.
  Optional<String> openDesignText(Path file);

  /// Whether the editor can take a solve now, with the reason when it cannot.
  EditorPanel.SolveAdmission solveAdmission();

  /// Accepts one solve, or every proposal of a review set together, as one transaction, answering
  /// `done` on the event thread. Only an admitted transaction calls `done`.
  EditorPanel.SolveAdmission acceptSolvers(
      List<SolverOffer.Request> requests,
      SolverAcceptance.Host host,
      BiConsumer<@Nullable List<SolverOffer>, WorkspaceEditApplier.@Nullable Refused> done);

  /// An open file's text and service version, as a solve acceptance compares them.
  Optional<EditorPanel.EditBuffer> editBuffer(Path file);

  /// The exact open buffers for one guarded check, including unsaved and newly created documents.
  default Map<String, SolverAcceptance.Buffer> solveBuffers() {
    throw new IllegalStateException("Studio can’t read all open documents.");
  }
}
