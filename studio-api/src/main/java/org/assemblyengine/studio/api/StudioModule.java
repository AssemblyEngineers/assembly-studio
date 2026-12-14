package org.assemblyengine.studio.api;

/// Entry point implemented by a Studio extension, started and closed on the EDT once per site. The
/// host closes the supplied context after shutdown, including after a failed start.
public interface StudioModule extends AutoCloseable {
  /// The supported binary contract level; a different level must not be loaded.
  int API_LEVEL = 1;

  /// The exact semantic version to declare as `studio.api` in `component.json`.
  String API_VERSION = API_LEVEL + ".7.0";

  void start(StudioContext context);

  /// Releases module-owned resources, including resources not registered through the context.
  @Override
  void close();
}
