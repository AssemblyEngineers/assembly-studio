package org.assemblyengine.studio.testkit;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import org.assemblyengine.studio.api.StudioModule;

/// Paints contributed Swing content without a window, with Studio's dark, light and high-contrast
/// tokens. Uses the JDK look and feel and logical fonts, not Studio's FlatLaf runtime dependencies.
public final class PaneScreenshots {
  private PaneScreenshots() {}

  public static List<Path> paint(StudioModule module, String paneId, Path directory)
      throws IOException {
    return paint(module, paneId, directory, 640, 480);
  }

  public static List<Path> paint(
      StudioModule module, String paneId, Path directory, int width, int height)
      throws IOException {
    if (width <= 0 || height <= 0)
      throw new IllegalArgumentException("Screenshot dimensions must be positive");
    if (!paneId.matches("[A-Za-z0-9_.-]+"))
      throw new IllegalArgumentException("Unsafe pane id: " + paneId);
    Files.createDirectories(directory);
    try {
      return Edt.call(() -> {
        var context = new FakeStudioContext();
        var previous = new LinkedHashMap<String, Object>();
        var paths = new ArrayList<Path>();
        try {
          installDefaults(context, previous);
          try {
            module.start(context);
            var pane = context.contributedPane(paneId).content().get();
            if (pane == null) throw new IllegalStateException("Pane content is null: " + paneId);
            for (var theme : ThemeTokens.THEMES) {
              context.useTheme(theme);
              installDefaults(context, previous);
              SwingUtilities.updateComponentTreeUI(pane);
              pane.setSize(width, height);
              layout(pane);
              var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
              var graphics = image.createGraphics();
              try {
                graphics.setColor(context.tokens().color("surface-panel"));
                graphics.fillRect(0, 0, width, height);
                pane.printAll(graphics);
              } finally {
                graphics.dispose();
              }
              Path file = directory.resolve(paneId + "-" + theme + ".png");
              try {
                if (!ImageIO.write(image, "png", file.toFile()))
                  throw new IOException("No PNG writer");
              } catch (IOException error) {
                throw new UncheckedIOException(error);
              }
              paths.add(file);
            }
          } finally {
            module.close();
          }
        } finally {
          context.close();
          previous.forEach(UIManager::put);
        }
        return List.copyOf(paths);
      });
    } catch (UncheckedIOException error) {
      throw error.getCause();
    }
  }

  private static void installDefaults(
      FakeStudioContext context, LinkedHashMap<String, Object> previous) {
    var tokens = context.tokens();
    for (var kind :
        List.of(
            "Panel",
            "Label",
            "Button",
            "TextField",
            "TextArea",
            "List",
            "Table",
            "Tree",
            "ComboBox",
            "CheckBox",
            "ScrollPane",
            "Viewport")) {
      put(
          kind + ".background",
          new javax.swing.plaf.ColorUIResource(tokens.color("surface-panel")),
          previous);
      put(
          kind + ".foreground",
          new javax.swing.plaf.ColorUIResource(tokens.color("text-primary")),
          previous);
      put(kind + ".font", new javax.swing.plaf.FontUIResource(tokens.type("ui-body")), previous);
    }
  }

  private static void put(String key, Object value, LinkedHashMap<String, Object> previous) {
    if (!previous.containsKey(key)) previous.put(key, UIManager.get(key));
    UIManager.put(key, value);
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }
}
