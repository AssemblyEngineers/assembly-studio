package org.assemblyengine.studio.view3d;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// A place in the world, as typed in the go to coordinates box.
///
/// @param x the east-west block
/// @param y the height, or null to keep the camera's own
/// @param z the north-south block
public record Coordinates(double x, @Nullable Double y, double z) {
  private static final Pattern SEPARATORS = Pattern.compile("[\\s,]+");

  /// Reads two numbers as x and z, keeping the height, or three as x, y and z. Spaces and commas
  /// both separate them.
  ///
  /// @throws IllegalArgumentException with a message fit for the user when the text is not a place
  public static Coordinates parse(String text) {
    String[] parts = SEPARATORS.split(text.strip());
    if (parts.length != 2 && parts.length != 3) {
      throw new IllegalArgumentException("Enter X and Z, or X, Y and Z, as numbers.");
    }
    try {
      double x = number(parts[0]);
      if (parts.length == 2) return new Coordinates(x, null, number(parts[1]));
      return new Coordinates(x, number(parts[1]), number(parts[2]));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Enter X and Z, or X, Y and Z, as numbers.", e);
    }
  }

  // Double.parseDouble accepts NaN and infinity, which are not places.
  private static double number(String part) {
    double value = Double.parseDouble(part);
    if (!Double.isFinite(value)) throw new NumberFormatException(part);
    return value;
  }
}
