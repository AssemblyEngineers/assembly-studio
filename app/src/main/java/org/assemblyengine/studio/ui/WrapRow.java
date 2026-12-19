package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;

/// A left aligned strip of controls that wraps to another line rather than cutting one off, as the
/// dialog button row does. Its height follows the width it is laid out at.
///
/// Whatever places it must give it the full width of its column: a row that is narrower than its
/// column wraps earlier than it needs to.
public final class WrapRow extends StudioPanel {
  // Used before the row, or any container above it, has a width.
  private static final int FIRST_WIDTH = 320;

  private final int gap;
  private int lastHeight = -1;

  public WrapRow(int gap, Component... children) {
    super(null);
    this.gap = gap;
    setOpaque(false);
    setLayout(new Flow());
    for (var child : children) add(child);
  }

  /// Measures the row before its container can assign the width.
  public Dimension preferredSizeAt(int width) {
    var lines = lines(width);
    int widest = 0;
    for (var line : lines) {
      int used = 0;
      for (var child : line) used += fit(child, width) + (used > 0 ? gap : 0);
      widest = Math.max(widest, used);
    }
    lastHeight = heightOf(lines);
    return new Dimension(widest, lastHeight);
  }

  private List<List<Component>> lines(int available) {
    var lines = new ArrayList<List<Component>>();
    var line = new ArrayList<Component>();
    int used = 0;
    for (var child : getComponents()) {
      if (!child.isVisible()) continue;
      int width = fit(child, available);
      if (!line.isEmpty() && used + gap + width > available) {
        lines.add(line);
        line = new ArrayList<>();
        used = 0;
      }
      used += (line.isEmpty() ? 0 : gap) + width;
      line.add(child);
    }
    if (!line.isEmpty()) lines.add(line);
    return lines;
  }

  private static int fit(Component child, int available) {
    int wanted = child.getPreferredSize().width;
    return available > 0 ? Math.max(1, Math.min(wanted, available)) : wanted;
  }

  private int heightOf(List<List<Component>> lines) {
    int height = 0;
    for (var line : lines) {
      int tallest = 0;
      for (var child : line) tallest = Math.max(tallest, child.getPreferredSize().height);
      height += tallest + (height > 0 ? gap : 0);
    }
    return height;
  }

  private int available() {
    if (getWidth() > 0) return getWidth();
    for (Container up = getParent(); up != null; up = up.getParent()) {
      if (up.getWidth() > 0) {
        var insets = up.getInsets();
        return Math.max(1, up.getWidth() - insets.left - insets.right);
      }
    }
    return FIRST_WIDTH;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private final class Flow implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      return preferredSizeAt(available());
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return preferredLayoutSize(parent);
    }

    @Override
    public void layoutContainer(Container parent) {
      var lines = lines(parent.getWidth());
      int y = 0;
      for (var line : lines) {
        int tallest = 0;
        for (var child : line) tallest = Math.max(tallest, child.getPreferredSize().height);
        int x = 0;
        for (var child : line) {
          var size = child.getPreferredSize();
          int width = fit(child, parent.getWidth());
          child.setBounds(x, y + (tallest - size.height) / 2, width, size.height);
          x += width + gap;
        }
        y += tallest + gap;
      }
      // The column asked for this height before it knew the width the row would get.
      if (heightOf(lines) != lastHeight && parent instanceof JComponent row) row.revalidate();
    }
  }
}
