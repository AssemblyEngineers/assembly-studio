package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ToolScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void fixtureWorkerHandlesAndConnectingLinesInEveryTheme(Theme theme) throws Exception {
    paintRecordedTool(
        theme, "fixtures/test-extension/recordings", "reshape", "view3d-tool-" + theme.id());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void handlesOnlyBoxCornersInEveryTheme(Theme theme) throws Exception {
    paintRecordedTool(
        theme,
        "fixtures/test-extension/recordings/tool-lifecycle",
        "resize",
        "view3d-tool-handles-only-" + theme.id());
  }

  // Begins a tool from real runtime replies and writes the view with its handles and overlay.
  private static void paintRecordedTool(Theme theme, String directory, String name, String file)
      throws Exception {
    var root = Path.of(System.getProperty("studio.root", ".."));
    var recordings = new RecordedServe(root.resolve(directory));
    var tool =
        new ToolClient(recordings)
            .list().get(5, TimeUnit.SECONDS).stream()
                .filter(info -> info.name().equals(name))
                .findFirst()
                .orElseThrow();
    var pane = new View3dPane[1];
    var session = new ToolSession[1];
    var begun = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(4, 4, 6, Math.toRadians(145), Math.toRadians(30), 16));
      session[0] =
          new ToolSession(
              recordings,
              new ToolSession.Host() {
                @Override
                public String text(String path) {
                  return "recorded design text";
                }

                @Override
                public void apply(WorkspaceEdit edit, Consumer<String> done) {
                  done.accept(null);
                }
              });
      session[0].onChange(() -> {
        if (session[0].session() != null) begun.countDown();
      });
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var before = View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        new ToolLayer(pane[0], session[0]);
        session[0].begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
      });
      assertTrue(begun.await(5, TimeUnit.SECONDS));
      var withTool = View3dPaneTest.paint(pane[0]);
      assertTrue(differing(before, withTool) > 100, "the worker's handles reach the canvas");
      View3dPaneTest.write(withTool, file);
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session[0].close();
        pane[0].close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void engineOverlayExamplesInEveryTheme(Theme theme) throws Exception {
    var fixtures = ToolLayerTest.overlayCases();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(0, 2, 2, Math.toRadians(145), Math.toRadians(30), 24));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      for (var fixture : fixtures) {
        var session = new ToolSession[1];
        SwingUtilities.invokeAndWait(() -> {
          session[0] = ToolLayerTest.overlaySession(fixture.overlay());
          new ToolLayer(pane[0], session[0]);
          ToolLayerTest.beginOverlay(session[0]);
          assertTrue(session[0].session() != null, session[0].message());
        });
        try {
          var image = View3dPaneTest.paint(pane[0]);
          View3dPaneTest.write(image, "view3d-tool-overlay-" + fixture.id() + "-" + theme.id());
        } finally {
          SwingUtilities.invokeAndWait(session[0]::close);
        }
      }
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void sequencePreviewAndRefusalInEveryTheme(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var session = new ToolSession[1];
    var response = new AtomicReference<CompletableFuture<Object>>();
    String explanation = "The two lines pass above one another with three blocks of clearance.";
    response.set(
        CompletableFuture.completedFuture(
            Map.of(
                "session",
                "1",
                "overlay",
                List.of(
                    Map.of(
                        "type", "column", "style", "warning", "x", 4L, "z", 4L, "fromY", 1L, "toY",
                        4L),
                    Map.of(
                        "type",
                        "line",
                        "style",
                        "guide",
                        "points",
                        List.of(List.of(4L, 1L, 0L), List.of(4L, 1L, 8L)))),
                "text",
                explanation)));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(4, 3, 6, Math.toRadians(145), Math.toRadians(30), 20));
      session[0] = ToolLayerTest.overlaySession(List.of(), response::get);
      new ToolLayer(pane[0], session[0]);
      session[0].begin(
          new ToolClient.ToolInfo(
              "fixture",
              "draw",
              List.of("piece"),
              List.of(),
              List.of(),
              List.of(),
              Optional.of(new ToolClient.Sequence(2, 64, false, true))),
          Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
      session[0].addCell(new Point(0, 4, 4));
      session[0].addCell(new Point(8, 4, 4));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(explanation, session[0].sequenceExplanation());
        assertEquals(2, session[0].sequenceMarks().size());
        assertVisiblePreview(pane[0], explanation);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "tool-sequence-preview-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        response.set(
            CompletableFuture.failedFuture(
                ServeError.of(
                    -32602,
                    "Input refused",
                    Map.of("gesture", "sequence", "text", "The lines overlap at this height."))));
        session[0].choosePointHeight(1, 1);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "The lines overlap at this height.\nPrevious preview · " + explanation,
            session[0].sequenceExplanation());
        assertEquals(2, session[0].sequenceMarks().size());
        assertNull(session[0].finishRefusal());
        assertVisiblePreview(pane[0], session[0].sequenceExplanation());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "tool-sequence-refused-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session[0].close();
        pane[0].close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void drawingBeforeSubmittingClosedSequence(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var session = new ToolSession[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(4, 3, 6, Math.toRadians(145), Math.toRadians(30), 20));
      session[0] = ToolLayerTest.overlaySession(List.of());
      new ToolLayer(pane[0], session[0]);
      session[0].begin(
          new ToolClient.ToolInfo(
              "fixture",
              "draw",
              List.of("piece"),
              List.of(),
              List.of(),
              List.of(),
              java.util.Optional.of(new ToolClient.Sequence(3, 64, true))),
          Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var before = View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        var points =
            List.of(
                new org.assemblyengine.studio.serve.Point(0, 4, 2),
                new org.assemblyengine.studio.serve.Point(8, 4, 3),
                new org.assemblyengine.studio.serve.Point(6, 4, 10));
        points.forEach(session[0]::addCell);
      });
      var after = View3dPaneTest.paint(pane[0]);
      assertTrue(differing(before, after) > 100);
      View3dPaneTest.write(after, "tool-drawing-sequence-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session[0].close();
        pane[0].close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void boxPromptAndRubberBandFollowEachCornerAndTheHeightStep(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var session = new ToolSession[1];
    var layer = new ToolLayer[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(5, 4, 6, Math.toRadians(145), Math.toRadians(30), 26));
      session[0] = new ToolSession(boxWorker(), recordedHost());
      layer[0] = new ToolLayer(pane[0], session[0]);
      layer[0].title("Grade area");
      layer[0].siteBounds(new Span(new Point(-32, 2, -32), new Point(32, 9, 32)));
      session[0].begin(
          new ToolClient.ToolInfo(
              "earthworks",
              "grade_area",
              List.of("earthwork"),
              List.of(),
              List.of(),
              List.of(),
              java.util.Optional.of(new ToolClient.Box())),
          Target.of("pad.ae", new WorkspaceEdit.Position(0, 0)));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      for (int state = 0; state < 3; state++) {
        int step = state;
        SwingUtilities.invokeAndWait(() -> {
          var a = HandleLayerTest.pixel(pane[0], 0, 4, 2);
          var b = HandleLayerTest.pixel(pane[0], 6, 4, 8);
          if (step > 0)
            pointer(pane[0], java.awt.event.MouseEvent.MOUSE_PRESSED, step == 1 ? a : b);
          pointer(pane[0], java.awt.event.MouseEvent.MOUSE_MOVED, step == 0 ? a : b);
          layoutAll(pane[0]);
          assertEquals(step, session[0].drawing().size());
        });
        View3dPaneTest.write(
            View3dPaneTest.paint(pane[0]),
            "tool-drawing-box-"
                + List.of("first", "opposite", "height").get(step)
                + "-"
                + theme.id());
        // The elevation beside the pointer names the height, so no second height chip covers it.
        if (step == 2)
          assertFalse(layer[0].pointerMeasurementPainted(), "One height label beside the pointer");
      }
      SwingUtilities.invokeAndWait(() -> {
        session[0].cancel();
        session[0].beginDrawing(
            new ToolSession.HostDraft(
                "Redraw Area 1",
                new ToolClient.Box(),
                List.of(new Point(0, 2, 0), new Point(5, 5, 4)),
                (p, done) -> {
                  throw new AssertionError();
                }));
        session[0].addCell(new Point(4, 2, 6));
        var end = HandleLayerTest.pixel(pane[0], 10, 2, 12);
        pointer(pane[0], MouseEvent.MOUSE_MOVED, end);
        layoutAll(pane[0]);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "shape-redraw-scene-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session[0].close();
        pane[0].close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void cursorMeasurementTypingAndInvalidInputInEveryTheme(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var session = new ToolSession[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].useSlices(
          new SliceSource() {
            public java.util.Optional<Extent> extent() {
              return java.util.Optional.of(new Extent(0, 0, 0, 15, 12, 15));
            }

            public int nearest(Plane plane, int middle) {
              return plane == Plane.LAYER ? 4 : 8;
            }

            public Slice slice(Plane plane, int at, int limit) {
              return new Slice(List.of(), false);
            }

            public void onChange(Runnable listener) {}
          });
      pane[0].setMode(ViewMode.PLAN);
      session[0] = new ToolSession(boxWorker(), recordedHost());
      var layer = new ToolLayer(pane[0], session[0]);
      layer.siteBounds(new Span(new Point(0, 0, 0), new Point(15, 12, 15)));
      session[0].beginDrawing(
          new ToolSession.HostDraft(
              "Add pad", new ToolClient.Box(), List.of(), (points, done) -> done.accept(null)));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        pick(pane[0], 2, 2, true);
        assertEquals(1, session[0].drawing().size());
        pick(pane[0], 8, 8, false);
        layoutAll(pane[0]);
        assertEquals(1, session[0].drawing().size());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "tool-measurement-width-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        var field = prompt(pane[0]).measurementField();
        field.input().setText("12");
        layoutAll(pane[0]);
        assertEquals("12", field.input().getText());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "tool-measurement-typing-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        var field = prompt(pane[0]).measurementField();
        field.input().setText("0");
        field
            .input()
            .getActionMap()
            .get("measurement.accept")
            .actionPerformed(
                new java.awt.event.ActionEvent(
                    field.input(), java.awt.event.ActionEvent.ACTION_PERFORMED, "accept"));
        layoutAll(pane[0]);
        assertEquals("Width must be at least 1 block.", field.invalidMessage());
        assertEquals("0", field.input().getText());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "tool-measurement-invalid-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session[0].close();
        pane[0].close();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void appendPromptCountsExistingPoints(Theme theme) throws Exception {
    for (int width : List.of(420, 1280)) {
      var pane = new View3dPane[1];
      var session = new ToolSession[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        pane[0] = new View3dPane(new TestScene(), ignored -> {});
        pane[0].setSize(width, width == 420 ? 280 : 720);
        pane[0].useSlices(
            new SliceSource() {
              public java.util.Optional<Extent> extent() {
                return java.util.Optional.of(new Extent(0, 0, 0, 15, 0, 15));
              }

              public int nearest(Plane plane, int middle) {
                return plane == Plane.LAYER ? 0 : 8;
              }

              public Slice slice(Plane plane, int at, int limit) {
                return new Slice(List.of(), false);
              }

              public void onChange(Runnable listener) {}
            });
        pane[0].setMode(ViewMode.PLAN);
        session[0] = new ToolSession(boxWorker(), recordedHost());
        var layer = new ToolLayer(pane[0], session[0]);
        session[0].beginDrawing(
            new ToolSession.HostDraft(
                "Add point (Points)",
                "Click to append to the point list.",
                false,
                new ToolClient.Sequence(1, 4096, false),
                List.of(new Point(2, 0, 2), new Point(4, 0, 5), new Point(7, 0, 8)),
                (points, done) -> {
                  throw new AssertionError("Drafting must not write");
                },
                null,
                "Update Points"));
        layer.appendPoints(false);
      });
      try {
        SwingUtilities.invokeAndWait(() -> assertStripReservesCanvas(pane[0]));
        for (int placed = 0; placed <= 2; placed++) {
          int stage = placed;
          SwingUtilities.invokeAndWait(() -> {
            var view = pane[0];
            if (stage == 1) pick(view, 8, 5, true);
            if (stage == 2) pick(view, 11, 6, true);
            pick(view, stage == 0 ? 8 : 11, stage == 0 ? 5 : 6, false);
            layoutAll(view);
            var prompt = prompt(view);
            var title = stage == 0 ? "Add point after 7, 0, 8" : "Add point (Points)";
            var point = "Point " + (4 + stage);
            assertEquals(stage, session[0].drawing().size());
            assertVisibleLabel(prompt, title);
            assertVisibleLabel(prompt, point);
            assertEquals(point + " · " + title, prompt.getAccessibleContext().getAccessibleName());
            assertFalse(view.readoutText().contains("Only loaded ground can be picked"));
            assertButtons(prompt, "Update Points", stage != 0, stage != 0);
          });
          View3dPaneTest.write(
              View3dPaneTest.paint(pane[0]),
              "shape-strip-" + width + "-append-point-" + (4 + stage) + "-" + theme.id());
        }
      } finally {
        SwingUtilities.invokeAndWait(() -> {
          session[0].close();
          pane[0].close();
        });
      }
    }
  }

  private static void assertStripReservesCanvas(View3dPane view) {
    layoutAll(view);
    var prompt = prompt(view);
    var parent = prompt.getParent();
    var strip = SwingUtilities.convertRectangle(parent, prompt.getBounds(), view);
    assertEquals(parent.getHeight(), prompt.getY() + prompt.getHeight());
    assertEquals(parent.getWidth(), prompt.getWidth());
    var slice = view.sliceView();
    var at = new java.awt.Point(strip.x + strip.width / 2, strip.y + strip.height / 2);
    var local = SwingUtilities.convertPoint(view, at, slice);
    assertTrue(view.drawingPromptContains(slice, local), "The strip reserves its full footprint.");
    assertFalse(
        SwingUtilities.getDeepestComponentAt(view, at.x, at.y) == slice,
        "The reserved strip does not forward input to the canvas.");
  }

  private static java.awt.Point canvasApproach(View3dPane view, int x, java.awt.Rectangle bounds) {
    int offset = StudioTheme.px("space-8");
    for (int y : new int[] {bounds.y - offset, bounds.y + bounds.height + offset}) {
      if (SwingUtilities.getDeepestComponentAt(view, x, y) == view.sliceView())
        return new java.awt.Point(x, y);
    }
    throw new AssertionError("No approach from the canvas at x " + x);
  }

  private static void sweep(
      View3dPane view,
      org.assemblyengine.studio.tools.DrawingPrompt prompt,
      java.awt.Point from,
      java.awt.Point to) {
    java.awt.Component last = null;
    int step = Integer.signum(to.y - from.y);
    for (int y = from.y; ; y += step) {
      var at = new java.awt.Point(from.x, y);
      var target = SwingUtilities.getDeepestComponentAt(view, at.x, at.y);
      if (target != last) {
        if (last != null) mouse(view, last, at, MouseEvent.MOUSE_EXITED);
        mouse(view, target, at, MouseEvent.MOUSE_ENTERED);
        last = target;
      }
      mouse(view, target, at, MouseEvent.MOUSE_MOVED);
      if (y == to.y) return;
    }
  }

  private static void mouse(
      View3dPane view, java.awt.Component target, java.awt.Point at, int event) {
    var local = SwingUtilities.convertPoint(view, at, target);
    boolean button =
        event == MouseEvent.MOUSE_PRESSED
            || event == MouseEvent.MOUSE_RELEASED
            || event == MouseEvent.MOUSE_CLICKED;
    target.dispatchEvent(
        new MouseEvent(
            target,
            event,
            0,
            event == MouseEvent.MOUSE_PRESSED ? java.awt.event.InputEvent.BUTTON1_DOWN_MASK : 0,
            local.x,
            local.y,
            button ? 1 : 0,
            false,
            button ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON));
  }

  private static void approachAndClick(View3dPane view, String label) {
    layoutAll(view);
    var prompt = prompt(view);
    var bounds = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), view);
    var button = button(prompt, label);
    var at =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, view);
    sweep(view, prompt, canvasApproach(view, at.x, bounds), at);
    assertEquals(
        bounds,
        SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), view),
        "Approaching a control must not move the prompt");
    assertEquals(button, SwingUtilities.getDeepestComponentAt(view, at.x, at.y));
    var resting = prompt.getBounds();
    mouse(view, button, at, MouseEvent.MOUSE_PRESSED);
    assertEquals(resting, prompt.getBounds(), "The press must still reach the same prompt");
    mouse(view, button, at, MouseEvent.MOUSE_RELEASED);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void bottomDrawingStripShowsEveryStepAndAvoidsTheInset(Theme theme) throws Exception {
    for (int width : List.of(380, 700, 1540)) {
      var strip = new DrawingStrip[1];
      SwingUtilities.invokeAndWait(() -> strip[0] = DrawingStrip.open(theme, width));
      try {
        paintDrawingSteps(strip[0], theme);
        paintOtherDrawingModes(strip[0], theme);
      } finally {
        SwingUtilities.invokeAndWait(strip[0]::close);
      }
    }
  }

  private enum StripStep {
    FIRST("first", "First corner", 0),
    OPPOSITE("opposite", "Opposite corner", 1),
    HEIGHT("height", "Change height", 2),
    ADJUSTED("adjusted", "Change height", 2);

    final String image;
    final String instruction;
    final int corners;

    StripStep(String image, String instruction, int corners) {
      this.image = image;
      this.instruction = instruction;
      this.corners = corners;
    }

    void advance(DrawingStrip strip) {
      var view = strip.view();
      switch (this) {
        case FIRST -> pick(view, 2, 2, false);
        case OPPOSITE -> {
          pick(view, 2, 2, true);
          pick(view, 8, 8, false);
        }
        case HEIGHT -> pick(view, 8, 8, true);
        case ADJUSTED -> strip.session().nudgeBoxEdge(false, 1);
      }
    }
  }

  private record DrawingStrip(View3dPane view, ToolSession session, ToolLayer layer) {
    static DrawingStrip open(Theme theme, int width) {
      StudioTheme.install(theme);
      var world = new TestScene();
      var view = new View3dPane(world, ignored -> {});
      view.setSize(width, width < 1540 ? 280 : 780);
      view.useSlices(padSlices());
      view.setMode(ViewMode.PLAN);
      var session = new ToolSession(boxWorker(), recordedHost());
      var layer = new ToolLayer(view, session);
      layer.terrain(world::meshes);
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add pad",
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {
                throw new AssertionError("Screenshot must not print");
              }));
      layoutAll(view);
      var resting = prompt(view);
      assertEquals(
          resting.getParent().getHeight(),
          resting.getY() + resting.getHeight(),
          "The strip rests at the bottom edge.");
      return new DrawingStrip(view, session, layer);
    }

    void close() {
      session.close();
      view.close();
    }
  }

  private static SliceSource padSlices() {
    return new SliceSource() {
      public Optional<Extent> extent() {
        return Optional.of(new Extent(0, 0, 0, 15, 12, 15));
      }

      public int nearest(Plane plane, int middle) {
        return plane == Plane.LAYER ? 4 : 8;
      }

      public Slice slice(Plane plane, int at, int limit) {
        if (plane == Plane.SECTION && at == 8) {
          return new Slice(List.of(stoneRun(0, 8, 16, "path"), stoneRun(12, 8, 1, "post")), false);
        }
        if (plane == Plane.LAYER && at == 4) {
          return new Slice(List.of(stoneRun(4, 0, 16, "path"), stoneRun(4, 15, 16, "path")), false);
        }
        return new Slice(List.of(), false);
      }

      public void onChange(Runnable listener) {}
    };
  }

  private static CellRun stoneRun(int y, int z, int count, String element) {
    return new CellRun(0, y, z, count, CellRun.Kind.WRITE, List.of(element), "minecraft:stone");
  }

  private static void paintDrawingSteps(DrawingStrip strip, Theme theme) throws Exception {
    var view = strip.view();
    for (var step : StripStep.values()) {
      SwingUtilities.invokeAndWait(() -> {
        step.advance(strip);
        assertEquals(step.corners, strip.session().drawing().size());
        layoutAll(view);
        assertStripStep(view, step);
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(view),
          "shape-strip-" + view.getWidth() + "-" + step.image + "-" + theme.id());
    }
  }

  private static void assertStripStep(View3dPane view, StripStep step) {
    var prompt = prompt(view);
    assertBottomAnchored(prompt);
    assertStripReservesCanvas(view);
    String caption = "Step " + (step.corners + 1) + " of 3";
    assertVisibleLabel(prompt, caption);
    assertVisibleLabel(prompt, step.instruction);
    var accessible = prompt.getAccessibleContext();
    assertTrue(accessible.getAccessibleName().startsWith(caption + " · " + step.instruction));
    assertButtons(prompt, "Add pad", step.corners == 2, step.corners != 0);
    if (step.corners != 2) return;

    assertFalse(accessible.getAccessibleDescription().contains("Viewing layer"));
    var slice = view.sliceView();
    assertEquals(4, slice.layerY());
    assertTrue(slice.getHeight() >= view.getHeight() / 2, "The plan remains visible");
    assertHeightControls(prompt, view.getWidth());
    assertHeightInset(view, prompt, step == StripStep.ADJUSTED ? 13 : 12);
    var finish = button(prompt, "Add pad");
    assertTrue(finish.getToolTipText().contains("Writes to this design file."));
    assertTrue(
        finish
            .getAccessibleContext()
            .getAccessibleDescription()
            .contains("Writes to this design file."));
  }

  private static void assertBottomAnchored(DrawingPrompt prompt) {
    assertEquals(prompt.getParent().getWidth(), prompt.getWidth());
    assertTrue(
        prompt.getY() >= 0 && prompt.getY() + prompt.getHeight() <= prompt.getParent().getHeight(),
        "The strip stays inside the view.");
    int bottomY = prompt.getParent().getHeight() - prompt.getHeight();
    assertEquals(bottomY, prompt.getY(), "The strip stays anchored at the bottom.");
    assertTrue(prompt.getHeight() >= prompt.fit(prompt.getWidth()).height);
  }

  private static void assertHeightControls(DrawingPrompt prompt, int width) {
    assertTrue(prompt.measurementField().isVisible());
    assertVisibleLabel(prompt, "Step 3 of 3");
    if (width >= 700)
      assertSame(
          button(prompt, "Back").getParent().getParent(),
          prompt.measurementField().getParent().getParent(),
          "The measurement field shares the action row where there is room");
    assertEquals(
        StudioTheme.px("inspector-label-max-width") - StudioTheme.px("space-24"),
        prompt.measurementField().getParent().getPreferredSize().width);
    var title =
        descendants(prompt).stream()
            .filter(JTextArea.class::isInstance)
            .map(JTextArea.class::cast)
            .filter(area -> "drawingStepTitle".equals(area.getName()))
            .findFirst()
            .orElseThrow();
    var caption = visibleLabel(prompt, "Step 3 of 3");
    var captionLocation =
        SwingUtilities.convertPoint(caption.getParent(), caption.getLocation(), prompt);
    var titleLocation = SwingUtilities.convertPoint(title.getParent(), title.getLocation(), prompt);
    assertTrue(captionLocation.x <= StudioTheme.px("space-12"));
    assertEquals(captionLocation.x, titleLocation.x);
    assertTrue(captionLocation.y < titleLocation.y);
    var titleBlock = title.getParent().getParent();
    var titleBounds =
        SwingUtilities.convertRectangle(titleBlock.getParent(), titleBlock.getBounds(), prompt);
    var fieldControl = prompt.measurementField().getParent();
    var fieldBounds =
        SwingUtilities.convertRectangle(fieldControl.getParent(), fieldControl.getBounds(), prompt);
    if (width >= 700)
      assertTrue(
          titleBounds.y < fieldBounds.y + fieldBounds.height
              && fieldBounds.y < titleBounds.y + titleBounds.height,
          "The field sits beside the title block when the strip has room.");
    else if (width == 380)
      assertTrue(
          fieldBounds.y >= titleBounds.y + titleBounds.height,
          "The field moves to the controls row at the default preview width.");
    // The field's own keys are on the field; the strip shows only the keys beside its buttons.
    var input = prompt.measurementField().input();
    assertTrue(input.getToolTipText().contains("Enter accepts"));
    assertTrue(input.getAccessibleContext().getAccessibleDescription().contains("Enter accepts"));
    var escape =
        descendants(prompt).stream()
            .filter(JLabel.class::isInstance)
            .filter(label -> "drawingCancelKey".equals(label.getName()))
            .findFirst()
            .orElseThrow();
    var cancel = button(prompt, "Cancel");
    assertTrue(escape.isVisible());
    assertTrue(escape.getX() >= cancel.getX() + cancel.getWidth(), "Esc follows Cancel");
    assertTrue(escape.getY() < cancel.getY() + cancel.getHeight(), "on Cancel's row");
  }

  private static void assertHeightInset(View3dPane view, DrawingPrompt prompt, int topY) {
    var promptBounds =
        SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), view);
    var inset =
        Arrays.stream(prompt.getParent().getComponents())
            .filter(DrawingMeasurements.HeightInset.class::isInstance)
            .map(DrawingMeasurements.HeightInset.class::cast)
            .findFirst()
            .orElseThrow();
    assertTrue(inset.isVisible());
    assertTrue(inset.getWidth() <= view.getWidth() / 3);
    var insetAt =
        SwingUtilities.convertPoint(inset, inset.getWidth() / 2, inset.getHeight() / 2, view);
    assertEquals(inset, SwingUtilities.getDeepestComponentAt(view, insetAt.x, insetAt.y));
    assertFalse(promptBounds.contains(insetAt));
    var insetFacts = inset.getAccessibleContext().getAccessibleDescription();
    assertTrue(insetFacts.contains("Box top Y " + topY));
    assertTrue(insetFacts.contains("Box bottom Y 0"));
    assertTrue(inset.getToolTipText().contains("hold Shift for the bottom"));
  }

  private static void paintOtherDrawingModes(DrawingStrip strip, Theme theme) throws Exception {
    var view = strip.view();
    int width = view.getWidth();
    SwingUtilities.invokeAndWait(() -> {
      view.setMode(ViewMode.ELEVATION);
      layoutAll(view);
      var slice = view.sliceView();
      var b = slice.placementPixel(8, 8, 8);
      pointer(slice, MouseEvent.MOUSE_MOVED, new int[] {(int) b[0], (int) b[1]});
    });
    View3dPaneTest.write(
        View3dPaneTest.paint(view), "shape-side-" + width + "-height-" + theme.id());
    if (width >= 1540) {
      paintTopRedraw(view, strip.session(), theme);
      paintTopPad(view, strip.session(), theme);
    }
    if (width == 700) {
      SwingUtilities.invokeAndWait(() -> {
        view.setMode(ViewMode.PLAN);
        layoutAll(view);
      });
      paintGroundPad(view, strip.session(), strip.layer(), theme);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void disabledDrawingReasonWrapsAtPreviewWidths(Theme theme) throws Exception {
    for (int width : List.of(380, 700)) {
      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var session = new ToolSession(boxWorker(), recordedHost());
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Add pad",
                new ToolClient.Box(),
                List.of(),
                (points, done) -> {
                  throw new AssertionError();
                }));
        var prompt = new org.assemblyengine.studio.tools.DrawingPrompt();
        String reason =
            "The pad level cannot be saved because its reachable range changed after the"
                + " corners were selected. Choose a level that remains reachable before"
                + " finishing.";
        prompt.commands(id -> "tools.commit".equals(id) ? reason : null, ignored -> {});
        prompt.measurement(
            new org.assemblyengine.studio.tools.MeasurementModel.State(
                true,
                org.assemblyengine.studio.tools.MeasurementModel.Dimension.HEIGHT,
                "Height",
                1,
                null,
                null),
            false);
        prompt.update(session, false, false);
        var size = prompt.fit(width);
        prompt.setSize(width, size.height);
        layoutAll(prompt);
        var wrapped =
            descendants(prompt).stream()
                .filter(JTextArea.class::isInstance)
                .map(JTextArea.class::cast)
                .filter(area -> reason.equals(area.getToolTipText()))
                .findFirst()
                .orElseThrow();
        assertEquals(reason, wrapped.getText());
        assertTrue(wrapped.getLineWrap());
        assertTrue(
            wrapped.getPreferredSize().height
                > wrapped.getFontMetrics(wrapped.getFont()).getHeight());
        image[0] = paintComponent(prompt);
        session.close();
      });
      View3dPaneTest.write(image[0], "drawing-prompt-reason-" + width + "-" + theme.id());
    }
  }

  private static void paintTopRedraw(View3dPane pane, ToolSession session, Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      session.cancel();
      pane.setMode(ViewMode.PLAN);
      // Top comes back as the builder left it, panned clear of the prompts. Fit is theirs.
      pane.zoomFit();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Redraw (Area 1)",
              "",
              false,
              new ToolClient.Box(),
              List.of(new Point(3, 1, 2), new Point(10, 7, 12)),
              (points, done) -> {
                assertEquals(List.of(new Point(2, 1, 2), new Point(8, 7, 8)), points);
                done.accept(null);
              },
              (footprint, replacement, done) -> {
                throw new AssertionError();
              },
              "Update Area 1"));
    });
    for (int state = 0; state < 5; state++) {
      int stage = state;
      SwingUtilities.invokeAndWait(() -> {
        layoutAll(pane);
        if (stage == 1 || stage == 2) pick(pane, stage == 1 ? 2 : 8, stage == 1 ? 2 : 8, true);
        if (stage == 3) click(prompt(pane), "Update Area 1");
        if (stage == 4) click(prompt(pane), "Change height");
        if (stage < 2) pick(pane, stage == 0 ? 2 : 8, stage == 0 ? 2 : 8, false);
        layoutAll(pane);
        if (stage < 3) assertButtons(prompt(pane), "Update Area 1", stage == 2, stage != 0);
        if (stage == 4) assertButtons(prompt(pane), "Update Area 1", true, true);
        var accessible = prompt(pane).getAccessibleContext();
        assertTrue(
            accessible
                .getAccessibleName()
                .startsWith(
                    List.of(
                            "Step 1 of 2 · First corner",
                            "Step 2 of 2 · Opposite corner",
                            "Step 2 of 2 · Opposite corner",
                            "Footprint redrawn",
                            "Change height (Area 1)")
                        .get(stage)));
        if (stage < 4)
          assertTrue(
              accessible.getAccessibleDescription().contains("Box bottom Y 1 · Box top Y 7 kept"));
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(pane),
          "shape-top-"
              + pane.getWidth()
              + "-redraw-"
              + List.of("first", "opposite", "ready", "kept", "height").get(stage)
              + "-"
              + theme.id());
    }
  }

  private static void paintTopPad(View3dPane pane, ToolSession session, Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      session.cancel();
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add pad",
              "",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, level, done) -> {
                throw new AssertionError("A pad must not be printed while choosing its level");
              },
              null,
              "Add pad",
              new ToolSession.Footprint(
                  new ToolSession.FootprintLevel(
                      "Pad level", MemberType.INTEGER, new MemberValue.IntegerValue(8)),
                  null)));
    });
    for (int state = 0; state < 4; state++) {
      int stage = state;
      SwingUtilities.invokeAndWait(() -> {
        layoutAll(pane);
        if (stage == 1) pick(pane, 2, 2, true);
        if (stage == 2) pick(pane, 7, 7, true);
        if (stage == 3) pick(pane, 6, 0, true);
        layoutAll(pane);
        String label =
            switch (stage) {
              case 3 -> "Add pad at level 4";
              case 2 -> "Add pad at level 8 (default)";
              default -> "Add pad";
            };
        assertButtons(prompt(pane), label, stage >= 2, stage != 0);
        if (stage >= 2) {
          String title = "Step 3 of 3 · Pick pad level";
          String owner = stage == 2 ? "Add pad · default 8" : "Add pad";
          assertVisibleLabel(prompt(pane), "Step 3 of 3");
          assertVisibleLabel(prompt(pane), "Pick pad level");
          assertEquals(
              title + " · " + owner, prompt(pane).getAccessibleContext().getAccessibleName());
          assertEquals(stage == 2 ? 8 : 4, session.footprintY());
          var finish = button(prompt(pane), label);
          if (finish == null && label.contains(" at level "))
            finish = button(prompt(pane), label.substring(0, label.indexOf(" at level ")));
          assertTrue(finish != null);
          assertTrue(finish.getToolTipText().startsWith(label + " (Enter)"));
          int labelWidth = finish.getFontMetrics(finish.getFont()).stringWidth(finish.getText());
          assertTrue(
              finish.getWidth() >= labelWidth,
              "Clipped finish label at width "
                  + pane.getWidth()
                  + " (button "
                  + finish.getWidth()
                  + ", label "
                  + labelWidth
                  + ").");
        }
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(pane),
          "shape-top-"
              + pane.getWidth()
              + "-pad-"
              + List.of("first", "opposite", "level", "picked").get(stage)
              + "-"
              + theme.id());
    }
  }

  private static void paintGroundPad(
      View3dPane pane, ToolSession session, ToolLayer layer, Theme theme) throws Exception {
    var written = new ArrayList<MemberValue>();
    var draft = groundPadDraft(written);
    var meshes = new AtomicReference<List<TileMesh>>(List.of());
    SwingUtilities.invokeAndWait(() -> {
      session.cancel();
      pane.sliceView().setWorldShown(false);
      layer.terrain(meshes::get);
      assertUnloadedGround(pane, session, draft);
    });
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pad-no-ground-" + theme.id());
    SwingUtilities.invokeAndWait(() -> {
      pane.sliceView().setWorldShown(true);
      pane.setMode(ViewMode.ELEVATION);
      layoutAll(pane);
      assertVisibleInstruction(prompt(pane), "Click the height to set the pad level");
      assertFalse(button(prompt(pane), "Add pad").getToolTipText().contains("switch to Side"));
    });
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pad-no-ground-side-" + theme.id());
    SwingUtilities.invokeAndWait(() -> {
      pane.setMode(ViewMode.PLAN);
      meshes.set(List.of(groundUnderPadCentre()));
      layer.terrainChanged();
      layoutAll(pane);
      assertVisibleInstruction(prompt(pane), GROUND_INSTRUCTION);
      assertButtons(prompt(pane), "Add pad at level 2 (ground)", true, true);
    });
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pad-ground-" + theme.id());
    SwingUtilities.invokeAndWait(() -> assertGroundPadActions(pane, session, draft, written));
    SwingUtilities.invokeAndWait(() -> assertExplicitPadLevel(pane, session, draft));
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pad-ground-picked-" + theme.id());
    SwingUtilities.invokeAndWait(session::cancel);
    paintLevelRepair(pane, session, theme);
  }

  private static final String GROUND_INSTRUCTION =
      "Click ground to set the pad level, or switch to Side for an exact height";

  private static ToolSession.HostDraft groundPadDraft(List<MemberValue> written) {
    return new ToolSession.HostDraft(
        "Add pad",
        "",
        false,
        new ToolClient.Box(),
        List.of(),
        (points, level, done) -> {
          written.add(level);
          done.accept(null);
        },
        null,
        "Add pad",
        new ToolSession.Footprint(
            new ToolSession.FootprintLevel("Pad level", MemberType.INTEGER, null), null));
  }

  private static TileMesh groundUnderPadCentre() {
    var fixture = WorldSlicesTest.terrain();
    // The fixture's top face sits at local X 2, Z 5. Translate it so it sits under the centre
    // between the corners.
    return new TileMesh(
        "pad ground", 0, fixture.vertices(), fixture.quadCount(), new Bounds(2, -1, 1, 3));
  }

  private static void assertUnloadedGround(
      View3dPane pane, ToolSession session, ToolSession.HostDraft draft) {
    session.beginDrawing(draft);
    pick(pane, 1, 1, true);
    assertPromptReservesCanvas(pane);
    pick(pane, 7, 7, true);
    layoutAll(pane);
    var finish = button(prompt(pane), "Add pad");
    BlockedButtons.assertInert(finish);
    assertTrue(finish.getToolTipText().contains("No ground is loaded"));
    assertVisibleInstruction(prompt(pane), GROUND_INSTRUCTION);
    pick(pane, 7, 7, false);
    var top = pane.sliceView();
    var pixel = top.placementPixel(7, top.layerY(), 7);
    assertNull(top.levelCell((int) pixel[0], (int) pixel[1], null), "The cut layer is not ground");
    pick(pane, 7, 7, true);
    assertNull(session.levelPick());
    assertEquals("Only loaded ground can be picked.", session.drawingError());
  }

  private static void assertGroundPadActions(
      View3dPane pane,
      ToolSession session,
      ToolSession.HostDraft draft,
      List<MemberValue> written) {
    approachAndClick(pane, "Back");
    assertEquals(1, session.drawing().size());
    assertTrue(written.isEmpty());
    approachAndClick(pane, "Cancel");
    assertFalse(prompt(pane).isVisible());
    assertTrue(written.isEmpty());

    session.beginDrawing(draft);
    pick(pane, 1, 1, true);
    pick(pane, 7, 7, true);
    approachAndClick(pane, "Add pad at level 2 (ground)");
    assertEquals(List.of(new MemberValue.IntegerValue(2)), written);
    assertFalse(prompt(pane).isVisible());
  }

  private static void assertExplicitPadLevel(
      View3dPane pane, ToolSession session, ToolSession.HostDraft draft) {
    // An explicit choice stays explicit, including when it is the same as the default ground.
    session.beginDrawing(draft);
    pick(pane, 1, 1, true);
    pick(pane, 7, 7, true);
    session.addCell(new Point(4, 1, 4));
    layoutAll(pane);
    assertButtons(prompt(pane), "Add pad at level 1", true, true);
    session.addCell(new Point(4, 2, 4));
    layoutAll(pane);
    assertButtons(prompt(pane), "Add pad at level 2", true, true);
  }

  private static void paintLevelRepair(View3dPane pane, ToolSession session, Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Pick pad level",
              "Pad level",
              true,
              new ToolClient.Sequence(1, 1, false),
              List.of(),
              (points, done) -> {
                throw new AssertionError("Mode changes must not write");
              }));
      layoutAll(pane);
      assertVisibleInstruction(
          prompt(pane), "Click ground, or switch to Side to pick an exact height");
    });
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pick-level-top-" + theme.id());
    SwingUtilities.invokeAndWait(() -> {
      pane.setMode(ViewMode.ELEVATION);
      layoutAll(pane);
      assertVisibleInstruction(prompt(pane), "Click the height to set the pad level");
    });
    View3dPaneTest.write(View3dPaneTest.paint(pane), "prompt-pick-level-side-" + theme.id());
  }

  private static void assertPromptReservesCanvas(View3dPane pane) {
    layoutAll(pane);
    var prompt = prompt(pane);
    var slice = pane.sliceView();
    var strip = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), pane);
    assertEquals(prompt.getParent().getHeight(), prompt.getY() + prompt.getHeight());
    var at = new java.awt.Point(strip.x + strip.width / 2, strip.y + strip.height / 2);
    var local = SwingUtilities.convertPoint(pane, at, slice);
    assertTrue(pane.drawingPromptContains(slice, local), "The strip reserves its full footprint.");
    assertFalse(
        SwingUtilities.getDeepestComponentAt(pane, at.x, at.y) == slice,
        "The reserved strip does not forward input to the canvas.");
  }

  private static void assertVisiblePreview(View3dPane pane, String explanation) {
    View3dPaneTest.layoutAfresh(pane);
    var strip = prompt(pane);
    var text = visibleInstruction(strip, explanation, true);
    assertTrue(text != null, "The explanation must be visible in the drawing prompt.");
    assertTrue(text.getWidth() > 0);
    assertTrue(text.getHeight() >= text.getPreferredSize().height, "The explanation is clipped.");
    assertEquals(text.getHeight(), text.getVisibleRect().height);
    assertTrue(visibleInstruction(strip, "1 Y 7", true) != null, "Missing height hint.");
  }

  private static void assertVisibleInstruction(java.awt.Container container, String instruction) {
    var text = visibleInstruction(container, instruction, false);
    assertTrue(text != null, "Missing instruction: " + instruction);
    assertTrue(text.getWidth() > 0);
    assertTrue(text.getHeight() >= text.getPreferredSize().height, "Instruction is clipped");
  }

  private static javax.swing.JTextArea visibleInstruction(
      java.awt.Container container, String instruction, boolean partial) {
    for (var child : container.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof javax.swing.JTextArea text
          && (partial ? text.getText().contains(instruction) : text.getText().equals(instruction)))
        return text;
      if (child instanceof java.awt.Container panel) {
        var text = visibleInstruction(panel, instruction, partial);
        if (text != null) return text;
      }
    }
    return null;
  }

  private static void assertVisibleLabel(java.awt.Container root, String text) {
    var label = visibleLabel(root, text);
    assertTrue(label != null, "Missing label: " + text);
    if (label instanceof javax.swing.JTextArea area) {
      assertEquals(text, area.getText());
      assertTrue(
          area.getHeight() >= area.getPreferredSize().height,
          "Clipped label at width " + root.getWidth() + ": " + text);
    } else
      assertTrue(
          label.getWidth() >= label.getFontMetrics(label.getFont()).stringWidth(text),
          "Clipped label at width " + root.getWidth() + ": " + text);
  }

  private static javax.swing.JComponent visibleLabel(java.awt.Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && label.getText().equals(text)) return label;
      if (child instanceof javax.swing.JTextArea area && area.getText().equals(text)) return area;
      if (child instanceof java.awt.Container group) {
        var label = visibleLabel(group, text);
        if (label != null) return label;
      }
    }
    return null;
  }

  private static void assertButtons(
      java.awt.Container prompt, String label, boolean canFinish, boolean canBack) {
    var finish = button(prompt, label);
    if (finish == null && label.contains(" at level "))
      finish = button(prompt, label.substring(0, label.indexOf(" at level ")));
    var back = button(prompt, "Back");
    var cancel = button(prompt, "Cancel");
    assertTrue(finish != null, "Missing finish button: " + label);
    for (var component : List.of(finish, back, cancel)) {
      var at =
          SwingUtilities.convertPoint(
              component, component.getWidth() / 2, component.getHeight() / 2, prompt);
      assertEquals(component, SwingUtilities.getDeepestComponentAt(prompt, at.x, at.y));
    }
    assertEquals(canFinish, Buttons.acts(finish));
    assertEquals(canBack, Buttons.acts(back));
    assertTrue(Buttons.acts(cancel));
  }

  private static void click(java.awt.Container prompt, String label) {
    var button = button(prompt, label);
    var at =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, prompt);
    var target = SwingUtilities.getDeepestComponentAt(prompt, at.x, at.y);
    assertEquals(button, target);
    for (int event :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      target.dispatchEvent(
          new MouseEvent(
              target,
              event,
              0,
              0,
              button.getWidth() / 2,
              button.getHeight() / 2,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  private static JButton button(java.awt.Container parent, String label) {
    for (var child : parent.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JButton button && button.getText().equals(label)) return button;
      if (child instanceof java.awt.Container container) {
        var button = button(container, label);
        if (button != null) return button;
      }
    }
    return null;
  }

  private static List<java.awt.Component> descendants(java.awt.Container parent) {
    var result = new java.util.ArrayList<java.awt.Component>();
    for (var child : parent.getComponents()) {
      result.add(child);
      if (child instanceof java.awt.Container nested) result.addAll(descendants(nested));
    }
    return result;
  }

  private static void pick(View3dPane pane, int x, int z, boolean click) {
    layoutAll(pane);
    var layer = pane.sliceView();
    var pixel = layer.placementPixel(x, layer.layerY(), z);
    var at = SwingUtilities.convertPoint(layer, (int) pixel[0], (int) pixel[1], pane);
    var target = SwingUtilities.getDeepestComponentAt(pane, at.x, at.y);
    if (target != layer || !layer.drawingBounds().contains(pixel[0], pixel[1])) {
      // Move the requested cell to the nearest row that is actually reached by the slice.
      var drawing = layer.drawingBounds();
      int targetX =
          Math.clamp((int) Math.round(pixel[0]), drawing.x, drawing.x + drawing.width - 1);
      int centerY = (int) drawing.getCenterY();
      int clearY = -1;
      for (int offset = 0; offset < drawing.height && clearY < 0; offset++) {
        int above = centerY - offset, below = centerY + offset;
        if (above >= drawing.y) {
          var point = SwingUtilities.convertPoint(layer, targetX, above, pane);
          if (SwingUtilities.getDeepestComponentAt(pane, point.x, point.y) == layer) clearY = above;
        }
        if (clearY < 0 && below < drawing.y + drawing.height) {
          var point = SwingUtilities.convertPoint(layer, targetX, below, pane);
          if (SwingUtilities.getDeepestComponentAt(pane, point.x, point.y) == layer) clearY = below;
        }
      }
      if (clearY < 0)
        throw new AssertionError(
            "The slice has no drawable row in "
                + pane.getWidth()
                + "x"
                + pane.getHeight()
                + " with a "
                + prompt(pane).getHeight()
                + " pixel strip.");
      layer.panBy(0, clearY - pixel[1]);
      pixel = layer.placementPixel(x, layer.layerY(), z);
      at = SwingUtilities.convertPoint(layer, (int) pixel[0], (int) pixel[1], pane);
      target = SwingUtilities.getDeepestComponentAt(pane, at.x, at.y);
    }
    assertEquals(layer, target, "The pick reaches the laid-out slice");
    var local = SwingUtilities.convertPoint(pane, at, target);
    var events =
        click
            ? List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)
            : List.of(MouseEvent.MOUSE_MOVED);
    for (int event : events) {
      target.dispatchEvent(
          new MouseEvent(
              target,
              event,
              0,
              0,
              local.x,
              local.y,
              1,
              false,
              click ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON));
    }
  }

  private static org.assemblyengine.studio.tools.DrawingPrompt prompt(java.awt.Container parent) {
    for (var child : parent.getComponents()) {
      if (child instanceof org.assemblyengine.studio.tools.DrawingPrompt prompt) return prompt;
      if (child instanceof java.awt.Container container) {
        var nested = prompt(container);
        if (nested != null) return nested;
      }
    }
    return null;
  }

  private static void pointer(java.awt.Component pane, int event, int[] pixel) {
    pane.dispatchEvent(
        new java.awt.event.MouseEvent(
            pane,
            event,
            0,
            0,
            pixel[0],
            pixel[1],
            1,
            false,
            event == java.awt.event.MouseEvent.MOUSE_PRESSED
                ? java.awt.event.MouseEvent.BUTTON1
                : java.awt.event.MouseEvent.NOBUTTON));
  }

  private static BufferedImage paintComponent(java.awt.Component component) {
    var image =
        new BufferedImage(
            Math.max(1, component.getWidth()),
            Math.max(1, component.getHeight()),
            BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    component.paint(graphics);
    graphics.dispose();
    return image;
  }

  private static void layoutAll(java.awt.Component component) {
    component.doLayout();
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static ToolSession.Host recordedHost() {
    return new ToolSession.Host() {
      @Override
      public String text(String path) {
        return "recorded design text";
      }

      @Override
      public void apply(WorkspaceEdit edit, Consumer<String> done) {
        done.accept(null);
      }
    };
  }

  private static org.assemblyengine.studio.serve.ServeChannel boxWorker() {
    var edit =
        java.util.Map.of(
            "documentChanges",
            List.of(
                java.util.Map.of(
                    "textDocument",
                    java.util.Map.of("uri", "file:///site/pad.ae", "version", 1L),
                    "edits",
                    List.of(
                        java.util.Map.of(
                            "range",
                            java.util.Map.of(
                                "start", java.util.Map.of("line", 0L, "character", 0L),
                                "end", java.util.Map.of("line", 0L, "character", 0L)),
                            "newText",
                            "earthwork pad2 {}\n")))));
    return new org.assemblyengine.studio.serve.ServeChannel() {
      @Override
      public java.util.concurrent.CompletableFuture<Object> request(
          String method, java.util.Map<String, Object> params) {
        Object reply =
            switch (method) {
              case "ae/tool/begin" ->
                  java.util.Map.of(
                      "session", "1", "handles", List.of(), "overlay", List.of(), "picks",
                      List.of(), "ranges", List.of());
              case "ae/tool/gesture" ->
                  java.util.Map.of(
                      "session", "1", "handles", List.of(), "overlay", List.of(), "edit", edit);
              case "ae/tool/cancel" -> null;
              default -> throw new AssertionError(method);
            };
        return java.util.concurrent.CompletableFuture.completedFuture(reply);
      }

      @Override
      public boolean notify(String method, java.util.Map<String, Object> params, Object key) {
        throw new AssertionError(method);
      }

      @Override
      public Runnable subscribe(
          String method, java.util.function.Consumer<java.util.Map<String, Object>> listener) {
        return () -> {};
      }
    };
  }

  private static int differing(BufferedImage left, BufferedImage right) {
    int count = 0;
    for (int y = 0; y < left.getHeight(); y++)
      for (int x = 0; x < left.getWidth(); x++)
        if (left.getRGB(x, y) != right.getRGB(x, y)) count++;
    return count;
  }
}
