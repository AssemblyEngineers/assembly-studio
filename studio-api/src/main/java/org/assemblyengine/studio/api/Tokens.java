package org.assemblyengine.studio.api;

import java.awt.Color;
import java.awt.Font;

/// Resolves Studio's named colors, fonts and sizes on the EDT. Keep token names and resolve
/// theme-dependent values when painting, or refresh stored values on a theme switch.
public interface Tokens {
  /// Resolves the same color names used by [Viewport.Primitive] and [ProfileSource.Line].
  ///
  /// @param name the token name, such as `earth-cut` or `earth-fill`
  /// @return the color in the current theme, with its alpha channel
  /// @throws IllegalArgumentException if there is no color token with this name
  Color color(String name);

  /// Resolves the typography token using Studio's current look and feel.
  ///
  /// @param name a typography token name, such as `ui-caption`
  /// @return the font with the requested family, size and weight
  /// @throws NullPointerException if there is no typography token with this name
  Font type(String name);

  /// Resolves a spacing, radius, size or stroke token.
  ///
  /// @param name the token name, such as `space-8`
  /// @return the size in pixels at 100 percent scale
  /// @throws NullPointerException if there is no size token with this name
  int size(String name);

  /// Subscribes to theme switches. Resolve initial values separately.
  ///
  /// @param changed the callback invoked on the EDT after the new theme is installed
  /// @return a registration that removes this subscription
  Registration listen(Runnable changed);
}
