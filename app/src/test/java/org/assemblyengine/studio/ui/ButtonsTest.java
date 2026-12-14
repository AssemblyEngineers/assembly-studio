package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.util.stream.IntStream;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ButtonsTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void threeRolesTwoHeightsAndContentSizedButtons(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var primary = Buttons.primary("Apply");
      var secondary = Buttons.secondary("Choose…");
      var quiet = Buttons.quiet("Expand");
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(primary));
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(secondary));
      assertEquals(Buttons.Role.QUIET, Buttons.role(quiet));
      for (var button : new javax.swing.AbstractButton[] {primary, secondary, quiet}) {
        assertTrue(
            button.getPreferredSize().height >= StudioTheme.px("control-height"), button.getText());
      }
      var compact = Buttons.secondary("Copy", Buttons.Height.COMPACT);
      assertEquals(StudioTheme.px("control-height-compact"), compact.getPreferredSize().height);
      assertTrue(compact.getPreferredSize().height < secondary.getPreferredSize().height);
      // Content sized: a box layout never stretches a button.
      assertEquals(primary.getPreferredSize(), primary.getMaximumSize());
      assertTrue(primary.getPreferredSize().width < 140);
      assertEquals("primary", primary.getClientProperty("FlatLaf.styleClass"));
      assertFalse(secondary.getClientProperty("FlatLaf.styleClass") != null);
    });
  }

  @org.junit.jupiter.api.Test
  void iconButtonsAreSquareNamedAndTakeNoFocus() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Icon icon = Icons.get("more");
      var button = Buttons.quiet(icon, "View options");
      int side = StudioTheme.px("toolbar-button");
      assertEquals(new Dimension(side, side), button.getPreferredSize());
      assertEquals("View options", button.getAccessibleContext().getAccessibleName());
      assertEquals("View options", button.getToolTipText());
      assertFalse(button.isFocusable());
      assertEquals(Buttons.Role.QUIET, Buttons.role(button));
      var toggle = Buttons.quietToggle(icon, "Filter");
      assertEquals(new Dimension(side, side), toggle.getPreferredSize());
      var tab = Buttons.quietToggle("Details");
      tab.setSelected(true);
      assertTrue(tab.isSelected());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void beingTheDefaultButtonNeverFillsOrBoldsASecondaryButton(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var secondary = Buttons.secondary("Close");
      var primary = Buttons.primary("Review command");
      var root = new JRootPane();
      var content = new JPanel();
      root.setContentPane(content);
      content.add(secondary);
      content.add(primary);
      var normalSecondary = paint(secondary);
      var normalPrimary = paint(primary);

      root.setDefaultButton(secondary);
      assertTrue(secondary.isDefaultButton());
      var defaultSecondary = paint(secondary);
      assertSameInterior(normalSecondary, defaultSecondary);
      int outline = StudioTheme.color("border-strong").getRGB();
      int y = defaultSecondary.getHeight() / 2;
      assertTrue(
          IntStream.range(0, secondary.getInsets().left)
              .anyMatch(x -> defaultSecondary.getRGB(x, y) == outline),
          "the safe default has a strong outline");

      root.setDefaultButton(primary);
      assertTrue(primary.isDefaultButton());
      var defaultPrimary = paint(primary);
      assertSameInterior(normalPrimary, defaultPrimary);
      // The inset includes text padding; sample halfway across that padding, not a glyph.
      int x = primary.getInsets().left - UIScale.scale(StudioTheme.px("space-4"));
      assertEquals(
          StudioTheme.color("accent-fill").getRGB(),
          defaultPrimary.getRGB(x, defaultPrimary.getHeight() / 2));
    });
  }

  private static BufferedImage paint(JButton button) {
    button.setSize(button.getPreferredSize());
    var image =
        new BufferedImage(button.getWidth(), button.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    button.printAll(graphics);
    graphics.dispose();
    return image;
  }

  private static void assertSameInterior(BufferedImage normal, BufferedImage selectedByEnter) {
    assertEquals(normal.getWidth(), selectedByEnter.getWidth(), "default text does not grow");
    assertEquals(normal.getHeight(), selectedByEnter.getHeight());
    // Compare the label and fill, leaving out the outline and the surrounding focus inset.
    int inset = UIScale.scale(StudioTheme.px("space-8"));
    int width = normal.getWidth() - 2 * inset;
    int height = normal.getHeight() - 2 * inset;
    assertArrayEquals(
        normal.getRGB(inset, inset, width, height, null, 0, width),
        selectedByEnter.getRGB(inset, inset, width, height, null, 0, width));
  }
}
