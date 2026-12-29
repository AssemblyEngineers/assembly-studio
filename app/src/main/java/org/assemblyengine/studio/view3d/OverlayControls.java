package org.assemblyengine.studio.view3d;

import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.jspecify.annotations.Nullable;

/// The controls for what modules draw over the view: the check boxes in the key, the hand and
/// tooltip over a pickable, and what the two overlay commands open.
///
/// The key is painted over the canvas, so each of its check boxes is a real one with no paint of
/// its own, placed over its row for the pointer, the focus order and assistive technology. The pane
/// paints the box in the key from that component's state.
final class OverlayControls {
  private final ExtensionOverlayLayer overlays;
  private final JComponent pane;
  private final JLayeredPane canvas;
  private final JPanel shelf;
  private final Map<String, Switch> switches = new LinkedHashMap<>();
  private List<ExtensionOverlayLayer.SwitchRow> placed = List.of();
  private boolean placing;
  private @Nullable JComponent pointing;
  // A cursor of its own, so this hand is told apart from one a tool puts up.
  private final Cursor hand = new Cursor(Cursor.HAND_CURSOR);
  private @Nullable Cursor cursorBefore;
  private @Nullable String tooltip;
  private @Nullable String tooltipBefore;

  OverlayControls(
      ExtensionOverlayLayer overlays, JComponent pane, JLayeredPane canvas, JPanel shelf) {
    this.overlays = overlays;
    this.pane = pane;
    this.canvas = canvas;
    this.shelf = shelf;
  }

  private static final class Switch extends JCheckBox {
    Switch() {
      setOpaque(false);
      // A click leaves the keyboard with the view; Tab still reaches the box.
      setRequestFocusEnabled(false);
    }

    @Override
    public void paint(Graphics graphics) {}
  }

  /// Keeps one check box for each layer, set as the layer is.
  void sync() {
    var layers = overlays.layers();
    var gone = new ArrayList<>(switches.keySet());
    for (var layer : layers) {
      gone.remove(layer.id());
      var box = switches.computeIfAbsent(layer.id(), this::add);
      box.setSelected(layer.shown());
      box.getAccessibleContext().setAccessibleName(layer.name());
      box.setToolTipText((layer.shown() ? "Hide " : "Show ") + layer.name());
    }
    for (var id : gone) {
      var box = Objects.requireNonNull(switches.remove(id));
      var parent = box.getParent();
      if (parent != null) parent.remove(box);
    }
  }

  private Switch add(String id) {
    var box = new Switch();
    box.setName("overlayLayer " + id);
    box.setVisible(false);
    box.addActionListener(event -> overlays.show(id, box.isSelected()));
    // A layer registered again keeps its row, so the next pass must place the new box.
    placed = List.of();
    return box;
  }

  /// Paints the boxes the key just made room for, and moves the components to them afterwards,
  /// since a paint pass must not change the component tree.
  void paintSwitches(Graphics2D graphics) {
    var rows = overlays.switchRows();
    var icon = UIManager.getIcon("CheckBox.icon");
    int side = ExtensionOverlayLayer.switchSize();
    for (var row : rows) {
      var box = switches.get(row.id());
      if (box == null || icon == null) continue;
      var area = row.bounds();
      icon.paintIcon(
          box,
          graphics,
          area.x + (side - icon.getIconWidth()) / 2,
          area.y + (area.height - icon.getIconHeight()) / 2);
    }
    if (rows.equals(placed) || placing) return;
    placing = true;
    SwingUtilities.invokeLater(this::place);
  }

  private void place() {
    placing = false;
    placed = overlays.switchRows();
    var shown = new ArrayList<String>();
    for (var row : placed) {
      var box = switches.get(row.id());
      if (box == null) continue;
      shown.add(row.id());
      place(box, row.bounds());
    }
    switches.forEach((id, box) -> {
      if (!shown.contains(id)) box.setVisible(false);
    });
  }

  // The key floats over the canvas, or sits in the status row's shelf when it has no corner.
  private void place(Switch box, Rectangle area) {
    var onCanvas = SwingUtilities.convertRectangle(pane, area, canvas);
    var parent = onCanvas.intersects(new Rectangle(canvas.getSize())) ? (JComponent) canvas : shelf;
    if (box.getParent() != parent) {
      if (parent == canvas) canvas.add(box, JLayeredPane.PALETTE_LAYER);
      else shelf.add(box);
    }
    var bounds = SwingUtilities.convertRectangle(pane, area, parent);
    if (!Objects.equals(box.getBounds(), bounds)) box.setBounds(bounds);
    box.setVisible(true);
  }

  /// Shows that the thing under the pointer can be picked, or takes that back.
  ///
  /// @param pick what is under the pointer on `surface`, or null
  void hover(JComponent surface, OverlayTargets.@Nullable Pick pick) {
    if (pick == null) {
      if (pointing == surface) leave();
      return;
    }
    if (pointing != surface) leave();
    // Whatever stands here that this did not put there is what leaving gives back.
    if (pointing == null || surface.getCursor() != hand)
      cursorBefore = surface.isCursorSet() ? surface.getCursor() : null;
    if (pointing == null || !Objects.equals(surface.getToolTipText(), tooltip))
      tooltipBefore = surface.getToolTipText();
    pointing = surface;
    surface.setCursor(hand);
    tooltip = Html.literal(pick.item().description());
    if (!tooltip.equals(surface.getToolTipText())) surface.setToolTipText(tooltip);
  }

  // Takes back only what is still this class's own: what a tool has set since stays.
  private void leave() {
    if (pointing == null) return;
    if (pointing.getCursor() == hand) pointing.setCursor(cursorBefore);
    if (Objects.equals(pointing.getToolTipText(), tooltip)) pointing.setToolTipText(tooltipBefore);
    pointing = null;
  }

  /// A check item for each layer, the same switches as the key's.
  JPopupMenu layerMenu() {
    var menu = new JPopupMenu();
    menu.setName("overlayLayerMenu");
    menu.getAccessibleContext().setAccessibleName("Overlay layers");
    for (var layer : overlays.layers()) {
      var item = new JCheckBoxMenuItem(layer.name(), layer.shown());
      item.addActionListener(event -> overlays.show(layer.id(), item.isSelected()));
      menu.add(item);
    }
    return menu;
  }

  /// The keyboard's way to pick: the items the view draws, by their descriptions.
  static QuickPicker<OverlayTargets.Pick> picker(List<OverlayTargets.Pick> picks) {
    var items = List.copyOf(picks);
    return new QuickPicker<OverlayTargets.Pick>(
        "overlayItem",
        "Search overlay items",
        () -> items,
        pick -> pick.item().description(),
        OverlayTargets.Pick::layer,
        pick -> pick.layer() + "|" + pick.item().description(),
        pick -> new ListRows.Cell(pick.item().description(), pick.layer()),
        new QuickPicker.Recents(0),
        blank -> blank ? "Nothing in this view can be picked." : "No overlay item matches.",
        pick -> {
          pick.run();
          return true;
        });
  }
}
