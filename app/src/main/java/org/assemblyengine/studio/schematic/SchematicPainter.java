package org.assemblyengine.studio.schematic;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.SchematicView.Mark;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Draws the schematic: the grid and its labels, one mark per run, then the selection, the conflict
/// ring and the hover outline on top.
///
/// The painter holds no state of its own. The [Viewport] says where cells fall, and each paint is
/// handed a [Scene] with everything else, so the view stays the only owner of what is shown.
final class SchematicPainter {
  /// What one paint shows, apart from the geometry.
  ///
  /// @param marks the marks in the current slice, in paint order
  /// @param cells every element's runs, for the faint outline of the layer below
  /// @param layerBelow whether to outline the layer below a plan
  /// @param dimmed whether to draw at half strength, for a site that is no longer current
  /// @param selected the selected element, or null
  /// @param hover the mark under the pointer, or null
  record Scene(
      List<Mark> marks,
      Map<String, List<Run>> cells,
      boolean layerBelow,
      boolean dimmed,
      @Nullable String selected,
      @Nullable Mark hover) {}

  /// What one paint left on the view.
  ///
  /// @param roles a bit per [Role] that has at least one mark drawn
  /// @param selectionMarks the selected element's frame edges with their corner handles, and its
  ///   name tag, as drawn in the view's coordinates. A caption drawn over the schematic keeps clear
  ///   of them, since the painter cannot see what is drawn after it.
  /// @param changes the ways the drawn cells of a saved plan change the world
  record Painted(int roles, Set<Kind> changes, List<Rectangle> selectionMarks) {
    Painted {
      changes = Set.copyOf(changes);
      selectionMarks = List.copyOf(selectionMarks);
    }
  }

  // Where the drawing sits in pixels: the grid's origin, its size, and the pixel size of a cell.
  private record Drawing(double cell, long x, long y, long width, long height) {}

  private static final float LABEL_SIZE = 11f;

  // A grid line is only worth drawing when cells are at least this wide.
  private static final int MIN_GRID_CELL = 6;
  private static final int MAJOR_GRID_EVERY = 16;

  // Cell width from which a mark draws a tick at every cell.
  private static final int MIN_TICK_CELL = 4;

  private static final float DIM_ALPHA = 0.5f;
  private static final float WRITE_FILL_ALPHA = 0.26f;
  private static final float WRITE_TICK_ALPHA = 0.45f;
  private static final float CLEAR_HATCH_ALPHA = 0.7f;
  private static final float CONFLICT_FILL_ALPHA = 0.5f;
  private static final float LAYER_BELOW_ALPHA = 0.3f;
  private static final int CLEAR_HATCH_SPACING = 5;
  private static final float[] ADOPT_DASH = {3, 2};
  private static final float[] SECTION_DASH = {4, 3};
  private static final float[] TAKEN_DASH = {1, 2};
  private static final float TAKEN_FILL_ALPHA = 0.3f;

  private static final int SELECTION_PADDING = 3;
  private static final int HANDLE_SIZE = 8;
  private static final int CONFLICT_RING_PADDING = 6;
  private static final int TAG_HEIGHT = StudioTheme.px("space-16");
  private static final int TAG_TEXT_PADDING = StudioTheme.px("space-6");

  private final Viewport viewport;
  private List<SchematicView.WorldPatch> world = List.of();
  private boolean worldShown = true;

  SchematicPainter(Viewport viewport) {
    this.viewport = viewport;
  }

  void setWorld(List<SchematicView.WorldPatch> next) {
    world = next;
  }

  void setWorldShown(boolean shown) {
    worldShown = shown;
  }

  /// Paints the scene onto the graphics.
  ///
  /// Changes the graphics' hints, color, font and composite, so the caller passes a copy it
  /// disposes afterwards.
  Painted paint(Graphics2D g, Scene scene) {
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setColor(StudioTheme.color("surface-canvas"));
    g.fillRect(0, 0, viewport.width(), viewport.height());

    var drawing = drawing();
    if (scene.dimmed()) {
      g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, DIM_ALPHA));
    }
    labels(g, drawing);

    // Everything below the labels is clipped so panning slides under them.
    var content = (Graphics2D) g.create();
    content.clipRect(
        Viewport.LABEL_WIDTH,
        Viewport.LABEL_HEIGHT,
        viewport.width() - Viewport.LABEL_WIDTH,
        viewport.height() - Viewport.LABEL_HEIGHT);
    double ox = viewport.originX(), oy = viewport.originY();
    if (worldShown && !world.isEmpty()) {
      var clip = content.getClipBounds();
      var transform = new java.awt.geom.AffineTransform();
      var ink = content.getComposite();
      // Terrain provides location, not plan intent. Keep its tint quieter than every mark.
      content.setComposite(
          AlphaComposite.SrcOver.derive(scene.dimmed() ? DIM_ALPHA * DIM_ALPHA : DIM_ALPHA));
      for (var tile : world) {
        double x = ox + ((long) tile.x() - viewport.extent().minX()) * drawing.cell();
        long row =
            viewport.mode() == Mode.PLAN
                ? (long) tile.top() - viewport.extent().minZ()
                : viewport.extent().maxY() - tile.top();
        double y = oy + row * drawing.cell();
        if (clip != null
            && !clip.intersects(
                x,
                y,
                tile.image().getWidth() * drawing.cell(),
                tile.image().getHeight() * drawing.cell())) continue;
        transform.setToTranslation(x, y);
        transform.scale(drawing.cell(), drawing.cell());
        content.drawImage(tile.image(), transform, null);
      }
      content.setComposite(ink);
    }
    grid(content, drawing);
    if (viewport.mode() == Mode.PLAN && scene.layerBelow()) {
      layerBelow(content, scene.cells());
    }
    var changes = EnumSet.noneOf(Kind.class);
    int roles = marks(content, scene, drawing, changes);
    sectionLine(content, drawing);
    var selectionMarks = selection(content, scene);
    conflictRing(content, scene);
    hover(content, scene.hover());
    content.dispose();
    return new Painted(roles, changes, selectionMarks);
  }

  /// Draws the marks, adds the ways they change the world to `changes` and returns the bits of the
  /// roles drawn.
  private int marks(Graphics2D content, Scene scene, Drawing drawing, Set<Kind> changes) {
    int roles = 0;
    // Cells an element lost are drawn over the later element that took them, whose own mark
    // would otherwise hide them. Hit testing keeps the scene's order.
    for (boolean taken : new boolean[] {false, true}) {
      for (var mark : scene.marks()) {
        if ((mark.role() == Role.TAKEN) != taken) continue;
        if (paintMark(
            content,
            mark,
            viewport.project(mark.run(), drawing.cell(), drawing.x(), drawing.y()),
            drawing.cell())) {
          roles |= 1 << mark.role().ordinal();
          if (mark.change() != null) changes.add(mark.change());
        }
      }
    }
    return roles;
  }

  private Drawing drawing() {
    double c = viewport.cell();
    return new Drawing(
        c,
        Math.round(viewport.originX()),
        Math.round(viewport.originY()),
        Math.round(viewport.columns() * c),
        Math.round(viewport.rows() * c));
  }

  private void grid(Graphics2D g, Drawing d) {
    Rectangle clip = g.getClipBounds();
    if (clip == null || clip.isEmpty()) return;
    long firstX = Math.max(0, (long) Math.floor((clip.x - d.x()) / d.cell()));
    long lastX =
        Math.min(viewport.columns(), (long) Math.ceil((clip.getMaxX() - d.x()) / d.cell()));
    long firstY = Math.max(0, (long) Math.floor((clip.y - d.y()) / d.cell()));
    long lastY = Math.min(viewport.rows(), (long) Math.ceil((clip.getMaxY() - d.y()) / d.cell()));
    int left = Viewport.clamp(Math.max(d.x(), clip.x));
    int right = Viewport.clamp(Math.min(d.x() + d.width(), (long) clip.x + clip.width));
    int top = Viewport.clamp(Math.max(d.y(), clip.y));
    int bottom = Viewport.clamp(Math.min(d.y() + d.height(), (long) clip.y + clip.height));
    if (left > right || top > bottom) return;
    for (int pass = 0; pass < 2; pass++) {
      if (pass == 0 && d.cell() < MIN_GRID_CELL) continue;
      long step = pass == 0 ? 1 : readableStep(MAJOR_GRID_EVERY, d.cell(), MIN_GRID_CELL);
      g.setColor(StudioTheme.color(pass == 0 ? "cad-grid-minor" : "cad-grid-major"));
      long start = firstX + Math.floorMod(-viewport.extent().minX() - firstX, step);
      for (long i = start; i <= lastX; i += step) {
        int x = Viewport.clamp(Math.round(d.x() + i * d.cell()));
        g.drawLine(x, top, x, bottom);
      }
      long offset =
          viewport.mode() == Mode.PLAN ? -viewport.extent().minZ() : viewport.extent().maxY() + 1;
      start = firstY + Math.floorMod(offset - firstY, step);
      for (long i = start; i <= lastY; i += step) {
        int y = Viewport.clamp(Math.round(d.y() + i * d.cell()));
        g.drawLine(left, y, right, y);
      }
    }
  }

  // The outline of the cells one layer down, so a plan shows what it will sit on.
  private void layerBelow(Graphics2D g, Map<String, List<Run>> cells) {
    g.setColor(withAlpha(StudioTheme.color("text-secondary"), LAYER_BELOW_ALPHA));
    double c = viewport.cell();
    for (var runs : cells.values()) {
      for (var run : runs) {
        if ((long) run.y() == (long) viewport.layerY() - 1) {
          // A plan places a run by X and Z alone, so the run's own Y does not move the outline.
          outline(g, viewport.project(run, c), 0);
        }
      }
    }
  }

  private void labels(Graphics2D g, Drawing d) {
    g.setFont(StudioTheme.mono(LABEL_SIZE));
    var fm = g.getFontMetrics();
    int baseline = Viewport.LABEL_HEIGHT - StudioTheme.px("space-8");
    String xCaption = "X →";
    int gap = StudioTheme.px("space-4");
    int xCaptionX =
        Viewport.clamp(
            Math.min(
                d.x() + d.width() + StudioTheme.px("space-6"),
                viewport.width() - fm.stringWidth(xCaption) - gap));
    g.setColor(StudioTheme.color("text-muted"));
    columnLabels(g, fm, d, xCaptionX - gap);
    rowLabels(g, fm, d);
    g.drawString(viewport.mode() == Mode.PLAN ? "Z ↓" : "Y ↑", StudioTheme.px("space-8"), baseline);
    g.setColor(StudioTheme.color("cad-axis-x"));
    g.drawString(xCaption, xCaptionX, baseline);
  }

  private void columnLabels(Graphics2D g, FontMetrics fm, Drawing d, int stop) {
    long step = readableStep(columnLabelStep(d.cell()), d.cell(), Viewport.LABEL_WIDTH);
    long first = Math.max(0, (long) Math.floor((Viewport.LABEL_WIDTH - d.x()) / d.cell()));
    long last = Math.min(viewport.columns() - 1, (long) Math.ceil((stop - d.x()) / d.cell()));
    first += Math.floorMod(-viewport.extent().minX() - first, step);
    long nextLabel = Viewport.LABEL_WIDTH;
    int gap = StudioTheme.px("space-4");
    for (long i = first; i <= last; i += step) {
      long x = viewport.extent().minX() + i;
      long px = Math.round(d.x() + i * d.cell());
      if (px < nextLabel || px >= stop) continue;
      var label = Long.toString(x);
      int width = fm.stringWidth(label);
      if (px + width > stop) break;
      g.drawString(label, (int) px, Viewport.LABEL_HEIGHT - StudioTheme.px("space-8"));
      nextLabel = px + width + gap;
    }
  }

  private void rowLabels(Graphics2D g, FontMetrics fm, Drawing d) {
    boolean plan = viewport.mode() == Mode.PLAN;
    long step = readableStep(rowLabelStep(plan, d.cell()), d.cell(), fm.getHeight());
    long first = Math.max(0, (long) Math.floor((Viewport.LABEL_HEIGHT - d.y()) / d.cell()) - 1);
    long last =
        Math.min(viewport.rows() - 1, (long) Math.ceil((viewport.height() - d.y()) / d.cell()) + 1);
    long offset = plan ? -viewport.extent().minZ() : viewport.extent().maxY();
    first += Math.floorMod(offset - first, step);
    for (long row = first; row <= last; row += step) {
      long v = plan ? viewport.extent().minZ() + row : viewport.extent().maxY() - row;
      long baseline = Math.round(d.y() + (row + 0.5) * d.cell()) + fm.getAscent() / 2 - 1;
      if (baseline >= Viewport.LABEL_HEIGHT + fm.getAscent() && baseline < viewport.height()) {
        var text = Long.toString(v);
        g.drawString(text, Viewport.LABEL_WIDTH - 8 - fm.stringWidth(text), (int) baseline);
      }
    }
  }

  // Skip hidden grid lines arithmetically, even when billions of blocks fit on screen.
  private static long readableStep(long step, double scale, int room) {
    while (step * scale < room) step *= 2;
    return step;
  }

  // Labels thin out as cells shrink, so neighbors never overlap.
  private static int columnLabelStep(double cell) {
    if (Math.round(cell) >= 24) {
      return 4;
    }
    return Math.round(cell) >= 12 ? 8 : 16;
  }

  // A plan thins its row labels at larger cell sizes than an elevation does.
  private static int rowLabelStep(boolean plan, double cell) {
    if (plan) {
      if (Math.round(cell) >= 24) {
        return 1;
      }
      return Math.round(cell) >= 12 ? 2 : 4;
    }
    return Math.round(cell) >= 12 ? 1 : 2;
  }

  private boolean paintMark(Graphics2D g, Mark mark, Viewport.Projected r, double c) {
    Rectangle clip = g.getClipBounds();
    if (clip == null) return false;
    Rectangle visible = r.clipped(clip);
    if (visible.isEmpty()) return false;
    // A design's own marks say what it asks for. A saved plan says what happens to the world.
    var change = mark.change();
    var write = StudioTheme.color(change == null ? "cad-plan-write" : ChangeColors.token(change));
    switch (mark.role()) {
      case WRITE -> {
        g.setColor(withAlpha(write, WRITE_FILL_ALPHA));
        g.fill(visible);
        if (c >= MIN_TICK_CELL) {
          g.setColor(withAlpha(write, WRITE_TICK_ALPHA));
          long first = Math.max(1, (long) Math.floor((visible.x - r.x()) / c));
          long last =
              Math.min(mark.run().length() - 1L, (long) Math.ceil((visible.getMaxX() - r.x()) / c));
          for (long i = first; i <= last; i++) {
            int x = Viewport.clamp(Math.round(r.x() + i * c));
            g.drawLine(x, visible.y, x, visible.y + visible.height - 1);
          }
        }
        g.setColor(write);
        outline(g, r, 0);
      }
      case CLEAR ->
          hatch(
              g,
              r,
              visible,
              StudioTheme.color(change == null ? "cad-plan-clear" : ChangeColors.token(change)));
      case HELD -> hatch(g, r, visible, StudioTheme.color("cad-plan-held"));
      case TAKEN -> {
        var taken = StudioTheme.color("cad-plan-taken");
        g.setColor(withAlpha(taken, TAKEN_FILL_ALPHA));
        g.fill(visible);
        var stroke = g.getStroke();
        g.setStroke(dashed(TAKEN_DASH));
        g.setColor(taken);
        outline(g, r, 0);
        g.setStroke(stroke);
      }
      case ADOPT -> {
        var stroke = g.getStroke();
        g.setStroke(dashed(ADOPT_DASH));
        g.setColor(StudioTheme.color("cad-plan-adopt"));
        outline(g, r, 0);
        g.setStroke(stroke);
      }
      case CONFLICT -> {
        var conflict = StudioTheme.color("cad-conflict");
        g.setColor(withAlpha(conflict, CONFLICT_FILL_ALPHA));
        g.fill(visible);
        g.setColor(conflict);
        g.setStroke(new BasicStroke(2));
        outline(g, r, 1);
        g.setStroke(new BasicStroke(1));
      }
    }
    return true;
  }

  private void hatch(Graphics2D g, Viewport.Projected r, Rectangle visible, Color color) {
    var oldClip = g.getClip();
    g.clip(visible);
    g.setColor(withAlpha(color, CLEAR_HATCH_ALPHA));
    long start = r.x() - r.height();
    long first =
        Math.max(0, Math.floorDiv((long) visible.x - r.height() - start, CLEAR_HATCH_SPACING));
    long last = Math.floorDiv((long) visible.x + visible.width - start, CLEAR_HATCH_SPACING);
    for (long i = first; i <= last; i++) {
      long x = start + i * CLEAR_HATCH_SPACING;
      if (x >= r.x() + r.width()) break;
      g.drawLine(
          Viewport.clamp(x),
          Viewport.clamp(r.y() + r.height()),
          Viewport.clamp(x + r.height()),
          Viewport.clamp(r.y()));
    }
    g.setClip(oldClip);
    g.setColor(color);
    outline(g, r, 0);
  }

  private void outline(Graphics2D g, Viewport.Projected r, int inset) {
    Rectangle clip = g.getClipBounds();
    if (clip == null || r.width() <= 2L * inset || r.height() <= 2L * inset) return;
    if (fitsDrawRect(r)) {
      g.drawRect(
          (int) r.x() + inset,
          (int) r.y() + inset,
          (int) r.width() - 1 - inset,
          (int) r.height() - 1 - inset);
      return;
    }
    drawClippedOutline(
        g,
        new OutlineAxis(r.x() + inset, r.x() + r.width() - 1, clip.x, (long) clip.x + clip.width),
        new OutlineAxis(
            r.y() + inset, r.y() + r.height() - 1, clip.y, (long) clip.y + clip.height));
  }

  private static boolean fitsDrawRect(Viewport.Projected r) {
    return r.x() >= Integer.MIN_VALUE
        && r.y() >= Integer.MIN_VALUE
        && r.x() + r.width() <= Integer.MAX_VALUE
        && r.y() + r.height() <= Integer.MAX_VALUE
        && r.width() <= Integer.MAX_VALUE
        && r.height() <= Integer.MAX_VALUE;
  }

  private static void drawClippedOutline(Graphics2D g, OutlineAxis x, OutlineAxis y) {
    int x1 = x.lineStart(), x2 = x.lineEnd();
    int y1 = y.lineStart(), y2 = y.lineEnd();
    if (x1 <= x2) {
      if (y.firstEdgeVisible()) g.drawLine(x1, (int) y.first(), x2, (int) y.first());
      if (y.lastEdgeVisible()) g.drawLine(x1, (int) y.last(), x2, (int) y.last());
    }
    if (y1 <= y2) {
      if (x.firstEdgeVisible()) g.drawLine((int) x.first(), y1, (int) x.first(), y2);
      if (x.lastEdgeVisible()) g.drawLine((int) x.last(), y1, (int) x.last(), y2);
    }
  }

  /// A projected axis keeps its real edges in long coordinates. A line along the axis may end on
  /// the clip boundary (Graphics clips the stroke there), but an edge must lie inside it.
  private record OutlineAxis(long first, long last, int clipStart, long clipEnd) {
    int lineStart() {
      return Viewport.clamp(Math.max(first, clipStart));
    }

    int lineEnd() {
      return Viewport.clamp(Math.min(last, clipEnd));
    }

    boolean firstEdgeVisible() {
      return containsEdge(first);
    }

    boolean lastEdgeVisible() {
      return last != first && containsEdge(last);
    }

    private boolean containsEdge(long edge) {
      return edge >= clipStart && edge < clipEnd;
    }
  }

  // The line where the other slice cuts this one: the section's Z in a plan, the layer's Y in an
  // elevation.
  private void sectionLine(Graphics2D g, Drawing d) {
    var extent = viewport.extent();
    boolean plan = viewport.mode() == Mode.PLAN;
    long row =
        plan ? (long) viewport.sectionZ() - extent.minZ() : extent.maxY() - viewport.layerY();
    long y = Math.round(d.y() + (row + 0.5) * d.cell());
    Rectangle clip = g.getClipBounds();
    long end = d.x() + d.width();
    int rightEdge = viewport.width();
    if (clip == null
        || y < Viewport.LABEL_HEIGHT
        || y >= viewport.height()
        || end <= Viewport.LABEL_WIDTH
        || d.x() >= rightEdge) return;
    g.setColor(StudioTheme.color("accent-text"));
    long left = Math.max(d.x(), clip.x);
    long right = Math.min(end, (long) clip.x + clip.width);
    if (left <= right && y >= clip.y && y < (long) clip.y + clip.height) {
      var stroke = g.getStroke();
      g.setStroke(dashed(SECTION_DASH));
      g.drawLine((int) left, (int) y, (int) right, (int) y);
      g.setStroke(stroke);
    }
    g.setFont(StudioTheme.mono(LABEL_SIZE));
    String caption = plan ? "Z " + viewport.sectionZ() : "Y " + viewport.layerY();
    var metrics = g.getFontMetrics();
    int gap = StudioTheme.px("space-6");
    long x = end + gap;
    long baseline = y + StudioTheme.px("space-4");
    int maxX = rightEdge - gap - metrics.stringWidth(caption);
    if (x > maxX) {
      x = maxX;
      baseline = y - gap;
      if (baseline - metrics.getAscent() < Viewport.LABEL_HEIGHT)
        baseline = y + gap + metrics.getAscent();
    }
    if (x >= Viewport.LABEL_WIDTH && baseline + metrics.getDescent() <= viewport.height())
      g.drawString(caption, (int) x, (int) baseline);
  }

  // A frame with corner handles and a name tag around everything the selected element draws here.
  // Returns where the frame's edges, with their handles, and the tag reached the clip.
  private List<Rectangle> selection(Graphics2D g, Scene scene) {
    var selected = scene.selected();
    if (selected == null) return List.of();
    var runs =
        scene.marks().stream()
            .filter(mark -> mark.element().equals(selected) && mark.role() != Role.CONFLICT)
            .map(Mark::run);
    var bounds = viewport.projectedBounds(runs);
    if (bounds.isEmpty()) return List.of();
    var box = expanded(bounds.get(), SELECTION_PADDING);
    g.setColor(StudioTheme.color("cad-selection"));
    g.setStroke(new BasicStroke(2));
    drawDecoration(g, box, false);
    g.setStroke(new BasicStroke(1));
    long[] xs = {box.x(), box.x() + box.width()};
    long[] ys = {box.y(), box.y() + box.height()};
    for (long x : xs) {
      for (long y : ys) {
        if (intersectsClip(g, x - HANDLE_SIZE / 2, y - HANDLE_SIZE / 2, HANDLE_SIZE, HANDLE_SIZE)) {
          g.fillRect(
              (int) (x - HANDLE_SIZE / 2), (int) (y - HANDLE_SIZE / 2), HANDLE_SIZE, HANDLE_SIZE);
        }
      }
    }
    var drawn = frameEdges(g, box);
    g.setFont(boldLabelFont());
    int tagWidth = g.getFontMetrics().stringWidth(selected) + 2 * TAG_TEXT_PADDING;
    if (intersectsClip(g, box.x(), box.y() - 19, tagWidth, TAG_HEIGHT)) {
      int x = (int) box.x();
      int y = (int) box.y();
      g.fillRect(x, y - 19, tagWidth, TAG_HEIGHT);
      drawn.add(new Rectangle(x, y - 19, tagWidth, TAG_HEIGHT));
      g.setColor(StudioTheme.color("surface-canvas"));
      g.drawString(selected, x + TAG_TEXT_PADDING, y - 7);
    }
    return drawn;
  }

  // Each edge of the frame as a band as wide as a handle, cut to the clip. The bands leave the
  // inside of the frame open, so a caption can still sit within a large selection.
  private static List<Rectangle> frameEdges(Graphics2D g, Viewport.Projected box) {
    var edges = new ArrayList<Rectangle>(4);
    var clip = g.getClipBounds();
    if (clip == null) return edges;
    int half = HANDLE_SIZE / 2;
    long right = box.x() + box.width(), bottom = box.y() + box.height();
    long[][] bands = {
      {box.x() - half, box.y() - half, right + half, box.y() + half},
      {box.x() - half, bottom - half, right + half, bottom + half},
      {box.x() - half, box.y() - half, box.x() + half, bottom + half},
      {right - half, box.y() - half, right + half, bottom + half}
    };
    for (var band : bands) {
      long left = Math.max(band[0], clip.x), top = Math.max(band[1], clip.y);
      long end = Math.min(band[2], (long) clip.x + clip.width);
      long low = Math.min(band[3], (long) clip.y + clip.height);
      if (left < end && top < low)
        edges.add(new Rectangle((int) left, (int) top, (int) (end - left), (int) (low - top)));
    }
    return edges;
  }

  // A rounded ring around every conflict mark in the slice, tagged with the finding's code.
  private void conflictRing(Graphics2D g, Scene scene) {
    var runs = scene.marks().stream().filter(mark -> mark.role() == Role.CONFLICT).map(Mark::run);
    var bounds = viewport.projectedBounds(runs);
    if (bounds.isEmpty()) return;
    var ring = expanded(bounds.get(), CONFLICT_RING_PADDING);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(StudioTheme.color("cad-conflict"));
    g.setStroke(new BasicStroke(2));
    drawDecoration(g, ring, true);
    g.setStroke(new BasicStroke(1));
    g.setFont(boldLabelFont());
    String code = SchematicView.CONFLICT_CODE;
    int tagWidth = g.getFontMetrics().stringWidth(code) + 2 * TAG_TEXT_PADDING;
    int gap = StudioTheme.px("space-6");
    int leftEdge = Viewport.LABEL_WIDTH;
    int rightEdge = viewport.width();
    int maxTagX = rightEdge - tagWidth - gap;
    long ringRight = ring.x() + ring.width();
    long tagX = ringRight + gap;
    if (tagX > maxTagX) tagX = Math.max(leftEdge, ring.x() - gap - tagWidth);
    if (maxTagX >= leftEdge
        && ring.x() < rightEdge
        && ringRight > leftEdge
        && intersectsClip(g, tagX, ring.y(), tagWidth, TAG_HEIGHT)) {
      int x = (int) tagX;
      int y = (int) ring.y();
      g.setColor(StudioTheme.color("danger-bg"));
      g.fillRect(x, y, tagWidth, TAG_HEIGHT);
      g.setColor(StudioTheme.color("danger-text"));
      g.drawString(code, x + TAG_TEXT_PADDING, y + 12);
    }
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
  }

  private static Viewport.Projected expanded(Viewport.Projected r, int padding) {
    return new Viewport.Projected(
        r.x() - padding, r.y() - padding, r.width() + 2L * padding, r.height() + 2L * padding);
  }

  private static boolean intersectsClip(Graphics2D g, long x, long y, int width, int height) {
    Rectangle clip = g.getClipBounds();
    return clip != null
        && x < (long) clip.x + clip.width
        && x + width > clip.x
        && y < (long) clip.y + clip.height
        && y + height > clip.y;
  }

  private static void drawDecoration(Graphics2D g, Viewport.Projected r, boolean rounded) {
    if (r.x() >= Integer.MIN_VALUE
        && r.y() >= Integer.MIN_VALUE
        && r.x() + r.width() <= Integer.MAX_VALUE
        && r.y() + r.height() <= Integer.MAX_VALUE
        && r.width() <= Integer.MAX_VALUE
        && r.height() <= Integer.MAX_VALUE) {
      if (rounded)
        g.drawRoundRect((int) r.x(), (int) r.y(), (int) r.width(), (int) r.height(), 8, 8);
      else g.drawRect((int) r.x(), (int) r.y(), (int) r.width(), (int) r.height());
    } else if (rounded) {
      g.draw(new java.awt.geom.RoundRectangle2D.Double(r.x(), r.y(), r.width(), r.height(), 8, 8));
    } else {
      g.draw(new java.awt.geom.Rectangle2D.Double(r.x(), r.y(), r.width(), r.height()));
    }
  }

  private void hover(Graphics2D g, @Nullable Mark hover) {
    if (hover == null) {
      return;
    }

    var r = viewport.project(hover.run(), viewport.cell());
    g.setColor(StudioTheme.color("cad-hover"));
    outline(g, r, 0);
  }

  private static BasicStroke dashed(float[] pattern) {
    return new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, pattern, 0);
  }

  private static Font boldLabelFont() {
    return StudioTheme.mono(LABEL_SIZE).deriveFont(Font.BOLD);
  }

  private static Color withAlpha(Color c, float alpha) {
    return new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.round(alpha * 255));
  }
}
