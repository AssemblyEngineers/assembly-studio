package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CellRun;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.TextureAtlas;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostShapeDrawingTest {
  @TempDir Path site;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "add",
        "redraw-top",
        "redraw-scene",
        "redraw-side",
        "height",
        "points-ridge",
        "points-hill",
        "level",
        "footprint",
        "footprint-default",
        "footprint-mouse",
        "footprint-typed",
        "footprint-redraw"
      })
  void cancelNeverPrintsAndKeepingPrintsOneWholeMemberWithOneUndo(String operation)
      throws Exception {
    var scenario = Scenario.valueOf(operation.replace('-', '_').toUpperCase(Locale.ROOT));
    var design = new DesignText(scenario);
    var file = site.resolve("valid.ae");
    Files.writeString(file, design.original());
    try (var fixture = new DrawingFixture(file, design)) {
      SwingUtilities.invokeAndWait(fixture::open);
      fixture.loaded.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(fixture::assertCancellation);
      SwingUtilities.invokeAndWait(fixture::keepDrawing);
      fixture.assertKeptDrawing();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"path-append", "path-redraw", "path-add", "path-remove"})
  void horizontalEditsPrintOnlyTheIntendedAuthoredPoints(String operation) throws Exception {
    var scenario = Scenario.valueOf(operation.replace('-', '_').toUpperCase(Locale.ROOT));
    var design = new DesignText(scenario);
    var file = site.resolve("valid.ae");
    Files.writeString(file, design.original());
    try (var fixture = new DrawingFixture(file, design)) {
      SwingUtilities.invokeAndWait(fixture::open);
      fixture.loaded.get(5, TimeUnit.SECONDS);
      if (scenario == Scenario.PATH_APPEND) {
        SwingUtilities.invokeAndWait(fixture::startPathAppend);
        fixture.awaitAppendPlane();
        ReviewScreenshotTest.shootEveryTheme(
            "horizontal-path-append", fixture.preview, new Dimension(640, 420));
      }
      SwingUtilities.invokeAndWait(fixture::keepDrawing);
      fixture.assertKeptDrawing();
    }
  }

  private static final ElementShapes.ShapeId SECOND_ROW =
      new ElementShapes.ShapeId("rows", 1, "box");
  private static final ElementShapes.ShapeId POINTS = new ElementShapes.ShapeId("points", -1, null);
  private static final Span EXISTING_BOX = new Span(new Point(0, 0, 0), new Point(2, 3, 4));
  private static final Span ADDED_BOX = new Span(new Point(1, 2, 3), new Point(7, 8, 9));
  private static final List<Point> EXISTING_POINTS =
      List.of(new Point(2, 4, 4), new Point(3, 4, 7), new Point(7, 4, 8));
  private static final List<Point> AUTHORED_PATH =
      List.of(new Point(2, -27, 4), new Point(3, 0, 7), new Point(7, 35, 8));
  private static final Point TYPED_PATH_POINT = new Point(4, 19, 6);
  private static final Point TOP_PATH_POINT = new Point(7, 2, 6);
  private static final Point THIRD_PATH_POINT = new Point(6, -39, 7);
  private static final Point FIRST_EXTRA_POINT = new Point(4, 4, 6);
  private static final Point SECOND_EXTRA_POINT = new Point(8, 4, 6);
  private static final String SNAPSHOT = "0".repeat(64);
  private static final Path RECORD_FIELDS =
      Path.of(System.getProperty("studio.root", "..")).resolve("fixtures/record-fields");

  private enum Operation {
    ADD_BOX,
    REDRAW_ROW,
    CHANGE_HEIGHT,
    APPEND_POINTS,
    REDRAW_PATH,
    ADD_PATH,
    REMOVE_PATH_POINT,
    PICK_LEVEL,
    ADD_PAD,
    REDRAW_PAD
  }

  private enum LevelChoice {
    NONE,
    DEFAULT,
    MOUSE,
    TYPED,
    KEEP;

    String printedLevel() {
      return switch (this) {
        case NONE, DEFAULT -> "3/2";
        case MOUSE -> "2";
        case TYPED -> "6";
        case KEEP -> throw new AssertionError("Redrawing a pad keeps its existing level");
      };
    }

    boolean explicit() {
      return this == MOUSE || this == TYPED;
    }
  }

  private enum Scenario {
    ADD(Operation.ADD_BOX, ViewMode.SCENE),
    REDRAW_TOP(Operation.REDRAW_ROW, ViewMode.PLAN),
    REDRAW_SCENE(Operation.REDRAW_ROW, ViewMode.SCENE),
    REDRAW_SIDE(Operation.REDRAW_ROW, ViewMode.ELEVATION),
    HEIGHT(Operation.CHANGE_HEIGHT, ViewMode.ELEVATION),
    POINTS_RIDGE(Operation.APPEND_POINTS, ViewMode.SCENE),
    POINTS_HILL(Operation.APPEND_POINTS, ViewMode.SCENE),
    PATH_APPEND(Operation.APPEND_POINTS, ViewMode.PLAN),
    PATH_REDRAW(Operation.REDRAW_PATH, ViewMode.PLAN),
    PATH_ADD(Operation.ADD_PATH, ViewMode.PLAN),
    PATH_REMOVE(Operation.REMOVE_PATH_POINT, ViewMode.PLAN),
    LEVEL(Operation.PICK_LEVEL, ViewMode.SCENE),
    FOOTPRINT(Operation.ADD_PAD, ViewMode.PLAN),
    FOOTPRINT_DEFAULT(Operation.ADD_PAD, ViewMode.PLAN, LevelChoice.DEFAULT),
    FOOTPRINT_MOUSE(Operation.ADD_PAD, ViewMode.PLAN, LevelChoice.MOUSE),
    FOOTPRINT_TYPED(Operation.ADD_PAD, ViewMode.PLAN, LevelChoice.TYPED),
    FOOTPRINT_REDRAW(Operation.REDRAW_PAD, ViewMode.PLAN, LevelChoice.KEEP);

    final Operation operation;
    final ViewMode mode;
    final LevelChoice choice;

    Scenario(Operation operation, ViewMode mode) {
      this(operation, mode, LevelChoice.NONE);
    }

    Scenario(Operation operation, ViewMode mode, LevelChoice choice) {
      this.operation = operation;
      this.mode = mode;
      this.choice = choice;
    }

    boolean footprint() {
      return operation == Operation.ADD_PAD || operation == Operation.REDRAW_PAD;
    }

    boolean hasPadLevelField() {
      return choice != LevelChoice.NONE;
    }

    boolean appendsRow() {
      return operation == Operation.ADD_BOX || operation == Operation.ADD_PAD;
    }

    boolean redraws() {
      return operation == Operation.REDRAW_ROW || operation == Operation.REDRAW_PAD;
    }

    boolean closedPoints() {
      return this == POINTS_HILL || this == PATH_REDRAW;
    }

    String pointShape() {
      if (horizontalPath()) return closedPoints() ? "loop" : "line";
      return closedPoints() ? "hill" : "ridge";
    }

    String pointLabel() {
      return switch (this) {
        case PATH_APPEND -> "Terrace points";
        case PATH_REDRAW -> "GPS points";
        case PATH_ADD -> "Hudson path";
        default -> "Points";
      };
    }

    List<Point> appendedPoints() {
      var points = new ArrayList<>(EXISTING_POINTS);
      points.add(FIRST_EXTRA_POINT);
      if (!closedPoints()) points.add(SECOND_EXTRA_POINT);
      return List.copyOf(points);
    }

    boolean horizontalPath() {
      return switch (this) {
        case PATH_APPEND, PATH_REDRAW, PATH_ADD, PATH_REMOVE -> true;
        default -> false;
      };
    }

    boolean editsPoints() {
      return horizontalPath() || operation == Operation.APPEND_POINTS;
    }

    List<Point> originalPoints() {
      return horizontalPath() ? AUTHORED_PATH : EXISTING_POINTS;
    }

    List<Point> printedPoints() {
      return switch (this) {
        case PATH_APPEND ->
            List.of(
                AUTHORED_PATH.get(0),
                AUTHORED_PATH.get(1),
                AUTHORED_PATH.get(2),
                TYPED_PATH_POINT,
                TOP_PATH_POINT);
        case PATH_REDRAW -> List.of(TYPED_PATH_POINT, TOP_PATH_POINT, THIRD_PATH_POINT);
        case PATH_ADD -> List.of(TYPED_PATH_POINT);
        case PATH_REMOVE -> List.of(AUTHORED_PATH.getFirst(), AUTHORED_PATH.getLast());
        default -> appendedPoints();
      };
    }

    Span drawnBox() {
      return switch (operation) {
        // The existing row's vertical extent governs the new pad.
        case ADD_PAD -> new Span(new Point(0, 0, 2), new Point(7, 3, 4));
        case ADD_BOX -> ADDED_BOX;
        case REDRAW_ROW, REDRAW_PAD -> redrawnBox();
        case CHANGE_HEIGHT -> new Span(new Point(0, -1, 0), new Point(2, 4, 4));
        case PICK_LEVEL -> EXISTING_BOX;
        case APPEND_POINTS, REDRAW_PATH, ADD_PATH, REMOVE_PATH_POINT ->
            throw new AssertionError("A point list has no drawn box");
      };
    }

    private Span redrawnBox() {
      return switch (mode) {
        case ELEVATION -> new Span(new Point(1, 0, 0), new Point(7, 3, 4));
        case PLAN -> new Span(new Point(1, 0, 2), new Point(7, 3, 3));
        case SCENE -> new Span(new Point(1, 0, 3), new Point(7, 3, 7));
        default -> throw new AssertionError(mode);
      };
    }

    Span adjustedBox() {
      var box = redrawnBox();
      long top = mode == ViewMode.PLAN ? 6 : 4;
      return new Span(
          new Point(box.min().x(), -1, box.min().z()),
          new Point(box.max().x(), top, box.max().z()));
    }
  }

  /// The recorded printer returns complete member text, including fields Studio did not change.
  private record DesignText(Scenario scenario) {
    private static String firstRow() {
      return "{ box = "
          + boxText(EXISTING_BOX)
          + " step = 4 width = 16.5 shape = contour slope = 1/3 face = west }";
    }

    private static String secondRow(Span box, String level) {
      return "{ box = " + boxText(box) + " step = " + level + " shape = axis }";
    }

    String original() {
      return document(
          secondRow(EXISTING_BOX, "4"),
          "",
          scenario.operation == Operation.ADD_PATH ? null : scenario.originalPoints());
    }

    String printed() {
      if (scenario.appendsRow()) {
        var added =
            ", { box = "
                + boxText(scenario.drawnBox())
                + " step = "
                + scenario.choice.printedLevel()
                + " }";
        return document(secondRow(EXISTING_BOX, "4"), added, EXISTING_POINTS);
      }
      if (scenario.editsPoints()) {
        return document(secondRow(EXISTING_BOX, "4"), "", scenario.printedPoints());
      }
      var level = scenario.operation == Operation.PICK_LEVEL ? "6" : "4";
      return document(secondRow(scenario.drawnBox(), level), "", EXISTING_POINTS);
    }

    String afterHeightChange() {
      return document(secondRow(scenario.adjustedBox(), "4"), "", EXISTING_POINTS);
    }

    private String document(String second, String added, List<Point> points) {
      String end = scenario.editsPoints() ? " shape = " + scenario.pointShape() : "";
      if (scenario.editsPoints() && points != null)
        end +=
            " points = "
                + points.stream()
                    .map(HostShapeDrawingTest::pointText)
                    .collect(Collectors.joining(",", "[", "]"));
      return "# untouched comment\nterrace explicit { rows = ["
          + firstRow()
          + ", "
          + second
          + added
          + "]"
          + end
          + " }\n";
    }
  }

  private static String boxText(Span box) {
    return "{ min = " + pointText(box.min()) + " max = " + pointText(box.max()) + " }";
  }

  private static String pointText(Point point) {
    return "[" + point.x() + "," + point.y() + "," + point.z() + "]";
  }

  private static Map<String, Object> boxPayload(Span box) {
    return Map.of("min", box.min().toJson(), "max", box.max().toJson());
  }

  private final class DrawingFixture implements AutoCloseable {
    final Path file;
    final DesignText design;
    final Scenario scenario;
    final List<Map<String, Object>> prints = new ArrayList<>();
    final CompletableFuture<Void> loaded = new CompletableFuture<>();
    final CompletableFuture<Void> refreshed = new CompletableFuture<>();
    final CompletableFuture<WorkspaceEditApplier.Outcome> applied = new CompletableFuture<>();
    final CompletableFuture<WorkspaceEditApplier.Outcome> heightApplied = new CompletableFuture<>();
    final ElementShapes shapes = new ElementShapes();
    String refusal;
    boolean checking;
    String reported;
    SiteActions actions;
    View3dPane preview;
    ToolPanel panel;
    ElementInspector inspector;
    HostShapeDrawing drawing;

    DrawingFixture(Path file, DesignText design) {
      this.file = file;
      this.design = design;
      scenario = design.scenario();
    }

    void open() {
      StudioTheme.install(Theme.DARK);
      actions = new SiteActions();
      var scene = scenario == Scenario.PATH_APPEND ? pathTerrain() : new TestScene();
      preview = new View3dPane(scene, ignored -> {});
      if (scenario.horizontalPath()) preview.setSize(640, 420);
      else preview.setSize(420, 280);
      preview.moveTo(new Camera(4, 0, 5, Math.toRadians(145), Math.toRadians(30), 30));
      preview.useSlices(new DrawingSlice(scenario.choice));
      preview.setMode(scenario.mode);
      if (scenario.horizontalPath()) preview.sliceView().setLayerY(2);
      var language = recordLanguage(() -> checking);
      var channel = new DrawingPrinter(file, design, prints, new RecordedServe(RECORD_FIELDS));
      panel =
          new ToolPanel(
              language,
              channel,
              actions,
              actionContext(),
              preview,
              path -> design.original(),
              (edit, done) -> fail("No worker edit"));
      panel.layer().siteBounds(new Span(new Point(-2, -4, -2), new Point(12, 8, 12)));

      var selection = new ElementSelection();
      inspector =
          new ElementInspector(
              language,
              new SchematicView(),
              selection,
              new WorkspaceClient(channel),
              this::applyPrint,
              id -> inspector.runFormAction(id),
              true);
      inspector.onMembers(this::publishMembers);
      drawing =
          new HostShapeDrawing(
              panel, shapes, inspector, () -> refusal, (element, member, row, field) -> null);
      if (scenario.operation == Operation.REMOVE_PATH_POINT)
        inspector.configureShapes(shapes, drawing);
      selection.select("explicit");
    }

    private ActionContext actionContext() {
      return new ActionContext() {
        public void run(String id) {
          if (id.equals("inspector.changeHeight")) panel.changeRedrawnHeight();
          else if (id.startsWith("tools.")) panel.run(id);
        }

        public String commandLine(String id) {
          return null;
        }

        public void status(String message) {
          reported = message;
        }

        public String unavailableReason(String id) {
          return id.startsWith("tools.") ? panel.unavailableReason(id) : null;
        }
      };
    }

    private void applyPrint(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      var completion = prints.size() == 1 ? applied : heightApplied;
      CompletableFuture.supplyAsync(
              () -> new WorkspaceEditApplier(site, path -> Optional.empty()).apply(edit))
          .whenComplete((outcome, failure) ->
              SwingUtilities.invokeLater(() -> {
                if (failure != null) completion.completeExceptionally(failure);
                else {
                  try {
                    done.accept(outcome);
                    completion.complete(outcome);
                  } catch (RuntimeException | Error callbackFailure) {
                    completion.completeExceptionally(callbackFailure);
                  }
                }
              }));
    }

    private void publishMembers(ElementInspector.MemberSelection selected) {
      panel.select(selected);
      if (selected == null) return;
      shapes.rebuild(
          selected.members(),
          (member, singular) -> shapeLabel(member.name(), singular),
          MemberPresentation.from(selected.members())::levelFields);
      loaded.complete(null);
      if (prints.size() == 1) refreshed.complete(null);
    }

    private String shapeLabel(String member, boolean singular) {
      if (member.equals("points")) return scenario.pointLabel();
      if (scenario.footprint()) return singular ? "Pad" : "Pads";
      return singular ? "Row" : "Rows";
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(() -> {
          if (inspector != null) inspector.dispose();
          if (panel != null) panel.close();
          if (preview != null) preview.close();
          if (actions != null) actions.close();
        });
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(failure);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new IllegalStateException(failure.getCause());
      }
    }

    void assertCancellation() {
      var session = panel.session();
      refusal = "Decide the open review first.";
      assertEquals(refusal, drawing.pickReason(SECOND_ROW));
      assertEquals(refusal, drawing.addReason("rows"));
      refusal = null;
      var selected = panel.selection();
      panel.select(InspectorTestHooks.memberSelection(selected.target(), selected.members(), true));
      assertNotNull(drawing.pickReason(SECOND_ROW));
      panel.select(selected);

      for (int step = 0; step < 4; step++) {
        drawing.add("rows");
        if (step >= 1) session.addCell(ADDED_BOX.min());
        if (step >= 2) session.addCell(ADDED_BOX.max());
        if (step == 3) session.setHeight(8, true);
        assertNotNull(session.hostDraft());
        press(preview, KeyEvent.VK_ESCAPE);
        assertNull(session.hostDraft(), "Escape cancels at box step " + step);
        assertTrue(prints.isEmpty());
      }
      drawing.redraw(SECOND_ROW);
      session.addCell(ADDED_BOX.min());
      press(preview, KeyEvent.VK_BACK_SPACE);
      assertTrue(session.drawing().isEmpty());
      assertNotNull(session.hostDraft());
      press(preview, KeyEvent.VK_ESCAPE);
      assertNull(session.hostDraft());
      assertTrue(prints.isEmpty());
    }

    void keepDrawing() {
      switch (scenario.operation) {
        case PICK_LEVEL -> pickStepLevel();
        case CHANGE_HEIGHT -> resizeExistingRow();
        case APPEND_POINTS -> {
          if (scenario.horizontalPath()) appendPath();
          else appendPoints();
        }
        case REDRAW_PATH -> redrawPath();
        case ADD_PATH -> addPath();
        case REMOVE_PATH_POINT -> removePathPoint();
        case ADD_PAD -> addPad();
        case REDRAW_ROW, REDRAW_PAD -> redraw();
        case ADD_BOX -> addBox();
      }
    }

    private void startPathAppend() {
      assertSavedInputsGate();
      drawing.addPoint(POINTS);
      var session = panel.session();
      assertEquals("Point 4 · Add point after X 7, Z 8", promptName());
      assertFinishCopy("Update terrace points", "Place a point first.");
      var prompt = find(preview, DrawingPrompt.class, null);
      assertTrue(
          prompt
              .getAccessibleContext()
              .getAccessibleDescription()
              .contains("Start typing X, Y, Z, then press Enter to place the point."));
      assertEquals(AUTHORED_PATH, session.hostDraft().ghost());
      assertNotNull(drawing.changeHeightReason(POINTS));
      assertNotNull(session.unavailableReason("insert"));
      assertNotNull(session.unavailableReason("remove"));
      assertNotNull(session.backReason());
      typePoint(TYPED_PATH_POINT);
      assertFinishCopy("Update terrace points", null);
      var slice = preview.sliceView();
      var drawingArea = slice.drawingBounds();
      var center = slice.placementPixel(4, 2, 6);
      slice.panBy(drawingArea.getCenterX() - center[0], drawingArea.getCenterY() - center[1]);
    }

    private void awaitAppendPlane() throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      var ready = new AtomicBoolean();
      do {
        SwingUtilities.invokeAndWait(() ->
            ready.set(
                preview
                    .footprintHeight(shapes.currentShape().orElseThrow())
                    .equals(OptionalLong.of(1))));
        if (ready.get()) return;
        Thread.sleep(5);
      } while (System.nanoTime() < deadline);
      fail("The resident ground did not resolve the append plane");
    }

    private void appendPath() {
      var session = panel.session();
      pick(preview, TOP_PATH_POINT);
      press(canvas(preview), KeyEvent.VK_BACK_SPACE);
      assertEquals(List.of(TYPED_PATH_POINT), session.drawing());
      assertEquals(AUTHORED_PATH, session.hostDraft().ghost());
      assertTrue(prints.isEmpty());
      preview.setMode(ViewMode.SCENE);
      preview.sliceView().setLayerY(2);
      pick(preview, new Point(TOP_PATH_POINT.x(), 1, TOP_PATH_POINT.z()));
      assertEquals(List.of(TYPED_PATH_POINT, TOP_PATH_POINT), session.drawing());
      checking = true;
      assertEquals(
          "Wait for the selected element to finish loading.",
          panel.unavailableReason("tools.commit"));
      press(canvas(preview), KeyEvent.VK_ENTER);
      assertTrue(prints.isEmpty());
      checking = false;
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void assertSavedInputsGate() {
      checking = true;
      var reason = "Wait for the selected element to finish loading.";
      assertEquals(reason, drawing.addPointReason(POINTS));
      assertEquals(reason, drawing.pickReason(POINTS));
      assertEquals(reason, drawing.addReason("points"));
      drawing.addPoint(POINTS);
      drawing.redraw(POINTS);
      drawing.add("points");
      assertNull(panel.session().hostDraft());
      assertTrue(prints.isEmpty());
      checking = false;
    }

    private void redrawPath() {
      drawing.redraw(POINTS);
      var session = panel.session();
      assertEquals(AUTHORED_PATH, session.hostDraft().ghost());
      assertEquals(3, session.placement().min());
      assertFinishCopy("Update GPS points", "Place at least 3 points first.");
      preview.setMode(ViewMode.SCENE);
      pick(preview, 4, 0, 6);
      assertTrue(session.drawing().isEmpty(), "The camera and authored Y cannot replace ground");
      preview.setMode(ViewMode.ELEVATION);
      pick(preview, 4, 2, 6);
      assertTrue(session.drawing().isEmpty(), "Side does not set horizontal points");
      preview.setMode(ViewMode.PLAN);
      preview.sliceView().setLayerY(2);
      typePoint(TYPED_PATH_POINT);
      pick(preview, TOP_PATH_POINT);
      assertFinishCopy("Update GPS points", "Place at least 3 points first.");
      press(canvas(preview), KeyEvent.VK_ENTER);
      assertTrue(prints.isEmpty(), "The replacement needs its own third point");
      typePoint(THIRD_PATH_POINT);
      assertFinishCopy("Update GPS points", null);
      assertFalse(session.heightStep());
      assertFalse(session.footprintLevelStep());
      assertEquals(POINTS, shapes.current().orElseThrow());
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void addPath() {
      drawing.add("points");
      assertTrue(panel.session().hostDraft().ghost().isEmpty());
      assertFinishCopy("Add “Hudson path”", "Place a point first.");
      typePoint(TYPED_PATH_POINT);
      assertFinishCopy("Add “Hudson path”", null);
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void removePathPoint() {
      assertTrue(
          InspectorTestHooks.runAddressAction(
              inspector, new ElementShapes.ShapeId("points", 1, null), "inspector.removeRow"));
    }

    private void typePoint(Point point) {
      assertNull(panel.unavailableReason("tools.draw"));
      String coordinates = point.x() + ", " + point.y() + ", " + point.z();
      var surface = canvas(preview);
      java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
          .redispatchEvent(
              surface,
              new KeyEvent(
                  surface, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, coordinates.charAt(0)));
      var input = findAfterLayout(preview, JTextField.class, "Drawing point X, Y, Z in blocks");
      assertNotNull(input);
      assertEquals(coordinates.substring(0, 1), input.getText());
      assertEquals(
          "Submit the typed value or clear the field first.",
          panel.unavailableReason("tools.commit"));
      input.setText(coordinates);
      input.postActionEvent();
    }

    private void assertFinishCopy(String label, String reason) {
      var button = findAfterLayout(preview, JButton.class, label);
      assertNotNull(button);
      assertEquals(label, button.getText());
      assertEquals(reason == null, Buttons.acts(button));
      if (reason != null) BlockedButtons.assertInert(button);
      assertEquals(reason, panel.unavailableReason("tools.commit"));
      if (reason != null) assertTrue(button.getToolTipText().contains(reason));
    }

    private void pickStepLevel() {
      var level = new ElementShapes.LevelId("rows", 1, "step");
      assertNull(drawing.pickLevelReason(level));
      drawing.pickLevel(level);
      assertEquals("Pick step level", panel.session().hostDraft().title());
      press(preview, KeyEvent.VK_ESCAPE);
      assertNull(panel.session().hostDraft());
      assertTrue(prints.isEmpty());
      drawing.pickLevel(level);
      panel.run("tools.draw");
      enterLevel("Set step level", "6");
    }

    private void resizeExistingRow() {
      assertNull(drawing.changeHeightReason(SECOND_ROW));
      drawing.changeHeight(SECOND_ROW);
      var session = panel.session();
      assertEquals("Update Row 2", session.hostDraft().finishLabel());
      assertNotNull(session.backReason());
      nudgeBothHeights();
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void addPad() {
      int stages = scenario.hasPadLevelField() ? 3 : 2;
      String first = "Step 1 of " + stages + " · First corner · Add pad";
      String opposite = "Step 2 of " + stages + " · Opposite corner · Add pad";
      drawPadCorners(first, opposite);
      completePadLevel(opposite);
      assertTrue(prints.isEmpty(), "Drafting does not write");

      press(canvas(preview), KeyEvent.VK_BACK_SPACE);
      assertEquals(opposite, promptName());
      pick(preview, 0, 2, 2);
      if (scenario.choice.explicit()) {
        assertFalse(
            Buttons.acts(find(preview, JButton.class, "Add pad")), "Back clears the picked level");
      }
      press(canvas(preview), KeyEvent.VK_ESCAPE);
      assertTrue(prints.isEmpty());
      assertNull(panel.session().hostDraft());

      drawPadCorners(first, opposite);
      completePadLevel(opposite);
      assertTrue(prints.isEmpty(), "Drafting does not write");
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void drawPadCorners(String first, String opposite) {
      drawing.add("rows");
      assertEquals(first, promptName());
      pick(preview, 7, 2, 4);
      assertEquals(opposite, promptName());
      pick(preview, 0, 2, 2);
      assertFalse(panel.session().heightStep());
      assertNull(find(preview, JPanel.class, "Box height"));
    }

    private String promptName() {
      return findAfterLayout(preview, DrawingPrompt.class, null)
          .getAccessibleContext()
          .getAccessibleName();
    }

    private void completePadLevel(String opposite) {
      if (!scenario.hasPadLevelField()) {
        assertEquals(opposite, promptName());
        assertTrue(Buttons.acts(find(preview, JButton.class, "Add pad")));
        return;
      }
      boolean defaultLevel = scenario.choice == LevelChoice.DEFAULT;
      assertEquals(
          "Step 3 of 3 · Pick pad level · Add pad" + (defaultLevel ? " · default 3/2" : ""),
          promptName());
      if (!defaultLevel) assertPadNeedsLevel();
      switch (scenario.choice) {
        case TYPED -> {
          press(canvas(preview), KeyEvent.VK_TAB);
          enterLevel("Set pad level", "6");
        }
        case MOUSE -> {
          pick(preview, 3, 2, 5);
          assertEquals(2, panel.session().footprintY(), "The picked level is Y, not X or Z");
        }
        case DEFAULT -> {}
        case NONE, KEEP -> throw new AssertionError(scenario);
      }
      String finish =
          "Add pad at level " + scenario.choice.printedLevel() + (defaultLevel ? " (default)" : "");
      assertTrue(Buttons.acts(find(preview, JButton.class, finish)));
    }

    private void assertPadNeedsLevel() {
      var finish = find(preview, JButton.class, "Add pad");
      BlockedButtons.assertInert(finish);
      assertTrue(finish.getToolTipText().contains("No ground is loaded"));
      press(canvas(preview), KeyEvent.VK_ENTER);
      assertTrue(prints.isEmpty());
    }

    private void enterLevel(String label, String value) {
      var field = findAfterLayout(preview, JTextField.class, "Y in blocks");
      assertNotNull(field, "expected the Y input for " + label);
      assertNotNull(find(preview, JButton.class, label));
      field.setText(value);
      field.postActionEvent();
    }

    private void redraw() {
      var session = panel.session();
      drawing.redraw(SECOND_ROW);
      boolean pad = scenario.operation == Operation.REDRAW_PAD;
      assertEquals(pad ? "Redraw (Pad 2)" : "Redraw (Row 2)", session.hostDraft().title());
      if (pad) {
        var prompt = findAfterLayout(preview, DrawingPrompt.class, null);
        assertFalse(prompt.getAccessibleContext().getAccessibleDescription().contains("kept"));
      }
      pick(preview, 1, 0, 3);
      assertEquals(1, session.drawing().size(), "First click reaches the drawing");
      press(canvas(preview), KeyEvent.VK_ENTER);
      assertTrue(prints.isEmpty(), "Return cannot finish with only one corner");
      assertNotNull(session.hostDraft());
      pick(
          preview,
          7,
          scenario.mode == ViewMode.ELEVATION ? 3 : 0,
          scenario.mode == ViewMode.PLAN ? 2 : 7);
      assertEquals(2, session.drawing().size(), "Second click drafts the footprint");
      assertTrue(prints.isEmpty(), "Only the finish action prints");
      var finish =
          scenario == Scenario.REDRAW_SIDE
              ? find(findAfterLayout(preview, DrawingPrompt.class, null), JButton.class, null)
              : canvas(preview);
      press(finish, KeyEvent.VK_ENTER);
    }

    private void addBox() {
      var session = panel.session();
      drawing.add("rows");
      assertEquals("Add row", session.hostDraft().title());
      session.addCell(ADDED_BOX.min());
      session.addCell(ADDED_BOX.max());
      session.setHeight(8, true);
      session.commit();
    }

    void assertKeptDrawing() throws Exception {
      var outcome =
          assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(1, prints.size());
      var request = prints.getFirst();
      assertEquals(SNAPSHOT, request.get("snapshot"));
      if (scenario.editsPoints()) {
        assertEquals("points", request.get("member"));
        assertEquals(
            scenario.printedPoints().stream().map(Point::toJson).toList(), request.get("value"));
      } else {
        assertPrintedRows(request);
        assertRedrawHeightBehavior();
      }
      assertEquals(design.printed(), Files.readString(file));
      assertTrue(outcome.undo().isEmpty());
      assertEquals(design.original(), Files.readString(file));
      assertTrue(outcome.redo().isEmpty());
      assertEquals(design.printed(), Files.readString(file));
    }

    private void assertPrintedRows(Map<String, Object> request) {
      assertEquals("rows", request.get("member"));
      var rows = Json.array(request.get("value"));
      var old = boxPayload(EXISTING_BOX);
      assertEquals(
          Map.of(
              "box", old, "step", "4", "width", "16.5", "shape", "contour", "slope", "1/3", "face",
              "west"),
          rows.getFirst());
      boolean appended = scenario.appendsRow();
      assertEquals(appended ? 3 : 2, rows.size());
      var replacement = boxPayload(scenario.drawnBox());
      assertEquals(
          Map.of(
              "box",
              appended ? old : replacement,
              "step",
              scenario.operation == Operation.PICK_LEVEL ? "6" : "4",
              "shape",
              "axis"),
          rows.get(1));
      if (appended) {
        assertEquals(
            Map.of("box", replacement, "step", scenario.choice.printedLevel()), rows.getLast());
      }
      if (scenario.operation == Operation.ADD_PAD && scenario.hasPadLevelField()) {
        assertEquals(
            "Pad 3 added at level "
                + scenario.choice.printedLevel()
                + ". "
                + Actions.designUndoHint(),
            reported);
      }
    }

    private void assertRedrawHeightBehavior() throws Exception {
      if (scenario.operation == Operation.REDRAW_PAD) {
        SwingUtilities.invokeAndWait(() -> {
          assertFalse(panel.session().hasRedrawHeightOffer());
          assertNotNull(drawing.changeHeightReason(SECOND_ROW));
        });
      }
      if (scenario.operation != Operation.REDRAW_ROW) return;
      assertEquals(design.printed(), Files.readString(file));
      SwingUtilities.invokeAndWait(inspector::refresh);
      refreshed.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(this::adjustRedrawnHeight);
      var adjusted =
          assertInstanceOf(
              WorkspaceEditApplier.Applied.class, heightApplied.get(5, TimeUnit.SECONDS));
      assertEquals(2, prints.size());
      var row = Json.object(Json.array(prints.getLast().get("value")).get(1));
      assertEquals(boxPayload(scenario.adjustedBox()), row.get("box"));
      assertEquals(design.afterHeightChange(), Files.readString(file));
      assertTrue(adjusted.undo().isEmpty());
    }

    private void adjustRedrawnHeight() {
      var session = panel.session();
      assertTrue(session.hasRedrawHeightOffer());
      layoutAll(preview);
      if (scenario.mode == ViewMode.PLAN) {
        var button = find(preview, JButton.class, "Change height");
        click(preview, button, button.getWidth() / 2, button.getHeight() / 2);
        layoutAll(preview);
        dragTopEdge(preview, find(preview, JPanel.class, "Box height"));
        assertEquals(5, session.drawing().getLast().y());
      } else {
        press(canvas(preview), KeyEvent.VK_H);
      }
      nudgeBothHeights();
      var expected = scenario.adjustedBox();
      assertEquals(expected.max().y(), session.drawing().getLast().y());
      assertEquals(expected.min().y(), session.drawing().getFirst().y());
      if (scenario.mode == ViewMode.PLAN) assertHeightControls(expected.max().y());
      press(canvas(preview), KeyEvent.VK_ENTER);
    }

    private void nudgeBothHeights() {
      var component = canvas(preview);
      press(component, KeyEvent.VK_UP);
      press(component, KeyEvent.VK_DOWN, InputEvent.SHIFT_DOWN_MASK);
    }

    private void assertHeightControls(long expectedTop) {
      layoutAll(preview);
      var status = find(preview, DrawingPrompt.class, null).getAccessibleContext();
      assertEquals("Change height (Row 2)", status.getAccessibleName());
      assertTrue(status.getAccessibleDescription().contains("Box top Y " + expectedTop));
      assertFalse(status.getAccessibleDescription().contains("Viewing layer"));
      var layer = find(preview, JSlider.class, "Layer Y");
      assertNotNull(layer);
      assertEquals(preview.sliceView().layerY(), layer.getValue());
      press(canvas(preview), KeyEvent.VK_TAB);
      enterLevel("Set height", Long.toString(expectedTop));
      assertEquals(1, prints.size(), "Enter in the field does not finish the drawing");
    }

    private void appendPoints() {
      var session = panel.session();
      var points = new ElementShapes.ShapeId("points", -1, null);
      assertNull(drawing.addPointReason(points));
      if (scenario.closedPoints()) {
        drawing.redraw(points);
        pick(preview, FIRST_EXTRA_POINT);
        assertNotNull(session.unavailableReason("commit"), "Redraw needs a new polygon.");
        press(canvas(preview), KeyEvent.VK_ESCAPE);
      }
      drawing.addPoint(points);
      assertEquals(scenario.closedPoints(), shapes.currentShape().orElseThrow().closed());
      assertNotNull(session.unavailableReason("commit"));
      var prompt = findAfterLayout(preview, DrawingPrompt.class, null).getAccessibleContext();
      assertEquals("Point 4 · Add point after 7, 4, 8", prompt.getAccessibleName());
      pick(preview, FIRST_EXTRA_POINT);
      assertEquals("Point 5 · Add point (Points)", prompt.getAccessibleName());
      assertNull(session.unavailableReason("commit"), "One new point is enough to append.");
      assertAppendClosure(preview, scenario.closedPoints());
      pick(preview, SECOND_EXTRA_POINT);
      assertEquals("Point 6 · Add point (Points)", prompt.getAccessibleName());
      press(canvas(preview), KeyEvent.VK_BACK_SPACE);
      assertEquals("Point 5 · Add point (Points)", prompt.getAccessibleName());
      assertEquals(List.of(FIRST_EXTRA_POINT), session.drawing());
      press(canvas(preview), KeyEvent.VK_ESCAPE);
      assertTrue(prints.isEmpty());
      drawing.addPoint(points);
      pick(preview, FIRST_EXTRA_POINT);
      if (!scenario.closedPoints()) pick(preview, SECOND_EXTRA_POINT);
      assertTrue(prints.isEmpty());
      press(canvas(preview), KeyEvent.VK_ENTER);
    }
  }

  private static LanguageServer recordLanguage(BooleanSupplier checking) {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "checkingDesign" -> checking.getAsBoolean();
                  case "elements" ->
                      List.of(
                          new LanguageServer.Element(
                              "explicit", "terrace", "fixture.records", "valid.ae", 1, 1, null));
                  default -> method.invoke(fallback, args);
                });
  }

  private record DrawingSlice(LevelChoice choice) implements SliceSource {
    public Optional<Extent> extent() {
      return Optional.of(new Extent(-2, -4, -2, 12, 8, 12));
    }

    public int nearest(Plane plane, int middle) {
      return 2;
    }

    public Slice slice(Plane plane, int at, int limit) {
      var point = choice == LevelChoice.MOUSE ? new Point(3, 2, 5) : new Point(0, 2, 2);
      return new Slice(
          List.of(
              new CellRun(
                  (int) point.x(),
                  (int) point.y(),
                  (int) point.z(),
                  1,
                  CellRun.Kind.WRITE,
                  List.of("explicit"),
                  "minecraft:stone")),
          false);
    }

    public void onChange(Runnable listener) {}
  }

  private static SceneSource pathTerrain() {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    // One upward face, on the plane above saved block Y 0.
    for (var corner : new int[][] {{0, 0}, {0, 12}, {12, 12}, {12, 0}}) {
      vertices.putShort((short) (corner[0] * VertexLayout.UNITS));
      vertices.putShort((short) VertexLayout.UNITS);
      vertices.putShort((short) (corner[1] * VertexLayout.UNITS));
      vertices.putInt(0).putShort((short) TileMesh.UNTEXTURED).putInt(-1);
    }
    vertices.flip();
    var meshes = List.of(new TileMesh("ground", 0, vertices, 1, new Bounds(0, 0, 0, 0)));
    return new SceneSource() {
      public List<TileMesh> meshes() {
        return meshes;
      }

      public TextureAtlas atlas() {
        return null;
      }

      public void onChange(Runnable listener) {}
    };
  }

  private record DrawingPrinter(
      Path file, DesignText design, List<Map<String, Object>> prints, RecordedServe recording)
      implements ServeChannel {
    private static final Map<String, Object> RETAINED =
        Map.of("compile", 1L, "snapshot", SNAPSHOT, "stale", false, "versions", Map.of());
    private static final Map<String, Object> WHOLE_FILE =
        Map.of(
            "start", Map.of("line", 0L, "character", 0L),
            "end", Map.of("line", 2L, "character", 0L));

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/tool/list" -> CompletableFuture.completedFuture(Map.of("tools", List.of()));
        case "ae/workspace/settings" ->
            CompletableFuture.completedFuture(replyWith("groups", List.of()));
        case "ae/workspace/print" -> CompletableFuture.completedFuture(print(params));
        case "ae/workspace/members" -> members(params);
        default -> throw new AssertionError(method);
      };
    }

    private CompletableFuture<Object> members(Map<String, Object> params) {
      // An accepted redraw publishes new rows so the separate height edit starts from them.
      var updated =
          design.scenario().redraws() && !prints.isEmpty() ? prints.getLast().get("value") : null;
      return recording
          .request("ae/workspace/members", params)
          .thenApply(reply -> withDrawingFields(reply, updated, design.scenario()));
    }

    private Map<String, Object> print(Map<String, Object> request) {
      prints.add(request);
      var text =
          switch (prints.size()) {
            case 1 -> design.printed();
            case 2 -> design.afterHeightChange();
            default -> throw new AssertionError("Unexpected print: " + request);
          };
      var document = new LinkedHashMap<String, Object>();
      document.put("uri", file.toUri().toString());
      document.put("version", null);
      var edit =
          Map.of(
              "documentChanges",
              List.of(
                  Map.of(
                      "textDocument",
                      document,
                      "edits",
                      List.of(Map.of("range", WHOLE_FILE, "newText", text)))));
      var response = replyWith("text", text);
      response.put("edit", edit);
      return response;
    }

    private static Map<String, Object> replyWith(String key, Object value) {
      var response = new LinkedHashMap<>(RETAINED);
      response.put(key, value);
      return response;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      throw new AssertionError(method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }

  private static Object withDrawingFields(Object response, Object updatedValue, Scenario scenario) {
    var result = new LinkedHashMap<>(Json.object(response));
    var members =
        new ArrayList<>(
            Json.array(result.get("members")).stream()
                .map(payload -> drawingMember(payload, updatedValue, scenario))
                .toList());
    if (scenario.editsPoints()) {
      members.addAll(pointMembers(scenario));
    }
    result.put("members", members);
    return result;
  }

  private static Map<String, Object> drawingMember(
      Object payload, Object value, Scenario scenario) {
    var member = new LinkedHashMap<>(Json.object(payload));
    if (!"rows".equals(member.get("name"))) return member;
    if (scenario.footprint()) {
      member.put("label", "Pads");
      member.put("singular", "Pad");
    }
    var fields =
        Json.array(member.get("fields")).stream().map(raw -> drawingField(raw, scenario)).toList();
    member.put("fields", fields);
    if (value != null) member.put("value", value);
    return member;
  }

  private static Map<String, Object> drawingField(Object raw, Scenario scenario) {
    var field = new LinkedHashMap<>(Json.object(raw));
    if (scenario.footprint() && "box".equals(field.get("name"))) field.put("footprint", true);
    if (!"step".equals(field.get("name"))) return field;
    if (!scenario.footprint() || scenario.hasPadLevelField()) {
      field.put("coordinate", "y");
      field.put("label", scenario.footprint() ? "Pad level" : "Step level");
    }
    if (scenario.choice == LevelChoice.NONE || scenario.choice == LevelChoice.DEFAULT) {
      field.put("presence", "optional");
      field.put("default", "3/2");
    }
    return field;
  }

  private static List<Map<String, Object>> pointMembers(Scenario scenario) {
    var range =
        Map.of(
            "start", Map.of("line", 1L, "character", 15L),
            "end", Map.of("line", 1L, "character", 16L));
    var shape = new LinkedHashMap<String, Object>();
    shape.put("name", "shape");
    shape.put("type", "CHOICE");
    shape.put("presence", "required");
    shape.put(
        "words", scenario.horizontalPath() ? List.of("loop", "line") : List.of("hill", "ridge"));
    shape.put("fields", null);
    shape.put("value", scenario.pointShape());
    shape.put("range", range);
    var points = new LinkedHashMap<String, Object>();
    points.put("name", "points");
    points.put("type", "POSITIONS");
    points.put("label", scenario.pointLabel());
    points.put("presence", scenario.operation == Operation.ADD_PATH ? "optional" : "required");
    points.put("words", null);
    points.put("fields", null);
    boolean written = scenario.operation != Operation.ADD_PATH;
    points.put(
        "value", written ? scenario.originalPoints().stream().map(Point::toJson).toList() : null);
    points.put("range", written ? range : null);
    if (scenario.horizontalPath()) points.put("footprint", true);
    points.put(
        "closedWhen",
        Map.of("member", "shape", "words", List.of(scenario.horizontalPath() ? "loop" : "hill")));
    return List.of(shape, points);
  }

  private static void pick(View3dPane preview, Point point) {
    pick(
        preview,
        Math.toIntExact(point.x()),
        Math.toIntExact(point.y()),
        Math.toIntExact(point.z()));
  }

  private static Component canvas(View3dPane preview) {
    return preview.mode() == ViewMode.SCENE ? preview : preview.sliceView();
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (type.isInstance(child)
          && (name == null || name.equals(child.getAccessibleContext().getAccessibleName())))
        return type.cast(child);
      if (child instanceof Container container) {
        var nested = find(container, type, name);
        if (nested != null) return nested;
      }
    }
    return null;
  }

  private static <T extends Component> T findAfterLayout(
      Container root, Class<T> type, String name) {
    layoutAll(root);
    return find(root, type, name);
  }

  private static void pick(View3dPane preview, int x, int y, int z) {
    layoutAll(preview);
    var surface = canvas(preview);
    double[] pixel;
    DrawingPrompt prompt = find(preview, DrawingPrompt.class, null);
    if (surface == preview) {
      pixel = scenePixel(preview, x, y, z);
      if (prompt != null) {
        var overlay =
            SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), preview);
        if (overlay.contains(pixel[0], pixel[1])) {
          // The strip is docked to the bottom edge of the preview, so the free scene is above it.
          preview.pan(0, overlay.y - StudioTheme.px("space-4") - pixel[1]);
          pixel = scenePixel(preview, x, y, z);
        }
      }
    } else {
      var slice = preview.sliceView();
      pixel = slice.placementPixel(x, y, z);
      java.awt.Rectangle overlay = null;
      if (prompt != null) {
        overlay = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), surface);
        var drawing = slice.drawingBounds();
        if (overlay.contains(pixel[0], pixel[1]) || !drawing.contains(pixel[0], pixel[1])) {
          slice.panBy(0, clearY(drawing, overlay) - pixel[1]);
          pixel = slice.placementPixel(x, y, z);
        }
      }
      var at = SwingUtilities.convertPoint(surface, (int) pixel[0], (int) pixel[1], preview);
      if (SwingUtilities.getDeepestComponentAt(preview, at.x, at.y) != surface) {
        var drawing = slice.drawingBounds();
        double clearY = overlay == null ? drawing.getCenterY() : clearY(drawing, overlay);
        slice.panBy(0, clearY - pixel[1]);
        pixel = slice.placementPixel(x, y, z);
      }
    }
    click(preview, surface, (int) pixel[0], (int) pixel[1]);
  }

  private static double[] scenePixel(View3dPane preview, int x, int y, int z) {
    int width = preview.getWidth(), height = preview.getHeight();
    var matrix = preview.camera().viewProjection((double) width / height, preview.isWalking());
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    return new double[] {
      ((matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w + 1) * width / 2,
      (1 - (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / w) * height / 2
    };
  }

  private static double clearY(java.awt.Rectangle drawing, java.awt.Rectangle overlay) {
    double top = drawing.getY();
    double bottom = drawing.getMaxY();
    double before = Math.max(0, Math.min(bottom, overlay.getY()) - top);
    double after = Math.max(0, bottom - Math.max(top, overlay.getMaxY()));
    if (before >= after && before > 0) return top + before / 2;
    if (after > 0) return bottom - after / 2;
    return (top + bottom) / 2;
  }

  private static void assertAppendClosure(View3dPane preview, boolean closed) {
    preview.setMode(ViewMode.PLAN);
    layoutAll(preview);
    var slice = preview.sliceView();
    // Halfway between the first existing point and the new point, away from their handles. The
    // slice paints no draft under the strip, so bring that spot into the drawing bounds first.
    var midpoint = slice.placementPixel(3, 4, 5);
    var drawing = slice.drawingBounds();
    if (!drawing.contains(midpoint[0], midpoint[1])) {
      slice.panBy(drawing.getCenterX() - midpoint[0], drawing.getCenterY() - midpoint[1]);
      midpoint = slice.placementPixel(3, 4, 5);
    }
    var image = new BufferedImage(slice.getWidth(), slice.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    slice.paint(graphics);
    graphics.dispose();
    int x = (int) Math.round(midpoint[0]), y = (int) Math.round(midpoint[1]);
    int ink = StudioTheme.color("cad-snap").getRGB();
    boolean closingEdge = false;
    for (int dy = -1; dy <= 1; dy++)
      for (int dx = -1; dx <= 1; dx++) closingEdge |= image.getRGB(x + dx, y + dy) == ink;
    preview.setMode(ViewMode.SCENE);
    assertEquals(
        closed, closingEdge, "Only a closed outline joins the draft back to the first point.");
  }

  private static void click(View3dPane root, Component surface, int x, int y) {
    var at = SwingUtilities.convertPoint(surface, x, y, root);
    var target = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
    assertNotNull(target);
    if (surface != root) assertSame(surface, target);
    var local = SwingUtilities.convertPoint(root, at, target);
    mouse(target, MouseEvent.MOUSE_PRESSED, local.x, local.y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_RELEASED, local.x, local.y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_CLICKED, local.x, local.y, MouseEvent.BUTTON1);
  }

  private static void dragTopEdge(View3dPane root, Component inset) {
    assertNotNull(inset);
    var image = new BufferedImage(inset.getWidth(), inset.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    inset.paint(graphics);
    graphics.dispose();
    int grip = StudioTheme.color("cad-snap").getRGB();
    int x = 0, y = 0;
    search:
    for (; y < image.getHeight(); y++) {
      for (x = 1; x < image.getWidth() - 1; x++) {
        if (image.getRGB(x - 1, y) == grip
            && image.getRGB(x, y) == grip
            && image.getRGB(x + 1, y) == grip) break search;
      }
    }
    assertTrue(y < image.getHeight(), "The top edge is visible in the laid-out inset");
    var at = SwingUtilities.convertPoint(inset, x, y, root);
    var target = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
    assertSame(inset, target);
    int after = y - 2 * StudioTheme.px("space-4");
    mouse(target, MouseEvent.MOUSE_PRESSED, x, y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_DRAGGED, x, after, MouseEvent.NOBUTTON);
    mouse(target, MouseEvent.MOUSE_RELEASED, x, after, MouseEvent.BUTTON1);
  }

  private static void mouse(Component target, int id, int x, int y, int button) {
    int modifiers =
        id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED
            ? InputEvent.BUTTON1_DOWN_MASK
            : 0;
    target.dispatchEvent(new MouseEvent(target, id, 0, modifiers, x, y, 1, false, button));
  }

  private static void press(Component target, int code) {
    press(target, code, 0);
  }

  private static void press(Component target, int code, int modifiers) {
    var keyboard = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
    keyboard.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
    keyboard.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_RELEASED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
  }
}
