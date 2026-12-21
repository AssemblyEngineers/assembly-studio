package org.assemblyengine.studio.actions;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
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
///
/// A right-click menu never offers a command that changes a world. Such a command starts its
/// confirmation from the pane that shows what it will do, and a menu opened under the pointer is
/// one stray click from running it, so [#build] refuses one with an exception rather than leave the
/// rule to each caller.
public final class ContextMenus {
  /// The client property that marks a menu's header row, which names what the menu acts on.
  public static final String HEADER = "studio.menuHeader";

  /// A submenu of a context menu, such as the preview's Show. An id of `-` separates two groups.
  public record Submenu(String title, List<String> ids) {
    public Submenu {
      ids = List.copyOf(ids);
    }
  }

  /// The key that opens a component's menu as the right button would, besides Shift+F10.
  private static final String OPEN = "studio.openContextMenu";

  private static final String SEPARATOR = "-";

  private ContextMenus() {}

  /// A menu of `groups` for `target`, or null when no group offers any row.
  ///
  /// @param name what a screen reader calls the menu, such as "Actions for east.ae"
  public static JPopupMenu build(
      String name, ActionContext context, JComponent target, List<List<String>> groups) {
    return build(name, context, target, null, groups, List.of());
  }

  /// A menu of `groups` and then `submenus` for `target`, led by `header` when it is not null, or
  /// null when no group or submenu offers any row. The header alone is not a menu.
  ///
  /// @param header what the menu acts on, such as an element's name, shown as a row that cannot be
  ///   chosen
  /// @throws IllegalArgumentException if any id names a command that changes a world
  public static JPopupMenu build(
      String name,
      ActionContext context,
      JComponent target,
      String header,
      List<List<String>> groups,
      List<Submenu> submenus) {
    for (var group : groups) refuseWorldChanges(context, group);
    for (var submenu : submenus) refuseWorldChanges(context, submenu.ids());
    var menu = popup(name);
    for (var group : groups) {
      var offered = offered(context, group);
      if (offered.isEmpty()) continue;
      if (menu.getComponentCount() > 0) menu.addSeparator();
      var radios = new ButtonGroup();
      for (var id : offered) {
        var item = MenuBars.contextItem(id, context, target);
        if (item instanceof JRadioButtonMenuItem radio) radios.add(radio);
        menu.add(item);
      }
    }
    for (var submenu : submenus) {
      var built = submenu(submenu, context, target);
      if (built == null) continue;
      if (menu.getComponentCount() > 0) menu.addSeparator();
      menu.add(built);
    }
    if (menu.getComponentCount() == 0) return null;
    if (header != null) addHeader(menu, header);
    return menu;
  }

  /// Whether `id` names a command that changes a world, built in or from an extension.
  public static boolean changesWorld(ActionContext context, String id) {
    var action = Actions.has(id) ? Actions.get(id) : context.siteActions().find(id).orElse(null);
    return action != null && action.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD;
  }

  private static void refuseWorldChanges(ActionContext context, List<String> ids) {
    for (var id : ids) {
      if (changesWorld(context, id))
        throw new IllegalArgumentException("a right-click menu never offers a world change: " + id);
    }
  }

  private static List<String> offered(ActionContext context, List<String> ids) {
    return ids.stream()
        .filter(id -> id.equals(SEPARATOR) || Availability.hidden(context, id) == null)
        .toList();
  }

  private static JPopupMenu popup(String name) {
    var menu = new JPopupMenu();
    menu.putClientProperty(
        FlatClientProperties.POPUP_BORDER_CORNER_RADIUS, StudioTheme.px("radius-lg"));
    menu.putClientProperty(
        FlatClientProperties.POPUP_DROP_SHADOW_PAINTED,
        StudioTheme.current() != Theme.HIGH_CONTRAST);
    menu.getAccessibleContext().setAccessibleName(name);
    return menu;
  }

  /// A submenu of the ids it offers here, or null when it offers none. A separator shows only
  /// between two offered rows.
  private static JMenu submenu(Submenu submenu, ActionContext context, JComponent target) {
    var menu = new JMenu(submenu.title());
    boolean separate = false;
    for (var id : offered(context, submenu.ids())) {
      if (id.equals(SEPARATOR)) {
        separate = menu.getMenuComponentCount() > 0;
        continue;
      }
      if (separate) menu.addSeparator();
      separate = false;
      menu.add(MenuBars.contextItem(id, context, target));
    }
    return menu.getMenuComponentCount() == 0 ? null : menu;
  }

  /// The name of what the menu acts on, in the face used for names, as a row a pointer or the arrow
  /// keys pass over. A separator sets it apart from the commands.
  private static void addHeader(JPopupMenu menu, String header) {
    var row = new JMenuItem(header);
    row.setEnabled(false);
    row.setFont(StudioTheme.font("code"));
    row.putClientProperty(HEADER, Boolean.TRUE);
    row.getAccessibleContext().setAccessibleName(header);
    menu.insert(row, 0);
    menu.insert(new JPopupMenu.Separator(), 1);
  }

  /// The header row's text, or null when the menu has none.
  public static String header(JPopupMenu menu) {
    if (menu == null || menu.getComponentCount() == 0) return null;
    return menu.getComponent(0) instanceof JMenuItem row
            && Boolean.TRUE.equals(row.getClientProperty(HEADER))
        ? row.getText()
        : null;
  }

  /// The action ids of a menu's rows in order, with "-" for each separator, as a test reads them. A
  /// submenu reads as its title followed by ":", and the header row and its separator are left out.
  public static List<String> ids(JPopupMenu menu) {
    var ids = new ArrayList<String>();
    if (menu == null) return ids;
    var parts = menu.getComponents();
    int start = header(menu) == null ? 0 : 2;
    for (int index = start; index < parts.length; index++) {
      Component part = parts[index];
      if (part instanceof JPopupMenu.Separator) ids.add(SEPARATOR);
      else if (part instanceof JMenu submenu) ids.add(submenu.getText() + ":");
      else if (part instanceof JMenuItem item
          && item.getClientProperty("studio.actionId") instanceof String id) ids.add(id);
    }
    return ids;
  }

  /// Every action id a menu offers, its submenus' included, as a test checks them.
  public static List<String> allIds(JPopupMenu menu) {
    var ids = new ArrayList<String>();
    if (menu == null) return ids;
    collect(menu.getComponents(), ids);
    return ids;
  }

  private static void collect(Component[] parts, List<String> ids) {
    for (var part : parts) {
      if (part instanceof JMenu submenu) collect(submenu.getMenuComponents(), ids);
      else if (part instanceof JMenuItem item
          && item.getClientProperty("studio.actionId") instanceof String id) ids.add(id);
    }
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
