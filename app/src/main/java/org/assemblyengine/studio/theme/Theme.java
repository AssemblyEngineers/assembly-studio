package org.assemblyengine.studio.theme;

/// One of the design system's three themes.
///
/// Each constant carries the id that `tokens.json` keys its per-theme values by, so a theme chosen
/// here always has a full set of token values to install.
public enum Theme {
  DARK("dark", "Dark"),
  LIGHT("light", "Light"),
  HIGH_CONTRAST("hc", "High contrast");

  private final String id;
  private final String label;

  Theme(String id, String label) {
    this.id = id;
    this.label = label;
  }

  /// The id `tokens.json` uses for this theme, such as `dark` or `hc`.
  public String id() {
    return id;
  }

  /// The name the View menu shows for this theme, in sentence case.
  public String label() {
    return label;
  }

  /// Whether the theme has light text on dark surfaces.
  ///
  /// High contrast counts as dark: it is built on black, and the look and feel picks its dark base
  /// for it.
  public boolean isDark() {
    return this != LIGHT;
  }

  /// Finds the theme with the given `tokens.json` id.
  ///
  /// @throws IllegalArgumentException if no theme has that id
  public static Theme byId(String id) {
    for (var theme : values()) {
      if (theme.id.equals(id)) {
        return theme;
      }
    }

    throw new IllegalArgumentException("Unknown theme: " + id + ". Use dark, light or hc.");
  }
}
