package org.assemblyengine.studio.testkit;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import org.assemblyengine.studio.api.StudioModule;

/// Paints contributed Swing content offscreen with Studio's dark, light and high contrast tokens.
/// It uses the active Swing look and feel and supplies shared defaults for common controls using
/// token colors and JDK logical fonts.
public final class PaneScreenshots {
  private static final List<String> CONTROLS =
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
          "Viewport");

  private PaneScreenshots() {}

  /// Paints a pane at 640 by 480 pixels using [#paint(StudioModule, String, Path, int, int)].
  ///
  /// @param module fresh module that registers the pane during startup
  /// @param paneId module-local pane ID made of ASCII letters, digits, underscores, dots or hyphens
  /// @param directory output directory, created if necessary
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException if the pane ID is empty, uses other characters or is absent
  ///   after module startup
  /// @throws IllegalStateException if the pane factory returns `null`
  public static List<Path> paint(StudioModule module, String paneId, Path directory)
      throws IOException {
    return paint(module, paneId, directory, 640, 480);
  }

  /// Starts the module with an empty dark context and calls the pane factory once. On the EDT it
  /// reuses the component across themes, updating its Swing UI and laying it out before printing.
  /// For custom styling, use token change listeners to update an already mounted component.
  ///
  /// Writes `<paneId>-dark.png`, `<paneId>-light.png` and `<paneId>-hc.png`. A later failure can
  /// leave earlier images in the output directory. The helper closes the module after attempted
  /// startup, closes the context, then restores the prior Swing defaults. Every cleanup step is
  /// attempted even after a failure. The first failure is propagated, with cleanup failures
  /// suppressed on it. Use [StudioModuleChecks] to assert module cleanup.
  ///
  /// @param module fresh module that registers the pane during startup
  /// @param paneId module-local pane ID made of ASCII letters, digits, underscores, dots or hyphens
  /// @param directory output directory, created if necessary
  /// @param width positive image width in pixels
  /// @param height positive image height in pixels
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException if either dimension is nonpositive or the pane ID is empty,
  ///   uses other characters or is absent after module startup
  /// @throws IllegalStateException if the pane factory returns `null`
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
        try {
          return capture(module, paneId, directory, width, height);
        } catch (IOException error) {
          throw new PngWriteFailure(error);
        }
      });
    } catch (PngWriteFailure error) {
      throw error.getCause();
    }
  }

  private static List<Path> capture(
      StudioModule module, String paneId, Path directory, int width, int height)
      throws IOException {
    var previous = captureDefaults();
    var context = new FakeStudioContext();
    boolean startAttempted = false;
    Throwable primary = null;
    try {
      installDefaults(context);
      startAttempted = true;
      module.start(context);
      var pane = context.contributedPane(paneId).content().get();
      if (pane == null) throw new IllegalStateException("Pane content is null: " + paneId);

      var paths = new ArrayList<Path>();
      for (var theme : ThemeTokens.THEMES) {
        context.useTheme(theme);
        installDefaults(context);
        Path file = directory.resolve(paneId + "-" + theme + ".png");
        writePane(pane, context, file, width, height);
        paths.add(file);
      }
      return List.copyOf(paths);
    } catch (IOException | RuntimeException | Error failure) {
      primary = failure;
      throw failure;
    } finally {
      var cleanup = new Failures(primary);
      if (startAttempted) cleanup.run(() -> module.close());
      cleanup.run(context::close);
      previous.forEach((key, value) -> cleanup.run(() -> UIManager.put(key, value)));
      cleanup.finish();
    }
  }

  private static void writePane(
      JComponent pane, FakeStudioContext context, Path file, int width, int height)
      throws IOException {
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
    if (!ImageIO.write(image, "png", file.toFile())) throw new IOException("No PNG writer");
  }

  private static Map<String, Object> captureDefaults() {
    // Iterate the developer defaults to preserve raw values and absent overrides. Lookup would
    // resolve lazy values and pick up inherited defaults from the look and feel.
    var overrides = new HashMap<Object, Object>();
    UIManager.getDefaults().forEach(overrides::put);
    var previous = new LinkedHashMap<String, Object>();
    for (var control : CONTROLS) {
      for (var property : List.of("background", "foreground", "font")) {
        String key = control + "." + property;
        previous.put(key, overrides.get(key));
      }
    }
    return previous;
  }

  private static void installDefaults(FakeStudioContext context) {
    var tokens = context.tokens();
    for (var control : CONTROLS) {
      UIManager.put(control + ".background", new ColorUIResource(tokens.color("surface-panel")));
      UIManager.put(control + ".foreground", new ColorUIResource(tokens.color("text-primary")));
      UIManager.put(control + ".font", new FontUIResource(tokens.type("ui-body")));
    }
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static final class PngWriteFailure extends UncheckedIOException {
    PngWriteFailure(IOException cause) {
      super(cause);
    }
  }
}
