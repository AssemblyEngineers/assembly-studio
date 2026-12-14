package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.formdev.flatlaf.util.UIScale;
import java.awt.image.BufferedImage;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PaneFocusUnderlineTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theFocusMarkDoesNotMoveThePaneOrPersistAfterFocusLeaves(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var tabs = Tabs.create();
      var tab = new JPanel();
      tabs.addTab("Site", tab);
      tabs.addTab("Plan", new JPanel());
      int height = UIScale.scale(StudioTheme.px("header-height"));
      var header = Ui.toolHeader("Site");
      header.setSize(280, height);
      tabs.setSize(280, 300);
      int color = StudioTheme.color("accent").getRGB();
      Tabs.focusUnderline(tabs, false);
      assertNotEquals(color, lastHeaderPixel(tabs, height));
      int contentY = tab.getY();
      Tabs.focusUnderline(tabs, true);
      assertEquals(color, lastHeaderPixel(tabs, height));
      assertEquals(contentY, tab.getY());
      Tabs.focusUnderline(tabs, false);
      Tabs.focusUnderline(header, true);
      assertNotEquals(color, lastHeaderPixel(tabs, height));
      assertEquals(color, lastHeaderPixel(header, height));
    });
  }

  private static int lastHeaderPixel(JComponent component, int headerHeight) {
    component.doLayout();
    var image =
        new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    component.printAll(graphics);
    graphics.dispose();
    return image.getRGB(component.getWidth() - 2, headerHeight - 1);
  }
}
