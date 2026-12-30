package org.assemblyengine.studio.workspace.dock;

import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.settings.SiteState;
import org.jspecify.annotations.Nullable;

/// Where a site's window opens: where it last was, on the screen it was on, kept inside the part of
/// that screen windows may use. A window whose screen is gone, or whose site never saved a place,
/// opens where Studio places a new window.
public final class WindowPlacement {
  private WindowPlacement() {}

  /// A screen as the desktop offers it.
  ///
  /// @param bounds its whole bounds, which tell it apart from the other screens
  /// @param usable the part windows may use, without the menu bar and the Dock
  public record Screen(Rectangle bounds, Rectangle usable) {}

  /// The screens attached now; none without a display.
  public static List<Screen> screens() {
    if (GraphicsEnvironment.isHeadless()) return List.of();
    var toolkit = Toolkit.getDefaultToolkit();
    var screens = new ArrayList<Screen>();
    for (var device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
      var configuration = device.getDefaultConfiguration();
      var bounds = configuration.getBounds();
      var insets = toolkit.getScreenInsets(configuration);
      var usable =
          new Rectangle(
              bounds.x + insets.left,
              bounds.y + insets.top,
              bounds.width - insets.left - insets.right,
              bounds.height - insets.top - insets.bottom);
      screens.add(new Screen(bounds, usable));
    }
    return List.copyOf(screens);
  }

  /// The window as a site saves it, on the screen that holds most of it, or null when no screen
  /// holds any of it.
  public static SiteState.@Nullable Window remembered(
      @Nullable Rectangle window, List<Screen> screens) {
    if (window == null || window.isEmpty()) return null;
    Screen holding = null;
    long most = 0;
    for (var screen : screens) {
      var shared = window.intersection(screen.bounds());
      long area = shared.isEmpty() ? 0 : (long) shared.width * shared.height;
      if (area > most) {
        most = area;
        holding = screen;
      }
    }
    return holding == null ? null : new SiteState.Window(bounds(window), bounds(holding.bounds()));
  }

  /// The bounds a site's window opens at, or null for the default placement: nothing was saved, or
  /// the screen it was on is gone. A window larger than its screen's usable part shrinks to it, and
  /// one partly off it moves onto it.
  public static @Nullable Rectangle restored(
      SiteState.@Nullable Window saved, List<Screen> screens) {
    if (saved == null) return null;
    var screen = rectangle(saved.screen());
    for (var candidate : screens)
      if (candidate.bounds().equals(screen))
        return within(rectangle(saved.bounds()), candidate.usable());
    return null;
  }

  /// Where a window goes back to when only its bounds were kept, as a floating pane's are: on the
  /// screen that holds most of them, moved and shrunk as [#restored] does. Null when no screen
  /// holds any of them, for the default placement.
  public static @Nullable Rectangle returned(@Nullable Rectangle window, List<Screen> screens) {
    return restored(remembered(window, screens), screens);
  }

  private static Rectangle within(Rectangle window, Rectangle usable) {
    int width = Math.min(window.width, usable.width);
    int height = Math.min(window.height, usable.height);
    int x = Math.clamp(window.x, usable.x, usable.x + usable.width - width);
    int y = Math.clamp(window.y, usable.y, usable.y + usable.height - height);
    return new Rectangle(x, y, width, height);
  }

  private static SiteState.Bounds bounds(Rectangle rectangle) {
    return new SiteState.Bounds(rectangle.x, rectangle.y, rectangle.width, rectangle.height);
  }

  private static Rectangle rectangle(SiteState.Bounds bounds) {
    return new Rectangle(bounds.x(), bounds.y(), bounds.width(), bounds.height());
  }
}
