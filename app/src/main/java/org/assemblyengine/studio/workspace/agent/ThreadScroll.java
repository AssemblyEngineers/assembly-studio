package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.function.Supplier;
import javax.swing.BoundedRangeModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;

/// Decides whether the conversation follows its newest words or holds where the reader is.
///
/// The reader is either at the bottom or not. While at the bottom, content that grows keeps the
/// bottom in view. Once the reader scrolls up, nothing moves their position: growth only shows a
/// "New messages" button that returns to the bottom. Position is read from the scrollbar after
/// every change the reader makes, and never from changes this class makes itself, so its own
/// scrolling cannot be mistaken for the reader leaving the bottom.
final class ThreadScroll extends StudioPanel {
  /// Pixels short of the end that still count as being at the bottom.
  private static final int AT_BOTTOM = 4;

  private final JScrollPane pane;
  private final JButton latest = Buttons.secondary("New messages", Buttons.Height.COMPACT);
  // The place the button shows in, held for as long as the reader is away from the bottom. Words
  // that arrive then show the button without moving the foot of the view, where a request's
  // choices are held.
  private final JComponent slot =
      new StudioPanel(new BorderLayout()) {
        @Override
        public Dimension getPreferredSize() {
          var size = super.getPreferredSize();
          size.height = latest.getPreferredSize().height;
          return size;
        }
      };
  private boolean following = true;
  private boolean scrolling;
  private int lastMaximum;
  private int lastRange;
  private int lastValue;
  // The request waiting for an answer, if any. Following the bottom never scrolls its start away.
  private Supplier<JComponent> pinned = () -> null;

  ThreadScroll(JComponent content) {
    super(new BorderLayout());
    setOpaque(false);
    pane =
        new JScrollPane(
            content,
            JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    pane.setBorder(null);
    StudioTheme.bg(pane.getViewport(), "surface-panel");
    latest.setName("agentNewMessages");
    latest.getAccessibleContext().setAccessibleName("Scroll to the newest message");
    latest.setVisible(false);
    latest.addActionListener(event -> jumpToLatest());
    add(pane, BorderLayout.CENTER);
    slot.setOpaque(false);
    slot.setVisible(false);
    slot.add(latest);
    add(slot, BorderLayout.SOUTH);
    pane.getVerticalScrollBar().getModel().addChangeListener(event -> moved());
  }

  JScrollPane pane() {
    return pane;
  }

  /// Keeps the start of a request that is taller than the view in view while following.
  void pin(Supplier<JComponent> request) {
    pinned = request;
  }

  JViewport viewport() {
    return pane.getViewport();
  }

  /// Whether new words keep the bottom in view.
  boolean following() {
    return following;
  }

  /// Whether words arrived below what the reader is looking at since they last were at the bottom.
  boolean hasUnseen() {
    return latest.isVisible();
  }

  void jumpToLatest() {
    follow(true);
    scrollToEnd();
  }

  /// Reads the scrollbar after each change. A changed value is the reader scrolling, or the pane
  /// settling after content left, and either way says where they now are. A changed range with the
  /// value unchanged is growth, or the pane being resized, and is judged by where the reader was
  /// before it, since after it they would always seem to be short of the end.
  private void moved() {
    if (scrolling) return;
    var model = pane.getVerticalScrollBar().getModel();
    boolean valueMoved = model.getValue() != lastValue;
    boolean grew = model.getMaximum() > lastMaximum;
    boolean reshaped = model.getMaximum() - model.getExtent() != lastRange;
    if (valueMoved) {
      follow(atBottom(model));
    } else if (following && reshaped) {
      scrollToEnd();
      return;
    } else if (!following && grew) {
      latest.setVisible(true);
    }
    remember(model);
  }

  private void follow(boolean bottom) {
    following = bottom;
    if (bottom) latest.setVisible(false);
    if (slot.isVisible() == bottom) {
      slot.setVisible(!bottom);
      revalidate();
    }
  }

  private void remember(BoundedRangeModel model) {
    lastValue = model.getValue();
    lastMaximum = model.getMaximum();
    lastRange = model.getMaximum() - model.getExtent();
  }

  private void scrollToEnd() {
    var model = pane.getVerticalScrollBar().getModel();
    scrolling = true;
    try {
      model.setValue(model.getMaximum() - model.getExtent());
      var request = pinned.get();
      if (request != null && request.isVisible()) {
        int top = SwingUtilities.convertPoint(request, 0, 0, pane.getViewport().getView()).y;
        if (request.getHeight() > model.getExtent()) model.setValue(top);
      }
    } finally {
      scrolling = false;
    }
    remember(model);
  }

  private static boolean atBottom(BoundedRangeModel model) {
    return model.getValue() + model.getExtent() >= model.getMaximum() - AT_BOTTOM;
  }
}
