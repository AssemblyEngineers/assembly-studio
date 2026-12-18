package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Dimension;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class ThreadScrollTest {
  /// A reader scrolled up to press something, such as a request's Deny held at the foot of the
  /// view. Words that arrive below say so without moving the foot of the view up.
  @Test
  void newMessagesBelowDoNotMoveTheFootOfTheView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var content = new JPanel();
      content.setPreferredSize(new Dimension(300, 2000));
      var scroll = new ThreadScroll(content);
      scroll.setSize(300, 400);
      layout(scroll);
      var bar = scroll.pane().getVerticalScrollBar();
      bar.setValue(bar.getMaximum());
      layout(scroll);
      bar.setValue(600);
      layout(scroll);
      int foot = scroll.viewport().getHeight();

      content.setPreferredSize(new Dimension(300, 2400));
      content.revalidate();
      layout(scroll);
      assertTrue(scroll.hasUnseen(), "the reader is told of the new words");
      layout(scroll);
      assertEquals(foot, scroll.viewport().getHeight(), "the foot of the view moved");
      assertEquals(600, bar.getValue(), "the reader's place moved");
    });
  }

  private static void layout(Container container) {
    container.invalidate();
    container.validate();
    container.doLayout();
    for (var child : container.getComponents()) if (child instanceof Container inner) layout(inner);
  }
}
