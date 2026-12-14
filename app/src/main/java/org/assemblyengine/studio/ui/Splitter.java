package org.assemblyengine.studio.ui;

import java.awt.Dimension;
import java.awt.Graphics;
import javax.swing.JComponent;
import javax.swing.JSplitPane;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;

/// A frame-coloured gap with a generous splitter hit target, rather than two pane outlines.
///
/// The panes get a small minimum size, since a tool window's own minimum is its toolbar's full
/// width and would pin the divider in place.
public final class Splitter extends JSplitPane {
  public static final String DEFAULT_LOCATION = "studio.resetSplit";
  private static final Dimension MINIMUM = new Dimension(160, 90);

  /// Splits two components with continuous layout.
  ///
  /// @param orientation [JSplitPane#HORIZONTAL_SPLIT] or [JSplitPane#VERTICAL_SPLIT]
  /// @param weight the share of extra space the first component gets when the split is resized,
  ///   from 0 to 1
  public Splitter(int orientation, JComponent a, JComponent b, double weight) {
    super(orientation, true, a, b);
    a.setMinimumSize(MINIMUM);
    b.setMinimumSize(MINIMUM);
    setResizeWeight(weight);
    setBorder(null);
  }

  @Override
  public void updateUI() {
    // FlatLaf's divider is replaced on every theme switch, so ours is put back each time.
    setUI(new LineUI());
    setDividerSize(StudioTheme.px("pane-gap"));
    setBorder(null);
    revalidate();
  }

  private static final class LineUI extends BasicSplitPaneUI {
    @Override
    public BasicSplitPaneDivider createDefaultDivider() {
      return new LineDivider(this);
    }
  }

  /// Empty frame space is enough separation; focus and selection retain their own marks.
  private static final class LineDivider extends BasicSplitPaneDivider {
    LineDivider(BasicSplitPaneUI ui) {
      super(ui);
      addMouseListener(
          new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
              if (event.getClickCount() == 2
                  && javax.swing.SwingUtilities.isLeftMouseButton(event)
                  && splitPane.getClientProperty(DEFAULT_LOCATION) instanceof Runnable reset)
                reset.run();
            }
          });
      setBorder(null);
    }

    @Override
    public void paint(Graphics g) {
      g.setColor(StudioTheme.color("surface-base"));
      g.fillRect(0, 0, getWidth(), getHeight());
    }
  }
}
