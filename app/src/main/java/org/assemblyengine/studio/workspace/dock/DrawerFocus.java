package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import javax.swing.JComponent;

/// Where focus goes when the person chooses a drawer tab: back to the control they last used in
/// that pane, such as the filter they were typing in or the run they had selected, rather than the
/// pane's first control. Only choosing the tab moves focus; a tab shown for them leaves focus
/// alone.
public final class DrawerFocus {
  private static final String KEY = "studio.drawerFocus";

  private DrawerFocus() {}

  /// Makes `pane` return focus with `restore` when its tab is chosen.
  public static void install(JComponent pane, Runnable restore) {
    pane.putClientProperty(KEY, restore);
  }

  /// Returns focus to where it was in `pane`.
  ///
  /// @return false when the pane is not a drawer pane, so the host focuses it as any other
  public static boolean restore(Component pane) {
    if (!(pane instanceof JComponent component)
        || !(component.getClientProperty(KEY) instanceof Runnable restore)) return false;
    restore.run();
    return true;
  }
}
