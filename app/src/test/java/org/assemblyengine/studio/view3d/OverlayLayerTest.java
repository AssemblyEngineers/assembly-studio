package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The overlay layer on its own: what it draws in 3D and in the key, what answers a pick, and where
/// a module's code is kept inside its boundary. The camera looks along z at the origin, so the
/// plane z = 0 faces the reader.
class OverlayLayerTest {
  private static final int WIDTH = 640;
  private static final int HEIGHT = 480;
  private static final Camera CAMERA = new Camera(0, 0, 0, Math.PI, 0, 20);

  // Plants: 3D dashes drawn solid; 3D labels or outlines not drawn; a label under a line, or
  // under the design's outlines.
  @Test
  void theSceneDrawsDashesAndOutlinesAndPutsLabelsOverEveryLine() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var dashed = line(point(-6, 3, 0), point(6, 3, 0), Viewport.LineStyle.DASHED);
      var box =
          new Viewport.Outline(
              point(-2, -4, 0),
              point(2, -2, 0),
              "accent",
              "stroke-selection",
              Viewport.LineStyle.SOLID);
      var label = new Viewport.Label(point(0, 0, 0), "Clear", "accent", "ui-caption");
      var across = line(point(-6, 0, 0), point(6, 0, 0), Viewport.LineStyle.SOLID);
      var layer = new ExtensionOverlayLayer(() -> {}, ignored -> {});
      layer.register("marks", new Viewport.Overlay(List.of(dashed, box, label)));
      // Registered after, so anything drawn in registration order would cross the label.
      layer.register("later", new Viewport.Overlay(List.of(across)));
      var anchors = new OverlayScenePainter();
      anchors.prepare(CAMERA, false, WIDTH, HEIGHT);

      var image = black();
      var g = image.createGraphics();
      var design = new AtomicInteger();
      try {
        layer.paint(
            g,
            CAMERA,
            false,
            WIDTH,
            HEIGHT,
            new Rectangle(WIDTH, HEIGHT),
            () -> {
              design.incrementAndGet();
              // The design's outline, straight down through the label.
              g.setColor(Color.RED);
              g.fillRect(WIDTH / 2 - 1, 0, 3, HEIGHT);
            });
      } finally {
        g.dispose();
        layer.close();
      }
      assertEquals(1, design.get());

      var start = anchors.anchor(point(-6, 3, 0));
      var end = anchors.anchor(point(6, 3, 0));
      var runs = runs(image, (int) start.x + 2, WIDTH / 2 - 4, (int) start.y);
      assertTrue(runs.size() > 3, "a dashed line has gaps: " + runs);
      for (int run : runs.subList(1, runs.size() - 1))
        assertTrue(run >= 3 && run <= 7, "dashes and gaps keep their length: " + runs);
      assertTrue(end.x > start.x);

      var side = anchors.anchor(point(-2, -3, 0));
      assertTrue(drawn(image, (int) side.x, (int) side.y), "the box's left edge");

      var at = anchors.anchor(point(0, 0, 0));
      // Above the text, inside the pill: both the later line's row and the design's column.
      int top = (int) Math.round(at.y) - labelHeight(image) / 2 + 2;
      var surface = StudioTheme.color("surface-raised").getRGB();
      assertEquals(surface, image.getRGB(WIDTH / 2, top), "over the design's outline");
      int left = (int) Math.round(at.x) - 14;
      assertEquals(surface, image.getRGB(left, (int) Math.round(at.y) - 6), "a pill is there");
      assertFalse(
          image.getRGB(left, (int) Math.round(at.y)) == StudioTheme.color("accent").getRGB(),
          "over the later line");
      return null;
    });
  }

  // A solve preview is Studio's own overlay, and a module can add a layer while one is up.
  @Test
  void studiosOwnOverlayStaysOverALayerAModuleAddsAfterIt() throws Exception {
    var from = point(-6, 0, 0);
    var to = point(6, 0, 0);
    var layer =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var overlays = new ExtensionOverlayLayer(() -> {}, ignored -> {});
          overlays.register(
              "proposal-preview",
              new Viewport.Overlay(
                  List.of(new Viewport.Line(from, to, "accent", "stroke-selection"))),
              Runnable::run);
          overlays.layer(
              "sample",
              0,
              "late",
              () ->
                  new Viewport.Overlay(
                      List.of(new Viewport.Line(from, to, "warning-text", "stroke-selection"))),
              Runnable::run);
          return overlays;
        });
    // The supplier is read on a later turn.
    onEdt(() -> null);
    onEdt(() -> {
      var image = black();
      var g = image.createGraphics();
      try {
        layer.paint(g, CAMERA, false, WIDTH, HEIGHT, new Rectangle(WIDTH, HEIGHT));
      } finally {
        g.dispose();
        layer.close();
      }
      int row = (int) anchor(point(0, 0, 0)).y;
      var column = new HashSet<Integer>();
      for (int y = row - 3; y <= row + 3; y++) column.add(image.getRGB(WIDTH / 2, y));
      assertTrue(column.contains(StudioTheme.color("accent").getRGB()), "Studio's line shows");
      assertFalse(column.contains(StudioTheme.color("warning-text").getRGB()), "over the module's");
      return null;
    });
  }

  // Plants: a switched-off layer that answers until something repaints; a keyboard list that
  // always runs its first item.
  @Test
  void theKeyboardListRunsTheChosenItemAndASwitchedOffLayerAnswersNothing() throws Exception {
    var picked = new ArrayList<String>();
    var layer =
        loaded(
            "sample",
            "marks",
            () ->
                new Viewport.Overlay(
                    List.of(
                        item("First", 2, () -> picked.add("first")),
                        item("Second", -2, () -> picked.add("second")))));
    onEdt(() -> {
      paint(layer);
      var picker = OverlayControls.picker(layer.picks(false));
      picker.refresh();
      var list = find(picker, JList.class);
      assertEquals(2, list.getModel().getSize());
      list.setSelectedIndex(1);
      picker.chooseSelected();
      assertEquals(List.of("second"), picked);

      var at = anchor(point(0, 2, 0));
      var pick = layer.pickAt(false, at.x, at.y);
      assertNotNull(pick);
      layer.show("sample/marks", false);
      assertNull(layer.pickAt(false, at.x, at.y), "before any repaint");
      assertEquals(List.of(), layer.picks(false));
      pick.run();
      assertEquals(List.of("second"), picked, "nor does a pick already held");
      layer.close();
      return null;
    });
  }

  // Plants: items told apart by their words, so two alike become one; a pick list that calls the
  // module's `hashCode` or `equals` outside its boundary.
  @Test
  void itemsAlikeInEveryWordStayTwoAndTheirCallbacksAreNeverCompared() throws Exception {
    var compared = new AtomicInteger();
    var callback = new Compared(compared, false);
    var same = item("Show it", 0, callback);
    var twin = item("Show it", 0, callback);
    var layer = loaded("sample", "marks", () -> new Viewport.Overlay(List.of(same, twin)));
    onEdt(() -> {
      compared.set(0);
      paint(layer);
      var picks = layer.picks(false);
      assertEquals(2, picks.size());
      assertEquals(2, new java.util.HashSet<>(picks).size());
      assertEquals(0, compared.get(), "no call into the module");
      layer.close();
      return null;
    });
  }

  // Plants: a comparison outside the guard, so one module's throwing `equals` stops the others
  // from being read; a repaint for a supplier that hands back equal content.
  @Test
  void aThrowingComparisonStopsOnlyItsOwnLayer() throws Exception {
    var changes = new AtomicInteger();
    var reported = new ArrayList<String>();
    var reads = new AtomicInteger();
    var layer = new AtomicReference<ExtensionOverlayLayer>();
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var overlays =
          new ExtensionOverlayLayer(
              changes::incrementAndGet, (message, retry) -> reported.add(message));
      // A new callback at every read, so comparing two reads calls its `equals`.
      overlays.layer(
          "sample",
          "broken",
          () -> overlay(item("Broken", 0, new Compared(new AtomicInteger(), true))),
          Runnable::run);
      overlays.layer(
          "sample",
          "counting",
          () -> overlay(item("Read " + reads.get(), -2, () -> {})),
          Runnable::run);
      layer.set(overlays);
      return null;
    });
    onEdt(() -> null);
    reads.incrementAndGet();
    onEdt(() -> {
      layer.get().invalidate();
      return null;
    });
    onEdt(() -> {
      assertEquals(
          List.of("Studio couldn’t draw the extension overlay."),
          reported.stream().filter(java.util.Objects::nonNull).toList());
      paint(layer.get());
      assertTrue(
          layer.get().picks(false).stream()
              .anyMatch(pick -> pick.item().description().equals("Read 1")),
          "the layer after it was read again");
      changes.set(0);
      layer.get().invalidate();
      return null;
    });
    onEdt(() -> {
      assertEquals(0, changes.get(), "equal content is no change");
      layer.get().close();
      return null;
    });
  }

  // Plants: a legend read outside the guard while the key is sized; a column with no corner read
  // before it is painted.
  @Test
  void aLegendWithoutALabelStopsOnlyItsOwnLayer() throws Exception {
    var reported = new ArrayList<String>();
    var retries = new ArrayList<Runnable>();
    var layer = new AtomicReference<ExtensionOverlayLayer>();
    var columnLess = new Viewport.ShadedColumn(null, null, "accent");
    var straight = line(point(-3, 0, 0), point(3, 0, 0), Viewport.LineStyle.SOLID);
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var overlays =
          new ExtensionOverlayLayer(
              () -> {},
              (message, retry) -> {
                reported.add(message);
                retries.add(retry);
              });
      overlays.layer(
          "sample",
          "unnamed",
          () ->
              new Viewport.Overlay(
                  List.of(straight), List.of(new Viewport.LegendEntry(null, "accent"))),
          Runnable::run);
      overlays.layer("sample", "sound", () -> overlay(straight), Runnable::run);
      overlays.layer("sample", "empty", () -> overlay(columnLess), Runnable::run);
      layer.set(overlays);
      return null;
    });
    onEdt(() -> {
      assertDoesNotThrow(() -> layer.get().hasSliceContent(Mode.PLAN, 0));
      assertDoesNotThrow(() -> layer.get().nearestShaded(Mode.PLAN, 0));
      paint(layer.get());
      assertDoesNotThrow(() -> key(layer.get()));
      return null;
    });
    onEdt(() -> null);
    onEdt(() -> {
      assertFalse(reported.isEmpty(), "the failure is reported");
      assertNotNull(retries.getFirst(), "with a way to try again");
      paint(layer.get());
      assertEquals(
          List.of("Sound"), key(layer.get()).rows.stream().map(row -> row.name()).toList());
      layer.get().close();
      return null;
    });
  }

  // Plant: a caption drawn like the layer's name over it.
  @Test
  void aCaptionIsQuieterThanTheLayersName() throws Exception {
    var layer =
        loaded(
            "sample",
            "work-limit",
            () ->
                new Viewport.Overlay(
                    List.of(line(point(-3, 0, 0), point(3, 0, 0), Viewport.LineStyle.SOLID)),
                    List.of(),
                    "HHHHHH"));
    onEdt(() -> {
      paint(layer);
      var key = key(layer);
      var row = key.rows.getFirst().bounds();
      var below = new Rectangle(row.x, row.y + row.height, row.width, row.height);
      var primary = StudioTheme.color("text-primary").getRGB();
      var secondary = StudioTheme.color("text-secondary").getRGB();
      assertTrue(has(key.image, row, primary), "the name");
      assertTrue(has(key.image, below, secondary), "the caption");
      assertFalse(has(key.image, below, primary), "the caption is not in the name's color");
      layer.close();
      return null;
    });
  }

  private record Key(BufferedImage image, List<ExtensionOverlayLayer.SwitchRow> rows) {}

  private static Key key(ExtensionOverlayLayer layer) {
    var image = black();
    var g = image.createGraphics();
    try {
      layer.paint(g, CAMERA, false, WIDTH, HEIGHT, new Rectangle(WIDTH, HEIGHT));
      layer.paintChrome(
          g,
          new Rectangle(WIDTH, HEIGHT),
          new Rectangle(),
          List.of(),
          new Rectangle(),
          new Dimension(WIDTH, HEIGHT),
          List.of(),
          false,
          true,
          ignored -> {});
    } finally {
      g.dispose();
    }
    return new Key(image, layer.switchRows());
  }

  // A module's callback that counts, or refuses, being compared.
  private record Compared(AtomicInteger calls, boolean refuses) implements Runnable {
    @Override
    public void run() {}

    @Override
    public boolean equals(Object other) {
      calls.incrementAndGet();
      if (refuses) throw new IllegalStateException("The module cannot compare");
      return this == other;
    }

    @Override
    public int hashCode() {
      calls.incrementAndGet();
      return System.identityHashCode(this);
    }
  }

  private static ExtensionOverlayLayer loaded(
      String component, String id, java.util.function.Supplier<Viewport.Overlay> supplier)
      throws Exception {
    var layer =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var overlays = new ExtensionOverlayLayer(() -> {}, ignored -> {});
          overlays.layer(component, id, supplier, Runnable::run);
          return overlays;
        });
    // The supplier is read on a later turn.
    onEdt(() -> null);
    return layer;
  }

  private static void paint(ExtensionOverlayLayer layer) {
    var g = black().createGraphics();
    try {
      layer.paint(g, CAMERA, false, WIDTH, HEIGHT, new Rectangle(WIDTH, HEIGHT));
    } finally {
      g.dispose();
    }
  }

  private static java.awt.geom.Point2D.Double anchor(Workspace.Point point) {
    var painter = new OverlayScenePainter();
    painter.prepare(CAMERA, false, WIDTH, HEIGHT);
    return painter.anchor(point);
  }

  private static BufferedImage black() {
    var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    g.setColor(Color.BLACK);
    g.fillRect(0, 0, WIDTH, HEIGHT);
    g.dispose();
    return image;
  }

  private static boolean drawn(BufferedImage image, int x, int y) {
    return image.getRGB(x, y) != Color.BLACK.getRGB();
  }

  private static boolean has(BufferedImage image, Rectangle area, int color) {
    for (int y = area.y; y < area.y + area.height; y++)
      for (int x = area.x; x < area.x + area.width; x++)
        if (image.getRGB(x, y) == color) return true;
    return false;
  }

  // The lengths of the drawn and undrawn stretches along a row.
  private static List<Integer> runs(BufferedImage image, int from, int to, int y) {
    var runs = new ArrayList<Integer>();
    int length = 0;
    boolean on = drawn(image, from, y);
    for (int x = from; x < to; x++) {
      if (drawn(image, x, y) != on) {
        runs.add(length);
        length = 0;
        on = !on;
      }
      length++;
    }
    runs.add(length);
    return runs;
  }

  private static int labelHeight(BufferedImage image) {
    var g = image.createGraphics();
    try {
      return g.getFontMetrics(StudioTheme.font("ui-caption")).getHeight()
          + 2 * StudioTheme.px("space-4");
    } finally {
      g.dispose();
    }
  }

  private static <T extends Component> T find(Container container, Class<T> type) {
    for (var child : container.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Viewport.Overlay overlay(Viewport.Primitive primitive) {
    return new Viewport.Overlay(List.of(primitive));
  }

  private static Viewport.Pickable item(String description, double height, Runnable picked) {
    return new Viewport.Pickable(
        List.of(line(point(-3, height, 0), point(3, height, 0), Viewport.LineStyle.SOLID)),
        description,
        picked);
  }

  private static Workspace.Point point(double x, double y, double z) {
    return new Workspace.Point(x, y, z);
  }

  private static Viewport.Line line(
      Workspace.Point from, Workspace.Point to, Viewport.LineStyle style) {
    return new Viewport.Line(from, to, "accent", "stroke-selection", style);
  }

  private static <T> T onEdt(java.util.concurrent.Callable<T> call) throws Exception {
    var task = new java.util.concurrent.FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
