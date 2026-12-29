package org.assemblyengine.studio.testkit;

import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// What Studio refuses when it draws an overlay or reads a profile. The records of `studio-api`
/// check what they can by themselves. Geometry and token names are only checked by the host.
final class DrawingRules {
  private DrawingRules() {}

  /// One primitive to draw, with the pickable it is a part of, or null.
  record Part(Viewport.Primitive primitive, Viewport.@Nullable Pickable pickable) {}

  /// The primitives of an overlay in drawing order, with each pickable replaced by its parts.
  static List<Part> parts(Viewport.Overlay overlay) {
    var parts = new ArrayList<Part>(overlay.primitives().size());
    for (var primitive : overlay.primitives()) {
      if (primitive instanceof Viewport.Pickable pickable) {
        for (var part : pickable.parts()) parts.add(new Part(part, pickable));
      } else parts.add(new Part(primitive, null));
    }
    return parts;
  }

  /// The color a primitive takes in the key. A pickable has none of its own.
  static String colorToken(Viewport.Primitive primitive) {
    return switch (primitive) {
      case Viewport.Line line -> line.colorToken();
      case Viewport.Shape shape -> shape.colorToken();
      case Viewport.ShadedColumn column -> column.colorToken();
      case Viewport.Outline outline -> outline.colorToken();
      case Viewport.Label label -> label.colorToken();
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    };
  }

  static void overlay(Viewport.Overlay overlay, ThemeTokens tokens) {
    for (var part : parts(overlay)) primitive(part.primitive(), tokens);
    for (var entry : swatches(overlay))
      Objects.requireNonNull(entry.label(), "Overlay legend label is null.");
  }

  /// The legend entries whose color the overlay draws, in whichever view. Studio's key shows no
  /// others.
  static List<Viewport.LegendEntry> swatches(Viewport.Overlay overlay) {
    var colors = parts(overlay).stream().map(part -> colorToken(part.primitive())).collect(toSet());
    return overlay.legend().stream().filter(entry -> colors.contains(entry.colorToken())).toList();
  }

  private static void primitive(Viewport.Primitive primitive, ThemeTokens tokens) {
    switch (primitive) {
      case Viewport.Line line -> {
        finite(line.from());
        finite(line.to());
        stroke(line.sizeToken(), tokens);
      }
      case Viewport.Shape shape -> planar(shape.vertices());
      case Viewport.ShadedColumn column -> box(column.minimum(), column.maximum());
      case Viewport.Outline outline -> {
        box(outline.minimum(), outline.maximum());
        stroke(outline.sizeToken(), tokens);
      }
      case Viewport.Label label -> {
        finite(label.at());
        tokens.type(label.sizeToken());
      }
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    }
    tokens.color(colorToken(primitive));
  }

  private static void stroke(String sizeToken, ThemeTokens tokens) {
    if (tokens.size(sizeToken) <= 0)
      throw new IllegalArgumentException("Line stroke must be positive.");
  }

  private static void finite(Workspace.Point point) {
    Objects.requireNonNull(point, "Overlay point is null.");
    if (!Double.isFinite(point.x()) || !Double.isFinite(point.y()) || !Double.isFinite(point.z())) {
      throw new IllegalArgumentException("Overlay coordinates must be finite.");
    }
  }

  private static void box(Workspace.Point minimum, Workspace.Point maximum) {
    finite(minimum);
    finite(maximum);
    if (minimum.x() > maximum.x() || minimum.y() > maximum.y() || minimum.z() > maximum.z()) {
      throw new IllegalArgumentException("Box minimum must not exceed its maximum.");
    }
  }

  private static void planar(List<Workspace.Point> vertices) {
    if (vertices.size() < 3) throw new IllegalArgumentException("A shape needs three vertices.");
    for (var vertex : vertices) finite(vertex);
    var origin = vertices.getFirst();
    double scale = 0;
    for (var vertex : vertices) {
      var from = minus(vertex, origin, 1);
      scale =
          Math.max(
              scale, Math.max(Math.abs(from[0]), Math.max(Math.abs(from[1]), Math.abs(from[2]))));
    }
    if (!Double.isFinite(scale) || scale == 0) {
      throw new IllegalArgumentException("Shape extent must be finite and nonzero.");
    }
    var normal = normal(vertices, scale);
    for (var vertex : vertices) {
      var from = minus(vertex, origin, scale);
      double distance = normal[0] * from[0] + normal[1] * from[1] + normal[2] * from[2];
      if (Math.abs(distance) > 1e-8) {
        throw new IllegalArgumentException("Shape vertices must be planar.");
      }
    }
  }

  // The unit normal of the first corner that is not straight.
  private static double[] normal(List<Workspace.Point> vertices, double scale) {
    var origin = vertices.getFirst();
    for (int i = 1; i + 1 < vertices.size(); i++) {
      var p = minus(vertices.get(i), origin, scale);
      var q = minus(vertices.get(i + 1), origin, scale);
      double x = p[1] * q[2] - p[2] * q[1];
      double y = p[2] * q[0] - p[0] * q[2];
      double z = p[0] * q[1] - p[1] * q[0];
      double length = Math.hypot(Math.hypot(x, y), z);
      if (length > 1e-12) return new double[] {x / length, y / length, z / length};
    }
    throw new IllegalArgumentException("Shape vertices are collinear.");
  }

  private static double[] minus(Workspace.Point a, Workspace.Point b, double scale) {
    return new double[] {(a.x() - b.x()) / scale, (a.y() - b.y()) / scale, (a.z() - b.z()) / scale};
  }

  /// Refuses what Studio leaves off the chart and reports.
  static void profile(ProfileSnapshot snapshot, Consumer<String> colorToken) {
    for (var line : snapshot.lines()) named(line.colorToken(), colorToken);
    for (var band : snapshot.bands()) named(band.colorToken(), colorToken);
    var ids = new HashSet<String>();
    for (ProfileSource.Marker marker : snapshot.markers()) {
      if (!ids.add(marker.id()))
        throw new IllegalArgumentException("Two profile markers have the id " + marker.id() + ".");
    }
    var at = snapshot.selectedAt();
    if (at.isPresent() && !(at.getAsDouble() >= 0 && Double.isFinite(at.getAsDouble())))
      throw new IllegalArgumentException(
          "The selected distance of a profile must be finite and not negative.");
  }

  // An empty token asks for the chart's own palette.
  private static void named(String token, Consumer<String> colorToken) {
    if (!token.isEmpty()) colorToken.accept(token);
  }
}
