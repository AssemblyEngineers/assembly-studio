package org.assemblyengine.studio.extensions;

import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;

/// A preview camera that can say which module asked for what it shows. The camera is shared by
/// every module of a site, so only a module's own context knows who is calling.
public interface AttributedCamera extends Workspace.Camera {
  /// Sees through to `element` as [Workspace.Camera#seeThrough] describes, for the module
  /// `extension`.
  Registration seeThrough(String element, String extension);

  @Override
  default Registration seeThrough(String element) {
    return seeThrough(element, "");
  }
}
