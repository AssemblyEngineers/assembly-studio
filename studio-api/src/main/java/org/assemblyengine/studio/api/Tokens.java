package org.assemblyengine.studio.api;

import java.awt.Color;
import java.awt.Font;

/// Current Studio design tokens. Query on the EDT when painting or rebuilding after a theme change;
/// never cache theme-specific values for the lifetime of a module or substitute literal
/// colors/sizes.
public interface Tokens {
  /// Resolves a color by name, including `earth-cut` and `earth-fill` for earthwork overlays. The
  /// same names may be supplied directly to [Viewport.Primitive] records.
  Color color(String name);

  Font type(String name);

  int size(String name);

  Registration listen(Runnable changed);
}
