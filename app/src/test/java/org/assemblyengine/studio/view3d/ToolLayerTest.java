package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolGestureFixtures;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ToolLayerTest {
  @Test
  void keyboardAndPointerAdjustWorkerPointsLocallyThenCommitOneReturnedEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.DARK);
      var channel =
          new RecordedServe(
              Path.of(System.getProperty("studio.root", ".."))
                  .resolve("fixtures/test-extension/recordings/tool-lifecycle"));
      var pane =
          new View3dPane(
              new TestScene(),
              text -> {},
              new Camera(4, 4, 6, Math.toRadians(145), Math.toRadians(30), 22));
      pane.setSize(800, 520);
      var edits = new ArrayList<WorkspaceEdit>();
      var session =
          new ToolSession(
              channel,
              new ToolSession.Host() {
                @Override
                public String text(String path) {
                  return "original";
                }

                @Override
                public void apply(WorkspaceEdit edit, Consumer<String> done) {
                  edits.add(edit);
                  done.accept(null);
                }
              });
      try {
        new HandleLayer(
            pane,
            path -> "original",
            (member, value, unchanged, done) ->
                fail("typed members must not run during a worker tool"));
        var layer = new ToolLayer(pane, session);
        var tool = new ToolClient(channel).list().join().getFirst();
        session.begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
        assertNotNull(session.session());
        focus.give(pane);
        key(focus, pane, KeyEvent.VK_TAB, 0);
        key(focus, pane, KeyEvent.VK_RIGHT, 0);
        assertEquals(new Point(7000, 4000, 8000), session.handles().get(1).position());
        assertTrue(
            edits.isEmpty(), "a keyboard adjustment is only a local tool preview until Enter");
        key(focus, pane, KeyEvent.VK_ENTER, 0);
        assertEquals(1, edits.size());
        assertNull(session.session());
        // A new gesture remains local during every drag frame, then commits only on release.
        session.begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
        var pixel = HandleLayerTest.pixel(pane, 2, 4, 4);
        mouse(pane, MouseEvent.MOUSE_PRESSED, pixel[0], pixel[1]);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, pixel[0] - 90, pixel[1] + 20);
        assertEquals(1, edits.size());
        assertEquals(
            4000,
            session.handles().getFirst().position().y(),
            "XZ tool axes hold Y on every frame");
        mouse(pane, MouseEvent.MOUSE_RELEASED, pixel[0] - 90, pixel[1] + 20);
        assertEquals(2, edits.size());
        assertNull(session.session());
        session.begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
        var externalJob = new AtomicBoolean(true);
        layer.externalJobs(externalJob::get);
        assertEquals("A solve is running.", layer.unavailableReason("handles.right"));
        key(focus, pane, KeyEvent.VK_RIGHT, 0);
        assertEquals(new Point(2000, 4000, 4000), session.handles().getFirst().position());
      } finally {
        session.close();
        pane.close();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("overlayCases")
  void rendersEngineOverlayFixturesInCellUnitsAndArrayOrder(OverlayCase fixture) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane =
          new View3dPane(
              new TestScene(),
              text -> {},
              new Camera(0, 2, 2, Math.toRadians(145), Math.toRadians(30), 24));
      pane.setSize(800, 520);
      var session = overlaySession(fixture.overlay());
      try {
        var layer = new ToolLayer(pane, session);
        beginOverlay(session);
        assertNotNull(session.session(), session.message());
        assertTrue(session.handles().isEmpty());
        var actual = new BufferedImage(800, 520, BufferedImage.TYPE_INT_ARGB);
        var graphics = actual.createGraphics();
        layer.paint(graphics);
        graphics.dispose();
        var expected = expectedOverlay(pane, fixture);
        assertArrayEquals(
            expected.getRGB(0, 0, 800, 520, null, 0, 800),
            actual.getRGB(0, 0, 800, 520, null, 0, 800),
            fixture.id());
        session.cancel();
        var cancelled = new BufferedImage(800, 520, BufferedImage.TYPE_INT_ARGB);
        graphics = cancelled.createGraphics();
        layer.paint(graphics);
        graphics.dispose();
        assertArrayEquals(new int[800 * 520], cancelled.getRGB(0, 0, 800, 520, null, 0, 800));
      } finally {
        session.close();
        pane.close();
      }
    });
  }

  @Test
  void adjacentCellsBeyondFloatPrecisionRemainDistinctInAnOrdinaryOverlay() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      long x = 16_777_216L;
      var pane =
          new View3dPane(
              new TestScene(),
              text -> {},
              new Camera(x, 2, 2, Math.toRadians(145), Math.toRadians(30), 24));
      pane.setSize(800, 520);
      var fixture =
          new OverlayCase(
              "adjacent cells",
              List.of(
                  Map.of(
                      "type",
                      "line",
                      "style",
                      "guide",
                      "points",
                      List.of(List.of(x, 2L, 2L), List.of(x + 1, 2L, 2L)))));
      try (var session = overlaySession(fixture.overlay())) {
        var layer = new ToolLayer(pane, session);
        beginOverlay(session);
        var expected = expectedOverlay(pane, fixture).getRGB(0, 0, 800, 520, null, 0, 800);
        assertTrue(java.util.Arrays.stream(expected).anyMatch(pixel -> pixel != 0));
        var actual = new BufferedImage(800, 520, BufferedImage.TYPE_INT_ARGB);
        var graphics = actual.createGraphics();
        layer.paint(graphics);
        graphics.dispose();
        assertArrayEquals(expected, actual.getRGB(0, 0, 800, 520, null, 0, 800));
      } finally {
        pane.close();
      }
    });
  }

  record OverlayCase(String id, List<Object> overlay) {
    @Override
    public String toString() {
      return id;
    }
  }

  static List<OverlayCase> overlayCases() throws IOException {
    // Failure cases include an out-of-range integer the wire reader must reject before rendering.
    return ToolGestureFixtures.lines("overlays").stream()
        .filter(line -> line.contains("\"expected\":{\"handles\":[],\"overlay\":"))
        .map(line -> Json.object(Json.parse(line)))
        .map(test ->
            new OverlayCase(
                (String) test.get("id"),
                Json.array(Json.object(test.get("expected")).get("overlay"))))
        .toList();
  }

  static ToolSession overlaySession(List<Object> overlay) {
    return overlaySession(
        overlay,
        () -> CompletableFuture.failedFuture(new AssertionError("Unexpected sequence preview")));
  }

  static ToolSession overlaySession(
      List<Object> overlay, Supplier<CompletableFuture<Object>> preview) {
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            return switch (method) {
              case "ae/tool/begin" ->
                  CompletableFuture.completedFuture(
                      Map.of(
                          "session", "1",
                          "handles", List.of(),
                          "overlay", overlay,
                          "picks", List.of(),
                          "ranges", List.of()));
              case "ae/tool/cancel" -> CompletableFuture.completedFuture(null);
              case "ae/tool/preview-sequence" -> preview.get();
              default ->
                  CompletableFuture.failedFuture(
                      new AssertionError("Unexpected fixture request: " + method));
            };
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object key) {
            throw new AssertionError("Drawing an overlay must not notify the worker");
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    return new ToolSession(
        channel,
        new ToolSession.Host() {
          @Override
          public String text(String path) {
            return "recorded design text";
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            fail("Drawing an overlay must not apply a workspace edit");
          }
        });
  }

  @Test
  void scenePointerSetsTheHeightButTopPointerLeavesItAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane =
          new View3dPane(
              new TestScene(),
              s -> {},
              new Camera(4, 4, 6, Math.toRadians(145), Math.toRadians(30), 22));
      pane.setSize(800, 520);
      pane.doLayout();
      try (var session = overlaySession(List.of())) {
        new ToolLayer(pane, session)
            .siteBounds(
                new org.assemblyengine.studio.serve.Span(
                    new Point(-100, -10, -100), new Point(100, 20, 100)));
        var tool =
            new ToolClient.ToolInfo(
                "fixture",
                "box",
                List.of("piece"),
                List.of(),
                List.of(),
                List.of(),
                java.util.Optional.of(new ToolClient.Box()));
        var target = Target.of("piece.ae", new WorkspaceEdit.Position(0, 0));
        session.begin(tool, target);
        var a = HandleLayerTest.pixel(pane, 6, 4, 3);
        var b = HandleLayerTest.pixel(pane, -2, 4, 5);
        mouse(pane, MouseEvent.MOUSE_PRESSED, a[0], a[1]);
        mouse(pane, MouseEvent.MOUSE_MOVED, b[0], b[1]);
        assertEquals(1, session.drawing().size(), "the rubber band is not a fixed point");
        mouse(pane, MouseEvent.MOUSE_PRESSED, b[0], b[1]);
        // Both corners are on ground at 4: the box starts 4 below it and ends 8 above.
        assertEquals(List.of(new Point(6, 0, 3), new Point(-2, 12, 5)), session.drawing());
        mouse(pane, MouseEvent.MOUSE_PRESSED, b[0], b[1] + 8);
        assertTrue(session.heightFixed());
        assertTrue(session.drawing().getLast().y() > session.drawing().getFirst().y());
        session.cancel();
        session.begin(tool, target);
        pane.setMode(ViewMode.PLAN);
        var top = pane.sliceView();
        top.setSize(640, 420);
        var first = top.placementCell(300, 180);
        var last = top.placementCell(180, 200);
        for (var xy : List.of(new int[] {300, 180}, new int[] {180, 200}, new int[] {180, 212}))
          for (int event : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED))
            top.dispatchEvent(
                new MouseEvent(top, event, 0, 0, xy[0], xy[1], 1, false, MouseEvent.BUTTON1));
        long floor = Math.max(-10, Math.min(first.y(), last.y()) - 4);
        long ceiling = Math.min(20, Math.max(first.y(), last.y()) + 8);
        assertEquals(new Point(first.x(), floor, first.z()), session.drawing().getFirst());
        assertEquals(new Point(last.x(), ceiling, last.z()), session.drawing().getLast());
        assertTrue(session.adjustableHeight(), "Top height is edited in the inset, not the plan");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void placingTheHoveredPointInvalidatesItsPreviewEvenAtTheSameCell() throws Exception {
    var replies = new ArrayList<CompletableFuture<Object>>();
    var sessions = new ToolSession[1];
    var panes = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = panes[0] = new View3dPane(new TestScene(), ignored -> {});
      pane.setSize(420, 520);
      pane.useSlices(InspectorViewTest.cells());
      var session =
          sessions[0] =
              overlaySession(
                  List.of(),
                  () -> {
                    var reply = new CompletableFuture<Object>();
                    replies.add(reply);
                    return reply;
                  });
      new ToolLayer(pane, session);
      pane.setMode(ViewMode.PLAN);
      session.begin(
          new ToolClient.ToolInfo(
              "fixture",
              "draw",
              List.of("piece"),
              List.of(),
              List.of(),
              List.of(),
              java.util.Optional.of(new ToolClient.Sequence(2, 4, false, true))),
          Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
      InspectorViewTest.layout(pane);
      var slice = pane.sliceView();
      var bounds = slice.drawingBounds();
      int x = bounds.x + bounds.width / 2, y = bounds.y + bounds.height / 2;
      InspectorViewTest.mouse(slice, MouseEvent.MOUSE_MOVED, x, y);
      assertEquals(1, replies.size());
      assertTrue(session.drawing().isEmpty());
      InspectorViewTest.mouse(slice, MouseEvent.MOUSE_PRESSED, x, y);
      assertEquals(1, session.drawing().size());
      assertEquals(1, replies.size());
      replies.getFirst().complete(Map.of("session", "1", "overlay", List.of(), "text", "Hover"));
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(2, replies.size());
        assertEquals("", sessions[0].sequenceExplanation());
        replies.getLast().complete(Map.of("session", "1", "overlay", List.of(), "text", "Placed"));
      });
      SwingUtilities.invokeAndWait(() -> {
        var session = sessions[0];
        assertEquals("Placed", session.sequenceExplanation());
        var slice = panes[0].sliceView();
        var bounds = slice.drawingBounds();
        int x = bounds.x + bounds.width / 2, y = bounds.y + bounds.height / 2;
        InspectorViewTest.mouse(slice, MouseEvent.MOUSE_MOVED, x + 10, y);
        assertNotNull(session.tentativePoint());
        session.addCell(new Point(4, 7, 0));
        assertNull(session.tentativePoint());
        var afterTyping = paintedSlice(slice);
        InspectorViewTest.mouse(slice, MouseEvent.MOUSE_EXITED, x + 10, y);
        assertArrayEquals(afterTyping, paintedSlice(slice), "Typing must clear the hover segment.");
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        sessions[0].close();
        panes[0].close();
      });
    }
  }

  private static int[] paintedSlice(Component slice) {
    int width = slice.getWidth(), height = slice.getHeight();
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    slice.paint(graphics);
    graphics.dispose();
    return image.getRGB(0, 0, width, height, null, 0, width);
  }

  @Test
  void drawingPromptReservesBottomAndLeavesCanvasAbove() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), ignored -> {});
      pane.setSize(380, 520);
      pane.useSlices(InspectorViewTest.cells());
      try (var session = overlaySession(List.of())) {
        new ToolLayer(pane, session);
        pane.setMode(ViewMode.PLAN);
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Draw area",
                "Area",
                false,
                new ToolClient.Sequence(2, 2, false),
                List.of(),
                (points, done) -> done.accept(null)));
        InspectorViewTest.layout(pane);
        var prompt = findPrompt(pane);
        var slice = pane.sliceView();
        var strip = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), pane);
        assertEquals(prompt.getParent().getHeight(), prompt.getY() + prompt.getHeight());
        var bounds = slice.drawingBounds();
        var point = new java.awt.Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        var before = prompt.getBounds();
        InspectorViewTest.mouse(slice, MouseEvent.MOUSE_MOVED, point.x, point.y);
        assertEquals(before, prompt.getBounds(), "The strip stays anchored at the bottom.");
        var stripPoint = new java.awt.Point(strip.x + strip.width / 2, strip.y + strip.height / 2);
        var localStripPoint = SwingUtilities.convertPoint(pane, stripPoint, slice);
        assertTrue(pane.drawingPromptContains(slice, localStripPoint));
        assertFalse(
            SwingUtilities.getDeepestComponentAt(pane, stripPoint.x, stripPoint.y) == slice,
            "The reserved strip does not forward input to the canvas.");
        assertTrue(session.drawing().isEmpty());
        InspectorViewTest.mouse(slice, MouseEvent.MOUSE_PRESSED, point.x, point.y);
        assertEquals(1, session.drawing().size());
        assertEquals(before, prompt.getBounds(), "Placing a point does not move the strip.");
        session.drawingError(
            "The disabled reason wraps at the narrow preview width and must remain visible.");
        InspectorViewTest.layout(pane);
        var wrappedPrompt =
            SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), slice);
        var wrappedBounds = slice.drawingBounds();
        assertEquals(
            wrappedBounds.y + wrappedBounds.height,
            wrappedPrompt.y,
            "Drawing bounds stop exactly where the fitted prompt starts.");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void pickingShowsAndKeepsTheHeightUnderThePointerInEveryMode() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), ignored -> {});
      pane.setSize(420, 350);
      pane.useSlices(InspectorViewTest.cells());
      try (var session = overlaySession(List.of())) {
        var tool = new ToolLayer(pane, session);
        tool.terrain(() -> List.of(WorldSlicesTest.terrain()));
        var kept = new ArrayList<Long>();
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.SCENE)) {
          pane.setMode(mode);
          var slice = pane.sliceView();
          var target = mode == ViewMode.SCENE ? pane : slice;
          if (mode == ViewMode.PLAN) {
            slice.setLayerY(-58);
            slice.setWorld(
                List.of(
                    new org.assemblyengine.studio.schematic.SchematicView.WorldPatch(
                        7,
                        6,
                        new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
                        new int[] {-61})));
          } else if (mode == ViewMode.ELEVATION) slice.setSectionZ(5);
          else
            pane.moveTo(new Camera(-61.5, 3, 133.5, Math.toRadians(145), Math.toRadians(30), 22));
          session.beginDrawing(
              new ToolSession.HostDraft(
                  "Pick level in view",
                  "Pad level",
                  true,
                  new ToolClient.Sequence(1, 1, false),
                  List.of(),
                  (points, done) -> {
                    kept.add(points.getFirst().y());
                    done.accept(null);
                  }));
          InspectorViewTest.layout(pane);
          var screen = mode == ViewMode.SCENE ? HandleLayerTest.pixel(pane, -61.5, 3, 133.5) : null;
          var at =
              screen == null
                  ? slice.placementPixel(7, -62, mode == ViewMode.PLAN ? 6 : 5)
                  : new double[] {screen[0], screen[1]};
          long expected =
              switch (mode) {
                // A level is the top solid cell; the patch height and the terrain face are the
                // planes above it, at -61 and 3.
                case PLAN -> -62;
                case ELEVATION -> -62;
                default -> 2;
              };
          InspectorViewTest.mouse(target, MouseEvent.MOUSE_MOVED, at[0], at[1]);
          var prompt = findPrompt(pane);
          assertNotNull(prompt);
          String instruction =
              mode == ViewMode.ELEVATION
                  ? "Click the height to set the pad level"
                  : "Click ground, or switch to Side to pick an exact height";
          assertTrue(prompt.getAccessibleContext().getAccessibleName().contains("Set level"));
          assertTrue(
              prompt
                  .getAccessibleContext()
                  .getAccessibleDescription()
                  .contains(instruction + ". Y " + expected));
          if (mode == ViewMode.PLAN) assertTrue(kept.isEmpty());
          for (int id :
              List.of(
                  MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
            InspectorViewTest.mouse(target, id, at[0], at[1]);
          assertEquals(expected, kept.getLast());
          assertNull(session.hostDraft());
        }
        assertEquals(List.of(-62L, -62L, 2L), kept);
      } finally {
        pane.close();
      }
    });
  }

  private static DrawingPrompt findPrompt(java.awt.Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof DrawingPrompt prompt) return prompt;
      if (child instanceof java.awt.Container nested) {
        var found = findPrompt(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  static void beginOverlay(ToolSession session) {
    var tool =
        new ToolClient.ToolInfo(
            "fixture", "overlay", List.of("piece"), List.of(), List.of(), List.of());
    session.begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
  }

  private static BufferedImage expectedOverlay(View3dPane pane, OverlayCase fixture) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    graphics.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
    var matrix = pane.viewProjection();
    for (var value : fixture.overlay()) {
      var mark = Json.object(value);
      graphics.setColor(
          StudioTheme.color(
              switch ((String) mark.get("style")) {
                case "guide" -> "cad-dimension";
                case "proposed" -> "cad-selection";
                case "warning" -> "cad-snap";
                default -> throw new AssertionError(mark);
              }));
      var points =
          "column".equals(mark.get("type"))
              ? List.of(
                  List.of(mark.get("x"), mark.get("fromY"), mark.get("z")),
                  List.of(mark.get("x"), mark.get("toY"), mark.get("z")))
              : Json.array(mark.get("points")).stream().map(Json::array).toList();
      var path = new Path2D.Double();
      int segments = points.size() - 1 + (Boolean.TRUE.equals(mark.get("closed")) ? 1 : 0);
      for (int index = 0; index < segments; index++) {
        var from = projected(pane, matrix, points.get(index));
        var to = projected(pane, matrix, points.get((index + 1) % points.size()));
        path.moveTo(from[0], from[1]);
        path.lineTo(to[0], to[1]);
      }
      graphics.draw(path);
    }
    graphics.dispose();
    return image;
  }

  private static double[] projected(View3dPane pane, float[] matrix, List<Object> point) {
    double x = ((Number) point.get(0)).doubleValue();
    double y = ((Number) point.get(1)).doubleValue();
    double z = ((Number) point.get(2)).doubleValue();
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    return new double[] {
      ((matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w + 1) * pane.getWidth() / 2,
      (1 - (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / w) * pane.getHeight() / 2
    };
  }

  /// Down a cave mouth or into a cutaway the only thing under the pointer is the floor the view
  /// draws under a tile. It is no ground: a drawing started there would start at the bottom of the
  /// world, so the first point falls back to the camera's level as it does over no tile.
  @Test
  void theGroundADrawingStartsOnIsNeverTheFloorUnderATile() {
    var down = new Ray(new double[] {4.5, 20, 4.5}, new double[] {0, -1, 0});
    var ground = square(5, 5, 0);
    var floor = square(5, -100, VertexLayout.FLAG_BACKSTOP);

    assertEquals(new Point(4, 5, 4), ToolLayer.ground(down, null, List.of(ground)));
    assertNull(ToolLayer.ground(down, null, List.of(floor)), "a ray that meets only the floor");
    // With the ground cut away, the floor under it is still not what the ray lands on.
    assertNull(ToolLayer.ground(down, CutRegion.above(3), List.of(ground, floor)));
  }

  /// A tile at the origin whose geometry is at `level`, with one face that looks up, eight blocks
  /// square at `y` blocks, with `flags` in its vertices. The floor under a tile is outside its
  /// bounds, as the mesh builder leaves it.
  private static TileMesh square(int level, int y, int flags) {
    var vertices =
        java.nio.ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{0, 0}, {0, 8}, {8, 8}, {8, 0}};
    for (var corner : corners) {
      vertices
          .putShort((short) (corner[0] * VertexLayout.UNITS))
          .putShort((short) (y * VertexLayout.UNITS))
          .putShort((short) (corner[1] * VertexLayout.UNITS));
      vertices.putInt(0).putShort((short) flags).putInt(-1);
    }
    vertices.flip();
    return new TileMesh("square", 0, vertices, 1, new Bounds(0, 0, level, level));
  }

  private static void mouse(View3dPane pane, int id, int x, int y) {
    pane.dispatchEvent(new MouseEvent(pane, id, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
  }

  private static void key(Focus focus, Component target, int code, int modifiers) {
    focus.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
    focus.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_RELEASED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
  }

  private static final class Focus extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }
}
