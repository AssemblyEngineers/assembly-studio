package org.assemblyengine.studio.workspace.agent;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import javax.swing.SwingUtilities;

/// Lays out the dock's footer: Attach at the start, the option chips, and Send or Stop at the end.
///
/// When the chips fit on one line between Attach and Send, the footer is that one line. When they
/// do not, the chips take a line of their own across the whole footer, where they wrap if they
/// must, and Attach and Send keep the line below, so Send stays at the corner of the dock. Each
/// chip stays whole, since a chip cut to "Cla…" names nothing.
final class AgentDockFooter implements LayoutManager {
  private final Component attach;
  private final AgentOptionChips chips;
  private final Component send;
  private final int gap;
  // The height the footer last asked its column for, or -1 before it has asked.
  private int asked = -1;

  AgentDockFooter(Component attach, AgentOptionChips chips, Component send, int gap) {
    this.attach = attach;
    this.chips = chips;
    this.send = send;
    this.gap = gap;
  }

  @Override
  public void addLayoutComponent(String name, Component component) {}

  @Override
  public void removeLayoutComponent(Component component) {}

  @Override
  public Dimension preferredLayoutSize(Container parent) {
    var size = sizeAt(widthOf(parent));
    asked = size.height;
    return size;
  }

  @Override
  public Dimension minimumLayoutSize(Container parent) {
    return preferredLayoutSize(parent);
  }

  @Override
  public void layoutContainer(Container parent) {
    int width = parent.getWidth();
    int ends = Math.max(height(attach), height(send));
    int attachWidth = width(attach);
    int sendWidth = width(send);
    var line = chipsAt(Integer.MAX_VALUE);
    if (oneLine(width, line)) {
      int tall = Math.max(ends, line.height);
      attach.setBounds(0, (tall - height(attach)) / 2, attachWidth, height(attach));
      int start = attachWidth + (attachWidth > 0 ? gap : 0);
      chips.setBounds(start, (tall - line.height) / 2, line.width, line.height);
      send.setBounds(width - sendWidth, (tall - height(send)) / 2, sendWidth, height(send));
    } else {
      var own = chipsAt(width);
      chips.setBounds(0, 0, width, own.height);
      int y = own.height + gap;
      attach.setBounds(0, y + (ends - height(attach)) / 2, attachWidth, height(attach));
      send.setBounds(width - sendWidth, y + (ends - height(send)) / 2, sendWidth, height(send));
    }
    // The column above asked for a height before it knew the width the footer would get. When
    // that width puts the chips on a line of their own, or back, the column must ask again. It
    // then asks at this width, and gets the height this layout used, so it asks only once.
    if (sizeAt(width).height != asked) SwingUtilities.invokeLater(parent::revalidate);
  }

  private Dimension sizeAt(int width) {
    int ends = Math.max(height(attach), height(send));
    int sides = width(attach) + (width(attach) > 0 ? gap : 0) + width(send);
    var line = chipsAt(Integer.MAX_VALUE);
    if (oneLine(width, line))
      return new Dimension(
          sides + (line.width > 0 ? line.width + gap : 0), Math.max(ends, line.height));
    var own = chipsAt(width);
    return new Dimension(Math.max(own.width, sides), own.height + gap + ends);
  }

  /// Whether the chips fit between Attach and Send, or there are none to place.
  private boolean oneLine(int width, Dimension line) {
    if (!chips.isVisible() || line.width == 0) return true;
    int sides = width(attach) + (width(attach) > 0 ? gap : 0) + width(send);
    return sides + gap + line.width <= width;
  }

  private Dimension chipsAt(int width) {
    return chips.isVisible() ? chips.preferredSizeAt(width) : new Dimension();
  }

  private static int width(Component control) {
    return control.isVisible() ? control.getPreferredSize().width : 0;
  }

  private static int height(Component control) {
    return control.isVisible() ? control.getPreferredSize().height : 0;
  }

  /// The width the footer is laid out at, or before it has one, the inner width of the first
  /// container above it that does.
  private static int widthOf(Container parent) {
    if (parent.getWidth() > 0) return parent.getWidth();
    for (Container up = parent.getParent(); up != null; up = up.getParent()) {
      if (up.getWidth() > 0) {
        var insets = up.getInsets();
        return Math.max(1, up.getWidth() - insets.left - insets.right);
      }
    }
    return Integer.MAX_VALUE;
  }
}
