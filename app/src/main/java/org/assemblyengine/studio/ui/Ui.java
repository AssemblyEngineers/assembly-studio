package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Insets;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.border.Border;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Small builders for the design system's recurring pieces.
///
/// Everything built here takes its colors from tokens and records them, so the pieces follow theme
/// switches without being rebuilt.
public final class Ui {
  private Ui() {}

  /// A label in the default interface font, colored with a token.
  public static JLabel label(@Nullable String text, String token) {
    return StudioTheme.fg(new JLabel(text), token);
  }

  /// A label in the small interface style: status text and secondary columns.
  public static JLabel small(@Nullable String text, String token) {
    var label = label(text, token);
    label.setFont(StudioTheme.font("ui-small"));
    return label;
  }

  /// A label in the caption style, for stripe labels and overlays. Captions are never sentences.
  public static JLabel caption(String text, String token) {
    var label = label(text, token);
    label.setFont(StudioTheme.font("ui-caption"));
    return label;
  }

  /// A bold label in primary text, for tool window titles and group headers.
  public static JLabel title(String text) {
    var label = label(text, "text-primary");
    label.setFont(StudioTheme.font("ui-title"));
    return label;
  }

  /// A bold label in primary text, for dialog and page titles.
  public static JLabel heading(String text) {
    var label = label(text, "text-primary");
    label.setFont(StudioTheme.font("ui-heading"));
    return label;
  }

  /// A label in the monospace face, for hashes, finding codes and file references.
  ///
  /// @param size the size in points, rounded to a whole number by [StudioTheme#mono]
  public static JLabel mono(String text, String token, float size) {
    var label = label(text, token);
    label.setFont(StudioTheme.mono(size));
    return label;
  }

  /// A transparent horizontal strip: left-to-right children with a gap between them.
  public static JPanel row(int gap, Component... children) {
    var panel = new StudioPanel();
    panel.setOpaque(false);
    panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));

    for (int i = 0; i < children.length; i++) {
      if (i > 0) {
        panel.add(Box.createHorizontalStrut(gap));
      }
      panel.add(children[i]);
    }

    return panel;
  }

  /// A transparent vertical strip: top-to-bottom children with a gap between them, aligned to the
  /// left edge.
  public static JPanel column(int gap, Component... children) {
    var panel = new StudioPanel();
    panel.setOpaque(false);
    panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));

    for (int i = 0; i < children.length; i++) {
      if (i > 0) {
        panel.add(Box.createVerticalStrut(gap));
      }
      if (children[i] instanceof JComponent child) {
        child.setAlignmentX(Component.LEFT_ALIGNMENT);
      }
      panel.add(children[i]);
    }

    return panel;
  }

  /// A column like [#column], except that a child that is not visible takes no gap with it.
  ///
  /// [#column] puts a fixed space before each child, which stays when the child is hidden: a column
  /// of sections that are mostly hidden then opens a tall empty band. Here the gap is between the
  /// children that show. Each child is as wide as the column and as tall as it asks to be at that
  /// width, so wrapped text gets its lines.
  public static JPanel stack(int gap, Component... children) {
    var panel = new StudioPanel(new StackLayout(gap));
    panel.setOpaque(false);
    for (var child : children) panel.add(child);
    return panel;
  }

  private static final class StackLayout implements java.awt.LayoutManager {
    private final int gap;

    StackLayout(int gap) {
      this.gap = gap;
    }

    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public java.awt.Dimension preferredLayoutSize(java.awt.Container parent) {
      var insets = parent.getInsets();
      int width = 0;
      int height = 0;
      boolean first = true;
      for (var child : parent.getComponents()) {
        if (!child.isVisible()) continue;
        var size = child.getPreferredSize();
        width = Math.max(width, size.width);
        height += size.height + (first ? 0 : gap);
        first = false;
      }
      return new java.awt.Dimension(
          width + insets.left + insets.right, height + insets.top + insets.bottom);
    }

    @Override
    public java.awt.Dimension minimumLayoutSize(java.awt.Container parent) {
      return new java.awt.Dimension(0, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(java.awt.Container parent) {
      var insets = parent.getInsets();
      int width = Math.max(0, parent.getWidth() - insets.left - insets.right);
      int y = insets.top;
      for (var child : parent.getComponents()) {
        if (!child.isVisible()) continue;
        // The width first, then the height: wrapped text knows its lines only at its width.
        child.setBounds(insets.left, y, width, child.getHeight());
        int height = child.getPreferredSize().height;
        child.setBounds(insets.left, y, width, height);
        y += height + gap;
      }
    }
  }

  /// A line in `border-subtle` on the given sides.
  ///
  /// Each argument is the thickness in pixels of the line on that side, and 0 leaves the side bare.
  /// The color is read each time the border paints, so it follows theme switches.
  public static Border line(int top, int left, int bottom, int right) {
    return new TokenLine(top, left, bottom, right);
  }

  /// A token-colored outline that follows the current theme when painted.
  public static Border outline(String token, int thickness, boolean rounded) {
    return new javax.swing.border.LineBorder(StudioTheme.color(token), thickness, rounded) {
      @Override
      public void paintBorder(
          Component component, Graphics graphics, int x, int y, int width, int height) {
        lineColor = StudioTheme.color(token);
        super.paintBorder(component, graphics, x, y, width, height);
      }
    };
  }

  /// Empty space of the given thickness in pixels on each side.
  public static Border pad(int top, int left, int bottom, int right) {
    return BorderFactory.createEmptyBorder(top, left, bottom, right);
  }

  /// A compact tonal header; the frame gap supplies separation without an extra box outline.
  public static JPanel toolHeader(String title, JComponent... trailing) {
    var gap = StudioTheme.px("space-12");
    var height = StudioTheme.px("header-height");

    var header =
        new StudioPanel() {
          @Override
          protected void paintChildren(Graphics graphics) {
            super.paintChildren(graphics);
            Tabs.paintFocusUnderline(this, graphics);
          }
        };
    header.setLayout(new BoxLayout(header, BoxLayout.X_AXIS));
    StudioTheme.bg(header, "surface-header");
    header.setBorder(pad(0, gap, 0, gap));
    header.setPreferredSize(new Dimension(10, height));
    header.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));

    header.add(title(title));
    header.add(Box.createHorizontalGlue());
    for (var component : trailing) {
      header.add(Box.createHorizontalStrut(gap));
      header.add(component);
    }

    return header;
  }

  /// A border of `border-subtle` lines, colored when it paints rather than when it is built.
  private static final class TokenLine implements Border {
    private final int top;
    private final int left;
    private final int bottom;
    private final int right;

    TokenLine(int top, int left, int bottom, int right) {
      this.top = top;
      this.left = left;
      this.bottom = bottom;
      this.right = right;
    }

    @Override
    public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
      g.setColor(StudioTheme.color("border-subtle"));

      if (top > 0) {
        g.fillRect(x, y, width, top);
      }
      if (bottom > 0) {
        g.fillRect(x, y + height - bottom, width, bottom);
      }
      if (left > 0) {
        g.fillRect(x, y, left, height);
      }
      if (right > 0) {
        g.fillRect(x + width - right, y, right, height);
      }
    }

    @Override
    public Insets getBorderInsets(Component c) {
      return new Insets(top, left, bottom, right);
    }

    @Override
    public boolean isBorderOpaque() {
      return true;
    }
  }
}
