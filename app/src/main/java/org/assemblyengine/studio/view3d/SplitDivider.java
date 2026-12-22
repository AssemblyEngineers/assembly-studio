package org.assemblyengine.studio.view3d;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;

/// The line between Before and After in a split view, which is dragged, or moved with the arrow
/// keys while it has focus. It names the side to each side of it near its top.
///
/// The line takes the pointer only near itself. The scene has it everywhere else, under the names
/// too.
final class SplitDivider extends JComponent {
  private static final double KEY_STEP = 0.02;

  private final PlanChangesView view;
  private int labelTop;
  private int dragOffset;

  SplitDivider(PlanChangesView view) {
    this.view = view;
    setName("planSplitDivider");
    setVisible(false);
    setFocusable(true);
    setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
    setToolTipText("Drag to show more of before or after");
    getAccessibleContext().setAccessibleName("Divider between before and after");
    var mouse =
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            if (!SwingUtilities.isLeftMouseButton(event)) return;
            requestFocusInWindow();
            dragOffset = event.getX() - getWidth() / 2;
          }

          @Override
          public void mouseDragged(MouseEvent event) {
            if (!SwingUtilities.isLeftMouseButton(event) || getParent() == null) return;
            view.splitAt((double) (getX() + event.getX() - dragOffset) / getParent().getWidth());
          }
        };
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            repaint();
          }
        });
    moveOn("LEFT", -KEY_STEP);
    moveOn("RIGHT", KEY_STEP);
  }

  private void moveOn(String key, double by) {
    getInputMap().put(KeyStroke.getKeyStroke(key), key);
    getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                view.splitAt(view.split() + by);
              }
            });
  }

  /// Places the divider over a canvas of this size, with the names below `top`.
  void place(int width, int height, int top) {
    labelTop = top;
    int half = Math.max(labelWidth("Before"), labelWidth("After")) + reach() + gap();
    setBounds((int) Math.round(view.split() * width) - half, 0, 2 * half, height);
  }

  private static int gap() {
    return StudioTheme.px("space-8");
  }

  /// How far from the line the pointer still takes it, which is also the grip's radius.
  private static int reach() {
    return StudioTheme.px("space-12");
  }

  private int labelWidth(String name) {
    return getFontMetrics(StudioTheme.font("ui-small")).stringWidth(name) + 2 * gap();
  }

  @Override
  public boolean contains(int x, int y) {
    return Math.abs(x - getWidth() / 2) <= reach() && y >= 0 && y < getHeight();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    int middle = getWidth() / 2;
    int stroke = StudioTheme.px("stroke-focus");
    Color line = StudioTheme.color(isFocusOwner() ? "focus-ring" : "text-primary");
    // An edge in the canvas color keeps the line apart from ground as bright as it is.
    g.setColor(StudioTheme.color("surface-canvas"));
    g.fillRect(middle - stroke, 0, 2 * stroke, getHeight());
    g.setColor(line);
    g.fillRect(middle - stroke / 2, 0, stroke, getHeight());
    paintGrip(g, middle, getHeight() / 2, line);
    paintName(g, "Before", middle - gap() - labelWidth("Before"));
    paintName(g, "After", middle + gap());
    g.dispose();
  }

  private void paintGrip(Graphics2D g, int x, int y, Color line) {
    int radius = reach();
    var grip = new Ellipse2D.Float(x - radius, y - radius, 2 * radius, 2 * radius);
    g.setColor(StudioTheme.color("surface-raised"));
    g.fill(grip);
    g.setColor(line);
    g.draw(grip);
    var left = Icons.get("chevron-left");
    var right = Icons.get("chevron-right");
    left.paintIcon(this, g, x - left.getIconWidth() * 3 / 4, y - left.getIconHeight() / 2);
    right.paintIcon(this, g, x - right.getIconWidth() / 4, y - right.getIconHeight() / 2);
  }

  private void paintName(Graphics2D g, String name, int x) {
    g.setFont(StudioTheme.font("ui-small"));
    var metrics = g.getFontMetrics();
    int height = metrics.getHeight() + 2 * StudioTheme.px("space-2");
    var pill =
        new RoundRectangle2D.Float(x, labelTop, labelWidth(name) - 1, height, height, height);
    g.setColor(StudioTheme.color("surface-raised"));
    g.fill(pill);
    g.setColor(StudioTheme.color("border-subtle"));
    g.draw(pill);
    g.setColor(StudioTheme.color("text-primary"));
    g.drawString(name, x + gap(), labelTop + StudioTheme.px("space-2") + metrics.getAscent());
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null)
      accessibleContext =
          new AccessibleJComponent() {
            @Override
            public AccessibleRole getAccessibleRole() {
              return AccessibleRole.SPLIT_PANE;
            }

            @Override
            public String getAccessibleDescription() {
              return "Before takes "
                  + Math.round(100 * view.split())
                  + "% of the view. Left and Right move the divider.";
            }
          };
    return accessibleContext;
  }
}
