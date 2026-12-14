package org.assemblyengine.studio.schematic;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.schematic.SchematicView.Mark;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.schematic.Viewport.Cell;

/// Builds the right-click menu: actions on the run under the pointer, then on the cell, then on the
/// view.
///
/// Every item acts through the view's own operations, so the menu offers nothing the keyboard and
/// the controls cannot do, and it never changes a design or a world.
final class SchematicMenu {
  private final SchematicView view;

  SchematicMenu(SchematicView view) {
    this.view = view;
  }

  /// The menu for a point.
  ///
  /// @param mark the run under the point, or null over an empty cell
  /// @param cell the cell under the point
  JPopupMenu build(Mark mark, Cell cell, int px, int py) {
    var menu = new JPopupMenu();
    if (mark != null) {
      addRunItems(menu, mark);
    }
    addCellItems(menu, cell);
    menu.addSeparator();
    addSliceItems(menu, cell);
    menu.addSeparator();
    addZoomItems(menu, px, py);
    return menu;
  }

  private void addRunItems(JPopupMenu menu, Mark mark) {
    var name = mark.element();
    menu.add(item("Go to " + name, () -> view.choose(name)));
    menu.add(item("Select " + name, () -> view.select(name)));
    menu.add(
        item(
            "Frame " + name,
            () -> {
              view.select(name);
              view.frame(name);
            }));
    menu.add(item("Copy name", () -> copy(name)));
    menu.addSeparator();
    menu.add(roleItem(mark.role(), false));
  }

  private void addCellItems(JPopupMenu menu, Cell cell) {
    // The position is copied as a design file writes one, so it pastes into a box or a point as it
    // is. The item is the cell that was clicked, where the action's key copies the one pointed at.
    var position = "[" + cell.x() + ", " + cell.y() + ", " + cell.z() + "]";
    menu.add(item(Actions.get("view.copy-position").name() + " " + position, () -> copy(position)));
  }

  // Switches between Top and Side through this cell, and offers back any role the view hides.
  private void addSliceItems(JPopupMenu menu, Cell cell) {
    if (view.mode() == Mode.PLAN) {
      menu.add(item("Side at Z " + cell.z(), () -> view.showSectionAt(cell.z())));
    } else {
      menu.add(item("Top at Y " + cell.y(), () -> view.showPlanAt(cell.y())));
    }

    for (var role : Role.values()) {
      if (!view.isShown(role)) menu.add(roleItem(role, true));
    }
  }

  private JMenuItem roleItem(Role role, boolean show) {
    var item =
        item(
            (show ? "Show " : "Hide ") + view.roleActionName(role),
            () -> view.setShown(role, show));
    item.putClientProperty("studio.actionId", "slice.toggle-" + role.label());
    return item;
  }

  private void addZoomItems(JPopupMenu menu, int px, int py) {
    menu.add(zoomItem("view.zoom-in", () -> view.zoomAt(SchematicView.ZOOM_IN, px, py)));
    menu.add(zoomItem("view.zoom-out", () -> view.zoomAt(SchematicView.ZOOM_OUT, px, py)));
    menu.add(zoomItem("view.zoom-reset", view::fit));
  }

  private JMenuItem zoomItem(String id, Runnable fallback) {
    var item = item(Actions.get(id).name(), () -> view.zoomAction(id, fallback));
    var reason = view.zoomUnavailableReason(id);
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    return item;
  }

  private static JMenuItem item(String text, Runnable action) {
    var item = new JMenuItem(text);
    item.addActionListener(e -> action.run());
    return item;
  }

  private static void copy(String text) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
  }
}
