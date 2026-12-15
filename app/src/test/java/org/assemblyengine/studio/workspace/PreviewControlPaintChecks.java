package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.view3d.View3dPane;

final class PreviewControlPaintChecks {
  private PreviewControlPaintChecks() {}

  static void cut(Container root, View3dPane preview, BufferedImage image, int current) {
    var slider = assertInstanceOf(JSlider.class, named(preview, "previewCutSlider"));
    var adjust = button(preview, "previewAdjustCut");
    var layers = button(preview, "previewLayers");
    assertHit(root, layers);
    assertTrue(layers.isFocusable());
    assertEquals("Show or hide slice layers", layers.getAccessibleContext().getAccessibleName());
    assertEquals(!slider.isVisible(), adjust.isVisible());
    if (slider.isVisible()) {
      assertHit(root, slider);
      assertTrue(slider.getWidth() >= slider.getMinimumSize().width);
      assertEquals(current, slider.getValue());
      assertThumb(root, slider, image);
      var value = assertInstanceOf(JLabel.class, named(preview, "previewCutValue"));
      assertEquals(Integer.toString(current), value.getText());
      assertText(root, image, value, value.getText(), JLabel.RIGHT);
    } else {
      assertHit(root, adjust);
      assertTrue(adjust.isFocusable());
      assertEquals("Y " + current, adjust.getText());
      assertText(root, image, adjust, adjust.getText(), JLabel.CENTER);
    }
    var slice = preview.sliceView();
    var drawing = SwingUtilities.convertRectangle(slice, slice.drawingBounds(), preview);
    var bar = layers.getParent();
    var header = SwingUtilities.convertRectangle(bar.getParent(), bar.getBounds(), preview);
    assertTrue(drawing.height > 0);
    assertEquals(header.y + header.height, SwingUtilities.convertPoint(slice, 0, 0, preview).y);
    assertFalse(drawing.intersects(header));
  }

  static void assets(Container root, View3dPane preview, BufferedImage image) {
    var status = assertInstanceOf(JLabel.class, named(preview, "previewBannerText"));
    var choose = button(preview, "previewBannerAction");
    var dismiss = button(preview, "previewDismissAssetHint");
    assertTrue(List.of("Untextured preview", "No textures").contains(status.getText()));
    assertTrue(List.of("Choose asset archive…", "Add textures…").contains(choose.getText()));
    assertEquals("Choose asset archive…", choose.getAccessibleContext().getAccessibleName());
    assertEquals("scene.choose-assets", choose.getClientProperty("studio.actionId"));
    assertEquals("scene.dismiss-asset-hint", dismiss.getClientProperty("studio.actionId"));
    assertTrue(choose.isFocusable() && dismiss.isFocusable());
    assertHit(root, choose);
    assertHit(root, dismiss);
    assertText(root, image, status, status.getText(), JLabel.LEFT);
    assertText(root, image, choose, choose.getText(), JLabel.CENTER);
    var statusBounds = bounds(root, status);
    var actionBounds = bounds(root, choose);
    assertTrue(statusBounds.x + statusBounds.width <= actionBounds.x);
    assertTrue(actionBounds.x + actionBounds.width <= bounds(root, dismiss).x);
    assertTrue(preview.editBounds().height > 0);
    assertTrue(preview.editBounds().getMaxY() <= bounds(preview, status).y);
  }

  private static JButton button(Container root, String name) {
    return assertInstanceOf(JButton.class, named(root, name));
  }

  private static Rectangle bounds(Container root, JComponent control) {
    return SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), root);
  }

  private static void assertHit(Container root, JComponent control) {
    var area = bounds(root, control);
    assertEquals(new Rectangle(control.getSize()), control.getVisibleRect());
    assertEquals(
        control,
        SwingUtilities.getDeepestComponentAt(
            root, (int) area.getCenterX(), (int) area.getCenterY()));
  }

  private static void assertText(
      Container root, BufferedImage image, JComponent component, String text, int alignment) {
    int preferred = component.getPreferredSize().width;
    assertTrue(component.getWidth() >= preferred, text + " requires " + preferred + " px");
    assertEquals(new Rectangle(component.getSize()), component.getVisibleRect());
    var area = bounds(root, component);
    var font = component.getFontMetrics(component.getFont());
    int textWidth = font.stringWidth(text);
    int right =
        switch (alignment) {
          case JLabel.RIGHT -> area.x + area.width;
          case JLabel.CENTER -> area.x + (area.width + textWidth) / 2;
          default -> area.x + textWidth;
        };
    var lastGlyph =
        new Rectangle(
            right - font.charWidth(text.charAt(text.length() - 1)),
            area.y + (area.height - font.getHeight()) / 2,
            font.charWidth(text.charAt(text.length() - 1)),
            font.getHeight());
    assertTrue(area.contains(lastGlyph));
    assertTrue(hasInk(image, lastGlyph), "Last glyph of " + text);
  }

  private static void assertThumb(Container root, JSlider slider, BufferedImage image) {
    var area = bounds(root, slider);
    var ink = new Rectangle(0, 0, -1, -1);
    int background = StudioTheme.color("surface-header").getRGB();
    for (int y = area.y; y < area.y + area.height; y++)
      for (int x = area.x; x < area.x + area.width; x++)
        if (image.getRGB(x, y) != background) ink.add(x, y);
    assertTrue(ink.height >= StudioTheme.px("space-8"), "The track contains the thumb at " + area);
  }

  private static boolean hasInk(BufferedImage image, Rectangle region) {
    // The last glyph sits on a flat fill. Include antialiased pixels in every theme.
    for (int x = region.x; x < region.x + region.width; x++) {
      int background = image.getRGB(x, region.y);
      for (int y = region.y + 1; y < region.y + region.height; y++)
        if (image.getRGB(x, y) != background) return true;
    }
    return false;
  }
}
