package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class SplitterTest {
  /// Swing stores the divider's place on each layout only once the split has painted, so a grab
  /// area counted as part of that place moves the panes a few pixels every time.
  @Test
  void theDividerStaysWhereItWasPutOverRepeatedLayouts() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (int orientation : new int[] {JSplitPane.HORIZONTAL_SPLIT, JSplitPane.VERTICAL_SPLIT}) {
        var split = split(orientation);
        for (int pass = 0; pass < 10; pass++) {
          split.doLayout();
          paint(split);
        }
        assertEquals(240, split.getDividerLocation());
        assertEquals(240, split.getUI().getDividerLocation(split));
      }
    });
  }

  @Test
  void theLineIsThinAndItsGripIsWide() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var split = split(JSplitPane.HORIZONTAL_SPLIT);
      var grip = split.grip();
      assertEquals(240, split.getLeftComponent().getWidth());
      assertEquals(240 + StudioTheme.px("pane-gap"), split.getRightComponent().getX());
      assertEquals(StudioTheme.px("pane-grab"), grip.getWidth());
      assertTrue(grip.getX() < 240 && grip.getX() + grip.getWidth() > 241);
      assertEquals(0, split.getComponentZOrder(grip));
    });
  }

  private static Splitter split(int orientation) {
    var split = new Splitter(orientation, new JPanel(), new JPanel(), 0);
    split.setSize(1000, 600);
    split.setDividerLocation(240);
    split.doLayout();
    paint(split);
    split.doLayout();
    return split;
  }

  private static void paint(Splitter split) {
    var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    split.paint(graphics);
    graphics.dispose();
  }
}
