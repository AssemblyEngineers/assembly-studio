package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;

/// A flow layout that starts a new row when the next component does not fit, so a bar of buttons
/// stays fully visible at any width. The preferred height is that of the wrapped rows at the width
/// the container has now, and a container that changes width must be revalidated for its parent to
/// see the new height.
final class WrapLayout extends FlowLayout {
  WrapLayout(int align, int hgap, int vgap) {
    super(align, hgap, vgap);
  }

  @Override
  public Dimension preferredLayoutSize(Container target) {
    return size(target, true);
  }

  @Override
  public Dimension minimumLayoutSize(Container target) {
    // The widest single component, so the bar never asks for more than one button of width.
    return size(target, false);
  }

  private Dimension size(Container target, boolean preferred) {
    synchronized (target.getTreeLock()) {
      int width = target.getWidth();
      if (width == 0) width = Integer.MAX_VALUE;
      Insets insets = target.getInsets();
      int horizontal = insets.left + insets.right + getHgap() * 2;
      int limit = width - horizontal;
      int rowWidth = 0;
      int rowHeight = 0;
      int totalHeight = 0;
      int widest = 0;
      for (int i = 0; i < target.getComponentCount(); i++) {
        Component part = target.getComponent(i);
        if (!part.isVisible()) continue;
        Dimension d = preferred ? part.getPreferredSize() : part.getMinimumSize();
        widest = Math.max(widest, d.width);
        if (rowWidth > 0 && rowWidth + getHgap() + d.width > limit) {
          totalHeight += rowHeight + getVgap();
          rowWidth = 0;
          rowHeight = 0;
        }
        rowWidth += (rowWidth > 0 ? getHgap() : 0) + d.width;
        rowHeight = Math.max(rowHeight, d.height);
      }
      totalHeight += rowHeight;
      int vertical = insets.top + insets.bottom + getVgap() * 2;
      // Report no more width than the widest part: the rows wrap to whatever width they get.
      return new Dimension(widest + horizontal, totalHeight + vertical);
    }
  }
}
