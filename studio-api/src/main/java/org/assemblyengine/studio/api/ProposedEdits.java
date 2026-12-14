package org.assemblyengine.studio.api;

import java.util.List;

/// Requests for local design changes. Studio validates paths and original content, and owns review
/// and undo. Neither route saves to a world. There is no bypass for arbitrary direct file writes.
/// Changes are limited to checkpoint-covered `.ae` design files and the site's named data files.
/// Other paths are refused explicitly so review and undo never promise a restore they cannot make.
public interface ProposedEdits {
  /// Previews the complete proposal under a checkpoint for explicit accept or reject.
  void review(Proposal proposal);

  /// Only this module's active tool can request this route; the complete edit becomes one undo step
  /// through Studio's workspace undo command. Session eligibility is not Engine provenance.
  /// Requests made synchronously inside a tool finish listener join that drawing's undo step.
  void oneUndoStep(String toolId, Proposal proposal);

  /// An atomic proposed change set. All paths are site-relative and checked by Studio.
  record Proposal(String title, List<Change> changes) {
    public Proposal {
      changes = List.copyOf(changes);
    }
  }

  /// Supported local file operations, including job-created files and conditional renames.
  sealed interface Change permits Replace, Create, Rename, Delete {}

  /// Replaces a complete document only if the captured original text still matches.
  record Replace(String file, String expectedText, String text) implements Change {}

  /// Creates a previously absent local document, subject to review or the active tool's undo step.
  record Create(String file, String text) implements Change {}

  /// Renames a local file; ignoreIfExists preserves an existing destination rather than
  /// overwriting.
  record Rename(String from, String to, boolean ignoreIfExists) implements Change {}

  /// Deletes a local file only if its original text still matches, with review and undo ownership.
  record Delete(String file, String expectedText) implements Change {}
}
