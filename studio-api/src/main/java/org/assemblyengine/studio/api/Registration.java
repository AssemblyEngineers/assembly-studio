package org.assemblyengine.studio.api;

/// An owned registration or request. Closing early is allowed and repeated close is harmless. The
/// owning context also closes it; no callback may arrive after close returns on the EDT.
public interface Registration extends AutoCloseable {
  @Override
  void close();
}
