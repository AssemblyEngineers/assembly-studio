package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.extensions.ExtensionSession;
import org.jspecify.annotations.Nullable;

/// The extensions a window hosts, as the window itself sees them: the answers it gives its parts,
/// and the lifecycle only the window drives. `NoExtensions` stands for a window that hosts none, so
/// no part has to ask whether there are any.
sealed interface WorkspaceExtensions extends ElementExtensions, ExtensionJobsStatus, AutoCloseable
    permits ExtensionWorkspace, NoExtensions {
  /// The builder trusted the site.
  void trustGranted();

  /// The site's checkpoints have opened.
  void checkpointsOpened();

  /// Gives the modules the window's places, once every one of them exists.
  void mount(ExtensionHost host, ExtensionPlaces places);

  /// The extensions that answer for solves, or null. Before mount, as in a window with none, no
  /// extension owns a solve.
  @Nullable ExtensionWorkspace solving();

  /// The session that loads the modules, or null when the window hosts none.
  @Nullable ExtensionSession session();

  /// Where mounted modules' contributions appear, or null before mount and when there are none.
  @Nullable ExtensionPresentation presentation();

  @Override
  void close();
}
