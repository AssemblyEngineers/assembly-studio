package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Paints annotation boxes, selection highlights, slice markers and live canvas drafts, and tests
/// screen-space hits on saved annotations in 3D, Top and Side views.
final class AnnotationOverlay {
  /// Live geometry being placed or held open in the canvas composer.
  record Draft(
      boolean boxMode,
      Annotation.@Nullable Position hover,
      Annotation.@Nullable Position anchor,
      Annotation.@Nullable Box box,
      @Nullable Point pointer,
      boolean locked) {}

  @FunctionalInterface
  private interface Projection {
    double @Nullable [] pixel(double x, double y, double z);
  }

  private final BasicStroke hairline = new BasicStroke(StudioTheme.px("stroke-hairline"));
  private final BasicStroke selectionStroke = new BasicStroke(StudioTheme.px("stroke-selection"));
  private final BasicStroke haloStroke =
      new BasicStroke(
          StudioTheme.px("stroke-selection") + StudioTheme.px("stroke-focus"),
          BasicStroke.CAP_ROUND,
          BasicStroke.JOIN_ROUND);
  private final BasicStroke dashedHairline =
      new BasicStroke(
          StudioTheme.px("stroke-hairline"),
          BasicStroke.CAP_BUTT,
          BasicStroke.JOIN_ROUND,
          1f,
          new float[] {StudioTheme.px("space-4"), StudioTheme.px("space-4")},
          0f);
  private final BasicStroke dashedSelection =
      new BasicStroke(
          StudioTheme.px("stroke-selection"),
          BasicStroke.CAP_BUTT,
          BasicStroke.JOIN_ROUND,
          1f,
          new float[] {StudioTheme.px("space-4"), StudioTheme.px("space-4")},
          0f);

  void paintScene(
      Graphics2D graphics,
      float[] matrix,
      int width,
      int height,
      List<Annotation> notes,
      boolean visible,
      @Nullable String selectedId,
      @Nullable String hoveredId,
      @Nullable Draft draft) {
    if ((!visible || notes.isEmpty()) && draft == null) return;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      Projection projection = (x, y, z) -> project(matrix, width, height, x, y, z);
      if (visible) paintSavedScene(g, projection, notes, selectedId, hoveredId);
      if (draft != null) paintDraft(g, projection, draft, false, 0);
    } finally {
      g.dispose();
    }
  }

  void paintSlice(
      Graphics2D graphics,
      SchematicView slice,
      List<Annotation> notes,
      boolean visible,
      @Nullable String selectedId,
      @Nullable String hoveredId,
      @Nullable Draft draft) {
    if ((!visible || notes.isEmpty()) && draft == null) return;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      boolean plan = slice.mode() == SchematicView.Mode.PLAN;
      int level = plan ? slice.layerY() : slice.sectionZ();
      Projection projection = (x, y, z) -> slicePixel(slice, x, y, z);
      if (visible) paintSavedSlice(g, slice, notes, plan, level, selectedId, hoveredId);
      if (draft != null) paintDraft(g, projection, draft, true, plan ? 0 : 1);
    } finally {
      g.dispose();
    }
  }

  private void paintSavedScene(
      Graphics2D g,
      Projection projection,
      List<Annotation> notes,
      @Nullable String selectedId,
      @Nullable String hoveredId) {
    for (var note : notes) {
      if (!note.isSpatial()) continue;
      boolean selected = Objects.equals(note.id(), selectedId);
      boolean hovered = Objects.equals(note.id(), hoveredId);
      if (note.box().isPresent()) {
        paintBox3d(
            g,
            projection,
            note.box().get(),
            note.status() == Annotation.Status.DONE,
            selected,
            hovered);
      } else if ((selected || hovered) && note.at().isPresent()) {
        paintPointHighlight(g, projection, note.at().get(), selected);
      }
    }
  }

  private void paintBox3d(
      Graphics2D g,
      Projection projection,
      Annotation.Box box,
      boolean done,
      boolean selected,
      boolean hovered) {
    double x0 = box.min().x();
    double y0 = box.min().y();
    double z0 = box.min().z();
    double x1 = (double) box.max().x() + 1.0;
    double y1 = (double) box.max().y() + 1.0;
    double z1 = (double) box.max().z() + 1.0;
    var corners = boxCorners(projection, x0, y0, z0, x1, y1, z1);
    paintFaceFill(g, corners, 0, 1, 5, 4, boxFill(done, selected, hovered));
    paintFaceFill(g, corners, 2, 3, 7, 6, boxFill(done, selected, hovered));
    var stroke =
        done
            ? (selected || hovered ? dashedSelection : dashedHairline)
            : (selected || hovered ? selectionStroke : hairline);
    var color = boxInk(done, selected, hovered);
    drawBoxEdgesWithHalo(g, corners, color, stroke);
    if (selected || hovered) {
      paintCornerDots(g, corners, color);
    }
  }

  private void paintPointHighlight(
      Graphics2D g, Projection projection, Annotation.Position at, boolean selected) {
    var pixel = projection.pixel(at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
    if (pixel == null) return;
    int radius = StudioTheme.px("annotation-pin-radius") + StudioTheme.px("space-2");
    int middle = StudioTheme.px("annotation-pin-height") * 2 / 3;
    double cx = pixel[0];
    double cy = pixel[1] - middle;
    g.setColor(StudioTheme.color("overlay-halo"));
    g.setStroke(haloStroke);
    g.draw(new Ellipse2D.Double(cx - radius, cy - radius, 2.0 * radius, 2.0 * radius));
    g.setColor(StudioTheme.color(selected ? "cad-snap" : "accent-text"));
    g.setStroke(selectionStroke);
    g.draw(new Ellipse2D.Double(cx - radius, cy - radius, 2.0 * radius, 2.0 * radius));
  }

  private void paintSavedSlice(
      Graphics2D g,
      SchematicView slice,
      List<Annotation> notes,
      boolean plan,
      int level,
      @Nullable String selectedId,
      @Nullable String hoveredId) {
    for (var note : notes) {
      if (!note.isSpatial()) continue;
      boolean selected = Objects.equals(note.id(), selectedId);
      boolean hovered = Objects.equals(note.id(), hoveredId);
      boolean done = note.status() == Annotation.Status.DONE;
      if (note.box().isPresent()) {
        paintSliceBox(g, slice, note.box().get(), plan, level, done, selected, hovered);
      } else if (note.at().isPresent()) {
        paintSlicePin(g, slice, note.at().get(), plan, level, done, selected, hovered);
      }
    }
  }

  private void paintSliceBox(
      Graphics2D g,
      SchematicView slice,
      Annotation.Box box,
      boolean plan,
      int level,
      boolean done,
      boolean selected,
      boolean hovered) {
    var rect = sliceBoxRect(slice, box, plan);
    if (rect == null) return;
    boolean onSlice =
        plan
            ? level >= box.min().y() && level <= box.max().y()
            : level >= box.min().z() && level <= box.max().z();
    if (onSlice) {
      g.setColor(boxFill(done, selected, hovered));
      g.fill(rect);
    }
    var stroke =
        (!onSlice || done)
            ? (selected || hovered ? dashedSelection : dashedHairline)
            : (selected || hovered ? selectionStroke : hairline);
    g.setColor(StudioTheme.color("overlay-halo"));
    g.setStroke(haloStroke);
    g.draw(rect);
    g.setColor(boxInk(done, selected, hovered));
    g.setStroke(stroke);
    g.draw(rect);
  }

  private void paintSlicePin(
      Graphics2D g,
      SchematicView slice,
      Annotation.Position at,
      boolean plan,
      int level,
      boolean done,
      boolean selected,
      boolean hovered) {
    var pixel = slicePixel(slice, at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
    if (pixel == null) return;
    boolean onSlice = plan ? at.y() == level : at.z() == level;
    int radius = StudioTheme.px("space-4") + (selected || hovered ? StudioTheme.px("space-2") : 0);
    var marker = diamond(pixel[0], pixel[1], radius);
    if (onSlice) {
      g.setColor(boxInk(done, selected, hovered));
      g.fill(marker);
    }
    g.setColor(StudioTheme.color(selected ? "cad-snap" : "text-primary"));
    g.setStroke(onSlice ? selectionStroke : dashedHairline);
    g.draw(marker);
  }

  private void paintDraft(
      Graphics2D g, Projection projection, Draft draft, boolean slice, int sliceAxis) {
    var snap = StudioTheme.color("cad-snap");
    if (draft.box() != null) {
      paintDraftBox(g, projection, draft.box(), slice);
      if (draft.pointer() != null && !draft.locked()) {
        paintChip(g, draft.pointer().x, draft.pointer().y, draft.box().sizeLabel() + " blocks");
      }
      return;
    }
    if (draft.hover() == null) return;
    var cell = draft.hover();
    if (draft.locked()) {
      paintDraftPin(g, projection, cell);
      return;
    }
    var box = new Annotation.Box(cell, cell);
    paintDraftBox(g, projection, box, slice);
    if (draft.pointer() != null) {
      paintCrosshair(g, draft.pointer().x, draft.pointer().y, snap);
      var label =
          slice && sliceAxis == 1
              ? "X " + cell.x() + "  Y " + cell.y() + "  Z " + cell.z()
              : "X " + cell.x() + "  Y " + cell.y() + "  Z " + cell.z();
      paintChip(g, draft.pointer().x, draft.pointer().y, label);
    }
  }

  private void paintDraftBox(
      Graphics2D g, Projection projection, Annotation.Box box, boolean slice) {
    var snap = StudioTheme.color("cad-snap");
    double x0 = box.min().x();
    double y0 = box.min().y();
    double z0 = box.min().z();
    double x1 = (double) box.max().x() + 1.0;
    double y1 = (double) box.max().y() + 1.0;
    double z1 = (double) box.max().z() + 1.0;
    var corners = boxCorners(projection, x0, y0, z0, x1, y1, z1);
    var fill = withAlpha(snap, slice ? 42 : 48);
    paintFaceFill(g, corners, 0, 1, 5, 4, fill);
    if (!slice) paintFaceFill(g, corners, 2, 3, 7, 6, fill);
    drawBoxEdgesWithHalo(g, corners, snap, selectionStroke);
    paintCornerDots(g, corners, snap);
  }

  private void paintDraftPin(Graphics2D g, Projection projection, Annotation.Position at) {
    var pixel = projection.pixel(at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
    if (pixel == null) return;
    int height = StudioTheme.px("annotation-pin-height");
    int radius = StudioTheme.px("annotation-pin-radius");
    var pin = new Path2D.Double();
    pin.moveTo(pixel[0], pixel[1]);
    pin.lineTo(pixel[0] - radius, pixel[1] - height * 2.0 / 3.0);
    pin.lineTo(pixel[0], pixel[1] - height);
    pin.lineTo(pixel[0] + radius, pixel[1] - height * 2.0 / 3.0);
    pin.closePath();
    g.setColor(StudioTheme.color("cad-snap"));
    g.fill(pin);
    g.setColor(StudioTheme.color("text-primary"));
    g.setStroke(selectionStroke);
    g.draw(pin);
  }

  private void paintCrosshair(Graphics2D g, int x, int y, Color color) {
    int radius = StudioTheme.px("space-6");
    g.setColor(StudioTheme.color("overlay-halo"));
    g.setStroke(haloStroke);
    g.drawLine(x - radius, y, x + radius, y);
    g.drawLine(x, y - radius, x, y + radius);
    g.setColor(color);
    g.setStroke(selectionStroke);
    g.drawLine(x - radius, y, x + radius, y);
    g.drawLine(x, y - radius, x, y + radius);
  }

  private void paintChip(Graphics2D g, int px, int py, String text) {
    g.setFont(StudioTheme.font("numeric"));
    var metrics = g.getFontMetrics();
    int pad = StudioTheme.px("space-4");
    int width = metrics.stringWidth(text) + 2 * pad;
    int height = metrics.getHeight() + 2 * pad;
    var clip = g.getClipBounds();
    int x = px + StudioTheme.px("space-12");
    int y = py + StudioTheme.px("space-12");
    if (clip != null) {
      x = Math.max(clip.x + pad, Math.min(x, clip.x + clip.width - width - pad));
      y = Math.max(clip.y + pad, Math.min(y, clip.y + clip.height - height - pad));
    }
    int radius = StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(x, y, width, height, radius, radius);
    g.setColor(StudioTheme.color("border-strong"));
    g.setStroke(hairline);
    g.drawRoundRect(x, y, width, height, radius, radius);
    g.setColor(StudioTheme.color("text-primary"));
    g.drawString(text, x + pad, y + pad + metrics.getAscent());
  }

  /// Returns the closest annotation hit in 3D screen coordinates, or null when none is under the
  /// pointer.
  @Nullable Annotation hitScene(
      int px, int py, float[] matrix, int width, int height, List<Annotation> notes) {
    if (notes.isEmpty() || width < 1 || height < 1) return null;
    Projection projection = (x, y, z) -> project(matrix, width, height, x, y, z);
    Annotation best = null;
    double bestDistance = Double.POSITIVE_INFINITY;
    for (var note : notes) {
      if (!note.isSpatial()) continue;
      double distance = sceneHitDistance(px, py, projection, note);
      if (distance < bestDistance) {
        bestDistance = distance;
        best = note;
      }
    }
    return best;
  }

  private double sceneHitDistance(int px, int py, Projection projection, Annotation note) {
    double best = Double.POSITIVE_INFINITY;
    var anchor = note.anchor().orElseThrow();
    double anchorY = note.box().isPresent() ? anchor.y() + 1.0 : anchor.y() + 0.5;
    var pin = projection.pixel(anchor.x() + 0.5, anchorY, anchor.z() + 0.5);
    if (pin != null) {
      int pinHeight = StudioTheme.px("annotation-pin-height");
      int hitRadius = StudioTheme.px("annotation-pin-radius") + StudioTheme.px("space-4");
      double cx = pin[0];
      double cy = pin[1] - pinHeight * 0.6;
      double d = Math.hypot(px - cx, py - cy);
      if (d <= hitRadius + pinHeight * 0.35) best = Math.min(best, d);
    }
    if (note.box().isPresent()) {
      var box = note.box().get();
      var corners =
          boxCorners(
              projection,
              box.min().x(),
              box.min().y(),
              box.min().z(),
              (double) box.max().x() + 1.0,
              (double) box.max().y() + 1.0,
              (double) box.max().z() + 1.0);
      double edgeHit = StudioTheme.px("cad-handle-hit") / 2.0;
      double d = distanceToBoxEdges(px, py, corners);
      if (d <= edgeHit) best = Math.min(best, d);
    }
    return best;
  }

  /// Returns the annotation hit in Top or Side slice coordinates, or null for none.
  @Nullable Annotation hitSlice(int px, int py, SchematicView slice, List<Annotation> notes) {
    if (notes.isEmpty()) return null;
    boolean plan = slice.mode() == SchematicView.Mode.PLAN;
    int hitRadius = StudioTheme.px("cad-handle-hit") / 2;
    Annotation best = null;
    double bestDistance = Double.POSITIVE_INFINITY;
    for (var note : notes) {
      if (!note.isSpatial()) continue;
      if (note.at().isPresent()) {
        var at = note.at().get();
        var pixel = slicePixel(slice, at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
        if (pixel != null) {
          double d = Math.hypot(px - pixel[0], py - pixel[1]);
          if (d <= hitRadius && d < bestDistance) {
            bestDistance = d;
            best = note;
          }
        }
      } else if (note.box().isPresent()) {
        var rect = sliceBoxRect(slice, note.box().get(), plan);
        if (rect != null && expanded(rect, hitRadius / 2.0).contains(px, py)) {
          double d = Math.hypot(px - rect.getCenterX(), py - rect.getCenterY());
          if (d < bestDistance) {
            bestDistance = d;
            best = note;
          }
        }
      }
    }
    return best;
  }

  /// Projects a point or box annotation into 3D pane screen bounds for floating popovers.
  @Nullable Rectangle anchorBoundsInScene(
      float[] matrix,
      int width,
      int height,
      Annotation.@Nullable Position at,
      Annotation.@Nullable Box box) {
    if (width < 1 || height < 1) return null;
    if (box != null) {
      Projection projection = (x, y, z) -> project(matrix, width, height, x, y, z);
      var corners =
          boxCorners(
              projection,
              box.min().x(),
              box.min().y(),
              box.min().z(),
              (double) box.max().x() + 1.0,
              (double) box.max().y() + 1.0,
              (double) box.max().z() + 1.0);
      return boundsOf(corners);
    }
    if (at != null) {
      var pixel = project(matrix, width, height, at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
      if (pixel == null) return null;
      int r = StudioTheme.px("annotation-pin-radius");
      int h = StudioTheme.px("annotation-pin-height");
      return new Rectangle(
          (int) Math.round(pixel[0]) - r, (int) Math.round(pixel[1]) - h, 2 * r, h);
    }
    return null;
  }

  /// Projects a point or box annotation into slice view screen bounds for floating popovers.
  @Nullable Rectangle anchorBoundsInSlice(
      SchematicView slice, Annotation.@Nullable Position at, Annotation.@Nullable Box box) {
    boolean plan = slice.mode() == SchematicView.Mode.PLAN;
    if (box != null) {
      var rect = sliceBoxRect(slice, box, plan);
      return rect == null ? null : rect.getBounds();
    }
    if (at != null) {
      var pixel = slicePixel(slice, at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
      if (pixel == null) return null;
      int r = StudioTheme.px("space-6");
      return new Rectangle(
          (int) Math.round(pixel[0]) - r, (int) Math.round(pixel[1]) - r, 2 * r, 2 * r);
    }
    return null;
  }

  private static @Nullable Rectangle boundsOf(double[] @Nullable [] corners) {
    double minX = Double.POSITIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    for (var c : corners) {
      if (c == null) continue;
      minX = Math.min(minX, c[0]);
      minY = Math.min(minY, c[1]);
      maxX = Math.max(maxX, c[0]);
      maxY = Math.max(maxY, c[1]);
    }
    if (!Double.isFinite(minX)) return null;
    return new Rectangle(
        (int) Math.floor(minX),
        (int) Math.floor(minY),
        Math.max(1, (int) Math.ceil(maxX - minX)),
        Math.max(1, (int) Math.ceil(maxY - minY)));
  }

  private static double[] @Nullable [] boxCorners(
      Projection projection, double x0, double y0, double z0, double x1, double y1, double z1) {
    double[] @Nullable [] corners = new double[8][];
    for (int i = 0; i < 8; i++) {
      corners[i] =
          projection.pixel((i & 1) == 0 ? x0 : x1, (i & 2) == 0 ? y0 : y1, (i & 4) == 0 ? z0 : z1);
    }
    return corners;
  }

  private void drawBoxEdgesWithHalo(
      Graphics2D g, double[] @Nullable [] corners, Color color, BasicStroke stroke) {
    g.setColor(StudioTheme.color("overlay-halo"));
    g.setStroke(haloStroke);
    drawBoxEdges(g, corners);
    g.setColor(color);
    g.setStroke(stroke);
    drawBoxEdges(g, corners);
  }

  private static void drawBoxEdges(Graphics2D g, double[] @Nullable [] corners) {
    for (int i = 0; i < corners.length; i++) {
      for (int axis = 1; axis <= 4; axis *= 2) {
        if ((i & axis) != 0) continue;
        var from = corners[i];
        var to = corners[i | axis];
        if (from != null && to != null) g.draw(new Line2D.Double(from[0], from[1], to[0], to[1]));
      }
    }
  }

  private static void paintFaceFill(
      Graphics2D g, double[] @Nullable [] corners, int a, int b, int c, int d, Color fill) {
    if (corners[a] == null || corners[b] == null || corners[c] == null || corners[d] == null)
      return;
    var face = new Path2D.Double();
    face.moveTo(corners[a][0], corners[a][1]);
    face.lineTo(corners[b][0], corners[b][1]);
    face.lineTo(corners[c][0], corners[c][1]);
    face.lineTo(corners[d][0], corners[d][1]);
    face.closePath();
    g.setColor(fill);
    g.fill(face);
  }

  private static void paintCornerDots(Graphics2D g, double[] @Nullable [] corners, Color color) {
    int r = StudioTheme.px("space-2");
    g.setColor(color);
    for (var corner : corners) {
      if (corner != null)
        g.fill(new Ellipse2D.Double(corner[0] - r, corner[1] - r, 2.0 * r, 2.0 * r));
    }
  }

  private static double distanceToBoxEdges(int px, int py, double[] @Nullable [] corners) {
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < corners.length; i++) {
      for (int axis = 1; axis <= 4; axis *= 2) {
        if ((i & axis) != 0) continue;
        var from = corners[i];
        var to = corners[i | axis];
        if (from == null || to == null) continue;
        double d = Line2D.ptSegDist(from[0], from[1], to[0], to[1], px, py);
        if (d < best) best = d;
      }
    }
    return best;
  }

  private static Rectangle2D.@Nullable Double sliceBoxRect(
      SchematicView slice, Annotation.Box box, boolean plan) {
    double[] a =
        plan
            ? slicePixel(slice, box.min().x(), box.min().y(), box.min().z())
            : slicePixel(slice, box.min().x(), box.min().y(), box.min().z());
    double[] b =
        plan
            ? slicePixel(
                slice, (double) box.max().x() + 1.0, box.min().y(), (double) box.max().z() + 1.0)
            : slicePixel(
                slice, (double) box.max().x() + 1.0, (double) box.max().y() + 1.0, box.min().z());
    if (a == null || b == null) return null;
    double x = Math.min(a[0], b[0]);
    double y = Math.min(a[1], b[1]);
    return new Rectangle2D.Double(
        x, y, Math.max(2.0, Math.abs(b[0] - a[0])), Math.max(2.0, Math.abs(b[1] - a[1])));
  }

  private static Rectangle2D.Double expanded(Rectangle2D.Double rect, double pad) {
    return new Rectangle2D.Double(
        rect.x - pad, rect.y - pad, rect.width + 2 * pad, rect.height + 2 * pad);
  }

  private static Path2D.Double diamond(double cx, double cy, double r) {
    var path = new Path2D.Double();
    path.moveTo(cx, cy - r);
    path.lineTo(cx + r, cy);
    path.lineTo(cx, cy + r);
    path.lineTo(cx - r, cy);
    path.closePath();
    return path;
  }

  private static Color boxInk(boolean done, boolean selected, boolean hovered) {
    if (selected) return StudioTheme.color("cad-snap");
    if (hovered) return StudioTheme.color("accent");
    return StudioTheme.color(done ? "text-muted" : "accent-text");
  }

  private static Color boxFill(boolean done, boolean selected, boolean hovered) {
    if (selected) return withAlpha(StudioTheme.color("cad-snap"), 56);
    if (done) return withAlpha(StudioTheme.color("text-muted"), hovered ? 40 : 24);
    return hovered ? withAlpha(StudioTheme.color("accent"), 64) : StudioTheme.color("dock-overlay");
  }

  private static Color withAlpha(Color base, int alpha) {
    return new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha);
  }

  private static double @Nullable [] slicePixel(SchematicView slice, double x, double y, double z) {
    double[] origin = slice.placementPixel(0, 0, 0);
    double[] unitX = slice.placementPixel(1, 0, 0);
    double[] unitSecond =
        slice.mode() == SchematicView.Mode.PLAN
            ? slice.placementPixel(0, 0, 1)
            : slice.placementPixel(0, 1, 0);
    if (origin == null || unitX == null || unitSecond == null) return null;
    double second = slice.mode() == SchematicView.Mode.PLAN ? z : y;
    return new double[] {
      origin[0] + x * (unitX[0] - origin[0]), origin[1] + second * (unitSecond[1] - origin[1])
    };
  }

  private static double @Nullable [] project(
      float[] m, int width, int height, double x, double y, double z) {
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    if (w <= 0) return null;
    double depth = (m[2] * x + m[6] * y + m[10] * z + m[14]) / w;
    if (depth < -1 || depth > 1) return null;
    return new double[] {
      ((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * width / 2.0,
      (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * height / 2.0
    };
  }

  static Rectangle clampPopover(Rectangle desired, Rectangle area, int margin) {
    int width = Math.min(desired.width, Math.max(0, area.width - 2 * margin));
    int height = Math.min(desired.height, Math.max(0, area.height - 2 * margin));
    int x = Math.max(area.x + margin, Math.min(desired.x, area.x + area.width - margin - width));
    int y = Math.max(area.y + margin, Math.min(desired.y, area.y + area.height - margin - height));
    return new Rectangle(x, y, width, height);
  }
}
