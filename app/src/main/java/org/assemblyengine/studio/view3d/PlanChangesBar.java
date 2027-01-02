package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.geom.RoundRectangle2D;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.swing.AbstractButton;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.PlanChangesView.Side;

/// The bar that floats over the 3D view while a plan or a review is open: the side that shows, the
/// steps through its changes and whether they are highlighted. Over a plan it can also be closed.
///
/// In a narrow view it lets go of the highlight switch first and then the count. Both stay in the
/// Preview menu and the command palette.
final class PlanChangesBar extends StudioPanel {
  private final PlanChangesView view;
  private final Map<Side, JToggleButton> sides = new EnumMap<>(Side.class);
  private final JButton previous;
  private final JButton next;
  private final JLabel count = Ui.small("", "text-secondary");
  private final JToggleButton highlight =
      Buttons.quietToggle("Highlight changes", Buttons.Height.COMPACT);

  /// @param closable whether the bar offers to end the comparison
  PlanChangesBar(PlanChangesView view, boolean closable) {
    super(new BorderLayout(StudioTheme.px("space-12"), 0));
    this.view = view;
    setName("planChangesBar");
    setOpaque(false);
    setVisible(false);
    getAccessibleContext().setAccessibleName("Plan changes");
    int pad = StudioTheme.px("space-4");
    setBorder(Ui.pad(pad, pad, pad, pad));
    var group = new ButtonGroup();
    var shown = Ui.row(StudioTheme.px("space-2"));
    for (var side : Side.values()) {
      var button = Buttons.quietToggle(label(side), Buttons.Height.COMPACT);
      names(button, action(side));
      button.addActionListener(event -> view.choose(side));
      group.add(button);
      sides.put(side, button);
      shown.add(button);
    }
    previous = step("chevron-left", "scene.previous-change", view::previous);
    next = step("chevron-right", "scene.next-change", view::next);
    count.setName("planChangesCount");
    names(highlight, "scene.toggle-highlight");
    highlight.addActionListener(event -> view.toggleHighlight());
    add(shown, BorderLayout.WEST);
    add(Ui.row(StudioTheme.px("space-4"), previous, count, next), BorderLayout.CENTER);
    add(closable ? highlightAndClose() : highlight, BorderLayout.EAST);
    // Without a listener of its own a press between the buttons would reach the scene below.
    addMouseListener(new MouseAdapter() {});
  }

  private JComponent highlightAndClose() {
    var close = Buttons.quiet(Icons.get("close"), "Close comparison", Buttons.Height.COMPACT);
    close.setName("planChangesClose");
    close.putClientProperty("studio.actionId", "scene.close-comparison");
    // Closing has no keys of its own, so the tooltip gives those of the whole layer.
    close.setToolTipText(
        "Close comparison. "
            + Actions.get("scene.toggle-plan").keyText()
            + " hides plan changes for every plan.");
    close.addActionListener(event -> view.dismiss());
    // Not Ui.row, whose box layout can keep its old width once the highlight switch is left out.
    var end = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    end.setOpaque(false);
    end.add(highlight, BorderLayout.CENTER);
    end.add(close, BorderLayout.EAST);
    return end;
  }

  static String label(Side side) {
    return switch (side) {
      case BEFORE -> "Before";
      case AFTER -> "After";
      case SPLIT -> "Split";
    };
  }

  static String action(Side side) {
    return switch (side) {
      case BEFORE -> "scene.show-before";
      case AFTER -> "scene.show-after";
      case SPLIT -> "scene.show-split";
    };
  }

  private static JButton step(String icon, String id, Runnable run) {
    var button = Buttons.quiet(Icons.get(icon), Actions.get(id).name(), Buttons.Height.COMPACT);
    names(button, id);
    button.addActionListener(event -> run.run());
    return button;
  }

  private static void names(AbstractButton button, String id) {
    var action = Actions.get(id);
    button.setName(id);
    button.putClientProperty("studio.actionId", id);
    button.setToolTipText(
        action.keyText().isBlank() ? action.name() : action.name() + " (" + action.keyText() + ")");
  }

  void refresh() {
    setVisible(view.barShown());
    sides.forEach((side, button) -> on(button, side == view.side()));
    on(highlight, view.highlighted());
    int groups = view.groups().size();
    // A review can wait for its cells, and "0 changes" would then say more than is known.
    for (var part : List.of(previous, count, next)) part.setVisible(groups > 0);
    String total = String.format(Locale.ROOT, "%,d", groups);
    var said =
        view.at() < 0
            ? total + (groups == 1 ? " change" : " changes")
            : String.format(Locale.ROOT, "%,d of %s", view.at() + 1, total);
    count.setText(view.cutOff() ? said + " shown" : said);
    revalidate();
    repaint();
  }

  /// The selected fill is faint on the bar's own raised surface, so the words tell the two apart.
  private static void on(JToggleButton button, boolean on) {
    button.setSelected(on);
    StudioTheme.fg(button, on ? "text-primary" : "text-muted");
  }

  /// Leaves out what does not fit `room`, and returns the bar's size.
  Dimension fit(int room) {
    highlight.setVisible(true);
    count.setVisible(!view.groups().isEmpty());
    for (var part : List.of(highlight, count)) {
      if (getPreferredSize().width <= room) break;
      part.setVisible(false);
    }
    var size = getPreferredSize();
    return new Dimension(Math.min(size.width, Math.max(0, room)), size.height);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    float arc = StudioTheme.px("radius-pane") * 2f;
    var card = new RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
    g.setColor(StudioTheme.color("surface-raised"));
    g.fill(card);
    g.setColor(StudioTheme.color("border-subtle"));
    g.draw(card);
    g.dispose();
  }
}
