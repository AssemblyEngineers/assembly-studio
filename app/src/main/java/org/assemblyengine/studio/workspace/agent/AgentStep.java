package org.assemblyengine.studio.workspace.agent;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;

/// One row of the rail the thread is drawn on: an icon cell, the content, and an optional control
/// at the right end.
///
/// Every row of the thread that is not the builder's own message uses this layout, so icons,
/// chevrons and the first line of text share one center. The cells do not measure fonts when they
/// are built. At each layout the row asks where the first line of its text lies and gives the icon
/// cell and the control the height of that line, so the center holds at any scale and for any
/// number of lines below the first.
///
/// A step joins the steps next to it with a line down the middle of its icon cell. Which neighbors
/// it joins is read from its siblings when it paints, so a step that folds away or comes back never
/// leaves a stub behind.
class AgentStep extends StudioPanel {
  private JComponent marker;
  private JComponent content;
  private JComponent firstLine;
  private JComponent trailing;
  private JComponent foot;

  AgentStep() {
    super(null);
    setLayout(new Rows());
    setOpaque(false);
    setName("agentStep");
  }

  /// Puts `cell` in the icon cell, or leaves the cell blank when null. A blank cell still carries
  /// the line of the rail.
  final void marker(JComponent cell) {
    if (marker != null) remove(marker);
    marker = cell;
    if (cell != null) add(cell);
    revalidate();
    repaint();
  }

  /// Puts a line icon, inked with a color token, in the icon cell.
  final void icon(String name, String token) {
    var label = new JLabel(Icons.get(name, StudioTheme.px("icon-md"), token));
    label.setHorizontalAlignment(SwingConstants.CENTER);
    marker(label);
  }

  /// Puts an accent dot in the icon cell: the mark of the agent's own words, which nothing of
  /// Studio's own is drawn with.
  final void dot() {
    marker(new Dot());
  }

  /// Sets what the row says. `first` is the part whose first line the icon is centered on: the
  /// content itself when it is one text, or a part at the top of it.
  final void content(JComponent body, JComponent first) {
    if (content != null) remove(content);
    content = body;
    firstLine = first;
    add(body);
    revalidate();
  }

  /// Sets what the row says, centered on its own first line.
  final void content(JComponent body) {
    content(body, body);
  }

  /// Puts a control at the right end of the row, centered on the first line.
  final void trailing(JComponent control) {
    if (trailing != null) remove(trailing);
    trailing = control;
    if (control != null) add(control);
    revalidate();
  }

  /// Puts a part under the row as wide as the row itself, past the icon cell, for what needs the
  /// whole width, such as a request that has choices to lay out.
  final void foot(JComponent part) {
    if (foot != null) remove(foot);
    foot = part;
    if (part != null) add(part);
    revalidate();
  }

  final JComponent marker() {
    return marker;
  }

  /// Whether the row is the agent's own words, which are marked with an accent dot and nothing else
  /// is.
  final boolean agents() {
    return marker instanceof Dot;
  }

  final JComponent content() {
    return content;
  }

  final JComponent trailing() {
    return trailing;
  }

  /// Makes the row something the keyboard can reach, drawn with a ring while it has focus.
  final void focusable(String spoken) {
    setFocusable(true);
    getAccessibleContext().setAccessibleName(spoken);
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
  }

  /// Where the first line of the row's text is, in the row's own coordinates: its top and its
  /// height. Read from the laid out text, so what a different scale or face does to a line is
  /// already in it.
  final Rectangle firstLineBox() {
    if (content == null) return new Rectangle();
    var line = lineOf(firstLine);
    int top = firstLine == content ? 0 : SwingUtilities.convertPoint(firstLine, 0, 0, content).y;
    var shown = content.getBounds();
    return new Rectangle(content.getX(), shown.y + top + line.y, content.getWidth(), line.height);
  }

  /// The icon cell's box, in the row's coordinates, or an empty box when the cell is blank.
  final Rectangle markerBox() {
    return marker == null || !marker.isVisible() ? new Rectangle() : marker.getBounds();
  }

  /// The first line of `part`: its top inside the part and its height. A text is asked where its
  /// first line is drawn once it has a width. Anything else is taken to be one line tall.
  private static Rectangle lineOf(JComponent part) {
    if (part instanceof JTextComponent text && text.getWidth() > 0 && !text.getText().isEmpty())
      try {
        var box = text.modelToView2D(0);
        if (box != null && box.getHeight() > 0)
          return new Rectangle(
              0, (int) Math.floor(box.getY()), 0, (int) Math.ceil(box.getHeight()));
      } catch (javax.swing.text.BadLocationException | RuntimeException unlaidOut) {
        // A text that cannot say yet is measured below, and again at the next layout.
      }
    if (part instanceof JTextComponent text) {
      var metrics = text.getFontMetrics(text.getFont());
      var insets = text.getInsets();
      return new Rectangle(0, insets.top, 0, metrics.getHeight());
    }
    return new Rectangle(0, 0, 0, part.getPreferredSize().height);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    boolean above = joined(-1);
    boolean below = joined(1);
    if (!above && !below) return;
    var g = (Graphics2D) graphics.create();
    try {
      int width = Math.max(1, UIScale.scale(StudioTheme.px("stroke-hairline")));
      int x = getInsets().left + (UIScale.scale(StudioTheme.px("icon-md")) - width) / 2;
      g.setColor(StudioTheme.color("border-subtle"));
      var cell = markerBox();
      if (cell.isEmpty()) {
        // A blank cell is the rail passing by: the line runs through, or stops at the row's
        // middle when it has only one neighbor.
        int middle = firstLineBox().y + firstLineBox().height / 2;
        int from = above ? 0 : middle;
        int to = below ? getHeight() : middle;
        g.fillRect(x, from, width, to - from);
        return;
      }
      int clear = UIScale.scale(StudioTheme.px("space-2"));
      if (above) g.fillRect(x, 0, width, Math.max(0, cell.y - clear));
      if (below)
        g.fillRect(
            x, cell.y + cell.height + clear, width, getHeight() - cell.y - cell.height - clear);
    } finally {
      g.dispose();
    }
  }

  /// Whether the nearest row showing above (-1) or below (1) is a step, and so on the same rail.
  private boolean joined(int direction) {
    var parent = getParent();
    if (parent == null) return false;
    int at = -1;
    for (int i = 0; i < parent.getComponentCount(); i++) if (parent.getComponent(i) == this) at = i;
    for (int i = at + direction;
        at >= 0 && i >= 0 && i < parent.getComponentCount();
        i += direction) {
      var next = parent.getComponent(i);
      if (next.isVisible()) return next instanceof AgentStep;
    }
    return false;
  }

  @Override
  public void paint(Graphics graphics) {
    super.paint(graphics);
    if (!isFocusable() || !isFocusOwner()) return;
    var ring = (Graphics2D) graphics.create();
    try {
      int width = UIScale.scale(StudioTheme.px("stroke-focus"));
      ring.setColor(StudioTheme.color("focus-ring"));
      ring.setStroke(new BasicStroke(width));
      ring.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      ring.drawRect(width / 2, width / 2, getWidth() - width, getHeight() - width);
    } finally {
      ring.dispose();
    }
  }

  /// Lays the cells out around one line height, the height of the first line of the text. The icon
  /// cell and the control are centered on it, and the content starts where its first line is
  /// centered on it too.
  private final class Rows implements LayoutManager {
    // The height the row last asked its container for, so a change in it is asked for once.
    private int lastHeight = -1;

    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    private int gutter() {
      return UIScale.scale(StudioTheme.px("icon-md"));
    }

    private int gap() {
      return UIScale.scale(StudioTheme.px("space-8"));
    }

    private int pad() {
      return UIScale.scale(StudioTheme.px("space-4"));
    }

    private boolean shows(JComponent cell) {
      return cell != null && cell.isVisible();
    }

    private int controlWidth() {
      return shows(trailing)
          ? trailing.getPreferredSize().width + UIScale.scale(StudioTheme.px("space-4"))
          : 0;
    }

    /// The width the row has, or 0 before it or anything above it has one.
    private int width(Container parent) {
      if (parent.getWidth() > 0) return parent.getWidth();
      for (Container up = parent.getParent(); up != null; up = up.getParent())
        if (up.getWidth() > 0) {
          var insets = up.getInsets();
          return Math.max(1, up.getWidth() - insets.left - insets.right);
        }
      return 0;
    }

    /// Where the row puts things, for a row whose content is `contentWidth` wide.
    private record Plan(int row, int shift, int height, int foot) {}

    private int footHeight(int width) {
      if (!shows(foot)) return 0;
      if (width > 0) foot.setSize(width, foot.getHeight());
      return foot.getPreferredSize().height;
    }

    private Plan plan(int contentWidth, int inner) {
      int marked = shows(marker) ? marker.getPreferredSize().height : 0;
      int controlled = shows(trailing) ? trailing.getPreferredSize().height : 0;
      int footed = footHeight(inner);
      if (!shows(content)) {
        int row = Math.max(marked, controlled);
        return new Plan(row, 0, row, footed);
      }
      // A text is told its width first: wrapped text knows its lines only at its width.
      if (contentWidth > 0 && content instanceof Prose prose) prose.setWidthHint(contentWidth);
      if (contentWidth > 0) content.setSize(contentWidth, content.getHeight());
      var box = lineOf(firstLine);
      int top = firstLine == content ? 0 : SwingUtilities.convertPoint(firstLine, 0, 0, content).y;
      int lineTop = top + box.y;
      int row = Math.max(Math.max(marked, controlled), lineTop * 2 + box.height);
      // The content starts where the middle of its first line is the middle of the row.
      int shift = row / 2 - (lineTop + box.height / 2);
      return new Plan(row, shift, Math.max(row, shift + content.getPreferredSize().height), footed);
    }

    private int contentWidth(int inner) {
      return inner <= 0 ? 0 : Math.max(1, inner - gutter() - gap() - controlWidth());
    }

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      var insets = parent.getInsets();
      int inner = width(parent) - insets.left - insets.right;
      var plan = plan(contentWidth(inner), inner);
      int wanted = shows(content) ? content.getPreferredSize().width : 0;
      return new Dimension(
          insets.left + insets.right + gutter() + gap() + controlWidth() + wanted,
          insets.top + insets.bottom + 2 * pad() + plan.height() + plan.foot());
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return new Dimension(0, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(Container parent) {
      if (parent.getWidth() <= 0) return;
      var insets = parent.getInsets();
      int inner = parent.getWidth() - insets.left - insets.right;
      int contentWidth = contentWidth(inner);
      int left = insets.left;
      int top = insets.top + pad();
      var plan = plan(contentWidth, inner);
      if (shows(foot)) {
        // Under the content, in the full width of the row.
        foot.setBounds(left, top + plan.height(), inner, plan.foot());
      }
      if (shows(content)) {
        content.setBounds(
            left + gutter() + gap(),
            top + Math.max(0, plan.shift()),
            contentWidth,
            content.getPreferredSize().height);
      }
      if (shows(marker)) {
        var size = marker.getPreferredSize();
        marker.setBounds(left, top + (plan.row() - size.height) / 2, gutter(), size.height);
      }
      if (shows(trailing)) {
        var size = trailing.getPreferredSize();
        trailing.setBounds(
            left + inner - size.width,
            top + (plan.row() - size.height) / 2,
            size.width,
            size.height);
      }
      int height = insets.top + insets.bottom + 2 * pad() + plan.height() + plan.foot();
      // The column asked for this height before it knew the width the row would get.
      if (height != lastHeight && parent instanceof JComponent row) {
        lastHeight = height;
        row.revalidate();
      }
    }
  }

  /// A filled circle in `accent`, drawn at the middle of the icon cell.
  private static final class Dot extends JComponent {
    @Override
    public Dimension getPreferredSize() {
      int side = UIScale.scale(StudioTheme.px("space-8"));
      return new Dimension(side, side);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(StudioTheme.color("accent"));
        int side = Math.min(getHeight(), UIScale.scale(StudioTheme.px("space-8")));
        g.fillOval((getWidth() - side) / 2, (getHeight() - side) / 2, side, side);
      } finally {
        g.dispose();
      }
    }
  }
}
