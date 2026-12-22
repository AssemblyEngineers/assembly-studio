package org.assemblyengine.studio.actions;

import java.awt.Component;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;

/// Where the menu of a row or a tab opens: at the pointer's horizontal position, but with its top
/// on the row's bottom edge, so the menu never covers the name of what it acts on.
///
/// A menu opened at the pointer hides the row it belongs to for as long as it is up, and the row's
/// name is what tells the person which file, element or run the commands will touch. When the
/// screen has no room for the menu below the row, it opens above the row instead. Left to itself,
/// Swing would slide a menu that does not fit up over the row, which is the cover this avoids.
///
/// The 3D view and the editor text have no rows, so their menus stay at the pointer and do not use
/// this.
public final class RowMenuPlacement {
  private RowMenuPlacement() {}

  /// Shows `menu` for the row at `row` in `invoker`, under the pointer's `x`.
  ///
  /// @param row the row's bounds in the invoker's coordinates
  /// @param x the pointer's horizontal position in the invoker, or the row's left edge when the
  ///   keyboard opened the menu
  public static void show(JPopupMenu menu, Component invoker, Rectangle row, int x) {
    var at = at(menu, invoker, row, x);
    menu.show(invoker, at.x, at.y);
  }

  /// The point in `invoker` for the menu's top left corner, as [#show] uses it. An invoker that is
  /// not on screen has no screen to fit, so the menu goes below the row.
  public static Point at(JPopupMenu menu, Component invoker, Rectangle row, int x) {
    var screen = usableScreen(invoker);
    if (screen == null) return new Point(x, row.y + row.height);
    var rowOnScreen = new Point(0, row.y);
    SwingUtilities.convertPointToScreen(rowOnScreen, invoker);
    return new Point(x, top(row, menu.getPreferredSize().height, rowOnScreen.y, screen));
  }

  /// The menu's top in the row's coordinates: the row's bottom when the menu fits between it and
  /// the bottom of the screen, otherwise a menu's height above the row's top when it fits there.
  /// When it fits on neither side, it goes below and Swing moves it as far up as the screen needs,
  /// since a menu that the screen cuts off would hide commands rather than a name.
  ///
  /// @param menuHeight the menu's preferred height
  /// @param rowScreenTop the screen position of the row's top edge
  /// @param screen the part of the screen a menu may cover, without the task bar or menu bar
  static int top(Rectangle row, int menuHeight, int rowScreenTop, Rectangle screen) {
    int below = row.y + row.height;
    if (rowScreenTop + row.height + menuHeight <= screen.y + screen.height) return below;
    if (rowScreenTop - menuHeight >= screen.y) return row.y - menuHeight;
    return below;
  }

  /// The screen of `invoker` less its task bar and menu bar, or null when the invoker is not on a
  /// screen. JPopupMenu keeps a menu off those bars too, so a menu that fits here stays where it is
  /// put.
  private static Rectangle usableScreen(Component invoker) {
    if (invoker == null || !invoker.isShowing()) return null;
    GraphicsConfiguration config = invoker.getGraphicsConfiguration();
    if (config == null) return null;
    var screen = new Rectangle(config.getBounds());
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(config);
    screen.x += insets.left;
    screen.y += insets.top;
    screen.width -= insets.left + insets.right;
    screen.height -= insets.top + insets.bottom;
    return screen;
  }
}
