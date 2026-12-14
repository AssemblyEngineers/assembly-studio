package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.extras.FlatSVGIcon;
import javax.swing.Icon;
import org.assemblyengine.studio.theme.StudioTheme;

/// The icon set: square line drawings in one ink, recolored from a token while they paint, so a
/// theme switch needs no new icons.
public final class Icons {
  private static final String RESOURCE_DIRECTORY = "org/assemblyengine/studio/icons/";

  private Icons() {}

  /// An icon at the medium icon size in `text-secondary`.
  ///
  /// @throws IllegalArgumentException if there is no icon with that name
  public static Icon get(String name) {
    return get(name, StudioTheme.px("icon-md"), "text-secondary");
  }

  /// An icon at a given size in pixels, inked with a color token.
  ///
  /// @param name the file name of the icon without its `.svg` extension
  /// @throws IllegalArgumentException if there is no icon with that name
  public static Icon get(String name, int size, String token) {
    var icon = new FlatSVGIcon(RESOURCE_DIRECTORY + name + ".svg", size, size);
    if (!icon.hasFound()) {
      throw new IllegalArgumentException("no icon " + name);
    }

    icon.setColorFilter(new FlatSVGIcon.ColorFilter(color -> StudioTheme.color(token)));
    return icon;
  }
}
