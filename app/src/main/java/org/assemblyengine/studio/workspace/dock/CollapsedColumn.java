package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import javax.swing.JSplitPane;

/// Keeps folded panes in ModernDocking's model, including the divider position it serializes.
final class CollapsedColumn implements LayoutManager {
  private final JSplitPane split;
  private final Component column;
  private final boolean hideFirst;
  private final double share;
  private LayoutManager original;

  CollapsedColumn(JSplitPane split, boolean hideFirst, double defaultShare) {
    this.split = split;
    this.hideFirst = hideFirst;
    column = hideFirst ? split.getLeftComponent() : split.getRightComponent();
    int room = extent() - split.getDividerSize();
    int location = split.getDividerLocation();
    share = location > 0 && location < room ? (double) location / room : defaultShare;
    original = split.getLayout();
    install();
  }

  boolean matches(JSplitPane candidate) {
    return candidate == split
        && (hideFirst ? split.getLeftComponent() : split.getRightComponent()) == column;
  }

  void install() {
    // A look and feel change installs a new split layout manager.
    if (split.getLayout() != this) {
      original = split.getLayout();
      split.setLayout(this);
    }
    column.setVisible(false);
  }

  void restore() {
    column.setVisible(true);
    if (split.getLayout() == this) split.setLayout(original);
    split.doLayout();
    if (extent() > split.getDividerSize()) split.setDividerLocation(share);
    split.doLayout();
    split.revalidate();
    split.repaint();
  }

  private int extent() {
    return split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
        ? split.getWidth()
        : split.getHeight();
  }

  @Override
  public void layoutContainer(Container parent) {
    int width = parent.getWidth();
    var remaining = hideFirst ? split.getRightComponent() : split.getLeftComponent();
    if (remaining != null) remaining.setBounds(0, 0, width, parent.getHeight());
    for (int i = 0; i < parent.getComponentCount(); i++) {
      var child = parent.getComponent(i);
      // Preserve the hidden subtree's geometry, including any splits the user arranged in it.
      if (child != remaining && child != column) child.setBounds(0, 0, 0, 0);
    }
    int location = (int) Math.round(share * Math.max(0, extent() - split.getDividerSize()));
    if (split.getDividerLocation() != location) split.setDividerLocation(location);
  }

  @Override
  public void addLayoutComponent(String name, Component component) {
    original.addLayoutComponent(name, component);
  }

  @Override
  public void removeLayoutComponent(Component component) {
    original.removeLayoutComponent(component);
  }

  @Override
  public Dimension minimumLayoutSize(Container parent) {
    return original.minimumLayoutSize(parent);
  }

  @Override
  public Dimension preferredLayoutSize(Container parent) {
    return original.preferredLayoutSize(parent);
  }
}
