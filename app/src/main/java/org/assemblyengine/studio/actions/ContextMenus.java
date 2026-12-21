package org.assemblyengine.studio.actions;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;

/// Builds the right-click menu of a row from groups of action ids.
///
/// Every row goes through [MenuBars#contextItem], so it shows its shortcut, stays in place when it
/// cannot run and says why in its tooltip and accessible description. A group lists the ids in the
/// order the row's menu offers them; groups are separated by a line and an empty group leaves no
/// line behind. An id that no surface offers in this site, such as a command a demo leaves out, is
/// dropped rather than shown disabled, since nothing the person does would make it run here.
public final class ContextMenus {
  /// The key that opens a component's menu as the right button would, besides Shift+F10.
  private static final String OPEN = "studio.openContextMenu";

  private ContextMenus() {}

  /// A menu of `groups` for `target`, or null when no group offers any row.
  ///
  /// @param name what a screen reader calls the menu, such as "Actions for east.ae"
  public static JPopupMenu build(
      String name, ActionContext context, JComponent target, List<List<String>> groups) {
    var menu = new JPopupMenu();
    menu.putClientProperty(
        FlatClientProperties.POPUP_BORDER_CORNER_RADIUS, StudioTheme.px("radius-lg"));
    menu.putClientProperty(
        FlatClientProperties.POPUP_DROP_SHADOW_PAINTED,
        StudioTheme.current() != Theme.HIGH_CONTRAST);
    menu.getAccessibleContext().setAccessibleName(name);
    for (var group : groups) {
      var offered = group.stream().filter(id -> Availability.hidden(context, id) == null).toList();
      if (offered.isEmpty()) continue;
      if (menu.getComponentCount() > 0) menu.addSeparator();
      for (var id : offered) menu.add(MenuBars.contextItem(id, context, target));
    }
    return menu.getComponentCount() == 0 ? null : menu;
  }

  /// The action ids of a menu's rows in order, with "-" for each separator, as a test reads them.
  public static List<String> ids(JPopupMenu menu) {
    var ids = new ArrayList<String>();
    if (menu == null) return ids;
    for (Component part : menu.getComponents()) {
      if (part instanceof JPopupMenu.Separator) ids.add("-");
      else if (part instanceof JMenuItem item
          && item.getClientProperty("studio.actionId") instanceof String id) ids.add(id);
    }
    return ids;
  }

  /// Lets Shift+F10 and the Context Menu key open the menu of the focused row of `component`.
  ///
  /// @param row the bounds of the focused row in the component's coordinates, or null when no row
  ///   has the focus, in which case the keys do nothing
  /// @param open shows the menu with its top left corner at a point in the component
  public static void installKeys(JComponent component, Supplier<Rectangle> row, MenuOpener open) {
    component.getInputMap().put(KeyStroke.getKeyStroke("shift F10"), OPEN);
    component.getInputMap().put(KeyStroke.getKeyStroke("CONTEXT_MENU"), OPEN);
    component
        .getActionMap()
        .put(
            OPEN,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                var bounds = row.get();
                if (bounds != null) open.open(bounds.x, bounds.y + bounds.height);
              }
            });
  }

  /// Shows a row's menu at a point in the component that owns the row.
  @FunctionalInterface
  public interface MenuOpener {
    void open(int x, int y);
  }
}
