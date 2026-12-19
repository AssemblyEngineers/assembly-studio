package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The pane's modes without a GPU: Top and Side read their cells a slice at a time with no cap of
/// the schematic's, a click selects the run's element, the profile draws the lines it is given, and
/// see-through is a state of the pane.
class ModesTest {
  /// A source of runs held in a list, which answers a slice as the design layer does.
  private static final class ListSource implements SliceSource {
    private final List<CellRun> runs;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    ListSource(List<CellRun> runs) {
      this.runs = runs;
    }

    @Override
    public Slice slice(Plane plane, int at, int limit) {
      var found = new ArrayList<CellRun>();
      for (var run : runs) {
        if ((plane == Plane.LAYER ? run.y() : run.z()) != at) continue;
        if (found.size() >= limit) return new Slice(found, true);
        found.add(run);
      }
      return new Slice(found, false);
    }

    @Override
    public Optional<Extent> extent() {
      if (runs.isEmpty()) return Optional.empty();
      int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
      int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
      for (var run : runs) {
        minX = Math.min(minX, run.x());
        maxX = Math.max(maxX, run.lastX());
        minY = Math.min(minY, run.y());
        maxY = Math.max(maxY, run.y());
        minZ = Math.min(minZ, run.z());
        maxZ = Math.max(maxZ, run.z());
      }
      return Optional.of(new Extent(minX, minY, minZ, maxX, maxY, maxZ));
    }

    @Override
    public int nearest(Plane plane, int middle) {
      return runs.stream()
          .map(r -> plane == Plane.LAYER ? r.y() : r.z())
          .min(
              java.util.Comparator.<Integer>comparingLong(at -> Math.abs((long) at - middle))
                  .thenComparingInt(Integer::intValue))
          .orElse(middle);
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  private static CellRun run(String element, int x, int y, int z, int length, CellRun.Kind kind) {
    return new CellRun(x, y, z, length, kind, List.of(element), "minecraft:stone");
  }

  /// `count` single cell runs on one layer, in rows of a hundred.
  private static List<CellRun> layer(int count, int y) {
    var runs = new ArrayList<CellRun>();
    for (int i = 0; i < count; i++)
      runs.add(run("floor", (i % 100) * 2, y, i / 100, 1, CellRun.Kind.WRITE));
    return runs;
  }

  @BeforeEach
  void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static View3dPane pane(SliceSource source) throws Exception {
    var holder = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      holder[0] = new View3dPane(new TestScene(), text -> {});
      holder[0].setSize(800, 520);
      layoutAll(holder[0]);
      holder[0].useSlices(source);
    });
    return holder[0];
  }

  private static void layoutAll(java.awt.Component component) {
    component.doLayout();
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  @Test
  void topDrawsPastTheSchematicsRunCapWithNoCap() throws Exception {
    // The schematic refuses a site over 4,096 runs.
    var pane = pane(new ListSource(layer(10_000, 64)));
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> {
      assertEquals(ViewMode.PLAN, pane.mode());
      assertEquals(10_000, pane.slicePane().view().visible().size());
      assertFalse(pane.slicePane().showsEmpty());
      assertFalse(pane.readoutText().contains("more than"));
    });
    onEdt(pane::close);
  }

  @Test
  void aSliceOverTheLimitSaysSoOnTheReadoutAndDrawsTheLimit() throws Exception {
    var pane = pane(new ListSource(layer(SlicePane.RUN_LIMIT + 5, 64)));
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> {
      assertEquals(SlicePane.RUN_LIMIT, pane.slicePane().view().visible().size());
      assertTrue(
          pane.readoutText().contains("This layer holds more than 50,000 runs"),
          pane.readoutText());
    });
    onEdt(pane::close);
  }

  @Test
  void sideOpensAtAnOccupiedMiddleSectionAndKeepsTheBuildersFrameWhenTheSliderMoves()
      throws Exception {
    var runs = new ArrayList<CellRun>();
    for (int z = 0; z < 4; z++)
      for (int y = 0; y < 3; y++) runs.add(run("wall" + z, 0, y, z, 5, CellRun.Kind.WRITE));
    var pane = pane(new ListSource(runs));
    onEdt(() -> pane.setMode(ViewMode.ELEVATION));
    onEdt(() -> {
      var view = pane.slicePane().view();
      assertEquals(SchematicView.Mode.ELEVATION, view.mode());
      assertEquals(1, view.sectionZ());
      assertEquals(3, view.visible().size());
      view.zoomIn();
      assertTrue(view.zoom() > 1);
      double zoomed = view.zoom();
      view.setSectionZ(2);
      assertEquals(zoomed, view.zoom(), "the slider moves the section, not the builder's frame");
      assertEquals(3, view.visible().size());
      assertTrue(view.visible().stream().allMatch(m -> m.element().equals("wall2")));
      assertEquals("Side at Z 2", view.getAccessibleContext().getAccessibleDescription());
    });
    onEdt(pane::close);
  }

  @Test
  void anEmptyReplacementDoesNotEraseTheRetainedSliceDuringACompile() throws Exception {
    var runs = new ArrayList<>(List.of(run("bridge", 8, -40, 110, 4, CellRun.Kind.WRITE)));
    var source = new ListSource(runs);
    var pane = pane(source);
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        pane.updating(true);
        runs.clear();
        source.listeners.forEach(Runnable::run);
        pane.sliceView()
            .setLayerBelow(!pane.sliceView().layerBelow()); // Requests an immediate reread.
        assertEquals("bridge", pane.sliceView().visible().getFirst().element());
        assertFalse(pane.slicePane().showsEmpty());
        pane.updating(false);
        assertTrue(pane.slicePane().showsEmpty());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void aSourceChangeReadsTheSliceAgain() throws Exception {
    var runs = new ArrayList<>(layer(3, 5));
    var source = new ListSource(runs);
    var pane = pane(source);
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> assertEquals(3, pane.slicePane().view().visible().size()));
    runs.addAll(layer(7, 5).subList(3, 7));
    source.listeners.forEach(Runnable::run);
    long deadline = System.currentTimeMillis() + 5_000;
    int[] seen = {0};
    while (seen[0] != 7 && System.currentTimeMillis() < deadline) {
      onEdt(() -> seen[0] = pane.slicePane().view().visible().size());
      Thread.sleep(20);
    }
    assertEquals(7, seen[0]);
    onEdt(pane::close);
  }

  @Test
  void aFilterChangeKeepsTheQueuedSourceRefresh() throws Exception {
    var runs = new ArrayList<>(List.of(run("old", 0, 5, 2, 3, CellRun.Kind.WRITE)));
    var source = new ListSource(runs);
    var pane = pane(source);
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        runs.set(0, run("new", 0, 5, 2, 3, CellRun.Kind.CLEAR));
        source.listeners.forEach(Runnable::run);
        SwingUtilities.invokeLater(() -> pane.runSliceFilter("slice.toggle-write"));
      });
      awaitVisibleElements(pane, List.of("new"));
      onEdt(() -> assertFalse(pane.sliceView().isShown(SchematicView.Role.WRITE)));
    } finally {
      onEdt(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void conflictEvidenceCanBeRevealedAndClearedOverRetainedCells(Theme theme) throws Exception {
    onEdt(() -> StudioTheme.install(theme));
    var runs = new ArrayList<>(List.of(run("floor", 0, 5, 2, 3, CellRun.Kind.WRITE)));
    var source = new ListSource(runs);
    var pane = pane(source);
    var overlap = new LanguageServer.Run(5, 2, 8, 2, "conflict", null);
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        var view = pane.sliceView();
        pane.runSliceFilter("slice.toggle-conflict");
        pane.updating(true);
        assertEquals(SchematicView.RevealResult.SHOWN, pane.showConflict("wall", List.of(overlap)));
        assertTrue(view.isShown(SchematicView.Role.CONFLICT));
        assertEquals(List.of("floor", "wall"), visibleElements(pane));
        pane.clearConflict();
        assertEquals(List.of("floor"), visibleElements(pane));
        assertEquals(SchematicView.RevealResult.SHOWN, pane.showConflict("wall", List.of(overlap)));
        pane.updating(false);
        runs.set(0, run("deck", 0, 5, 2, 3, CellRun.Kind.WRITE));
        source.listeners.forEach(Runnable::run);
      });
      awaitVisibleElements(pane, List.of("deck", "wall"));
      onEdt(() -> {
        pane.useSlices(null);
        assertTrue(visibleElements(pane).isEmpty());
        assertFalse(pane.hasNearestDesignLayer());
        assertEquals(SchematicView.RevealResult.SHOWN, pane.showConflict("wall", List.of(overlap)));
        pane.runSliceFilter("slice.toggle-conflict");
        layoutAll(pane);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane), "preview-conflict-filter-" + theme.id());
      onEdt(() -> {
        var show = noticeButton(pane.slicePane().sliceNotice(), "slice.toggle-conflict");
        assertNotNull(show);
        assertTrue(show.isVisible());
        assertTrue(visibleElements(pane).isEmpty());
        show.doClick(0);
        assertEquals(List.of("wall"), visibleElements(pane));
        var frame = pane.sliceView().rememberSlice(SchematicView.Mode.PLAN, true).frame();
        assertTrue(frame.minX() <= overlap.x() && frame.maxX() >= overlap.lastX());
        layoutAll(pane);
      });
      var revealed = View3dPaneTest.paint(pane);
      onEdt(() ->
          assertEquals(
              1 << SchematicView.Role.CONFLICT.ordinal(), pane.sliceView().paintedRoles()));
      View3dPaneTest.write(revealed, "preview-conflict-revealed-" + theme.id());
    } finally {
      onEdt(pane::close);
    }
  }

  private static void awaitVisibleElements(View3dPane pane, List<String> expected)
      throws Exception {
    var visible = new AtomicReference<List<String>>();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    do {
      onEdt(() -> visible.set(visibleElements(pane)));
      if (expected.equals(visible.get())) return;
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    assertEquals(expected, visible.get());
  }

  private static List<String> visibleElements(View3dPane pane) {
    return pane.sliceView().visible().stream().map(SchematicView.Mark::element).toList();
  }

  @Test
  void resettingFiltersRestoresTheAuthoredOutlineOnTheHeldCut() throws Exception {
    var pane = pane(new ListSource(List.of(run("grade", 4, -60, 4, 2, CellRun.Kind.WRITE))));
    try {
      onEdt(() -> {
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        pane.setMode(ViewMode.PLAN);
        var view = pane.sliceView();
        assertTrue(view.hasOutlineInSlice());
        pane.toggleOutlines();
        assertFalse(view.hasOutlineInSlice());

        pane.updating(true);
        pane.runSliceFilter("slice.reset-filters");
        assertTrue(pane.outlinesShown());
        assertTrue(view.hasOutlineInSlice());
        assertEquals(-60, view.layerY());
        assertEquals(List.of("grade"), visibleElements(pane));
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void withNoCellsPlanSaysWhy() throws Exception {
    var pane = pane(null);
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> {
      assertTrue(pane.slicePane().showsEmpty());
      assertTrue(pane.slicePane().emptyReason().contains("engine"));
      assertFalse(pane.slicePane().emptyReason().contains("world snapshot"));
    });
    onEdt(pane::close);
  }

  @Test
  void fitFromAnEmptyLayerKeepsTheCutAndNearestLayerMovesIt() throws Exception {
    var runs = new ArrayList<>(layer(1, 5));
    runs.addAll(layer(1, 9));
    var pane = pane(new ListSource(runs));
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        pane.sliceView().setLayerY(7);
        assertTrue(pane.sliceView().visible().isEmpty());
        pane.sliceView().zoomIn();
        assertTrue(pane.sliceView().zoom() > 1);
        pane.zoomFit();
        assertEquals(1, pane.sliceView().zoom());
        assertEquals(7, pane.sliceView().layerY());
        assertTrue(pane.sliceView().visible().isEmpty());
        pane.showNearestDesignLayer();
        assertEquals(5, pane.sliceView().layerY());
        assertFalse(pane.sliceView().visible().isEmpty());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void historicalPlanKeepsItsCutsSeparateFromTheDesigns() throws Exception {
    var pane = pane(new ListSource(List.of(run("wall", 0, 5, 2, 3, CellRun.Kind.WRITE))));
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        var slice = pane.sliceView();
        slice.panBy(12, 7);
        var top = slice.shapePixel(1, 5, 2);
        pane.setMode(ViewMode.ELEVATION);
        slice.panBy(20, 14);
        var side = slice.shapePixel(1, 5, 2);
        pane.showPlanCells(
            List.of(
                new PlanCells.Cell(
                    4, 7, 9, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null),
                new PlanCells.Cell(
                    4, 10, 12, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null)));
        slice.setSectionZ(12);
        pane.setMode(ViewMode.PLAN);
        slice.setLayerY(10);
        pane.setMode(ViewMode.ELEVATION);
        assertEquals(12, slice.sectionZ());
        assertEquals(10, slice.layerY());
        pane.clearPlanCells();
        assertEquals(2, slice.sectionZ());
        assertEquals(5, slice.layerY());
        assertArrayEquals(side, slice.shapePixel(1, 5, 2), 0.01);
        pane.setMode(ViewMode.PLAN);
        assertArrayEquals(top, slice.shapePixel(1, 5, 2), 0.01);
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void savedPlanNavigationLeavesTheFirstLiveCutsForTheArrivingDesign() throws Exception {
    var pane = pane(null);
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        pane.showPlanCells(
            List.of(
                new PlanCells.Cell(
                    4, 7, 9, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null)));
        var view = pane.sliceView();
        view.setLayerY(6);
        pane.showNearestChangedLayer();
        assertEquals(7, view.layerY());
        pane.setMode(ViewMode.PROFILE);
        pane.useSlices(new ListSource(List.of(run("floor", 0, 18, 26, 3, CellRun.Kind.WRITE))));
        pane.clearPlanCells();

        pane.setMode(ViewMode.ELEVATION);
        assertEquals(26, view.sectionZ());
        assertEquals("floor", view.visible().getFirst().element());
        pane.setMode(ViewMode.PLAN);
        assertEquals(18, view.layerY());
        assertEquals("floor", view.visible().getFirst().element());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void leavingThePlanRestoresTheCurrentDesignSelectionWithTheChosenFilters() throws Exception {
    var pane =
        pane(
            new ListSource(
                List.of(
                    run("floor", 0, 5, 2, 3, CellRun.Kind.WRITE),
                    run("opening", 5, 5, 2, 1, CellRun.Kind.CLEAR))));
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        pane.selectElement("floor", new LanguageServer.Box(0, 5, 2, 2, 5, 2));
        pane.showPlanCells(
            List.of(
                new PlanCells.Cell(
                    4, 7, 9, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null)));
        pane.selectElement("opening", new LanguageServer.Box(5, 5, 2, 5, 5, 2));
        pane.runSliceFilter("slice.toggle-write");
        assertTrue(visibleElements(pane).isEmpty());

        pane.setMode(ViewMode.ELEVATION);
        pane.clearPlanCells();
        assertEquals("opening", pane.sliceView().selected());
        assertEquals(List.of("opening"), visibleElements(pane));
        pane.setMode(ViewMode.PLAN);
        assertEquals("opening", pane.sliceView().selected());
        assertEquals(List.of("opening"), visibleElements(pane));
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void aSavedPlanKeepsItsTopAndSideFramesAndOffersAJumpFromAnEmptyCut() throws Exception {
    var pane = pane(null);
    try {
      onEdt(() -> {
        var camera = new Camera(4, 8, 9, 0.8, 0.3, 20);
        pane.moveTo(camera);
        pane.setMode(ViewMode.PLAN);
        pane.showPlanCells(
            List.of(
                new PlanCells.Cell(
                    4, 7, 9, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null),
                new PlanCells.Cell(
                    6, 10, 12, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null)));
        var slice = pane.sliceView();
        slice.zoomIn();
        slice.panBy(12, 7);
        double[] top = slice.shapePixel(4, 7, 9);
        pane.setMode(ViewMode.ELEVATION);
        slice.zoomIn();
        slice.panBy(20, 14);
        double[] side = slice.shapePixel(4, 7, 9);
        pane.setMode(ViewMode.SCENE);
        assertEquals(camera, pane.camera());
        pane.setMode(ViewMode.PLAN);
        assertArrayEquals(top, slice.shapePixel(4, 7, 9), 0.01);
        pane.setMode(ViewMode.ELEVATION);
        assertArrayEquals(side, slice.shapePixel(4, 7, 9), 0.01);

        slice.setSectionZ(10);
        assertTrue(slice.visible().isEmpty());
        assertTrue(pane.hasNearestChangedLayer());
        var jump = noticeButton(pane.slicePane().sliceNotice(), "view.nearest-changed-layer");
        assertNotNull(jump);
        jump.doClick(0);
        assertEquals(9, slice.sectionZ());
        assertEquals(1, slice.visible().size());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void selectionStaysOnTheChosenLayerUntilShowInViewAndFiltersOfferRecovery() throws Exception {
    var pane =
        pane(
            new ListSource(
                List.of(
                    run("base", 0, 62, 0, 2, CellRun.Kind.WRITE),
                    run("canopy", 0, 88, 0, 2, CellRun.Kind.WRITE))));
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        var slice = pane.sliceView();
        slice.setLayerY(62);
        pane.selectElement("canopy", new LanguageServer.Box(0, 88, 0, 1, 88, 0));
        assertEquals(62, slice.layerY());
        assertEquals("canopy", pane.selectionOutOfView());
        assertEquals(
            "canopy is outside Y 62. Show it at Y 88.",
            pane.slicePane().selectionOutsideSlice("canopy"));

        pane.showSelectionInView();
        assertEquals(88, slice.layerY());
        slice.setShown(SchematicView.Role.WRITE, false);
        assertTrue(slice.visible().isEmpty());
        assertFalse(pane.hasNearestDesignLayer());
        var showWrites = noticeButton(pane.slicePane().sliceNotice(), "slice.toggle-write");
        assertNotNull(showWrites);
        showWrites.doClick(0);
        assertEquals(88, slice.layerY());
        assertEquals("canopy", slice.visible().getFirst().element());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  private static JButton noticeButton(Component component, String actionId) {
    if (component instanceof JButton button
        && actionId.equals(button.getClientProperty("studio.actionId"))) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var button = noticeButton(child, actionId);
        if (button != null) return button;
      }
    return null;
  }

  @Test
  void anOffSliceSelectionLeavesTheSliceRecoveryAndSolveOwnerAvailable() throws Exception {
    var pane =
        pane(
            new ListSource(
                List.of(
                    run("base", 0, 62, 0, 2, CellRun.Kind.WRITE),
                    run("canopy", 0, 88, 0, 2, CellRun.Kind.WRITE))));
    try {
      onEdt(() -> {
        pane.previewTools(new JPanel());
        pane.designFacts(DesignState.Facts.empty().withEngine(DesignState.Engine.READY));
        pane.setMode(ViewMode.PLAN);
        pane.sliceView().setLayerY(70);
        pane.selectElement("canopy", new LanguageServer.Box(0, 88, 0, 1, 88, 0));

        assertEquals("canopy", pane.selectionOutOfView());
        assertNotNull(noticeButton(pane, "view.nearest-design-layer"));
        assertEquals(70, pane.sliceView().layerY());
        pane.solvingElements(true, List.of("grade"));
        assertNotNull(noticeButton(pane, "scene.go-to-solving-element"));
        assertEquals(70, pane.sliceView().layerY());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void the3dNoticeNamesTheCutawayAndHiddenDesignWithoutMovingTheCamera() throws Exception {
    var pane = pane(null);
    try {
      onEdt(() -> {
        var camera = pane.camera();
        pane.selectElement("canopy", new LanguageServer.Box(0, 88, 0, 1, 88, 0));
        pane.cutAbove(70);
        var notice = componentNamed(pane, "previewOutOfView", JTextArea.class);
        assertNotNull(notice);
        assertEquals(
            "The 3D cutaway at Y 70 hides canopy, which starts at Y 88.", notice.getText());
        pane.designLayerShown(false);
        assertEquals(
            "The design layer is hidden and the 3D cutaway at Y 70 is below canopy.",
            notice.getText());
        assertEquals(camera, pane.camera());
        assertEquals(CutRegion.above(70), pane.cutRegion());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  private static <T extends Component> T componentNamed(
      Component component, String name, Class<T> type) {
    if (type.isInstance(component) && name.equals(component.getName())) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var match = componentNamed(child, name, type);
        if (match != null) return match;
      }
    return null;
  }

  @Test
  void clickingARunSelectsItsElementAndLeavesOthersAlone() throws Exception {
    var runs = new ArrayList<CellRun>();
    runs.add(run("alpha", 0, 5, 0, 4, CellRun.Kind.WRITE));
    runs.add(run("beta", 10, 5, 0, 4, CellRun.Kind.WRITE));
    runs.add(run("gamma", 10, 5, 3, 4, CellRun.Kind.CLEAR));
    var pane = pane(new ListSource(runs));
    var picked = new CopyOnWriteArrayList<String>();
    pane.onElementPick(picked::add);
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> {
      clickOn(pane, "beta");
      clickOn(pane, "gamma");
    });
    assertEquals(List.of("beta", "gamma"), picked);
    // Choosing from elsewhere marks the run without reporting it back.
    onEdt(() -> pane.selectElement("alpha"));
    assertEquals(List.of("beta", "gamma"), picked);
    onEdt(() -> assertEquals("alpha", pane.slicePane().view().selected()));
    onEdt(pane::close);
  }

  // Moves over the view until the readout names the element under the pointer, then clicks there.
  private static void clickOn(View3dPane pane, String element) {
    var view = pane.slicePane().view();
    var underMouse = new java.util.concurrent.atomic.AtomicReference<SchematicView.Pointer>();
    view.onPointer(underMouse::set);
    for (int y = 40; y < view.getHeight(); y += 2) {
      for (int x = 60; x < view.getWidth(); x += 2) {
        view.dispatchEvent(mouse(view, MouseEvent.MOUSE_MOVED, x, y));
        var pointer = underMouse.get();
        if (pointer != null && pointer.mark() != null && element.equals(pointer.mark().element())) {
          view.dispatchEvent(mouse(view, MouseEvent.MOUSE_PRESSED, x, y));
          view.dispatchEvent(mouse(view, MouseEvent.MOUSE_RELEASED, x, y));
          return;
        }
      }
    }
    throw new AssertionError("No run of " + element + " under the pointer anywhere in the view.");
  }

  private static MouseEvent mouse(java.awt.Component source, int id, int x, int y) {
    return new MouseEvent(
        source, id, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1);
  }

  @Test
  void conflictAndAdoptRunsAreDrawnAsTheirOwnKinds() throws Exception {
    var runs =
        List.of(
            run("a", 0, 5, 0, 3, CellRun.Kind.WRITE),
            new CellRun(0, 5, 1, 3, CellRun.Kind.CONFLICT, List.of("a", "b"), null),
            new CellRun(0, 5, 2, 3, CellRun.Kind.ADOPT, List.of("b"), null));
    var pane = pane(new ListSource(runs));
    onEdt(() -> pane.setMode(ViewMode.PLAN));
    onEdt(() -> {
      pane.sliceView().setShown(SchematicView.Role.ADOPT, true);
      var kinds =
          pane.slicePane().view().visible().stream()
              .map(m -> m.role())
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(
          java.util.Set.of(
              SchematicView.Role.WRITE, SchematicView.Role.CONFLICT, SchematicView.Role.ADOPT),
          kinds);
    });
    onEdt(pane::close);
  }

  // ---- profile ----

  @Test
  void theProfileDrawsTheLinesItIsGivenAndSaysWhenThereAreNone() throws Exception {
    var pane = pane(null);
    onEdt(() -> pane.setMode(ViewMode.PROFILE));
    onEdt(() -> {
      assertTrue(pane.profileView().showsEmpty(), "no source, no lines");
      assertTrue(pane.readoutText().contains("No profile lines"));
    });
    var feeder = new TestProfile();
    onEdt(() -> pane.useProfile(feeder));
    var image = new BufferedImage(600, 300, BufferedImage.TYPE_INT_RGB);
    onEdt(() -> {
      assertFalse(pane.profileView().showsEmpty());
      assertEquals(3, pane.profileView().series().size());
      assertTrue(pane.readoutText().contains("3 profile lines"));
      var view = pane.profileView();
      view.setSize(600, 300);
      layoutAll(view);
      var g = image.createGraphics();
      view.paint(g);
      g.dispose();
    });
    // Each line draws in its own color, and the first is the accent.
    Color accent = StudioTheme.color("accent-text");
    Color write = StudioTheme.color("cad-plan-write");
    assertTrue(contains(image, accent), "the first line is drawn");
    assertTrue(contains(image, write), "the second line is drawn");

    feeder.set(List.of());
    onEdt(() -> {
      assertTrue(pane.profileView().showsEmpty(), "a change in the feeder is drawn");
      assertTrue(pane.readoutText().contains("No profile lines"));
    });
    onEdt(pane::close);
  }

  private static boolean contains(BufferedImage image, Color color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++)
        if (image.getRGB(x, y) == (color.getRGB() | 0xff000000)) return true;
    return false;
  }

  @Test
  void recordedProfileRetainsItsGroundDistances() throws Exception {
    onEdt(() -> {
      var ground = new TestProfile().lines().getFirst();
      assertEquals(Math.hypot(40, 10) + 80, ground.points().get(3).distance(), 1e-9);
      assertEquals(92, ground.points().get(3).height());
    });
    assertEquals(50, ProfileView.niceStep(240, 6));
  }

  // ---- see-through ----

  @Test
  void seeThroughTogglesAndReturnsToTheSceneWhenSwitchedOn() throws Exception {
    var pane = pane(null);
    onEdt(() -> {
      assertFalse(pane.isSeeThrough());
      pane.setMode(ViewMode.PLAN);
      pane.setSeeThrough(true);
      assertTrue(pane.isSeeThrough());
      assertEquals(ViewMode.SCENE, pane.mode(), "it has no meaning in the other modes");
      pane.setSeeThrough(false);
      assertFalse(pane.isSeeThrough());
    });
    onEdt(pane::close);
  }

  @Test
  void seeThroughChangesWhatTheRendererDraws() throws Exception {
    var holder = new View3dPane[1];
    onEdt(() -> holder[0] = View3dPaneTest.sized(new TestScene()));
    var pane = holder[0];
    try {
      View3dPaneTest.awaitFrame(pane);
      // From inside the scene, where terrain lies between the camera and what is beyond it.
      onEdt(() -> pane.moveTo(new Camera(0, 1, 0, 0.6, 0.5, 20)));
      // At rest, the frame of the last change has reached the pane, so the paint shows it.
      assertTrue(pane.awaitRest(View3dPaneTest.WAIT_MILLIS), "the move was drawn");
      var solid = View3dPaneTest.paint(pane);
      onEdt(() -> pane.setSeeThrough(true));
      assertTrue(pane.awaitRest(View3dPaneTest.WAIT_MILLIS), "see-through was drawn");
      var seen = View3dPaneTest.paint(pane);
      View3dPaneTest.write(seen, "view3d-see-through-dark");
      int differing = 0;
      for (int y = 0; y < solid.getHeight(); y += 2)
        for (int x = 0; x < solid.getWidth(); x += 2)
          if (solid.getRGB(x, y) != seen.getRGB(x, y)) differing++;
      assertNotEquals(0, differing, "terrain near the target is drawn differently");
    } finally {
      onEdt(pane::close);
    }
  }
}
