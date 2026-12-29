package org.assemblyengine.studio.view3d;

import java.awt.AlphaComposite;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// EDT-owned extension snapshots. These are vector overlays, never scene cells or meshes.
///
/// An overlay a module registers is a layer the builder can switch off. Which layers are off is
/// Studio's to remember: nothing here lets a module read or change it.
final class ExtensionOverlayLayer {
  private final LongSupplier clock;
  private final long slowCall;
  private boolean queued;
  private final Runnable changed;
  private final BiConsumer<@Nullable String, @Nullable Runnable> failure;
  private final OverlayScenePainter painter = new OverlayScenePainter();
  private final OverlayTargets sceneTargets = new OverlayTargets();
  private final OverlayTargets sliceTargets = new OverlayTargets();
  private final List<Key> keys = new ArrayList<>();
  private final List<SwitchRow> switchRows = new ArrayList<>();
  // Ids of switched-off layers, kept for layers not registered now as well.
  private final Set<String> hidden = new LinkedHashSet<>();
  private final List<Runnable> switchListeners = new CopyOnWriteArrayList<>();
  // Paint reads only the snapshots already published on the EDT.
  private List<Entry> entries = List.of();
  private @Nullable Entry visibleFailure;
  private boolean closed;

  ExtensionOverlayLayer(Runnable changed, Consumer<@Nullable String> failure) {
    this(changed, (message, enable) -> failure.accept(message));
  }

  ExtensionOverlayLayer(
      Runnable changed, BiConsumer<@Nullable String, @Nullable Runnable> failure) {
    this(
        changed,
        failure,
        System::nanoTime,
        TimeUnit.MILLISECONDS.toNanos(
            Math.max(1, Long.getLong("studio.extensionWatchdogMillis", 3000L))));
  }

  ExtensionOverlayLayer(
      Runnable changed,
      BiConsumer<@Nullable String, @Nullable Runnable> failure,
      LongSupplier clock,
      long slowCall) {
    this.changed = changed;
    this.failure = failure;
    this.clock = clock;
    this.slowCall = slowCall;
  }

  Registration register(String id, Supplier<Viewport.Overlay> supplier) {
    return add(new Entry(id, Objects.requireNonNull(supplier)), null);
  }

  Registration register(String id, Viewport.Overlay snapshot) {
    return register(id, snapshot, Runnable::run);
  }

  /// Registers an overlay Studio itself puts up for a module, which has no switch.
  Registration register(String id, Viewport.Overlay snapshot, Consumer<Runnable> guard) {
    var entry = new Entry(id, null);
    entry.guard = Objects.requireNonNull(guard);
    return add(entry, Objects.requireNonNull(snapshot));
  }

  /// Registers a module's layer under `component/id`, as the only module's would be.
  Registration layer(
      String component, String id, Supplier<Viewport.Overlay> supplier, Consumer<Runnable> guard) {
    return layer(component, 0, id, supplier, guard);
  }

  /// Registers a module's layer under `component/id`. Layers are listed and drawn in the order of
  /// their modules, whenever each was added.
  ///
  /// @param order the module's place among the loaded modules
  /// @param guard runs the module's callbacks inside the boundary for calls into it
  Registration layer(
      String component,
      int order,
      String id,
      Supplier<Viewport.Overlay> supplier,
      Consumer<Runnable> guard) {
    var entry = new Entry(component + "/" + id, Objects.requireNonNull(supplier));
    entry.guard = Objects.requireNonNull(guard);
    entry.name = layerName(id);
    entry.component = component;
    entry.order = order;
    return add(entry, null);
  }

  private Registration add(Entry entry, Viewport.@Nullable Overlay snapshot) {
    requireEdt();
    if (closed) throw new IllegalStateException("The 3D view is closed.");
    Objects.requireNonNull(entry.id, "id");
    if (entry.id.isBlank()) throw new IllegalArgumentException("An overlay needs an id.");
    for (var other : entries) {
      if (other.id.equals(entry.id))
        throw new IllegalArgumentException("Duplicate overlay id: " + entry.id);
    }
    entry.snapshot = snapshot;
    entry.live = () -> entry.active && shown(entry);
    var next = new ArrayList<>(entries);
    next.add(placeFor(entry), entry);
    entries = List.copyOf(next);
    if (entry.supplier != null) invalidate();
    changed.run();
    return () -> remove(entry);
  }

  // A module's layer goes before the layers of later modules and before Studio's own overlays,
  // which stay on top. Studio's go last, as they are added.
  private int placeFor(Entry entry) {
    if (entry.component == null) return entries.size();
    int at = 0;
    while (at < entries.size()
        && entries.get(at).component != null
        && entries.get(at).order <= entry.order) at++;
    return at;
  }

  // `work-limit` reads Work limit.
  private static String layerName(String id) {
    var words = id.replaceAll("[-._/]+", " ").strip();
    if (words.isEmpty()) return id;
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  // Two modules may register one id, and then each name says whose it is.
  private String title(Entry entry) {
    if (entry.name == null) return "";
    for (var other : entries) {
      if (other != entry && entry.name.equals(other.name))
        return entry.name + " (" + entry.component + ")";
    }
    return entry.name;
  }

  /// What the overlay registered as `id` holds, or null.
  Viewport.@Nullable Overlay snapshot(String id) {
    for (var entry : entries) if (entry.id.equals(id)) return entry.snapshot;
    return null;
  }

  /// A module's layer as the key and the menu list it.
  record Layer(String id, String name, boolean shown) {}

  List<Layer> layers() {
    requireEdt();
    return entries.stream()
        .filter(entry -> entry.name != null)
        .map(entry -> new Layer(entry.id, title(entry), shown(entry)))
        .toList();
  }

  private boolean shown(Entry entry) {
    return entry.name == null || !hidden.contains(entry.id);
  }

  /// Switches a layer on or off, as the builder asked.
  void show(String id, boolean on) {
    requireEdt();
    if (on ? !hidden.remove(id) : !hidden.add(id)) return;
    changed.run();
    for (var listener : switchListeners) listener.run();
  }

  /// The ids of the switched-off layers, to remember for the site.
  Set<String> hidden() {
    return Set.copyOf(hidden);
  }

  /// Puts back what was remembered for the site.
  void restoreHidden(Set<String> ids) {
    requireEdt();
    hidden.clear();
    hidden.addAll(ids);
    changed.run();
  }

  /// Calls `listener` after the builder switches a layer.
  void onSwitch(Runnable listener) {
    switchListeners.add(listener);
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
    paint(graphics, camera, walking, width, height, scene, () -> {});
  }

  /// Draws the 3D view's overlays.
  ///
  /// @param design draws the design's outlines, which go under the labels
  void paint(
      Graphics2D graphics,
      Camera camera,
      boolean walking,
      int width,
      int height,
      Rectangle scene,
      Runnable design) {
    requireEdt();
    if (width <= 0 || height <= 0) {
      design.run();
      return;
    }
    painter.prepare(camera, walking, width, height);
    paintEntries(graphics, scene, null, design);
  }

  // Only what is on screen or could be: a switched-off layer draws nothing and answers nothing.
  private List<OverlayMarks.Part> shownParts() {
    var parts = new ArrayList<OverlayMarks.Part>();
    for (var entry : entries) {
      if (!entry.active || entry.paintFailed || entry.snapshot == null || !shown(entry)) continue;
      parts.addAll(OverlayMarks.parts(entry.snapshot));
    }
    return parts;
  }

  // A column with a corner missing is reported when it is drawn. These reads can come first.
  private Stream<Viewport.ShadedColumn> shownColumns() {
    return shownParts().stream()
        .map(OverlayMarks.Part::primitive)
        .filter(Viewport.ShadedColumn.class::isInstance)
        .map(Viewport.ShadedColumn.class::cast)
        .filter(column -> column.minimum() != null && column.maximum() != null);
  }

  /// Whether an extension draws shaded cells anywhere, such as the last solve's ghosted ground.
  boolean hasShadedCells() {
    requireEdt();
    return shownColumns().findAny().isPresent();
  }

  /// The layer or section nearest `at` that an extension's shaded cells cross, or null for none.
  @Nullable Integer nearestShaded(Mode mode, int at) {
    requireEdt();
    Integer found = null;
    for (var column : shownColumns().toList()) {
      double low = mode == Mode.PLAN ? column.minimum().y() : column.minimum().z();
      double high = mode == Mode.PLAN ? column.maximum().y() : column.maximum().z();
      int first = (int) Math.ceil(low - .5);
      int last = (int) Math.ceil(high - .5) - 1;
      if (last < first) continue;
      int candidate = Math.max(first, Math.min(last, at));
      if (found == null || Math.abs((long) candidate - at) < Math.abs((long) found - at))
        found = candidate;
    }
    return found;
  }

  /// A column crosses a layer or section if it covers the centre of that block.
  boolean hasSliceContent(Mode mode, int at) {
    requireEdt();
    return shownColumns().anyMatch(column -> crosses(column, mode, at));
  }

  private static boolean crosses(Viewport.ShadedColumn column, Mode mode, int at) {
    double plane = at + .5;
    var min = column.minimum();
    var max = column.maximum();
    return mode == Mode.PLAN
        ? min.y() <= plane && plane < max.y()
        : min.z() <= plane && plane < max.z();
  }

  /// Draws what crosses the active schematic plane.
  void paintSlice(
      Graphics2D graphics, AffineTransform transform, Mode mode, int at, Rectangle scene) {
    paintSlice(graphics, transform, mode, at, scene, () -> {});
  }

  /// @param design draws the design's outlines, which go under the labels
  void paintSlice(
      Graphics2D graphics,
      AffineTransform transform,
      Mode mode,
      int at,
      Rectangle scene,
      Runnable design) {
    requireEdt();
    if (transform == null) {
      design.run();
      return;
    }
    var g = (Graphics2D) graphics.create();
    try {
      g.clip(scene);
      paintEntries(g, scene, new OverlaySlicePainter(transform, mode, at), design);
    } finally {
      g.dispose();
    }
  }

  /// The pickable drawn at a point of the 3D view or the slice, or null.
  OverlayTargets.@Nullable Pick pickAt(boolean slice, double x, double y) {
    requireEdt();
    var pick = (slice ? sliceTargets : sceneTargets).at(x, y);
    return pick == null || !pick.live().getAsBoolean() ? null : pick;
  }

  /// Every pickable the 3D view or the slice last drew.
  List<OverlayTargets.Pick> picks(boolean slice) {
    requireEdt();
    return (slice ? sliceTargets : sceneTargets)
        .picks().stream().filter(pick -> pick.live().getAsBoolean()).toList();
  }

  // One overlay's share of a pass: what of it reached the view.
  private static final class Drawing {
    final Entry entry;
    final Viewport.Overlay snapshot;
    final List<OverlayMarks.Part> parts;
    final Set<String> colors = new HashSet<>();
    boolean drawn;

    Drawing(Entry entry) {
      this.entry = entry;
      // A drawing is made only for an entry that holds a snapshot.
      snapshot = Objects.requireNonNull(entry.snapshot);
      parts = OverlayMarks.parts(snapshot);
    }

    void note(boolean reached, Viewport.Primitive primitive) {
      if (!reached) return;
      drawn = true;
      colors.add(OverlayMarks.colorToken(primitive));
    }
  }

  /// @param slice draws into a slice, or null for the 3D view
  /// @param design draws what goes over the overlays' geometry and under their labels
  private void paintEntries(
      Graphics2D graphics, Rectangle scene, @Nullable OverlaySlicePainter slice, Runnable design) {
    keys.clear();
    var targets = slice == null ? sceneTargets : sliceTargets;
    targets.reset(shownParts().stream().anyMatch(part -> part.pickable() != null));
    if (closed || entries.isEmpty() || scene.isEmpty()) {
      design.run();
      return;
    }
    var shading =
        AlphaComposite.SrcOver.derive(StudioTheme.color("dock-overlay").getAlpha() / 255f);
    var drawings = new ArrayList<Drawing>(entries.size());
    for (var entry : entries) {
      if (!entry.active || entry.paintFailed || entry.snapshot == null || !shown(entry)) continue;
      var drawing = new Drawing(entry);
      drawings.add(drawing);
      paintGeometry(graphics, scene, slice, shading, targets, drawing);
    }
    design.run();
    // Labels go over every overlay's geometry and the design's outlines, so no line crosses one.
    for (var drawing : drawings) paintLabels(graphics, scene, slice, targets, drawing);
    for (var entry : entries) {
      addKey(entry, drawings.stream().filter(d -> d.entry == entry).findFirst().orElse(null));
    }
  }

  private void paintGeometry(
      Graphics2D graphics,
      Rectangle scene,
      @Nullable OverlaySlicePainter slice,
      AlphaComposite shading,
      OverlayTargets targets,
      Drawing drawing) {
    draw(
        graphics,
        drawing.entry,
        g -> {
          for (var part : drawing.parts) {
            if (!drawing.entry.active) return;
            if (part.primitive() instanceof Viewport.Label) continue;
            targets.owner(pick(drawing.entry, part.pickable()));
            drawing.note(
                slice == null
                    ? painter.paint(g, part.primitive(), shading, scene, targets)
                    : slice.paint(g, part.primitive(), shading, scene, targets),
                part.primitive());
          }
        });
  }

  private void paintLabels(
      Graphics2D graphics,
      Rectangle scene,
      @Nullable OverlaySlicePainter slice,
      OverlayTargets targets,
      Drawing drawing) {
    draw(
        graphics,
        drawing.entry,
        g -> {
          for (var part : drawing.parts) {
            if (!drawing.entry.active || drawing.entry.paintFailed) return;
            if (!(part.primitive() instanceof Viewport.Label label)) continue;
            targets.owner(pick(drawing.entry, part.pickable()));
            var at = slice == null ? painter.anchor(label.at()) : slice.anchor(label.at());
            drawing.note(
                at != null && OverlayMarks.label(g, label, at.x, at.y, scene, targets), label);
          }
        });
  }

  private void draw(Graphics2D graphics, Entry entry, Consumer<Graphics2D> marks) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      marks.accept(g);
    } catch (Throwable cause) {
      paintFailed(entry, cause);
    } finally {
      g.dispose();
    }
  }

  private OverlayTargets.@Nullable Pick pick(Entry entry, Viewport.@Nullable Pickable pickable) {
    if (pickable == null) return null;
    return new OverlayTargets.Pick(pickable, title(entry), entry.guard, entry.live);
  }

  // The key describes only primitives that reached this view. A layer keeps its row, switched off
  // or with nothing in this view, so it can be switched again.
  private void addKey(Entry entry, @Nullable Drawing drawing) {
    if (!entry.active || entry.paintFailed || entry.snapshot == null) return;
    var legend = List.<Viewport.LegendEntry>of();
    var caption = "";
    if (drawing != null && drawing.drawn) {
      legend =
          drawing.snapshot.legend().stream()
              .filter(swatch -> drawing.colors.contains(swatch.colorToken()))
              .toList();
      caption = drawing.snapshot.caption();
      if (entry.disabled)
        caption = caption.isEmpty() ? "Overlay out of date" : caption + " (out of date)";
    }
    @Nullable Toggle toggle = null;
    if (entry.name != null && (!shown(entry) || !entry.snapshot.primitives().isEmpty()))
      toggle = new Toggle(entry.id, title(entry), shown(entry));
    if (toggle != null || !legend.isEmpty() || !caption.isEmpty())
      keys.add(new Key(entry, legend, caption, toggle));
  }

  record LegendNote(Rectangle bounds, String text) {}

  /// A layer's switch as the last pass painted it in the key, in the surface's coordinates. The
  /// check box itself is painted over `bounds` at its leading edge.
  record SwitchRow(String id, String name, boolean shown, Rectangle bounds) {}

  List<SwitchRow> switchRows() {
    return List.copyOf(switchRows);
  }

  private @Nullable Rectangle paintedKey;

  private @Nullable LegendNote legendNote;

  @Nullable LegendNote legendNote() {
    return legendNote;
  }

  /// Where the last pass painted the keys, in the surface's coordinates, or null when it painted
  /// none.
  @Nullable Rectangle paintedKeyBounds() {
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
      int share = Math.max(drawing.width / (combined ? 2 : 3), (combined ? 6 : 3) * inset);
      // A narrow view's share is less than a check box and a layer's name need.
      if (includeExtension) share = Math.max(share, switchKeyWidth(g.getFontMetrics()));
      int width = Math.min(viewport.width / 2 - inset, share);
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

  // The width at which every layer's name, swatch labels and caption words show whole, or zero
  // with no switch in the key.
  private int switchKeyWidth(FontMetrics metrics) {
    int widest = 0;
    for (var key : keys) {
      if (key.toggle() == null) continue;
      try {
        widest = Math.max(widest, wholeWidth(metrics, key));
      } catch (Throwable cause) {
        paintFailed(key.owner(), cause);
      }
    }
    return widest;
  }

  private static int wholeWidth(FontMetrics metrics, Key key) {
    int content = contentWidth(metrics, key, List.of(), key.entries().size());
    for (var word : key.caption().split("\\s+"))
      content = Math.max(content, metrics.stringWidth(word));
    return content + switchSize() + StudioTheme.px("space-6") + 2 * StudioTheme.px("space-8");
  }

  void clearChrome(Graphics2D g, Dimension viewport, Consumer<Rectangle> repaint) {
    if (keyPaintReady(g, null, viewport, repaint)) switchRows.clear();
  }

  private boolean keyPaintReady(
      Graphics2D g, @Nullable Rectangle next, Dimension viewport, Consumer<Rectangle> repaint) {
    if (Objects.equals(paintedKey, next)) return true;
    var clip = g.getClipBounds();
    // The two are unequal, so they are not both null.
    var dirty =
        paintedKey == null
            ? Objects.requireNonNull(next)
            : next == null ? paintedKey : paintedKey.union(next);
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
      available -= measureKey(g, width, available, new Key(studioKey, cells, "", null), stack);
    if (!includeExtension) return stack;
    available -= measureLayers(g, width, available, cells, stack);
    // Captions take precedence over keys that merely label their colors.
    for (var key : keys) {
      if (key.toggle() == null && key.owner().active && !key.caption().isEmpty())
        available -= measureKey(g, width, available, key, stack);
    }
    for (int i = keys.size() - 1; i >= 0; i--) {
      var key = keys.get(i);
      if (key.toggle() == null && key.owner().active && key.caption().isEmpty()) {
        var unique = unlisted(key.entries(), cells);
        if (!unique.isEmpty())
          available -=
              measureKey(g, width, available, new Key(key.owner(), unique, "", null), stack);
      }
    }
    return stack;
  }

  // Switches come first and in the order the layers registered, and each layer's swatches take only
  // what the switches below it leave.
  private int measureLayers(
      Graphics2D g,
      int width,
      int height,
      List<Viewport.LegendEntry> cells,
      List<MeasuredKey> stack) {
    var layers = keys.stream().filter(k -> k.toggle() != null && k.owner().active).toList();
    int switchOnly =
        2 * StudioTheme.px("space-8")
            + switchHeight(g.getFontMetrics())
            + StudioTheme.px("space-4");
    int taken = 0;
    for (int i = 0; i < layers.size(); i++) {
      var key = layers.get(i);
      int below = (layers.size() - 1 - i) * switchOnly;
      var unique = unlisted(key.entries(), cells);
      taken +=
          measureKey(
              g,
              width,
              height - taken - below,
              new Key(key.owner(), unique, key.caption(), key.toggle()),
              stack);
    }
    return taken;
  }

  // Studio's own key already names a role the cells and an extension share.
  private static List<Viewport.LegendEntry> unlisted(
      List<Viewport.LegendEntry> entries, List<Viewport.LegendEntry> cells) {
    return entries.stream()
        .filter(swatch -> cells.stream().noneMatch(cell -> cell.label().equals(swatch.label())))
        .toList();
  }

  // The box a layer's check box takes in the key.
  static int switchSize() {
    return StudioTheme.px("icon-md");
  }

  private static int switchHeight(FontMetrics metrics) {
    return Math.max(metrics.getHeight(), switchSize());
  }

  private int measureKey(
      Graphics2D g, int maxWidth, int maxHeight, Key key, List<MeasuredKey> stack) {
    try {
      var measured = measure(g, maxWidth, maxHeight, key);
      if (measured == null) return 0;
      stack.add(measured);
      return measured.height() + StudioTheme.px("space-4");
    } catch (Throwable cause) {
      paintFailed(key.owner(), cause);
      return 0;
    }
  }

  // Null when the key has nothing it can show in the room. A switch keeps its row whatever else
  // has to go.
  private static @Nullable MeasuredKey measure(Graphics2D g, int maxWidth, int maxHeight, Key key) {
    int padding = StudioTheme.px("space-8");
    var metrics = g.getFontMetrics();
    var toggle = key.toggle();
    int head = toggle == null ? 0 : switchHeight(metrics);
    int indent = toggle == null ? 0 : switchSize() + StudioTheme.px("space-6");
    int textWidth = maxWidth - 2 * padding - indent;
    if (textWidth <= StudioTheme.px("space-8") + StudioTheme.px("space-6")) return null;
    int row = Math.max(metrics.getHeight(), StudioTheme.px("space-8"));
    int room = maxHeight - 2 * padding - head;
    if (room < (toggle == null ? row : 0)) return null;
    var lines = layoutCaption(g, metrics, key.caption(), textWidth, room / row);
    if (lines == null && toggle == null) return null;
    if (lines == null) lines = List.of();
    int rows = Math.min(key.entries().size(), room / row - lines.size());
    if (toggle == null && lines.isEmpty() && rows == 0) return null;
    int width = Math.min(contentWidth(metrics, key, lines, rows), textWidth);
    int height = 2 * padding + head + (lines.size() + rows) * row;
    return new MeasuredKey(key, lines, rows, width + indent + 2 * padding, height);
  }

  private static int contentWidth(FontMetrics metrics, Key key, List<TextLayout> lines, int rows) {
    int swatchAndGap = StudioTheme.px("space-8") + StudioTheme.px("space-6");
    int width = key.toggle() == null ? 0 : metrics.stringWidth(key.toggle().name());
    for (var line : lines) width = Math.max(width, (int) Math.ceil(line.getAdvance()));
    for (int i = 0; i < rows; i++)
      width = Math.max(width, swatchAndGap + metrics.stringWidth(key.entries().get(i).label()));
    return width;
  }

  /// Null indicates overflow. A caption is shown whole or the key is omitted.
  private static @Nullable List<TextLayout> layoutCaption(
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

  private static @Nullable Rectangle clearCorner(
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
    switchRows.clear();
    if (combined) paintKeyBase(g, bounds.x, bounds.y, bounds.width, bounds.height);
    int y = bounds.y;
    int gap = StudioTheme.px("space-4");
    for (var key : stack) {
      try {
        noteShortened(g, key, bounds, y);
        paintKey(g, key, bounds.x, y, combined);
      } catch (Throwable cause) {
        paintFailed(key.key().owner(), cause);
      }
      y += key.height() + gap;
    }
  }

  private void noteShortened(Graphics2D g, MeasuredKey key, Rectangle bounds, int y) {
    String caption = key.key().caption();
    int width = bounds.width - 2 * StudioTheme.px("space-8");
    if (key.lines().size() != 1 || !shortenCaption(g.getFontMetrics(), width, caption)) return;
    // The note sits over the caption alone, so it never takes the clicks meant for a switch.
    int top = key.key().toggle() == null ? y : y + switchHeight(g.getFontMetrics());
    legendNote =
        new LegendNote(
            new Rectangle(
                bounds.x,
                top,
                bounds.width,
                g.getFontMetrics().getHeight() + 2 * StudioTheme.px("space-8")),
            caption);
  }

  private void paintKey(Graphics2D g, MeasuredKey measured, int x, int y, boolean combined) {
    int padding = StudioTheme.px("space-8");
    int gap = StudioTheme.px("space-6");
    int swatch = StudioTheme.px("space-8");
    var metrics = g.getFontMetrics();
    int row = Math.max(metrics.getHeight(), swatch);
    var entries = measured.key().entries();
    int width = measured.width();
    int height = measured.height();
    if (!combined) paintKeyBase(g, x, y, width, height);

    int left = x + padding;
    int line = y + padding;
    var foreground = StudioTheme.color("text-primary");
    var toggle = measured.key().toggle();
    if (toggle != null) {
      int head = switchHeight(metrics);
      int indent = switchSize() + gap;
      var area = new Rectangle(left, line, width - 2 * padding, head);
      switchRows.add(new SwitchRow(toggle.id(), toggle.name(), toggle.shown(), area));
      g.setColor(toggle.shown() ? foreground : StudioTheme.color("text-muted"));
      g.drawString(
          fitted(metrics, toggle.name(), area.width - indent, row),
          left + indent,
          line + (head - metrics.getHeight()) / 2 + metrics.getAscent());
      line += head;
      left += indent;
    }
    int labelWidth = x + width - padding - left - gap - swatch;
    for (var title : measured.lines()) {
      // Quieter than the name over it, so a caption does not read as part of that name.
      g.setColor(StudioTheme.color("text-secondary"));
      title.draw(g, left, line + metrics.getAscent());
      line += row;
    }
    for (int i = 0; i < measured.rows(); i++) {
      var entry = entries.get(i);
      paintSwatch(g, entry.colorToken(), left, line + (row - swatch) / 2, swatch);
      g.setColor(foreground);
      g.drawString(
          fitted(metrics, entry.label(), labelWidth, row),
          left + swatch + gap,
          line + metrics.getAscent());
      line += row;
    }
  }

  private static String fitted(FontMetrics metrics, String label, int width, int row) {
    if (metrics.stringWidth(label) <= width) return label;
    return SwingUtilities.layoutCompoundLabel(
        metrics,
        label,
        null,
        SwingConstants.CENTER,
        SwingConstants.LEFT,
        SwingConstants.CENTER,
        SwingConstants.LEFT,
        new Rectangle(width, row),
        new Rectangle(),
        new Rectangle(),
        0);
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
      boolean same = false;
      try {
        // ExtensionSession's heartbeat identifies a blocking callback by its extension class.
        snapshot = Objects.requireNonNull(entry.supplier.get(), "Overlay snapshot is null.");
        // Comparing calls `equals` on the module's pick callbacks, so it is its code as well.
        same = Objects.equals(entry.snapshot, snapshot);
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
      } else if (!same) {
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

  private record Toggle(String id, String name, boolean shown) {}

  /// @param toggle the layer's switch, or null for a key with nothing to switch
  private record Key(
      Entry owner, List<Viewport.LegendEntry> entries, String caption, @Nullable Toggle toggle) {}

  private record MeasuredKey(Key key, List<TextLayout> lines, int rows, int width, int height) {}

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Extension overlays belong to the event thread.");
    }
  }

  private static final class Entry {
    final String id;
    final @Nullable Supplier<Viewport.Overlay> supplier;
    Consumer<Runnable> guard = Runnable::run;
    // Replaced when the entry is added, before anything can draw or pick it.
    BooleanSupplier live = () -> false;
    // Both null unless the overlay is a module's layer.
    @Nullable String name;
    @Nullable String component;
    // The module's place among the loaded modules.
    int order;
    boolean active = true;
    boolean paintFailed;
    boolean disabled;
    @Nullable String failure;
    Viewport.@Nullable Overlay snapshot;

    Entry(String id, @Nullable Supplier<Viewport.Overlay> supplier) {
      this.id = id;
      this.supplier = supplier;
    }
  }
}
