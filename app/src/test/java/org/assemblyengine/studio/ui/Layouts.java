package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/// Test helpers that lay a component out and paint it without a window.
final class Layouts {
  private Layouts() {}

  /// Gives the component its preferred size and lays out everything under it.
  static void settle(JComponent root) {
    settle(root, root.getPreferredSize().width);
  }

  /// Gives the component a width, and its preferred height at that width, and lays it out.
  static void settle(JComponent root, int width) {
    invalidate(root);
    root.setSize(width, 10);
    layout(root);
    root.setSize(width, root.getPreferredSize().height);
    layout(root);
    layout(root);
  }

  /// Drops the sizes layouts cached, as the revalidation of a component in a window would.
  static void invalidate(Component component) {
    component.invalidate();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        invalidate(child);
      }
    }
  }

  static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) {
        layout(child);
      }
    }
  }

  /// The bounds of a component in the coordinates of an ancestor.
  static Rectangle in(Component ancestor, Component component) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), ancestor);
  }

  /// Paints a settled component to `build/screenshots/<name>.png`.
  static void paint(JComponent root, String name) {
    try {
      var image = new BufferedImage(root.getWidth(), root.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      root.printAll(graphics);
      graphics.dispose();
      var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }
}
