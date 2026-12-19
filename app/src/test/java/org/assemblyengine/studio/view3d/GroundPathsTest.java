package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.junit.jupiter.api.Test;

class GroundPathsTest {
  private static final Path FILE = Path.of("trails.ae");
  private static final MemberValue.PositionsValue WRITTEN =
      new MemberValue.PositionsValue(
          List.of(new Point(-3, 43, -4), new Point(0, 9, 1), new Point(0, -12, 1)));

  @Test
  void readsTheKindFootprintInBothSelectedAndReportedGeometry() {
    var reply = members(WRITTEN);
    var selected = new ElementShapes();
    selected.rebuild(reply);
    var reported = OutlineLayer.fromMembers(FILE, reply).values();

    var path = selected.currentShape().orElseThrow();
    assertTrue(path.horizontalPath());
    assertFalse(path.hasFootprintLevel());
    assertEquals(path, reported.getFirst());
    assertSame(WRITTEN, path.value());
    assertSame(WRITTEN, selected.withValue(path.id(), path.value()));

    var xyz = reported.get(1);
    assertFalse(xyz.horizontalPath());
    assertFalse(xyz.footprint());
    assertSame(WRITTEN, xyz.value());

    var box = reported.get(2);
    assertFalse(box.horizontalPath());
    assertTrue(box.footprint());
    assertTrue(box.hasFootprintLevel());
    assertEquals(-45.0, box.footprintY());
  }

  @Test
  void samplesTheExactFaceAtTheNegativeBoundsCenter() throws Exception {
    try (var sampler = new Sampler()) {
      var shapes = OutlineLayer.fromMembers(FILE, members(WRITTEN)).values();
      var gap = pathAt(-2, -1);
      sampler.track(shapes.getFirst(), shapes.get(1), shapes.get(2), gap);
      assertTrue(sampler.height(shapes.getFirst()).isEmpty());
      var tile =
          PickMeshes.tile(
              "ground",
              -64,
              -64,
              List.of(PickMeshes.Box.block(62, -61, 62, 0), PickMeshes.Box.block(63, 10, 63, 0)));
      sampler.show(tile);
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(shapes.getFirst()));
      assertTrue(sampler.height(shapes.get(1)).isEmpty());
      assertTrue(sampler.height(shapes.get(2)).isEmpty());
      assertEquals(WRITTEN, shapes.getFirst().value());
      // No interpolation or borrowing a nearby face across a missing column.
      assertTrue(sampler.height(gap).isEmpty());
    }
  }

  @Test
  void missesSyntheticFloorsFarDetailsAndUnrepresentablePlanes() throws Exception {
    try (var sampler = new Sampler()) {
      var path = pathAt(-2, -2);
      sampler.track(path);
      var floor = groundTile(-64);
      flagAsBackstop(floor);
      var far = withDetail(groundTile(5), TilePlan.SKIN);
      var simplified = withDetail(groundTile(6), 1);
      sampler.show(floor, far, simplified);
      sampler.finishSample();
      assertTrue(sampler.height(path).isEmpty());

      int unit = VertexLayout.UNITS;
      var slab =
          PickMeshes.tile(
              "slab",
              -64,
              -64,
              List.of(
                  new PickMeshes.Box(62 * unit, 0, 62 * unit, 63 * unit, unit / 2, 63 * unit, 0)));
      var exact = groundTile(-61);
      sampler.show(exact, slab, floor, far, simplified);
      sampler.finishSample();
      assertTrue(sampler.height(path).isEmpty());
      sampler.show(exact, floor, far, simplified);
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(path));
    }
  }

  @Test
  void requiresHigherTerrainInEveryColumnAndWithinTheCut() throws Exception {
    try (var sampler = new Sampler()) {
      sampler.select(new Extent(-2, -63, -2, -1, -63, -2));
      sampler.show(groundTile(-61));
      sampler.finishSample();
      assertFalse(sampler.buried(null), "one column is still unknown");

      var levelWithSelection = adjacentGround(-63);
      sampler.show(groundTile(-61), levelWithSelection);
      sampler.finishSample();
      assertFalse(sampler.buried(null), "the selected block's own top is not cover");

      sampler.show(groundTile(-61), adjacentGround(-62));
      sampler.finishSample();
      assertTrue(sampler.buried(null));
      assertFalse(sampler.buried(-62), "the cut removes the highest sampled top");
      assertTrue(sampler.buried(-61));

      sampler.select(new Extent(Integer.MIN_VALUE, -63, -2, Integer.MAX_VALUE, -63, -2));
      assertFalse(sampler.buried(null));
      assertTrue(sampler.worker.jobs.isEmpty(), "an oversized footprint makes no sample demand");
    }
  }

  @Test
  void simplifiedBlendedSyntheticAndPartialFacesDoNotSupplyTerrainEvidence() throws Exception {
    try (var sampler = new Sampler()) {
      sampler.select(new Extent(-2, -63, -2, -2, -63, -2));
      var floor = groundTile(-60);
      flagAsBackstop(floor);
      var skin = withDetail(groundTile(-61), TilePlan.SKIN);
      var block = groundTile(-59);
      var blended =
          new TileMesh(
              block.key(),
              block.detail(),
              block.vertices(),
              block.quadCount(),
              block.quadCount(),
              block.bounds());
      var partial =
          PickMeshes.tile(
              "partial",
              -64,
              -64,
              List.of(
                  new PickMeshes.Box(
                      62 * 64 + 16, -61 * 64, 62 * 64, 63 * 64 - 16, -60 * 64, 63 * 64, 0)));
      sampler.show(floor, skin, blended, partial);
      sampler.finishSample();
      assertFalse(sampler.buried(null));
    }
  }

  @Test
  void aCutoutInTheTextureCannotProveSolidTerrain() {
    var mesh = groundTile(-61);
    var vertices = mesh.vertices();
    for (int at = vertices.position(); at < vertices.limit(); at += TileMesh.VERTEX_BYTES) {
      vertices.putShort(at + VertexLayout.OFFSET_FLAGS, (short) 0);
      short u = vertices.getShort(at) == 62 * VertexLayout.UNITS ? 0 : (short) 0xffff;
      vertices.putShort(at + VertexLayout.OFFSET_UV, u);
    }
    var column = new GroundPaths.Column(-2, -2);
    var demand = Map.of(column, Set.of(mesh));
    var pixels = ByteBuffer.allocateDirect(8);
    pixels.put(3, (byte) 255);
    var cutout = new TextureAtlas("cutout", 2, 1, pixels, "cutout", 1, 1);
    var result = GroundColumns.sample(demand, cutout, () -> false).get(column);
    assertEquals(OptionalLong.of(-60), result.path());
    assertTrue(result.terrain().isEmpty());

    var opaquePixels = ByteBuffer.allocateDirect(8);
    opaquePixels.put(3, (byte) 255).put(7, (byte) 255);
    var opaque = new TextureAtlas("opaque", 2, 1, opaquePixels);
    assertEquals(
        OptionalLong.of(-60),
        GroundColumns.sample(demand, opaque, () -> false).get(column).terrain());
  }

  @Test
  void aLateSampleCannotDescribeAReplacementTerrainOrSelection() throws Exception {
    try (var sampler = new Sampler()) {
      var first = new Extent(-2, -63, -2, -2, -63, -2);
      sampler.select(first);
      var higher = groundTile(-61);
      sampler.show(higher);
      var oldTerrain = sampler.takeWork();
      sampler.show(groundTile(-63));
      sampler.finishSample(oldTerrain);
      sampler.finishSample();
      assertFalse(sampler.buried(null));

      sampler.show(higher);
      var oldSelection = sampler.takeWork();
      sampler.select(new Extent(-1, -63, -2, -1, -63, -2));
      sampler.finishSample(oldSelection);
      sampler.finishSample();
      assertFalse(sampler.buried(null));
      sampler.select(first);
      sampler.finishSample();
      assertTrue(sampler.buried(null));
      SwingUtilities.invokeAndWait(() -> sampler.world.show(List.of(higher)));
      assertTrue(sampler.buried(null), "republishing the same mesh keeps current evidence");
      SwingUtilities.invokeAndWait(() -> sampler.world.show(List.of(groundTile(-63))));
      assertFalse(sampler.buried(null), "replacement retires evidence before notification");
    }
  }

  @Test
  void handlesExtremeCoordinatesAndFacesOverhangingTheirTile() throws Exception {
    try (var sampler = new Sampler()) {
      var acrossWorld =
          path(
              new MemberValue.PositionsValue(
                  List.of(
                      new Point(Long.MIN_VALUE, 4, Long.MIN_VALUE),
                      new Point(Long.MAX_VALUE, 8, Long.MAX_VALUE))));
      var outside = pathAt(Long.MAX_VALUE, Long.MIN_VALUE);
      var acrossTile = pathAt(Integer.MAX_VALUE + 1L, 0);
      var empty = path(new MemberValue.PositionsValue(List.of()));
      sampler.track(acrossWorld, outside, acrossTile, empty);
      int origin = Integer.MAX_VALUE;
      var tile =
          PickMeshes.tile("overhang", origin, -64, List.of(PickMeshes.Box.block(1, 40, 64, 0)));
      var overhang =
          new TileMesh(
              tile.key(),
              tile.detail(),
              tile.vertices(),
              tile.quadCount(),
              new Bounds(origin, -64, 40, 41, origin, origin + 64L, -64, 1));
      var atMinusOne =
          PickMeshes.tile("center", -64, -64, List.of(PickMeshes.Box.block(63, -61, 63, 0)));
      sampler.show(overhang, atMinusOne);
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(acrossWorld));
      assertEquals(OptionalLong.of(41), sampler.height(acrossTile));
      assertTrue(sampler.height(outside).isEmpty());
      assertTrue(sampler.height(empty).isEmpty());
    }
  }

  @Test
  void tracksDemandAndReusesColumnResultsAcrossUnrelatedChanges() throws Exception {
    try (var sampler = new Sampler()) {
      var path = pathAt(-2, -2);
      var sameColumn = path(WRITTEN);
      var original = groundTile(-61);
      var unrelated =
          PickMeshes.tile("another tile", 64, 0, List.of(PickMeshes.Box.block(1, 2, 1, 0)));
      // Any attempt to read this unreachable tile's vertices fails.
      unrelated.vertices().limit(0);
      sampler.show(original, unrelated);
      assertTrue(sampler.worker.jobs.isEmpty(), "no footprint has requested a column");
      assertTrue(sampler.height(path).isEmpty());
      assertEquals(0, sampler.world.reads.get());
      assertTrue(sampler.worker.jobs.isEmpty(), "an untracked lookup doesn't start work");

      sampler.track(path);
      assertEquals(1, sampler.worker.jobs.size());
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(path));

      // Probe the cache independently of the normal immutable-buffer contract.
      flagAsBackstop(original);
      sampler.show(original);
      assertTrue(sampler.worker.jobs.isEmpty(), "removing a distant tile should leave the plane");
      assertEquals(OptionalLong.of(-60), sampler.height(sameColumn));
      sampler.track(sameColumn);
      assertTrue(sampler.worker.jobs.isEmpty(), "a new shape at the same column keeps the sample");
      assertEquals(OptionalLong.of(-60), sampler.height(sameColumn));
      sampler.show();
      assertTrue(sampler.height(sameColumn).isEmpty());
      assertTrue(sampler.worker.jobs.isEmpty(), "there is no matching resident tile");
      sampler.show(groundTile(-61));
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(sameColumn));
    }
  }

  @Test
  void aDraftWithoutAnOutlineLosesAndRecoversItsPlaneWithResidentTerrain() throws Exception {
    try (var sampler = new Sampler()) {
      var column = GroundPaths.Column.center(WRITTEN.points());
      assertEquals(new GroundPaths.Column(-2, -2), column);
      sampler.draft(column);
      sampler.show(groundTile(-61));
      assertTrue(sampler.height(column).isEmpty());
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(column));

      sampler.show();
      assertTrue(sampler.height(column).isEmpty());
      sampler.show(groundTile(-52));
      sampler.finishSample();
      assertEquals(OptionalLong.of(-51), sampler.height(column));

      sampler.draft(null);
      assertTrue(sampler.height(column).isEmpty());
      assertTrue(sampler.worker.jobs.isEmpty());
    }
  }

  @Test
  void clearingDraftDemandKeepsSharedAndInFlightOutlineSamples() throws Exception {
    try (var sampler = new Sampler()) {
      var outline = path(WRITTEN);
      var shared = GroundPaths.Column.center(WRITTEN.points());
      var draft = new GroundPaths.Column(-1, -1);
      sampler.track(outline);
      sampler.draft(draft);
      sampler.show(
          PickMeshes.tile(
              "ground",
              -64,
              -64,
              List.of(PickMeshes.Box.block(62, -61, 62, 0), PickMeshes.Box.block(63, -52, 63, 0))));
      sampler.draft(null);
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(outline));
      assertTrue(sampler.height(draft).isEmpty());
      sampler.draft(shared);
      assertEquals(OptionalLong.of(-60), sampler.height(shared));
      sampler.draft(null);
      assertEquals(OptionalLong.of(-60), sampler.height(shared));
      assertTrue(sampler.worker.jobs.isEmpty());
    }
  }

  @Test
  void draftChangesNotifyWhenTheyObserveASceneReplacementBeforeRefresh() throws Exception {
    try (var sampler = new Sampler()) {
      var outline = path(WRITTEN);
      var retained = GroundPaths.Column.center(WRITTEN.points());
      sampler.track(outline);
      sampler.show(groundTile(-61));
      sampler.finishSample();
      assertDraftReplacement(sampler, retained, retained, -51);
      assertDraftReplacement(sampler, retained, new GroundPaths.Column(-1, -1), -41);
      assertDraftReplacement(sampler, retained, null, -31);
    }
  }

  private static void assertDraftReplacement(
      Sampler sampler, GroundPaths.Column retained, GroundPaths.Column draft, int block)
      throws Exception {
    int before = onEdt(() -> sampler.changes);
    SwingUtilities.invokeAndWait(() -> {
      sampler.world.show(List.of(groundTile(block)));
      sampler.ground.trackDraft(draft);
      assertTrue(sampler.ground.height(retained).isEmpty());
      sampler.ground.refresh();
      assertEquals(before, sampler.changes, "Draft updates do not call observers recursively");
    });
    SwingUtilities.invokeAndWait(() -> assertEquals(before + 1, sampler.changes));
    sampler.finishSample();
    assertEquals(OptionalLong.of(block + 1), sampler.height(retained));
    SwingUtilities.invokeAndWait(() -> assertEquals(before + 2, sampler.changes));
  }

  @Test
  void aReplacementRetiresThePlaneAndRejectsAQueuedAnswerForTheSameColumn() throws Exception {
    try (var sampler = new Sampler()) {
      var path = pathAt(-2, -2);
      sampler.track(path);
      sampler.show(groundTile(-61));
      sampler.finishSample();
      assertEquals(OptionalLong.of(-60), sampler.height(path));

      sampler.show(groundTile(-55));
      assertTrue(sampler.height(path).isEmpty(), "the prior plane was retired synchronously");
      var outdated = sampler.takeWork();
      // Queue the answer while EDT delivery is blocked. Change the input before publication,
      // without the scene notification, so publication must also check the current meshes.
      SwingUtilities.invokeAndWait(() -> {
        runWorker(outdated);
        sampler.world.show(List.of(groundTile(-49)));
      });
      SwingUtilities.invokeAndWait(() -> {});
      assertTrue(sampler.height(path).isEmpty());
      sampler.finishSample();
      assertEquals(OptionalLong.of(-48), sampler.height(path));
    }
  }

  @Test
  void editingExtentRechecksThePlaneAndDisposalDropsPendingResults() throws Exception {
    try (var sampler = new Sampler()) {
      var path = pathAt(-2, -2);
      sampler.track(path);
      sampler.show(groundTile(-61));
      sampler.finishSample();
      SwingUtilities.invokeAndWait(() ->
          sampler.ground.track(
              Stream.of(path), new Span(new Point(-8, -64, -8), new Point(0, 12, 0))));
      assertTrue(sampler.height(path).isEmpty());
      var lastJob = sampler.takeWork();
      SwingUtilities.invokeAndWait(() -> {
        runWorker(lastJob);
        sampler.ground.close();
      });
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(2, sampler.changes, "The extent retired the prior plane before disposal");
      assertTrue(sampler.height(path).isEmpty());
      assertTrue(sampler.worker.isShutdown());
    }
  }

  @Test
  void sceneNotificationsRefreshTheSharedPlaneWithoutMovingTheCameraOrCut() throws Exception {
    var world = new SwitchingScene(null);
    var resident = new ResidentScene(List.of(groundTile(15)));
    var camera = new Camera(-2, -55, -2, 1, 0.6, 24);
    var declaration = OutlineLayer.fromMembers(FILE, members(WRITTEN));
    var path = declaration.values().getFirst();
    var pane = new View3dPane[1];
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        world.use(resident);
        pane[0] = new View3dPane(world, ignored -> {}, camera);
        pane[0].setSize(640, 480);
        pane[0].useOutlines(List.of(declaration));
        pane[0].selectElement(declaration.name(), declaration.file(), null);
        pane[0].moveTo(camera);
        pane[0].setMode(ViewMode.PLAN);
        pane[0].sliceView().setLayerY(-17);
        assertTrue(
            pane[0].footprintHeight(path).isEmpty(), "proposed cells are in a separate layer");
        resident.show(List.of(groundTile(-61)));
      });
      awaitHeight(pane[0], path, -60);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(camera, pane[0].camera());
        assertEquals(-17, pane[0].sliceView().layerY());
        var replacement = new ResidentScene(List.of(groundTile(15)));
        replacement.show(List.of(groundTile(-32)));
        world.use(replacement);
        pane[0].pointerSceneChanged();
        assertTrue(pane[0].footprintHeight(path).isEmpty());
      });
      awaitHeight(pane[0], path, -31);
      SwingUtilities.invokeAndWait(() -> world.use(null));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane[0].footprintHeight(path).isEmpty());
        assertEquals(camera, pane[0].camera());
        assertEquals(-17, pane[0].sliceView().layerY());
        pane[0].close();
        world.use(resident);
      });
      SwingUtilities.invokeAndWait(() -> assertTrue(pane[0].footprintHeight(path).isEmpty()));
    } finally {
      if (pane[0] != null) SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void runWorker(Runnable task) {
    var worker = Thread.ofPlatform().start(task);
    try {
      worker.join();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private static void awaitHeight(View3dPane pane, Shape path, long height) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      if (onEdt(() -> pane.footprintHeight(path)).equals(OptionalLong.of(height))) return;
      Thread.sleep(5);
    }
    assertEquals(OptionalLong.of(height), onEdt(() -> pane.footprintHeight(path)));
  }

  private static <T> T onEdt(Supplier<T> read) throws Exception {
    var value = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> value.set(read.get()));
    return value.get();
  }

  private static TileMesh groundTile(int topBlock) {
    return PickMeshes.tile("ground", -64, -64, List.of(PickMeshes.Box.block(62, topBlock, 62, 0)));
  }

  private static TileMesh adjacentGround(int topBlock) {
    return PickMeshes.tile(
        "adjacent", -64, -64, List.of(PickMeshes.Box.block(63, topBlock, 62, 0)));
  }

  private static void flagAsBackstop(TileMesh mesh) {
    var vertices = mesh.vertices();
    for (int at = vertices.position(); at < vertices.limit(); at += TileMesh.VERTEX_BYTES) {
      int flags = at + VertexLayout.OFFSET_FLAGS;
      vertices.putShort(flags, (short) (vertices.getShort(flags) | VertexLayout.FLAG_BACKSTOP));
    }
  }

  private static TileMesh withDetail(TileMesh mesh, int detail) {
    return new TileMesh(mesh.key(), detail, mesh.vertices(), mesh.quadCount(), mesh.bounds());
  }

  private static Shape pathAt(long x, long z) {
    return path(new MemberValue.PositionsValue(List.of(new Point(x, 0, z))));
  }

  private static Shape path(MemberValue.PositionsValue points) {
    return OutlineLayer.fromMembers(FILE, members(points)).values().getFirst();
  }

  private static WorkspaceClient.Members members(MemberValue.PositionsValue points) {
    return new WorkspaceClient.Members(
        new Retained(1, "test", Map.of(FILE.toString(), 1), false),
        new WorkspaceClient.ElementRef("south", "trail", "example"),
        List.of(
            written("route", MemberType.POSITIONS, points),
            written("xyz", MemberType.POSITIONS, points),
            written(
                "area",
                MemberType.BOX,
                new MemberValue.BoxValue(new Span(new Point(-3, -70, -4), new Point(0, 2, 1)))),
            written("level", MemberType.INTEGER, new MemberValue.IntegerValue(-45))),
        Map.of(),
        Map.of(
            "route", facts(true, Optional.empty()),
            "area", facts(true, Optional.empty()),
            "level", facts(false, Optional.of("y"))),
        List.of());
  }

  private static Member written(String name, MemberType type, MemberValue value) {
    return new Member(
        name,
        type,
        true,
        List.of(),
        List.of(),
        Optional.of(new Member.Written(value, new Range(new Position(1, 0), new Position(1, 20)))));
  }

  private static WorkspaceClient.MemberFacts facts(boolean footprint, Optional<String> coordinate) {
    return new WorkspaceClient.MemberFacts(
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        coordinate,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        footprint);
  }

  private static final class Sampler implements AutoCloseable {
    final ManualWorker worker = new ManualWorker();
    final GroundPaths ground = new GroundPaths(worker);
    final ResidentScene world = new ResidentScene(List.of());
    int changes;

    Sampler() throws Exception {
      SwingUtilities.invokeAndWait(() -> ground.connect(world, () -> changes++, () -> {}));
    }

    void track(Shape... shapes) throws Exception {
      SwingUtilities.invokeAndWait(() -> ground.track(Stream.of(shapes), null));
    }

    void draft(GroundPaths.Column column) throws Exception {
      SwingUtilities.invokeAndWait(() -> ground.trackDraft(column));
    }

    void select(Extent footprint) throws Exception {
      SwingUtilities.invokeAndWait(() -> ground.trackSelection(footprint));
    }

    boolean buried(Integer cut) throws Exception {
      var region = cut == null ? null : CutRegion.above(cut);
      return onEdt(() -> ground.selectionBelowTerrain(region));
    }

    void show(TileMesh... meshes) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        world.show(List.of(meshes));
        ground.refresh();
      });
    }

    OptionalLong height(Shape shape) throws Exception {
      return onEdt(() -> ground.height(shape));
    }

    OptionalLong height(GroundPaths.Column column) throws Exception {
      return onEdt(() -> ground.height(column));
    }

    Runnable takeWork() throws Exception {
      return onEdt(worker.jobs::removeFirst);
    }

    void finishSample() throws Exception {
      finishSample(takeWork());
    }

    void finishSample(Runnable work) throws Exception {
      work.run();
      SwingUtilities.invokeAndWait(() -> {});
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(ground::close);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (InvocationTargetException failed) {
        throw new AssertionError(failed.getCause());
      }
    }
  }

  private static final class ManualWorker extends AbstractExecutorService {
    final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private boolean closed;

    @Override
    public void execute(Runnable work) {
      jobs.addLast(work);
    }

    @Override
    public void shutdown() {
      closed = true;
    }

    @Override
    public List<Runnable> shutdownNow() {
      shutdown();
      var dropped = List.copyOf(jobs);
      jobs.clear();
      return dropped;
    }

    @Override
    public boolean isShutdown() {
      return closed;
    }

    @Override
    public boolean isTerminated() {
      return closed && jobs.isEmpty();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) {
      return isTerminated();
    }
  }

  private static final class ResidentScene implements SceneSource {
    private final List<Runnable> listeners = new ArrayList<>();
    private final List<TileMesh> design;
    private volatile List<TileMesh> world = List.of();
    private final AtomicInteger reads = new AtomicInteger();

    ResidentScene(List<TileMesh> design) {
      this.design = design;
    }

    void show(List<TileMesh> next) {
      world = next;
      listeners.forEach(Runnable::run);
    }

    @Override
    public List<TileMesh> meshes() {
      reads.incrementAndGet();
      return world;
    }

    @Override
    public List<TileMesh> designMeshes() {
      return design;
    }

    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }
}
