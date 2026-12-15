package org.assemblyengine.studio.api;

/// The lifetime handle for a contribution, subscription or request. Studio closes handles owned by
/// a context when the context closes. A module can close a handle sooner to end the associated
/// contribution, subscription or request.
public interface Registration extends AutoCloseable {
  /// Releases this registration on the EDT. Repeated calls are harmless. A callback subject to this
  /// registration can no longer begin once it closes. An in-progress operation may take longer to
  /// stop if the handle requests cancellation.
  @Override
  void close();
}
