package org.assemblyengine.studio.schematic;

import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.schematic.SchematicView.Mark;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.schematic.Viewport.Cell;
import org.jspecify.annotations.Nullable;

/// Builds the right-click menu. Its groups run as every Studio context menu's do: the run's element
/// first, then moving the view to it, then the view's zoom and its shown roles, then copying.
///
/// Every item acts through the view's own operations, so the menu offers nothing the keyboard and
/// the controls cannot do, and it never changes a design or a world. The element and cell items
/// name the point that was clicked, which no window command can, so they are built here. Zoom is
/// the window's command when the view has one, so it shows its shortcut and why it is unavailable.
final class SchematicMenu {
  private final SchematicView view;

  SchematicMenu(SchematicView view) {
    this.view = view;
  }

  /// The menu for a point.
  ///
  /// @param mark the run under the point, or null over an empty cell
  /// @param cell the cell under the point
  JPopupMenu build(@Nullable Mark mark, Cell cell, int px, int py) {
    var name = mark == null ? null : mark.element();
    var groups = new ArrayList<List<JMenuItem>>();
    if (name != null) groups.add(List.of(item("Select " + name, () -> view.choose(name))));
    groups.add(goToItems(name, cell));
    groups.add(zoomItems(px, py));
    groups.add(roleItems());
    groups.add(copyItems(name, cell));

    var menu = new JPopupMenu();
    for (var group : groups) {
      if (group.isEmpty()) continue;
      if (menu.getComponentCount() > 0) menu.addSeparator();
      group.forEach(menu::add);
    }
    return menu;
  }

  // Frames the element, and switches between Top and Side through this cell.
  private List<JMenuItem> goToItems(@Nullable String name, Cell cell) {
    var items = new ArrayList<JMenuItem>();
    if (name != null)
      items.add(
          item(
              "Frame " + name,
              () -> {
                view.select(name);
                view.frame(name);
              }));
    if (view.mode() == Mode.PLAN)
      items.add(item("Side at Z " + cell.z(), () -> view.showSectionAt(cell.z())));
    else items.add(item("Top at Y " + cell.y(), () -> view.showPlanAt(cell.y())));
    return items;
  }

  private List<JMenuItem> zoomItems(int px, int py) {
    return List.of(
        zoomItem("view.zoom-in", () -> view.zoomAt(SchematicView.ZOOM_IN, px, py)),
        zoomItem("view.zoom-out", () -> view.zoomAt(SchematicView.ZOOM_OUT, px, py)),
        zoomItem("view.zoom-reset", view::fit));
  }

  // One checked item for each role the design has cells of, whatever the slice or the pointer, so
  // that the click which hides a role leaves the way back in the same place.
  private List<JMenuItem> roleItems() {
    var here = view.sliceRoles();
    boolean whole = view.sliceWhole();
    return view.designRoles().stream()
        .map(role -> roleItem(role, whole && !here.contains(role)))
        .toList();
  }

  // The position is copied as a design file writes one, so it pastes into a box or a point as it
  // is. The item is the cell that was clicked, where the action's key copies the one pointed at.
  private List<JMenuItem> copyItems(@Nullable String name, Cell cell) {
    var position = "[" + cell.x() + ", " + cell.y() + ", " + cell.z() + "]";
    var copyPosition =
        item(Actions.get("view.copy-position").name() + " " + position, () -> copy(position));
    if (name == null) return List.of(copyPosition);
    return List.of(item(Actions.get("element.copy-name").name(), () -> copy(name)), copyPosition);
  }

  private JMenuItem roleItem(Role role, boolean absent) {
    var text = "Show " + view.roleActionName(role);
    // Without this, checking a role the slice lacks would look as if it had failed.
    if (absent)
      text += view.mode() == Mode.PLAN ? " (none in this layer)" : " (none in this section)";
    var item = new JCheckBoxMenuItem(text, view.isShown(role));
    item.addActionListener(e -> view.setShown(role, item.isSelected()));
    item.putClientProperty("studio.actionId", "slice.toggle-" + role.label());
    return item;
  }

  private JMenuItem zoomItem(String id, Runnable fallback) {
    var context = view.actionContext();
    if (context != null) return MenuBars.contextItem(id, context, view);
    // A view shown on its own has no window commands, so it zooms at the clicked point itself.
    return item(Actions.get(id).name(), fallback);
  }

  private static JMenuItem item(String text, Runnable action) {
    var item = new JMenuItem(text);
    item.addActionListener(e -> action.run());
    return item;
  }

  private static void copy(String text) {
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    } catch (HeadlessException | IllegalStateException unavailable) {
      // A copy with no clipboard leaves nothing to undo, and the view has no status line to say so.
    }
  }
}
