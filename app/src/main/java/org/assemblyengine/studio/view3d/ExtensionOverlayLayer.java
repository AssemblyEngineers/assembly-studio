package org.assemblyengine.studio.view3d;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;

/// EDT-owned extension snapshots. These are vector overlays, never scene cells or meshes.
final class ExtensionOverlayLayer {
  private final LongSupplier clock;
  private final long slowCall;
  private boolean queued;
  private final Runnable changed;
  private final BiConsumer<String, Runnable> failure;
  private final Painter painter = new Painter();
  private final Rectangle2D.Double sliceColumn = new Rectangle2D.Double();
  private final List<Key> keys = new ArrayList<>();
  // Paint reads only the snapshots already published on the EDT.
  private List<Entry> entries = List.of();
  private Entry visibleFailure;
  private boolean closed;

  ExtensionOverlayLayer(Runnable changed, Consumer<String> failure) {
    this(changed, (message, enable) -> failure.accept(message));
  }

  ExtensionOverlayLayer(Runnable changed, BiConsumer<String, Runnable> failure) {
    this(
        changed,
        failure,
        System::nanoTime,
        TimeUnit.MILLISECONDS.toNanos(
            Math.max(1, Long.getLong("studio.extensionWatchdogMillis", 3000L))));
  }

  ExtensionOverlayLayer(
      Runnable changed, BiConsumer<String, Runnable> failure, LongSupplier clock, long slowCall) {
    this.changed = changed;
    this.failure = failure;
    this.clock = clock;
    this.slowCall = slowCall;
  }

  Registration register(String id, Supplier<Viewport.Overlay> supplier) {
    return add(id, Objects.requireNonNull(supplier), null);
  }

  Registration register(String id, Viewport.Overlay snapshot) {
    return add(id, null, Objects.requireNonNull(snapshot));
  }

  private Registration add(
      String id, Supplier<Viewport.Overlay> supplier, Viewport.Overlay snapshot) {
    requireEdt();
    if (closed) throw new IllegalStateException("The 3D view is closed.");
    Objects.requireNonNull(id, "id");
    if (id.isBlank()) throw new IllegalArgumentException("An overlay needs an id.");
    for (var entry : entries) {
      if (entry.id.equals(id)) throw new IllegalArgumentException("Duplicate overlay id: " + id);
    }
    var entry = new Entry(id, supplier);
    entry.snapshot = snapshot;
    var next = new ArrayList<>(entries);
    next.add(entry);
    entries = List.copyOf(next);
    if (supplier != null) invalidate();
    changed.run();
    return () -> remove(entry);
  }

  private void remove(Entry entry) {
    requireEdt();
    if (!entry.active) return;
    entry.active = false;
    var next = new ArrayList<>(entries);
    next.remove(entry);
    entries = List.copyOf(next);
    publishFailure();
    changed.run();
  }

  void close() {
    requireEdt();
    closed = true;
    for (var entry : entries) entry.active = false;
    entries = List.of();
    publishFailure();
    keys.clear();
    changed.run();
  }

  boolean isActive() {
    return !entries.isEmpty();
  }

  boolean hasKeys() {
    return !keys.isEmpty();
  }

  private final Entry studioKey = new Entry("studio.cells", null);

  void paint(
      Graphics2D graphics, Camera camera, boolean walking, int width, int height, Rectangle scene) {
    requireEdt();
    if (width <= 0 || height <= 0) return;
    painter.prepare(camera, walking, width, height);
    paintEntries(graphics, scene, null);
  }

  /// Whether an extension draws shaded cells anywhere, such as the last solve's ghosted ground.
  boolean hasShadedCells() {
    requireEdt();
    for (var entry : entries) {
      if (!entry.active || entry.paintFailed || entry.snapshot == null) continue;
      for (var primitive : entry.snapshot.primitives())
        if (primitive instanceof Viewport.ShadedColumn) return true;
    }
    return false;
  }

  /// The layer or section nearest `at` that an extension's shaded cells cross, or null for none.
  Integer nearestShaded(Mode mode, int at) {
    requireEdt();
    Integer found = null;
    for (var entry : entries) {
      if (!entry.active || entry.paintFailed || entry.snapshot == null) continue;
      for (var primitive : entry.snapshot.primitives()) {
        if (!(primitive instanceof Viewport.ShadedColumn column)) continue;
        double low = mode == Mode.PLAN ? column.minimum().y() : column.minimum().z();
        double high = mode == Mode.PLAN ? column.maximum().y() : column.maximum().z();
        int first = (int) Math.ceil(low - .5);
        int last = (int) Math.ceil(high - .5) - 1;
        if (last < first) continue;
        int candidate = Math.max(first, Math.min(last, at));
        if (found == null || Math.abs((long) candidate - at) < Math.abs((long) found - at))
          found = candidate;
      }
    }
    return found;
  }

  /// A column crosses a layer or section if it covers the centre of that block.
  boolean hasSliceContent(Mode mode, int at) {
    requireEdt();
    for (var entry : entries) {
      if (!entry.active || entry.paintFailed || entry.snapshot == null) continue;
      for (var primitive : entry.snapshot.primitives())
        if (primitive instanceof Viewport.ShadedColumn column && crosses(column, mode, at))
          return true;
    }
    return false;
  }

  /// Draws the shaded columns that cross the active schematic plane.
  void paintSlice(
      Graphics2D graphics, AffineTransform transform, Mode mode, int at, Rectangle scene) {
    requireEdt();
    var g = (Graphics2D) graphics.create();
    try {
      g.clip(scene);
      paintEntries(g, scene, transform == null ? null : new SliceView(transform, mode, at));
    } finally {
      g.dispose();
    }
  }

  private record SliceView(AffineTransform transform, Mode mode, int at) {}

  private void paintEntries(Graphics2D graphics, Rectangle scene, SliceView slice) {
    keys.clear();
    if (closed || entries.isEmpty() || scene.isEmpty()) return;
    var shading =
        AlphaComposite.SrcOver.derive(StudioTheme.color("dock-overlay").getAlpha() / 255f);
    for (var entry : entries) {
      var snapshot = entry.snapshot;
      if (!entry.active || entry.paintFailed || snapshot == null) continue;
      paintEntry(graphics, scene, slice, shading, entry, snapshot);
    }
  }

  private void paintEntry(
      Graphics2D graphics,
      Rectangle scene,
      SliceView slice,
      AlphaComposite shading,
      Entry entry,
      Viewport.Overlay snapshot) {
    var g = (Graphics2D) graphics.create();
    try {
      var caption = snapshot.caption();
      if (entry.disabled)
        caption = caption.isEmpty() ? "Overlay out of date" : caption + " (out of date)";
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      if (slice != null) g.setComposite(shading);
      boolean drawn = false;
      var colors = snapshot.legend().isEmpty() ? null : new HashSet<String>();
      for (var primitive : snapshot.primitives()) {
        if (!entry.active) break;
        if (!paintPrimitive(g, scene, slice, shading, primitive)) continue;
        drawn = true;
        if (colors != null) colors.add(colorToken(primitive));
      }
      // The key describes only primitives that reached this view and still belong to it.
      if (!entry.active || !drawn) return;
      var visibleLegend =
          colors == null
              ? List.<Viewport.LegendEntry>of()
              : snapshot.legend().stream()
                  .filter(swatch -> colors.contains(swatch.colorToken()))
                  .toList();
      if (!visibleLegend.isEmpty() || !caption.isEmpty())
        keys.add(new Key(entry, visibleLegend, caption));
    } catch (Throwable cause) {
      paintFailed(entry, cause);
    } finally {
      g.dispose();
    }
  }

  private boolean paintPrimitive(
      Graphics2D g,
      Rectangle scene,
      SliceView slice,
      AlphaComposite shading,
      Viewport.Primitive primitive) {
    if (slice == null) return painter.paint(g, primitive, shading, scene);
    return primitive instanceof Viewport.ShadedColumn column
        && crosses(column, slice.mode(), slice.at())
        && paintSliceColumn(g, slice.transform(), slice.mode(), column, scene);
  }

  private static String colorToken(Viewport.Primitive primitive) {
    return switch (primitive) {
      case Viewport.Line line -> line.colorToken();
      case Viewport.Shape shape -> shape.colorToken();
      case Viewport.ShadedColumn column -> column.colorToken();
    };
  }

  private static boolean crosses(Viewport.ShadedColumn column, Mode mode, int at) {
    double plane = at + .5;
    var min = column.minimum();
    var max = column.maximum();
    return mode == Mode.PLAN
        ? min.y() <= plane && plane < max.y()
        : min.z() <= plane && plane < max.z();
  }

  private boolean paintSliceColumn(
      Graphics2D g,
      AffineTransform transform,
      Mode mode,
      Viewport.ShadedColumn column,
      Rectangle scene) {
    var min = column.minimum();
    var max = column.maximum();
    double x = transform.getTranslateX() + min.x() * transform.getScaleX();
    double row = mode == Mode.PLAN ? min.z() : max.y();
    double y = transform.getTranslateY() + row * transform.getScaleY();
    double height = mode == Mode.PLAN ? max.z() - min.z() : max.y() - min.y();
    sliceColumn.setRect(
        x,
        y,
        (max.x() - min.x()) * transform.getScaleX(),
        height * Math.abs(transform.getScaleY()));
    if (!sliceColumn.intersects(scene)) return false;
    g.setColor(StudioTheme.color(column.colorToken()));
    g.fill(sliceColumn);
    return true;
  }

  record LegendNote(Rectangle bounds, String text) {}

  private Rectangle paintedKey;

  private LegendNote legendNote;

  LegendNote legendNote() {
    return legendNote;
  }

  /// Where the last pass painted the keys, in the surface's coordinates, or null when it painted
  /// none.
  Rectangle paintedKeyBounds() {
    return paintedKey == null ? null : new Rectangle(paintedKey);
  }

  /// The part of `drawing` past the trailing edge of `rail`, the tool palette that floats over the
  /// drawing's leading edge. The legend takes the corner furthest from the selected shape, so with
  /// the palette only an obstacle a shape toward the lower right sent the key to the top-left
  /// corner, over the palette's first button. Starting the drawing past the palette keeps every
  /// corner in the room beside it, where the hints and outline labels already start.
  static Rectangle besideRail(Rectangle drawing, Rectangle rail) {
    if (rail.isEmpty() || !rail.intersects(drawing)) return drawing;
    int left = rail.x + rail.width;
    if (left <= drawing.x) return drawing;
    int right = drawing.x + drawing.width;
    return new Rectangle(left, drawing.y, Math.max(0, right - left), drawing.height);
  }

  /// The shape the key keeps clear of. While a drawing is in progress the key holds the lower right
  /// corner and only rises with the guide strip: the drawn shape and the strip change on every
  /// step, and avoiding the shape's bounds sent the key to another corner when the coordinate row
  /// lifted it by a few pixels. The palette and the floating controls still decide, so the key
  /// never lands on them.
  static Rectangle keyAvoids(Rectangle shape, boolean drawing) {
    return drawing ? new Rectangle(0, 0, -1, -1) : shape;
  }

  /// Paints keys after every affordance, or returns the size to reserve beside the status line.
  Dimension paintChrome(
      Graphics2D graphics,
      Rectangle drawing,
      Rectangle shape,
      List<Rectangle> floating,
      Rectangle shelf,
      Dimension viewport,
      List<Viewport.LegendEntry> cells,
      boolean combined,
      boolean includeExtension,
      Consumer<Rectangle> repaint) {
    legendNote = null;
    var g = (Graphics2D) graphics.create();
    try {
      g.setFont(StudioTheme.font("ui-caption"));
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      int inset = StudioTheme.px("space-12");
      var available = new Rectangle(drawing);
      available.grow(-inset, -inset);
      int width =
          Math.min(
              viewport.width / 2 - inset,
              Math.max(drawing.width / (combined ? 2 : 3), (combined ? 6 : 3) * inset));
      var stack = measureKeys(g, width, viewport.height / 2, cells, includeExtension);
      if (stack.isEmpty()) {
        clearChrome(g, viewport, repaint);
        return new Dimension();
      }
      var size = stackSize(stack);
      Rectangle lowerRight =
          new Rectangle(
              available.x + available.width - size.width,
              available.y + available.height - size.height,
              size.width,
              size.height);
      var corner =
          combined
                  && available.contains(lowerRight)
                  && !shape.intersects(lowerRight)
                  && floating.stream().noneMatch(lowerRight::intersects)
              ? lowerRight
              : clearCorner(available, shape, floating, size);
      if (corner != null) {
        if (keyPaintReady(g, corner, viewport, repaint)) paintStack(g, stack, corner, combined);
        return new Dimension();
      }
      if (size.width > 0 && shelf.width >= size.width && shelf.height >= size.height) {
        var bounds =
            new Rectangle(
                shelf.x + shelf.width - size.width,
                shelf.y + (shelf.height - size.height) / 2,
                size.width,
                size.height);
        if (keyPaintReady(g, bounds, viewport, repaint)) paintStack(g, stack, bounds, combined);
      } else clearChrome(g, viewport, repaint);
      return size;
    } finally {
      g.dispose();
    }
  }

  void clearChrome(Graphics2D g, Dimension viewport, Consumer<Rectangle> repaint) {
    keyPaintReady(g, null, viewport, repaint);
  }

  private boolean keyPaintReady(
      Graphics2D g, Rectangle next, Dimension viewport, Consumer<Rectangle> repaint) {
    if (Objects.equals(paintedKey, next)) return true;
    var clip = g.getClipBounds();
    var dirty = paintedKey == null ? next : next == null ? paintedKey : paintedKey.union(next);
    dirty = dirty.intersection(new Rectangle(viewport));
    // A child repaint can reach the new corner without erasing the old key. Paint the move
    // only when the same pass refreshes both places.
    if (!dirty.isEmpty() && clip != null && !clip.contains(dirty)) {
      repaint.accept(dirty);
      return false;
    }
    paintedKey = next;
    return true;
  }

  private List<MeasuredKey> measureKeys(
      Graphics2D g,
      int width,
      int height,
      List<Viewport.LegendEntry> cells,
      boolean includeExtension) {
    List<MeasuredKey> stack = new ArrayList<>(keys.size() + 1);
    int available = height;
    if (!cells.isEmpty())
      available -= measureKey(g, width, available, new Key(studioKey, cells, ""), stack);
    if (!includeExtension) return stack;
    // Captions take precedence over keys that merely label their colors.
    for (var key : keys) {
      if (key.owner().active && !key.caption().isEmpty())
        available -= measureKey(g, width, available, key, stack);
    }
    for (int i = keys.size() - 1; i >= 0; i--) {
      var key = keys.get(i);
      if (key.owner().active && key.caption().isEmpty()) {
        if (cells.isEmpty()) {
          available -= measureKey(g, width, available, key, stack);
        } else {
          var unique =
              key.entries().stream()
                  .filter(swatch ->
                      cells.stream().noneMatch(cell -> cell.label().equals(swatch.label())))
                  .toList();
          if (!unique.isEmpty())
            available -= measureKey(g, width, available, new Key(key.owner(), unique, ""), stack);
        }
      }
    }
    return stack;
  }

  private int measureKey(
      Graphics2D g, int maxWidth, int maxHeight, Key key, List<MeasuredKey> stack) {
    try {
      int padding = StudioTheme.px("space-8");
      int swatchAndGap = StudioTheme.px("space-8") + StudioTheme.px("space-6");
      int textWidth = maxWidth - 2 * padding;
      if (textWidth <= swatchAndGap) return 0;
      var metrics = g.getFontMetrics();
      int row = Math.max(metrics.getHeight(), StudioTheme.px("space-8"));
      int maxRows = (maxHeight - 2 * padding) / row;
      if (maxRows <= 0) return 0;
      var lines = layoutCaption(g, metrics, key.caption(), textWidth, maxRows);
      if (lines == null) return 0;
      int width = 0;
      for (var line : lines) width = Math.max(width, (int) Math.ceil(line.getAdvance()));
      int rows = Math.min(key.entries().size(), maxRows - lines.size());
      for (int i = 0; i < rows; i++)
        width = Math.max(width, swatchAndGap + metrics.stringWidth(key.entries().get(i).label()));
      if (lines.isEmpty() && rows == 0) return 0;
      int height = 2 * padding + (lines.size() + rows) * row;
      stack.add(
          new MeasuredKey(key, lines, rows, Math.min(width, textWidth) + 2 * padding, height));
      return height + StudioTheme.px("space-4");
    } catch (Throwable cause) {
      paintFailed(key.owner(), cause);
      return 0;
    }
  }

  /// Null indicates overflow. A caption is shown whole or the key is omitted.
  private static List<TextLayout> layoutCaption(
      Graphics2D g, FontMetrics metrics, String caption, int width, int maxRows) {
    if (caption.isEmpty()) return List.of();
    if (shortenCaption(metrics, width, caption)) caption = "Last solve";
    if (metrics.stringWidth(caption) > width && caption.equals("Last solve")) return null;
    var lines = new ArrayList<TextLayout>();
    for (String paragraph : caption.split("\\R")) {
      if (paragraph.isBlank()) continue;
      var title = new AttributedString(paragraph);
      title.addAttribute(TextAttribute.FONT, g.getFont());
      var breaker = new LineBreakMeasurer(title.getIterator(), g.getFontRenderContext());
      while (breaker.getPosition() < paragraph.length()) {
        if (lines.size() == maxRows) return null;
        lines.add(breaker.nextLayout(width));
      }
    }
    return lines;
  }

  private static boolean shortenCaption(FontMetrics font, int width, String caption) {
    return caption.startsWith("Last solve") && font.stringWidth(caption) > 2 * width;
  }

  private static Dimension stackSize(List<MeasuredKey> stack) {
    int width = 0, height = 0;
    int gap = StudioTheme.px("space-4");
    for (var key : stack) {
      width = Math.max(width, key.width());
      height += key.height() + gap;
    }
    return new Dimension(width, Math.max(0, height - gap));
  }

  private static Rectangle clearCorner(
      Rectangle drawing, Rectangle shape, List<Rectangle> floating, Dimension size) {
    if (size.width > drawing.width || size.height > drawing.height) return null;
    if (!shape.isEmpty()) shape.grow(StudioTheme.px("space-8"), StudioTheme.px("space-8"));
    Rectangle best = null;
    double furthest = -1;
    // Without a shape or on a tie, retain the existing bottom-right placement.
    for (int corner = 0; corner < 4; corner++) {
      boolean left = (corner & 1) != 0, top = (corner & 2) != 0;
      int x = left ? drawing.x : drawing.x + drawing.width;
      int y = top ? drawing.y : drawing.y + drawing.height;
      var box =
          new Rectangle(
              left ? x : x - size.width, top ? y : y - size.height, size.width, size.height);
      if (box.intersects(shape) || floating.stream().anyMatch(box::intersects)) continue;
      double dx = Math.max(shape.getMinX() - x, x - shape.getMaxX());
      double dy = Math.max(shape.getMinY() - y, y - shape.getMaxY());
      double distance = shape.isEmpty() ? 0 : Math.hypot(Math.max(0, dx), Math.max(0, dy));
      if (distance > furthest) {
        best = box;
        furthest = distance;
      }
    }
    return best;
  }

  private void paintStack(
      Graphics2D g, List<MeasuredKey> stack, Rectangle bounds, boolean combined) {
    if (combined) paintKeyBase(g, bounds.x, bounds.y, bounds.width, bounds.height);
    int y = bounds.y;
    int gap = StudioTheme.px("space-4");
    for (var key : stack) {
      try {
        String caption = key.key().caption();
        int width = bounds.width - 2 * StudioTheme.px("space-8");
        if (key.lines().size() == 1 && shortenCaption(g.getFontMetrics(), width, caption))
          legendNote =
              new LegendNote(
                  new Rectangle(
                      bounds.x,
                      y,
                      bounds.width,
                      g.getFontMetrics().getHeight() + 2 * StudioTheme.px("space-8")),
                  caption);
        paintKey(g, key, bounds.x, y, combined);
      } catch (Throwable cause) {
        paintFailed(key.key().owner(), cause);
      }
      y += key.height() + gap;
    }
  }

  private static void paintKey(Graphics2D g, MeasuredKey measured, int x, int y, boolean combined) {
    int padding = StudioTheme.px("space-8");
    int gap = StudioTheme.px("space-6");
    int swatch = StudioTheme.px("space-8");
    var metrics = g.getFontMetrics();
    int row = Math.max(metrics.getHeight(), swatch);
    var entries = measured.key().entries();
    int width = measured.width();
    int height = measured.height();
    int labelWidth = width - 2 * padding - gap - swatch;
    if (!combined) paintKeyBase(g, x, y, width, height);

    int left = x + padding;
    int line = y + padding;
    var foreground = StudioTheme.color("text-primary");
    for (var title : measured.lines()) {
      g.setColor(foreground);
      title.draw(g, left, line + metrics.getAscent());
      line += row;
    }
    for (int i = 0; i < measured.rows(); i++) {
      var entry = entries.get(i);
      paintSwatch(g, entry.colorToken(), left, line + (row - swatch) / 2, swatch);
      var label = entry.label();
      if (metrics.stringWidth(label) > labelWidth)
        label =
            SwingUtilities.layoutCompoundLabel(
                metrics,
                label,
                null,
                SwingConstants.CENTER,
                SwingConstants.LEFT,
                SwingConstants.CENTER,
                SwingConstants.LEFT,
                new Rectangle(labelWidth, row),
                new Rectangle(),
                new Rectangle(),
                0);
      g.setColor(foreground);
      g.drawString(label, left + swatch + gap, line + metrics.getAscent());
      line += row;
    }
  }

  /// The key floats over the canvas, so it takes the camera hint's rounded surface and edge: one
  /// family for everything over the scene. The edge stays inside the key's bounds, which the
  /// repaint of a moved key relies on.
  private static void paintKeyBase(Graphics2D g, int x, int y, int width, int height) {
    var base = (Graphics2D) g.create();
    try {
      base.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      float arc = Math.min(height, StudioTheme.px("radius-pane") * 2f);
      var card = new RoundRectangle2D.Float(x, y, width - 1, height - 1, arc, arc);
      base.setColor(StudioTheme.color("surface-raised"));
      base.fill(card);
      base.setColor(StudioTheme.color("border-subtle"));
      base.draw(card);
    } finally {
      base.dispose();
    }
  }

  private static void paintSwatch(Graphics2D g, String token, int x, int y, int size) {
    g.setColor(StudioTheme.color(token));
    switch (token) {
      case "cad-plan-clear", "cad-plan-held", "earth-cut-muted" -> {
        g.drawRect(x, y, size - 1, size - 1);
        int step = StudioTheme.px("space-4");
        for (int at = -size + step; at < size; at += step) {
          int low = Math.max(0, at), high = Math.min(size - 1, at + size - 1);
          g.drawLine(x + low, y + size - 1 - (low - at), x + high, y + size - 1 - (high - at));
        }
      }
      case "cad-plan-adopt" -> {
        int dash = StudioTheme.px("space-2");
        for (int n = 0; n < size; n += 2 * dash) {
          int end = Math.min(size - 1, n + dash);
          g.drawLine(x + n, y, x + end, y);
          g.drawLine(x + n, y + size - 1, x + end, y + size - 1);
          g.drawLine(x, y + n, x, y + end);
          g.drawLine(x + size - 1, y + n, x + size - 1, y + end);
        }
      }
      default -> g.fillRect(x, y, size, size);
    }
  }

  /// An invalidation calls each supplier at most once, on the EDT but never inside painting.
  void invalidate() {
    requireEdt();
    if (closed || queued || entries.isEmpty()) return;
    queued = true;
    SwingUtilities.invokeLater(this::refresh);
  }

  private void refresh() {
    queued = false;
    if (closed) return;
    boolean updated = false;
    for (var entry : entries) {
      if (!entry.active || entry.disabled || entry.paintFailed || entry.supplier == null) continue;
      long started = clock.getAsLong();
      Viewport.Overlay snapshot = null;
      boolean failed = false;
      try {
        // ExtensionSession's heartbeat identifies a blocking callback by its extension class.
        snapshot = Objects.requireNonNull(entry.supplier.get(), "Overlay snapshot is null.");
      } catch (RuntimeException | LinkageError cause) {
        failed = true;
      }
      if (!entry.active) continue;
      if (clock.getAsLong() - started >= slowCall) {
        entry.disabled = true;
        report(entry, true);
        updated = true;
      } else if (failed) {
        entry.disabled = true;
        report(entry, false);
        updated = true;
      } else if (!Objects.equals(entry.snapshot, snapshot)) {
        entry.snapshot = snapshot;
        updated = true;
      }
    }
    if (updated) changed.run();
  }

  private void paintFailed(Entry entry, Throwable cause) {
    if (cause instanceof VirtualMachineError fatal) throw fatal;
    if (entry.paintFailed) return;
    entry.paintFailed = true;
    // A repaint must not modify the notice hierarchy while Swing is painting it.
    SwingUtilities.invokeLater(() -> {
      if (!entry.active) return;
      report(entry, false);
      changed.run();
    });
  }

  private void report(Entry entry, boolean stoppedResponding) {
    var name = entry.snapshot == null ? "" : entry.snapshot.caption();
    String message =
        stoppedResponding
            ? "The extension overlay stopped responding"
            : "Studio couldn’t draw the extension overlay";
    entry.failure = name.isBlank() ? message + "." : message + ": " + name;
    publishFailure();
  }

  private void publishFailure() {
    if (visibleFailure != null && visibleFailure.active && visibleFailure.failure != null) return;
    for (var entry : entries) {
      if (entry.failure == null) continue;
      visibleFailure = entry;
      failure.accept(entry.failure, () -> retry(entry));
      return;
    }
    if (visibleFailure != null) {
      visibleFailure = null;
      failure.accept(null, null);
    }
  }

  private void retry(Entry entry) {
    if (!entry.active || entry.failure == null) return;
    entry.failure = null;
    entry.disabled = false;
    entry.paintFailed = false;
    publishFailure();
    invalidate();
    changed.run();
  }

  private record Key(Entry owner, List<Viewport.LegendEntry> entries, String caption) {}

  private record MeasuredKey(Key key, List<TextLayout> lines, int rows, int width, int height) {}

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Extension overlays belong to the event thread.");
    }
  }

  private static final class Entry {
    final String id;
    final Supplier<Viewport.Overlay> supplier;
    boolean active = true;
    boolean paintFailed;
    boolean disabled;
    String failure;
    Viewport.Overlay snapshot;

    Entry(String id, Supplier<Viewport.Overlay> supplier) {
      this.id = id;
      this.supplier = supplier;
    }
  }

  private static final class Painter {
    private static final int[][] FACES = {
      {0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1},
      {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}
    };
    private Camera camera;
    private boolean walking;
    private float[] matrix;
    private int width;
    private int height;
    private BasicStroke stroke;
    private final Path2D.Double path = new Path2D.Double();
    private final double[] corners = new double[32];
    private double[] a = new double[128];
    private double[] b = new double[128];

    void prepare(Camera next, boolean nextWalking, int nextWidth, int nextHeight) {
      if (camera != next || walking != nextWalking || width != nextWidth || height != nextHeight) {
        camera = next;
        walking = nextWalking;
        width = nextWidth;
        height = nextHeight;
        matrix = next.viewProjection((double) width / height, walking);
      }
    }

    boolean paint(
        Graphics2D g, Viewport.Primitive primitive, AlphaComposite shading, Rectangle scene) {
      return switch (primitive) {
        case Viewport.Line line -> {
          finite(line.from());
          finite(line.to());
          g.setColor(StudioTheme.color(line.colorToken()));
          int size = StudioTheme.px(line.sizeToken());
          if (size <= 0) throw new IllegalArgumentException("Line stroke must be positive.");
          if (stroke == null || stroke.getLineWidth() != size) stroke = new BasicStroke(size);
          g.setStroke(stroke);
          transform(line.from().x(), line.from().y(), line.from().z(), a, 0);
          transform(line.to().x(), line.to().y(), line.to().z(), a, 4);
          if (!clipLine()) yield false;
          double x1 = screenX(a, 0), y1 = screenY(a, 0), x2 = screenX(a, 4), y2 = screenY(a, 4);
          if (!scene.intersectsLine(x1, y1, x2, y2)) yield false;
          path.reset();
          path.moveTo(x1, y1);
          path.lineTo(x2, y2);
          g.draw(path);
          yield true;
        }
        case Viewport.Shape shape -> {
          planar(shape.vertices());
          g.setColor(StudioTheme.color(shape.colorToken()));
          ensureCapacity(shape.vertices().size());
          int offset = 0;
          for (var vertex : shape.vertices()) {
            transform(vertex.x(), vertex.y(), vertex.z(), a, offset);
            offset += 4;
          }
          yield fill(g, shape.vertices().size(), scene);
        }
        case Viewport.ShadedColumn column -> {
          var min = column.minimum();
          var max = column.maximum();
          finite(min);
          finite(max);
          if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
            throw new IllegalArgumentException("Column minimum must not exceed its maximum.");
          }
          g.setColor(StudioTheme.color(column.colorToken()));
          // The docking overlay token supplies the shared translucent-overlay opacity.
          var composite = g.getComposite();
          g.setComposite(shading);
          boolean drawn = false;
          try {
            for (int corner = 0; corner < 8; corner++) {
              transform(
                  (corner & 1) == 0 ? min.x() : max.x(),
                  (corner & 2) == 0 ? min.y() : max.y(),
                  (corner & 4) == 0 ? min.z() : max.z(),
                  corners,
                  corner * 4);
            }
            for (var face : FACES) {
              for (int i = 0; i < face.length; i++) {
                System.arraycopy(corners, face[i] * 4, a, i * 4, 4);
              }
              drawn |= fill(g, face.length, scene);
            }
          } finally {
            g.setComposite(composite);
          }
          yield drawn;
        }
      };
    }

    private void ensureCapacity(int count) {
      // Clipping either depth plane can split a concave polygon's edges.
      int needed = Math.multiplyExact(Math.addExact(Math.multiplyExact(count, 4), 8), 4);
      if (a.length >= needed) return;
      a = new double[needed];
      b = new double[needed];
    }

    private void transform(double x, double y, double z, double[] out, int offset) {
      for (int row = 0; row < 4; row++) {
        double value =
            matrix[row] * x + matrix[row + 4] * y + matrix[row + 8] * z + matrix[row + 12];
        if (!Double.isFinite(value)) {
          throw new IllegalArgumentException("Overlay projection is not finite.");
        }
        out[offset + row] = value;
      }
    }

    private boolean clipLine() {
      for (int plane = 0; plane < 2; plane++) {
        double from = depth(a, 0, plane);
        double to = depth(a, 4, plane);
        if (from < 0 && to < 0) return false;
        if (from < 0 || to < 0) {
          double fraction = from / (from - to);
          int outside = from < 0 ? 0 : 4;
          for (int axis = 0; axis < 4; axis++) {
            a[outside + axis] = a[axis] + fraction * (a[4 + axis] - a[axis]);
          }
        }
      }
      return a[3] > 0 && a[7] > 0;
    }

    private boolean fill(Graphics2D g, int count, Rectangle scene) {
      // Clip in homogeneous space before dividing by w. Java2D clips the viewport sides.
      for (int plane = 0; plane < 2 && count > 0; plane++) {
        int output = 0;
        int previous = (count - 1) * 4;
        double previousDepth = depth(a, previous, plane);
        for (int i = 0; i < count; i++) {
          int current = i * 4;
          double currentDepth = depth(a, current, plane);
          if ((previousDepth < 0) != (currentDepth < 0)) {
            double fraction = previousDepth / (previousDepth - currentDepth);
            for (int axis = 0; axis < 4; axis++) {
              b[output * 4 + axis] =
                  a[previous + axis] + fraction * (a[current + axis] - a[previous + axis]);
            }
            output++;
          }
          if (currentDepth >= 0) {
            System.arraycopy(a, current, b, output * 4, 4);
            output++;
          }
          previous = current;
          previousDepth = currentDepth;
        }
        var swap = a;
        a = b;
        b = swap;
        count = output;
      }
      if (count < 3) return false;
      path.reset();
      for (int i = 0; i < count; i++) {
        if (a[i * 4 + 3] <= 0) return false;
        double x = screenX(a, i * 4);
        double y = screenY(a, i * 4);
        if (i == 0) path.moveTo(x, y);
        else path.lineTo(x, y);
      }
      path.closePath();
      if (!path.intersects(scene)) return false;
      g.fill(path);
      return true;
    }

    private static double depth(double[] vertices, int offset, int plane) {
      return projected(
          vertices[offset + 3] + (plane == 0 ? vertices[offset + 2] : -vertices[offset + 2]));
    }

    private double screenX(double[] vertices, int offset) {
      return projected((vertices[offset] / vertices[offset + 3] + 1) * width / 2);
    }

    private double screenY(double[] vertices, int offset) {
      return projected((1 - vertices[offset + 1] / vertices[offset + 3]) * height / 2);
    }

    private static double projected(double value) {
      if (!Double.isFinite(value)) {
        throw new IllegalArgumentException("Overlay projection is not finite.");
      }
      return value;
    }

    private static void finite(Workspace.Point point) {
      Objects.requireNonNull(point, "Overlay point is null.");
      if (!Double.isFinite(point.x())
          || !Double.isFinite(point.y())
          || !Double.isFinite(point.z())) {
        throw new IllegalArgumentException("Overlay coordinates must be finite.");
      }
    }

    private static void planar(List<Workspace.Point> vertices) {
      if (vertices.size() < 3) throw new IllegalArgumentException("A shape needs three vertices.");
      for (var vertex : vertices) finite(vertex);
      var origin = vertices.getFirst();
      double scale = 0;
      for (var vertex : vertices) {
        scale =
            Math.max(
                scale,
                Math.max(
                    Math.abs(vertex.x() - origin.x()),
                    Math.max(
                        Math.abs(vertex.y() - origin.y()), Math.abs(vertex.z() - origin.z()))));
      }
      if (!Double.isFinite(scale) || scale == 0) {
        throw new IllegalArgumentException("Shape extent must be finite and nonzero.");
      }
      double nx = 0;
      double ny = 0;
      double nz = 0;
      double length = 0;
      for (int i = 1; i + 1 < vertices.size(); i++) {
        var p = vertices.get(i);
        var q = vertices.get(i + 1);
        double px = (p.x() - origin.x()) / scale;
        double py = (p.y() - origin.y()) / scale;
        double pz = (p.z() - origin.z()) / scale;
        double qx = (q.x() - origin.x()) / scale;
        double qy = (q.y() - origin.y()) / scale;
        double qz = (q.z() - origin.z()) / scale;
        nx = py * qz - pz * qy;
        ny = pz * qx - px * qz;
        nz = px * qy - py * qx;
        length = Math.hypot(Math.hypot(nx, ny), nz);
        if (length > 1e-12) break;
      }
      if (length <= 1e-12) throw new IllegalArgumentException("Shape vertices are collinear.");
      for (var vertex : vertices) {
        double distance =
            (nx * ((vertex.x() - origin.x()) / scale)
                    + ny * ((vertex.y() - origin.y()) / scale)
                    + nz * ((vertex.z() - origin.z()) / scale))
                / length;
        if (Math.abs(distance) > 1e-8) {
          throw new IllegalArgumentException("Shape vertices must be planar.");
        }
      }
    }
  }
}
