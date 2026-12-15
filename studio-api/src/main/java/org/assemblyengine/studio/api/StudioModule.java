package org.assemblyengine.studio.api;

/// Entry point named by the extension's `studio.entry` in `component.json`. Supply a public
/// implementation with a public no-argument constructor. Studio creates one instance per loaded
/// site session and starts and closes it on the EDT, including cleanup after a failed start.
public interface StudioModule extends AutoCloseable {
  /// The major version of the binary contract.
  int API_LEVEL = 1;

  /// The current API version to use for `studio.api` in `component.json` when building against this
  /// contract.
  String API_VERSION = API_LEVEL + ".8.0";

  /// Registers contributions and starts site-scoped work. Send blocking work through
  /// [StudioContext#background()] so startup returns promptly.
  ///
  /// @param context the host-owned context for this instance's services and contributions
  void start(StudioContext context);

  /// Releases resources this module owns outside the context. Handle a partially completed
  /// [#start(StudioContext)]. Studio closes the context after this method returns or throws.
  @Override
  void close();
}
