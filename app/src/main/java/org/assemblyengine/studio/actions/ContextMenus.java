package org.assemblyengine.studio.actions;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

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
  /// The client property of a menu's header row, which holds the name of what the menu acts on.
  public static final String HEADER = "studio.menuHeader";

  /// What a menu acts on: its name, such as an element's, and optional quiet detail, such as the
  /// element's kind or size.
  public record Header(String name, @Nullable String detail) {
    public Header {
      if (name == null || name.isBlank()) throw new IllegalArgumentException("a header has a name");
    }

    /// A header of `name` alone, or null when there is no name.
    public static @Nullable Header of(@Nullable String name) {
      return name == null ? null : new Header(name, null);
    }
  }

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
  public static @Nullable JPopupMenu build(
      String name, ActionContext context, JComponent target, List<List<String>> groups) {
    return build(name, context, target, null, groups, List.of());
  }

  /// A menu of `groups` and then `submenus` for `target`, led by `header` when it is not null, or
  /// null when no group or submenu offers any row. The header alone is not a menu.
  ///
  /// @param header what the menu acts on, such as an element's name, shown as a title that cannot
  ///   be chosen
  /// @throws IllegalArgumentException if any id names a command that changes a world
  public static @Nullable JPopupMenu build(
      String name,
      ActionContext context,
      JComponent target,
      @Nullable String header,
      List<List<String>> groups,
      List<Submenu> submenus) {
    return titled(name, context, target, Header.of(header), groups, submenus);
  }

  /// A menu as [#build(String, ActionContext, JComponent, String, List, List)] builds it, led by a
  /// header that may carry detail beside the name. It has its own name so that a literal null
  /// header still picks one method.
  public static @Nullable JPopupMenu titled(
      String name,
      ActionContext context,
      JComponent target,
      @Nullable Header header,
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

  /// An empty menu card named `name` for a screen reader, with the corners, shadow and least width
  /// every context menu shares. The Layout menu uses it too, so a dropdown and a right-click menu
  /// read as the same card.
  public static JPopupMenu popup(String name) {
    var menu = new MenuCard();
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
  private static @Nullable JMenu submenu(
      Submenu submenu, ActionContext context, JComponent target) {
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

  /// The name of what the menu acts on as the menu's title: the face used for names at title weight
  /// in primary text, its detail quiet beside it, and a separator below. The row is a plain panel
  /// rather than a disabled menu item, so it reads as a title instead of a command that cannot run,
  /// and the arrow keys and the pointer pass over it, since a popup moves only between its menu
  /// elements. Its text starts where the rows' labels start.
  private static void addHeader(JPopupMenu menu, Header header) {
    var row = new StudioPanel();
    row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
    row.setOpaque(false);
    row.setFocusable(false);
    var name = StudioTheme.fg(new JLabel(header.name()), "text-primary");
    name.setFont(StudioTheme.font("code").deriveFont(Font.BOLD));
    row.add(name);
    String spoken = header.name();
    if (header.detail() != null && !header.detail().isBlank()) {
      row.add(Box.createHorizontalStrut(UIScale.scale(StudioTheme.px("space-8"))));
      var detail = StudioTheme.fg(new JLabel(header.detail()), "text-secondary");
      detail.setFont(StudioTheme.font("ui-small"));
      row.add(detail);
      spoken = header.name() + ", " + header.detail();
    }
    row.add(Box.createHorizontalGlue());
    row.setBorder(headerInsets());
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    row.putClientProperty(HEADER, header.name());
    row.getAccessibleContext().setAccessibleName(spoken);
    menu.insert(row, 0);
    menu.insert(new JPopupMenu.Separator(), 1);
  }

  /// Room around the header that lines its text up with the labels of the rows below. FlatLaf keeps
  /// an icon column at the start of every row, whether or not a row has an icon, so the labels
  /// start after the row's margin, that column and the gap after it.
  private static EmptyBorder headerInsets() {
    var margin = new JMenuItem().getInsets();
    var icon = UIManager.getDimension("MenuItem.minimumIconSize");
    int column = icon == null ? 0 : UIScale.scale(icon.width);
    int gap = UIScale.scale(UIManager.getInt("MenuItem.iconTextGap"));
    int room = UIScale.scale(StudioTheme.px("space-4"));
    return new EmptyBorder(
        margin.top + room, margin.left + column + gap, margin.bottom + room, margin.right);
  }

  /// The name in a menu's header, or null when the menu has none.
  public static @Nullable String header(@Nullable JPopupMenu menu) {
    if (menu == null || menu.getComponentCount() == 0) return null;
    return menu.getComponent(0) instanceof JComponent row
            && row.getClientProperty(HEADER) instanceof String name
        ? name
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

  /// A menu at least `menu-min-width` wide. A menu of two short rows is otherwise a narrow strip
  /// beside the others, and its rows' highlights read as buttons rather than menu rows.
  private static final class MenuCard extends JPopupMenu {
    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      if (!isPreferredSizeSet()) {
        size.width = Math.max(size.width, UIScale.scale(StudioTheme.px("menu-min-width")));
      }
      return size;
    }
  }
}
