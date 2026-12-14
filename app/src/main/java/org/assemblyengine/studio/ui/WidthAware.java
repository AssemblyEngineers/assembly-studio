package org.assemblyengine.studio.ui;

/// A component whose height depends on its width and can be told the width before it is laid out.
interface WidthAware {
  /// The width in pixels the component will get, or 0 to measure it from its place in the dialog.
  void setWidthHint(int width);
}
