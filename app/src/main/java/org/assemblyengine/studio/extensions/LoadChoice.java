package org.assemblyengine.studio.extensions;

/// What someone answered when Studio asked whether to load an extension's module.
public enum LoadChoice {
  /// Load it, and remember that.
  LOAD,
  /// Leave it out, and remember that.
  DO_NOT_LOAD,
  /// The question was closed without a choice. The module stays out of the windows that asked, and
  /// the next open asks again.
  NONE;

  static LoadChoice of(boolean load) {
    return load ? LOAD : DO_NOT_LOAD;
  }
}
