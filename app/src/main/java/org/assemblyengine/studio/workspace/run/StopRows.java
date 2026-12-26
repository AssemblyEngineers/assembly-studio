package org.assemblyengine.studio.workspace.run;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.List;
import java.util.function.IntConsumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The places a survey stopped at, each with a button that shows it in the 3D view. One place needs
/// only its button. Several say why beside each, and a long list scrolls.
public final class StopRows extends JScrollPane {
  /// The command that shows a place of the selected run, which every one of these buttons does for
  /// its own place.
  static final String ACTION = "run.show-stop";

  private static final int ROWS_SHOWN = 4;

  /// @param reasons why the survey stopped at each place, in order
  /// @param show given the index of the place to show
  public StopRows(List<String> reasons, IntConsumer show) {
    var rows = new JComponent[reasons.size()];
    for (int i = 0; i < rows.length; i++) rows[i] = row(reasons, i, show);
    var listing = new Listing(Ui.stack(StudioTheme.px("space-4"), rows));
    setViewportView(listing);
    setBorder(BorderFactory.createEmptyBorder());
    setOpaque(false);
    getViewport().setOpaque(false);
    setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    setAlignmentX(LEFT_ALIGNMENT);
    // The rows learn how tall their text is only once they know how wide they are.
    listing.addComponentListener(
        new ComponentAdapter() {
          private int width;

          @Override
          public void componentResized(ComponentEvent event) {
            if (listing.getWidth() == width) return;
            width = listing.getWidth();
            revalidate();
          }
        });
  }

  @Override
  public Dimension getPreferredSize() {
    var size = super.getPreferredSize();
    int limit = ROWS_SHOWN * (StudioTheme.px("row-height-compact") + StudioTheme.px("space-4"));
    size.height = Math.min(size.height, limit);
    return size;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private static JComponent row(List<String> reasons, int index, IntConsumer show) {
    var button = Buttons.secondary("Show", Buttons.Height.COMPACT);
    button.setName("stopShow");
    button.putClientProperty("studio.actionId", ACTION);
    button.getAccessibleContext().setAccessibleDescription(reasons.get(index));
    button.addActionListener(event -> show.accept(index));
    Prose reason = null;
    if (reasons.size() > 1) {
      reason = Prose.small(reasons.get(index), "text-primary");
      reason.setName("stopReason");
    }
    var row = new Row(button, reason);
    button.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            row.scrollRectToVisible(new Rectangle(row.getSize()));
          }
        });
    return row;
  }

  /// A button with its reason wrapped beside it, level with the reason's first line.
  private static final class Row extends StudioPanel {
    private final JButton button;
    private final Prose reason;

    Row(JButton button, Prose reason) {
      super((LayoutManager) null);
      setOpaque(false);
      this.button = button;
      this.reason = reason;
      add(button);
      if (reason != null) add(reason);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = button.getPreferredSize();
      if (reason == null) return size;
      int left = size.width + StudioTheme.px("space-8");
      if (getWidth() > left) reason.setSize(getWidth() - left, reason.getHeight());
      var text = reason.getPreferredSize();
      return new Dimension(left + text.width, Math.max(size.height, top(size) + text.height));
    }

    @Override
    public void doLayout() {
      var size = button.getPreferredSize();
      button.setBounds(0, 0, size.width, size.height);
      if (reason == null) return;
      int left = size.width + StudioTheme.px("space-8");
      reason.setBounds(left, top(size), Math.max(0, getWidth() - left), getHeight() - top(size));
    }

    private int top(Dimension button) {
      var line = reason.getFontMetrics(reason.getFont()).getHeight();
      return Math.max(0, (button.height - line) / 2);
    }
  }

  /// The rows, as wide as the list so that a reason wraps inside it.
  private static final class Listing extends StudioPanel implements Scrollable {
    Listing(JComponent rows) {
      super(new BorderLayout());
      setOpaque(false);
      add(rows, BorderLayout.NORTH);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height-compact");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return visible.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }
}
