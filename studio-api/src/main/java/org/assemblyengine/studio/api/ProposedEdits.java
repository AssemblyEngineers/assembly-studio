package org.assemblyengine.studio.api;

import java.util.List;

/// Requests to change local design files and named data files under Studio's review or undo. Studio
/// accepts only files covered by the site's design checkpoint. Use slash-separated site-relative
/// paths without empty, dot or parent segments. Paths through symbolic links and files belonging to
/// a solve are refused.
public interface ProposedEdits {
  /// Queues a proposal for review. Studio checks the targets and saves the draft locally under a
  /// checkpoint. Accept keeps those changes and Reject asks Studio to restore the checkpoint. The
  /// method returns before review opens. Studio reports refusals in the workspace.
  ///
  /// @param proposal the whole edit to review
  /// @throws IllegalStateException if the service is closed or the caller is off the EDT
  void review(Proposal proposal);

  /// Queues one edit for Studio's workspace undo history. Only this module's active tool can
  /// request it. Make the request directly in a [Viewport.ToolRegistration#listenFinished] callback
  /// to join the drawing's undo step. Studio can refuse the edit if the tool, engine connection or
  /// target files change during preparation.
  ///
  /// @param toolId the active tool's module-local [Viewport.Tool#id()]
  /// @param proposal the whole edit to apply
  /// @throws IllegalArgumentException if the tool ID is null or blank
  /// @throws IllegalStateException if the service is closed or the caller is off the EDT
  void oneUndoStep(String toolId, Proposal proposal);

  /// A change set Studio validates as a whole. Operations are evaluated in list order against the
  /// effective documents, including open buffers and the effects of earlier operations in the same
  /// list. Studio refuses a proposal with no net change.
  ///
  /// @param title the builder-facing title for review
  /// @param changes an immutable copy of the ordered operations
  record Proposal(String title, List<Change> changes) {
    /// Captures the operations without reading or validating their target files.
    ///
    /// @param title the builder-facing title for review
    /// @param changes the operations in application order
    /// @throws NullPointerException if the list or any operation is null
    public Proposal {
      changes = List.copyOf(changes);
    }
  }

  /// File operations evaluated against complete documents. Studio validates permissions and content
  /// when it processes the proposal.
  sealed interface Change permits Replace, Create, Rename, Delete {}

  /// Replaces a complete document if its text still matches the expected version.
  ///
  /// @param file the site-relative document path
  /// @param expectedText the entire expected document, including unsaved text if it is open
  /// @param text the complete replacement document
  record Replace(String file, String expectedText, String text) implements Change {}

  /// Creates a local document at an unoccupied path.
  ///
  /// @param file the site-relative path for the new document
  /// @param text the complete initial contents, which may be empty
  record Create(String file, String text) implements Change {}

  /// Moves a document's effective text to a new path.
  ///
  /// @param from the site-relative path of an existing document
  /// @param to the site-relative destination
  /// @param ignoreIfExists if true and the destination exists, keep both documents and continue
  ///   with the remaining operations. If false, an existing destination refuses the proposal.
  record Rename(String from, String to, boolean ignoreIfExists) implements Change {}

  /// Deletes a document if its text still matches the expected version.
  ///
  /// @param file the site-relative document path
  /// @param expectedText the entire expected document, including unsaved text if it is open
  record Delete(String file, String expectedText) implements Change {}
}
