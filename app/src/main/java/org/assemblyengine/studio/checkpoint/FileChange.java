package org.assemblyengine.studio.checkpoint;

/// A file of a site that differs from a checkpoint.
///
/// @param path the file's path relative to the site, joined with `/`
/// @param kind what happened to the file since the checkpoint
/// @param data whether the file is data (named data or a component store), not a design file
public record FileChange(String path, Kind kind, boolean data) {
  /// What happened to a file since a checkpoint.
  public enum Kind {
    /// The file did not exist then and does now.
    ADDED,
    /// The file existed then and its bytes differ now.
    CHANGED,
    /// The file existed then and is gone.
    DELETED
  }
}
