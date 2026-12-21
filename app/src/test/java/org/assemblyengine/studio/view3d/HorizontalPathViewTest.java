package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.OutlineLayer.Declaration;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.SliceSource.Plane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class HorizontalPathViewTest {
  private static final Path FILE = Path.of("routes.ae");
  private static final Range RANGE = new Range(new Position(1, 2), new Position(1, 20));
  private static final Camera SKY = new Camera(7, 25, 7, 0.7, 0.65, 22);
  private static final Camera GROUND = SKY.lookingAt(7, -60, 7);
  private static final LanguageServer.Box SOURCE_BOUNDS =
      new LanguageServer.Box(4, -35, 4, 10, 72, 10);

  @Test
  void paintAndPickShareTheFootprintClosureSectionAndCut() throws Exception {
    var world = new SwitchingScene(null);
    var closed = declaration("loop", 0, true);
    var open = declaration("trail", 0, false);
    var ground = new GroundPaths();
    var layer = new OutlineLayer();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        ground.connect(world, layer::groundChanged, () -> {});
        layer.groundPaths(ground);
        layer.use(List.of(open, closed));
        assertTopClosure(layer, closed);
        assertNull(layer.framingExtent());
        assertNull(layer.sliceExtent(Plane.SECTION, 7));
        assertNull(pickScene(layer));
        world.use(terrain(-61));
        ground.refresh();
      });
      awaitHeight(() -> ground.height(closed.values().getFirst()), -60);
      SwingUtilities.invokeAndWait(() -> assertLoadedProjection(layer, closed));
    } finally {
      SwingUtilities.invokeAndWait(ground::close);
    }
  }

  private static void assertTopClosure(OutlineLayer layer, Declaration closed) {
    var canvas = new Rectangle(0, 0, 260, 260);
    var top = new AffineTransform(15, 0, 0, 15, 10, 10);
    for (int y : new int[] {-64, -60, 72}) {
      assertEquals(new Extent(4, y, 4, 10, y, 10), layer.sliceExtent(Plane.LAYER, y));
      assertEquals(
          closed.identity(), layer.pickSlice(122, 122, top, Plane.LAYER, y, canvas, id -> true));
      assertNull(
          layer.pickSlice(
              122, 122, top, Plane.LAYER, y, canvas, id -> !id.equals(closed.identity())));
    }
  }

  private static void assertLoadedProjection(OutlineLayer layer, Declaration closed) {
    assertEquals(new Extent(4, -60, 4, 10, -60, 10), layer.framingExtent());
    layer.select(closed.name(), FILE);
    assertEquals(layer.framingExtent(), layer.selection().bounds());
    assertNull(layer.sliceExtent(Plane.SECTION, 3));
    var side = new AffineTransform(15, 0, 0, -15, 10, -800);
    var canvas = new Rectangle(0, 0, 260, 260);
    assertEquals(
        closed.identity(), layer.pickSlice(122, 99, side, Plane.SECTION, 7, canvas, id -> true));
    assertNull(layer.pickSlice(122, 92, side, Plane.SECTION, 7, canvas, id -> true));
    assertEquals(closed.identity(), pickScene(layer));
    layer.cutRegion(CutRegion.above(-62));
    assertNull(pickScene(layer));
    assertTopClosure(layer, closed);
    layer.cutRegion(CutRegion.above(-61));
    assertEquals(closed.identity(), pickScene(layer));
    layer.toggle();
    assertNull(pickScene(layer));
    assertNull(layer.sliceExtent(Plane.LAYER, -60));
  }

  private static OutlineLayer.Identity pickScene(OutlineLayer layer) {
    int size = 480;
    var matrix = GROUND.viewProjection(1, false);
    double w = matrix[3] * 7 + matrix[7] * -60 + matrix[11] * 7 + matrix[15];
    double x = (matrix[0] * 7 + matrix[4] * -60 + matrix[8] * 7 + matrix[12]) / w;
    double y = (matrix[1] * 7 + matrix[5] * -60 + matrix[9] * 7 + matrix[13]) / w;
    return layer.pickScene(
        (1 + x) * size / 2,
        (1 - y) * size / 2,
        GROUND.rayThrough(x, y, 1),
        GROUND.viewProjection(1, false),
        size,
        size,
        new Rectangle(0, 0, size, size),
        id -> true);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aThinSectionLeavesItsWireAndTheProposedCellRowVisible(Theme theme) throws Exception {
    var path =
        new MemberValue.PositionsValue(
            List.of(new Point(4, 23, 4), new Point(8, -35, 4), new Point(7, 72, 8)));
    var reply = members("loop", path, true, "Boundary points");
    var declaration = OutlineLayer.fromMembers(FILE, reply);
    var layer = new OutlineLayer();
    var ground = new GroundPaths();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var shapes = new ElementShapes();
        shapes.rebuild(reply);
        ground.connect(terrain(-61), layer::groundChanged, () -> {});
        layer.groundPaths(ground);
        layer.bind(shapes);
        layer.use(List.of(declaration));
        layer.select(declaration.name(), FILE);
        shapes.select(shapes.shapes().getFirst().id(), this);
      });
      var shape = declaration.values().getFirst();
      awaitHeight(() -> ground.height(shape), -60);
      var image = onEdt(() -> paintThinSection(layer));
      assertThinSectionLegible(image);
      View3dPaneTest.write(image, "horizontal-path-thin-side-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(ground::close);
    }
  }

  private static BufferedImage paintThinSection(OutlineLayer layer) {
    var clip = new Rectangle(0, 0, 414, 688);
    var image = new BufferedImage(clip.width, clip.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setClip(clip);
      graphics.setColor(StudioTheme.color("surface-canvas"));
      graphics.fill(clip);
      graphics.setColor(StudioTheme.color("earth-fill"));
      graphics.fillRect(183, 347, 120, 24);
      graphics.fillRect(183, 419, 120, 24);
      var projection = new AffineTransform(24, 0, 0, -24, 63, -1069);
      layer.paintSlice(graphics, projection, Plane.SECTION, 7, clip);
      return image;
    } finally {
      graphics.dispose();
    }
  }

  private static void assertThinSectionLegible(BufferedImage image) {
    int fill = StudioTheme.color("earth-fill").getRGB();
    assertEquals(fill, image.getRGB(230, 356), "the caption leaves Y -60 unobstructed");
    assertEquals(fill, image.getRGB(270, 366), "the caption leaves Y -60 unobstructed");
    assertEquals(fill, image.getRGB(270, 430), "the next row of proposed cells is also clear");
    // The element has one shape, so the wire is the selection and takes its color.
    int wire = StudioTheme.color("cad-selection").getRGB();
    assertEquals(wire, image.getRGB(226, 371), "the longer wire crossing stays visible");
    assertEquals(wire, image.getRGB(249, 371), "the shorter wire crossing stays visible");
    assertEquals(StudioTheme.color("surface-canvas").getRGB(), image.getRGB(240, 371));
    assertEquals(StudioTheme.color("surface-raised").getRGB(), image.getRGB(300, 380));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void focusingAPathUsesTheCurrentProjectionAsGroundArrivesAndClears(Theme theme) throws Exception {
    var world = new SwitchingScene(null);
    var fixture = new Footprints(theme, world);
    try {
      SwingUtilities.invokeAndWait(fixture::assertMissingScene);
      fixture.capture("missing-scene");
      SwingUtilities.invokeAndWait(fixture::assertMissingSlices);
      fixture.capture("missing-top");
      SwingUtilities.invokeAndWait(() -> world.use(terrain(-61)));
      awaitHeight(() -> fixture.pane.footprintHeight(fixture.loop.values().getFirst()), -60);
      awaitHeight(() -> fixture.pane.footprintHeight(fixture.trail.values().getFirst()), -60);
      SwingUtilities.invokeAndWait(fixture::assertLoadedReference);
      fixture.capture("scene");
      SwingUtilities.invokeAndWait(fixture::assertIndependentTopLayers);
      fixture.capture("top");
      SwingUtilities.invokeAndWait(fixture::assertTopAndSideNavigation);
      fixture.capture("side");
      SwingUtilities.invokeAndWait(fixture::assertFiltersAndClearing);
      fixture.capture("cleared-side");
    } finally {
      SwingUtilities.invokeAndWait(fixture.pane::close);
    }
  }

  private static final class Footprints {
    final View3dPane pane;
    final Declaration loop = declaration("loop", 0, true);
    final Declaration trail = declaration("trail", 10, false);
    private final ElementShapes shapes = new ElementShapes();
    private final SwitchingScene world;
    private final Theme theme;

    Footprints(Theme theme, SwitchingScene world) throws Exception {
      this.world = world;
      this.theme = theme;
      pane =
          onEdt(() -> {
            StudioTheme.install(theme);
            var preview = new View3dPane(world, ignored -> {}, SKY);
            preview.setSize(650, 500);
            preview.previewTools(new JPanel());
            preview.bindShapes(shapes);
            preview.designFacts(DesignState.Facts.empty().withEngine(DesignState.Engine.READY));
            preview.designCheck(LanguageServer.State.READY, false, false);
            preview.useSlices(
                new AcceptedCells(
                    new CellRun(
                        5, -60, 7, 3, CellRun.Kind.WRITE, List.of("grade"), "minecraft:stone")));
            preview.useOutlines(List.of(loop, trail));
            preview.selectElement(loop.name(), FILE, SOURCE_BOUNDS);
            shapes.rebuild(members(loop.name(), 0, true));
            shapes.select(shapes.shapes().getFirst().id(), this);
            preview.solvingElements(true, List.of("grade"));
            layout(preview);
            return preview;
          });
    }

    void assertMissingScene() {
      assertEquals(SKY, pane.camera(), "the reported source bounds cannot frame a footprint");
      assertNull(pane.selectionShown());
      assertTrue(pane.footprintSelectionUnavailable().contains("Saved ground height"));
      assertTrue(pane.readoutText().contains("Saved ground height"));
      assertNull(pane.selectionOutOfView());
      pane.showSelectionInView();
      assertEquals(SKY, pane.camera());
      pane.zoomFit();
      assertEquals(SKY, pane.camera());
    }

    void assertMissingSlices() {
      pane.setMode(ViewMode.ELEVATION);
      assertFalse(pane.sliceView().hasOutlineInSlice());
      assertTrue(pane.footprintSelectionUnavailable().contains("Saved ground height"));
      assertTrue(pane.readoutText().contains("Saved ground height"));
      pane.setMode(ViewMode.PLAN);
      pane.sliceView().setLayerY(-53);
      pane.showSelectionInView();
      layout(pane);
      assertNull(pane.footprintSelectionUnavailable());
      assertTrue(pane.sliceView().hasOutlineInSlice());
      assertEquals(-53, pane.sliceView().layerY());
    }

    void assertLoadedReference() {
      assertEquals(-53, pane.sliceView().layerY());
      pane.setMode(ViewMode.SCENE);
      layout(pane);
      assertEquals(SKY, pane.camera(), "a resident tile notification cannot take the camera");
      assertNotNull(pane.selectionOutOfView());
      assertEquals(-60, pane.selectionShown().bottom());
      var authored = (MemberValue.PositionsValue) shapes.currentShape().orElseThrow().value();
      assertEquals(List.of(23L, -35L, 72L), authored.points().stream().map(Point::y).toList());
      pane.showSelectionInView();
      assertTrue(Math.abs(pane.camera().y() + 60) <= 1);
      pane.designLayerShown(false);
      assertNull(pane.footprintSelectionUnavailable());
      pane.zoomFit();
      assertTrue(Math.abs(pane.camera().y() + 60) <= 1);
      pane.cutAbove(-62);
      assertTrue(pane.selectionShown().hiddenByCut(pane.cutRegion()));
      assertEquals(CutRegion.above(-61), pane.selectionShown().revealedFrom(pane.cutRegion()));
      pane.cutAbove(-61);
      assertFalse(pane.selectionShown().hiddenByCut(pane.cutRegion()));
    }

    void assertTopAndSideNavigation() {
      pane.setMode(ViewMode.ELEVATION);
      pane.sliceView().setSectionZ(16);
      layout(pane);
      assertNotNull(pane.selectionOutOfView());
      assertTrue(pane.slicePane().selectionOutsideSlice("Route").contains("Z 10"));
      pane.showSelectionInView();
      assertEquals(10, pane.sliceView().sectionZ());
      pane.sliceView().setSectionZ(7);
      pane.showSelectionInView();
      layout(pane);
      assertTrue(pane.sliceView().hasOutlineInSlice());
      var pixel = pane.sliceView().shapePixel(7.5, -60, 7.5);
      assertTrue(pane.sliceView().drawingBounds().contains(pixel[0], pixel[1]));
    }

    void assertIndependentTopLayers() {
      pane.setMode(ViewMode.PLAN);
      pane.showSelectionInView();
      // Show in view in 3D chose the path's place, so Top opens there rather than at its old -53.
      assertEquals(-60, pane.sliceView().layerY());
      var top = pane.sliceView();
      top.setLayerY(-60);
      assertEquals("grade", top.visible().getFirst().element());
      assertTrue(top.hasOutlineInSlice());
      pane.toggleOutlines();
      assertFalse(top.hasOutlineInSlice());
      assertEquals("grade", top.visible().getFirst().element());
      top.setShown(SchematicView.Role.WRITE, false);
      pane.toggleOutlines();
      assertTrue(top.visible().isEmpty());
      assertTrue(top.hasOutlineInSlice());
      top.setShown(SchematicView.Role.WRITE, true);
      pane.zoomFit();
      layout(pane);
    }

    void assertFiltersAndClearing() {
      pane.toggleOutlines();
      assertFalse(pane.sliceView().hasOutlineInSlice());
      assertTrue(pane.sliceSelectionHiddenByOutlines());
      pane.showSelectionInView();
      assertEquals(7, pane.sliceView().sectionZ());
      pane.toggleOutlines();
      assertTrue(pane.sliceView().hasOutlineInSlice());
      var camera = pane.camera();
      world.use(null);
      assertFalse(pane.sliceView().hasOutlineInSlice());
      assertTrue(pane.footprintSelectionUnavailable().contains("Saved ground height"));
      assertTrue(pane.readoutText().contains("Saved ground height"));
      assertEquals(camera, pane.camera());
      assertEquals(7, pane.sliceView().sectionZ());
      layout(pane);
    }

    void capture(String state) throws Exception {
      View3dPaneTest.write(
          View3dPaneTest.paint(pane), "horizontal-path-" + state + "-" + theme.id());
    }
  }

  private record AcceptedCells(CellRun run) implements SliceSource {
    @Override
    public Slice slice(Plane plane, int at, int limit) {
      return new Slice(at == nearest(plane, at) ? List.of(run) : List.of(), false);
    }

    @Override
    public Optional<Extent> extent() {
      return Optional.of(new Extent(run.x(), run.y(), run.z(), run.lastX(), run.y(), run.z()));
    }

    @Override
    public int nearest(Plane plane, int at) {
      return plane == Plane.LAYER ? run.y() : run.z();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static Declaration declaration(String name, int offset, boolean closed) {
    return OutlineLayer.fromMembers(FILE, members(name, offset, closed));
  }

  private static WorkspaceClient.Members members(String name, int offset, boolean closed) {
    var points =
        new MemberValue.PositionsValue(
            List.of(
                new Point(4 + offset, 23, 4),
                new Point(10 + offset, -35, 4),
                new Point(10 + offset, 72, 10)));
    return members(name, points, closed, "Route");
  }

  private static WorkspaceClient.Members members(
      String name, MemberValue.PositionsValue points, boolean closed, String label) {
    var form = new MemberValue.TextValue(closed ? "loop" : "trail");
    var facts =
        new WorkspaceClient.MemberFacts(
            Optional.of(label),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of(new WorkspaceClient.ChoiceCondition("form", List.of("loop"))),
            true);
    return new WorkspaceClient.Members(
        new Retained(3, "a".repeat(64), Map.of(FILE.toString(), 3), false),
        new WorkspaceClient.ElementRef(name, "route", "example"),
        List.of(
            written("form", MemberType.CHOICE, form),
            written("vertices", MemberType.POSITIONS, points)),
        Map.of(),
        Map.of("vertices", facts),
        List.of());
  }

  private static Member written(String name, MemberType type, MemberValue value) {
    return new Member(
        name, type, true, List.of(), List.of(), Optional.of(new Member.Written(value, RANGE)));
  }

  private static SceneSource terrain(int block) {
    var plateau =
        new PickMeshes.Box(
            2 * 64, (block - 2) * 64, 2 * 64, 22 * 64, (block + 1) * 64, 12 * 64, 0x74826b);
    return PickMeshes.scene(List.of(PickMeshes.tile("saved", 0, 0, List.of(plateau))));
  }

  private static void awaitHeight(Supplier<OptionalLong> height, long expected) throws Exception {
    var result = OptionalLong.empty();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      result = onEdt(height);
      if (result.equals(OptionalLong.of(expected))) return;
      Thread.sleep(5);
    }
    assertEquals(OptionalLong.of(expected), result);
  }

  private static <T> T onEdt(Supplier<T> read) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    return result.get();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
