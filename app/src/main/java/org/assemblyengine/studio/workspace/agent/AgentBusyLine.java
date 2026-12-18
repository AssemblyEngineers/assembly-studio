package org.assemblyengine.studio.workspace.agent;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;

/// What a running turn waits for, and the way to the request when it waits for the builder.
///
/// The status words are short and fixed, so they are never wrapped or cut. The way to the request
/// sits beside them when both fit, and under them when they do not, which only happens in the state
/// that shows the button at all. The line therefore changes height at the moment the button appears
/// and never while a turn runs on with the same words.
final class AgentBusyLine extends StudioPanel {
  private final JLabel status;
  private final JButton request;

  AgentBusyLine(JLabel status, JButton request) {
    super(null);
    this.status = status;
    this.request = request;
    setOpaque(false);
    setLayout(new Flow());
    add(status);
    add(request);
  }

  private int gap() {
    return StudioTheme.px("space-6");
  }

  /// Whether the button fits beside the words at this width.
  private boolean beside(int width) {
    if (!request.isVisible()) return true;
    return status.getPreferredSize().width + gap() + request.getPreferredSize().width <= width;
  }

  private final class Flow implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      var words = status.getPreferredSize();
      if (!request.isVisible()) return words;
      var button = request.getPreferredSize();
      int width = parent.getWidth() > 0 ? parent.getWidth() : words.width + gap() + button.width;
      if (beside(width))
        return new Dimension(
            words.width + gap() + button.width, Math.max(words.height, button.height));
      return new Dimension(
          Math.max(words.width, button.width), words.height + gap() + button.height);
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return new Dimension(0, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(Container parent) {
      var words = status.getPreferredSize();
      var button = request.getPreferredSize();
      int width = parent.getWidth();
      if (!request.isVisible()) {
        status.setBounds(0, 0, width, parent.getHeight());
        return;
      }
      if (beside(width)) {
        int height = Math.max(words.height, button.height);
        status.setBounds(
            0, (height - words.height) / 2, width - button.width - gap(), words.height);
        request.setBounds(
            width - button.width, (height - button.height) / 2, button.width, button.height);
        return;
      }
      status.setBounds(0, 0, width, words.height);
      request.setBounds(0, words.height + gap(), Math.min(width, button.width), button.height);
    }
  }
}
