package org.assemblyengine.studio.testkit;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Tokens;

/// Paints a module's profile, overlays and element pictures offscreen with Studio's dark, light and
/// high contrast tokens, from a context the test has set up: a started module, its site files and
/// its selection.
///
/// These are testing aids. They put the items Studio would draw in their places, in their token
/// colors and with their labels, so that a test can be read by eye. They are not Studio's painters
/// and their pixels differ from Studio's:
///
/// - Every label is drawn. Studio leaves off a profile label that would cover another.
/// - An overlay shows one Top layer or Side section, fitted to all of the overlay, with its key
///   beside it. There is no 3D view, no design outline, no block and no other overlay.
/// - The key takes up to two fifths of the image. A caption wraps into it in full, and Studio
///   shortens some long ones and leaves a key out when it does not fit. A label or a swatch's name
///   that has no room is cut with an ellipsis.
/// - Nothing under a pointer is drawn: no readout, ring or tooltip.
/// - Fonts are the JDK's logical fonts and no size is scaled.
///
/// Each call switches the context through the three themes, which notifies token listeners, and
/// then puts its theme back. A call from another thread hops to the EDT.
public final class DrawingScreenshots {
  private static final String NAME = "[A-Za-z0-9_.-]+";

  private DrawingScreenshots() {}

  /// Paints the profile chart at 640 by 360 pixels using [#paintProfile(FakeStudioContext, Path,
  /// int, int)].
  ///
  /// @param context open context with the module's sources registered
  /// @param directory output directory, created if necessary
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  public static List<Path> paintProfile(FakeStudioContext context, Path directory)
      throws IOException {
    return paintProfile(context, directory, 640, 360);
  }

  /// Paints what the profile chart shows for the context's selection: the legend, axes, bands,
  /// lines, marked distances and markers of every source in [FakeStudioContext#shownProfileIds()].
  /// Each marker state has the head and stem style Studio gives it. With nothing to show, the image
  /// holds the sentence Studio shows instead.
  ///
  /// Writes `profile-dark.png`, `profile-light.png` and `profile-hc.png`.
  ///
  /// @param context open context with the module's sources registered
  /// @param directory output directory, created if necessary
  /// @param width positive image width in pixels
  /// @param height positive image height in pixels
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException if a dimension is nonpositive or a source fails as
  ///   [FakeStudioContext#readProfile] describes
  public static List<Path> paintProfile(
      FakeStudioContext context, Path directory, int width, int height) throws IOException {
    return paint(
        context,
        "profile",
        directory,
        width,
        height,
        () -> {
          var shown = context.shownProfiles();
          var empty = context.profileAwaitsSelection();
          return g -> ChartDrawing.paint(g, context.tokens(), width, height, shown, empty);
        });
  }

  /// Paints one Top layer of an overlay at 640 by 480 pixels using [#paintTop(FakeStudioContext,
  /// String, int, Path, int, int)].
  ///
  /// @param context open context with the overlay registered
  /// @param overlayId module-local overlay ID
  /// @param layer the block layer on Y
  /// @param directory output directory, created if necessary
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  public static List<Path> paintTop(
      FakeStudioContext context, String overlayId, int layer, Path directory) throws IOException {
    return paintTop(context, overlayId, layer, directory, 640, 480);
  }

  /// Paints what an overlay shows in the Top view at one layer, X to the right and Z downward, with
  /// the key Studio gives the layer. What shows in a layer follows
  /// [org.assemblyengine.studio.api.Viewport]. The overlay is read as
  /// [FakeStudioContext#readOverlay] reads it, and the view is fitted to all of it, so two layers
  /// of one overlay line up.
  ///
  /// Writes `<overlayId>-top-<layer>-dark.png`, `-light.png` and `-hc.png`.
  ///
  /// @param context open context with the overlay registered
  /// @param overlayId module-local overlay ID made of ASCII letters, digits, underscores, dots or
  ///   hyphens
  /// @param layer the block layer on Y, which covers `layer` up to `layer + 1`
  /// @param directory output directory, created if necessary
  /// @param width positive image width in pixels
  /// @param height positive image height in pixels
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException if a dimension is nonpositive, the ID is unsafe or unknown,
  ///   or the overlay fails as [FakeStudioContext#readOverlay] describes
  public static List<Path> paintTop(
      FakeStudioContext context, String overlayId, int layer, Path directory, int width, int height)
      throws IOException {
    return paintSlice(context, overlayId, true, layer, directory, width, height);
  }

  /// Paints one Side section of an overlay at 640 by 480 pixels using
  /// [#paintSide(FakeStudioContext, String, int, Path, int, int)].
  ///
  /// @param context open context with the overlay registered
  /// @param overlayId module-local overlay ID
  /// @param section the block section on Z
  /// @param directory output directory, created if necessary
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  public static List<Path> paintSide(
      FakeStudioContext context, String overlayId, int section, Path directory) throws IOException {
    return paintSide(context, overlayId, section, directory, 640, 480);
  }

  /// Paints what an overlay shows in the Side view at one section, X to the right and Y upward. It
  /// is [#paintTop(FakeStudioContext, String, int, Path, int, int)] along Z.
  ///
  /// Writes `<overlayId>-side-<section>-dark.png`, `-light.png` and `-hc.png`.
  ///
  /// @param context open context with the overlay registered
  /// @param overlayId module-local overlay ID
  /// @param section the block section on Z
  /// @param directory output directory, created if necessary
  /// @param width positive image width in pixels
  /// @param height positive image height in pixels
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException as for [#paintTop(FakeStudioContext, String, int, Path, int,
  ///   int)]
  public static List<Path> paintSide(
      FakeStudioContext context,
      String overlayId,
      int section,
      Path directory,
      int width,
      int height)
      throws IOException {
    return paintSlice(context, overlayId, false, section, directory, width, height);
  }

  private static List<Path> paintSlice(
      FakeStudioContext context,
      String overlayId,
      boolean top,
      int at,
      Path directory,
      int width,
      int height)
      throws IOException {
    String name = safe(overlayId) + (top ? "-top-" : "-side-") + at;
    return paint(
        context,
        name,
        directory,
        width,
        height,
        () -> {
          var overlay = context.readOverlay(overlayId);
          return g ->
              new SliceDrawing(g, context.tokens(), top, at)
                  .paint(overlay, overlayId, width, height);
        });
  }

  /// Paints an element's picture at 128 by 96 pixels using [#paintPicture(FakeStudioContext,
  /// String, Path, int, int)].
  ///
  /// @param context open context with the module's pictures registered
  /// @param element name of the element the picture is of
  /// @param directory output directory, created if necessary
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  public static List<Path> paintPicture(FakeStudioContext context, String element, Path directory)
      throws IOException {
    return paintPicture(context, element, directory, 128, 96);
  }

  /// Paints the picture that [FakeStudioContext#picture(String)] gives for an element, fitted to
  /// the image with its proportions, as a picker's tile draws it. A stroke that names no color
  /// takes the tile's text color.
  ///
  /// Writes `picture-<element>-dark.png`, `-light.png` and `-hc.png`.
  ///
  /// @param context open context with the module's pictures registered
  /// @param element name of the element, made of ASCII letters, digits, underscores, dots or
  ///   hyphens
  /// @param directory output directory, created if necessary
  /// @param width positive image width in pixels
  /// @param height positive image height in pixels
  /// @return immutable paths to the dark, light and high contrast PNGs, in that order
  /// @throws IOException if the directory cannot be created or a PNG cannot be written
  /// @throws IllegalArgumentException if a dimension is nonpositive, the name is unsafe, the module
  ///   gives no picture for the element or a stroke names an unknown color token
  public static List<Path> paintPicture(
      FakeStudioContext context, String element, Path directory, int width, int height)
      throws IOException {
    return paint(
        context,
        "picture-" + safe(element),
        directory,
        width,
        height,
        () -> {
          var picture =
              context
                  .picture(element)
                  .orElseThrow(
                      () -> new IllegalArgumentException("No picture for element: " + element));
          return g -> picture(g, context.tokens(), picture, width, height);
        });
  }

  private static void picture(
      Graphics2D g, Tokens tokens, Contributions.Picture picture, int width, int height) {
    g.setColor(tokens.color("surface-base"));
    g.fillRect(0, 0, width, height);
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    int inset = tokens.size("space-8");
    double across = Math.max(1, width - 2 * inset);
    double down = Math.max(1, height - 2 * inset);
    double scale = Math.min(across / picture.width(), down / picture.height());
    double left = (width - picture.width() * scale) / 2;
    double bottom = (height + picture.height() * scale) / 2;
    g.setStroke(
        new BasicStroke(
            tokens.size("stroke-selection"), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    for (var stroke : picture.strokes()) {
      var path = new Path2D.Double();
      for (var point : stroke.points()) {
        double x = left + point.x() * scale;
        double y = bottom - point.y() * scale;
        if (path.getCurrentPoint() == null) path.moveTo(x, y);
        else path.lineTo(x, y);
      }
      String token = stroke.colorToken().isEmpty() ? "text-primary" : stroke.colorToken();
      g.setColor(tokens.color(token));
      if (stroke.filled()) {
        path.closePath();
        g.fill(path);
      } else g.draw(path);
    }
  }

  private static String safe(String name) {
    if (!name.matches(NAME)) throw new IllegalArgumentException("Unsafe name: " + name);
    return name;
  }

  /// @param read reads what the module supplies, once for each theme, and says how to paint it
  private static List<Path> paint(
      FakeStudioContext context,
      String name,
      Path directory,
      int width,
      int height,
      Supplier<Consumer<Graphics2D>> read)
      throws IOException {
    if (width <= 0 || height <= 0)
      throw new IllegalArgumentException("Screenshot dimensions must be positive");
    Files.createDirectories(directory);
    try {
      return Edt.call(() -> inThemes(context, name, directory, width, height, read));
    } catch (UncheckedIOException error) {
      throw error.getCause();
    }
  }

  private static List<Path> inThemes(
      FakeStudioContext context,
      String name,
      Path directory,
      int width,
      int height,
      Supplier<Consumer<Graphics2D>> read) {
    String before = context.theme();
    Throwable primary = null;
    try {
      var paths = new ArrayList<Path>();
      for (var theme : ThemeTokens.THEMES) {
        context.useTheme(theme);
        Path file = directory.resolve(name + "-" + theme + ".png");
        write(file, width, height, read.get());
        paths.add(file);
      }
      return List.copyOf(paths);
    } catch (RuntimeException | Error failure) {
      primary = failure;
      throw failure;
    } finally {
      var restore = new Failures(primary);
      restore.run(() -> context.useTheme(before));
      restore.finish();
    }
  }

  private static void write(Path file, int width, int height, Consumer<Graphics2D> drawing) {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      graphics.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      drawing.accept(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      if (!ImageIO.write(image, "png", file.toFile())) throw new IOException("No PNG writer");
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}
