package org.assemblyengine.studio.capture;

import java.awt.Dimension;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.studio.theme.Theme;

/// What one capture run draws. An empty scenario list means every scenario, each at its own sizes.
///
/// @param scenarios the names to capture, or none for all of them
/// @param sizes the content sizes that replace each scenario's own, or none to keep them
/// @param themes the themes to capture
/// @param scale image pixels for each layout pixel
/// @param root the checkout, which holds the demo sites
/// @param output the folder the images are written to
/// @param listOnly whether to print the scenarios and stop
record CaptureOptions(
    List<String> scenarios,
    List<Dimension> sizes,
    List<Theme> themes,
    double scale,
    Path root,
    Path output,
    boolean listOnly) {
  private static final double MAXIMUM_SCALE = 4;

  /// Reads the `studio.capture.*` system properties the Gradle task sets.
  static CaptureOptions fromProperties() {
    double scale = Double.parseDouble(property("scale", "1"));
    if (!(scale > 0 && scale <= MAXIMUM_SCALE))
      throw new IllegalArgumentException("Choose a scale above 0 and up to 4, not " + scale + ".");
    return new CaptureOptions(
        names(property("scenarios", "")),
        names(property("sizes", "")).stream().map(CaptureOptions::size).toList(),
        names(property("themes", "dark,light")).stream().map(Theme::byId).toList(),
        scale,
        Path.of(property("root", ".")).toAbsolutePath().normalize(),
        Path.of(property("output", "build/screenshots")).toAbsolutePath().normalize(),
        Boolean.parseBoolean(property("list", "false")));
  }

  private static String property(String name, String fallback) {
    return System.getProperty("studio.capture." + name, fallback);
  }

  private static List<String> names(String text) {
    return Arrays.stream(text.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
  }

  static Dimension size(String text) {
    var parts = text.toLowerCase(java.util.Locale.ROOT).split("x");
    if (parts.length != 2)
      throw new IllegalArgumentException("Write a size as 1440x900, not " + text + ".");
    return new Dimension(Integer.parseInt(parts[0].strip()), Integer.parseInt(parts[1].strip()));
  }
}
