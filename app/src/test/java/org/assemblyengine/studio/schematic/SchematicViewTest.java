package org.assemblyengine.studio.schematic;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanCells.Cell;
import org.assemblyengine.studio.artifacts.PlanCells.Kind;
import org.assemblyengine.studio.artifacts.PlanCells.Owner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.schematic.SchematicView.WorldPatch;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class SchematicViewTest {
  @Test
  void savedPlanChoosesOccupiedPlanesAndFramesTheirCellsInsteadOfTheOtherLayers() {
    var view = new SchematicView();
    view.setSize(320, 220);
    var plan =
        java.util.stream.IntStream.of(-60, 40, 100)
            .mapToObj(at ->
                new org.assemblyengine.studio.artifacts.PlanCells.Cell(
                    at * 1000,
                    at,
                    at + 7,
                    org.assemblyengine.studio.artifacts.PlanCells.Kind.CONFLICT,
                    null,
                    List.of(),
                    List.of("floor", "wall"),
                    null,
                    null))
            .toList();
    view.setPlanCells(plan);
    assertEquals(40, view.layerY());
    assertEquals(47, view.sectionZ());
    int x = (Viewport.LABEL_WIDTH + 320) / 2, y = (Viewport.LABEL_HEIGHT + 220) / 2;
    assertEquals(plan.get(1), view.markAt(x, y).planCell());
    view.zoomIn();
    view.setLayerY(-60);
    assertEquals(1, view.zoom());
    assertEquals(plan.getFirst(), view.markAt(x, y).planCell());
    view.setMode(SchematicView.Mode.ELEVATION);
    assertEquals(plan.get(1), view.markAt(x, y).planCell());
    view.setLayerY(100);
    view.setMode(SchematicView.Mode.PLAN);
    assertEquals(plan.getLast(), view.markAt(x, y).planCell());
  }

  @Test
  void previewKeepsTabTraversalInBothDirections() {
    var view = new SchematicView();
    assertEquals("Preview", view.getAccessibleContext().getAccessibleName());
    assertTrue(
        view.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
            .contains(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0)));
    assertTrue(
        view.getFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS)
            .contains(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, InputEvent.SHIFT_DOWN_MASK)));
  }

  @Test
  void plannedMarksKeepTheirContractIdentityAndDoNotNavigate() {
    var view = new SchematicView();
    var owner = new Owner("floor", "core:base");
    int x = Integer.MAX_VALUE, z = Integer.MIN_VALUE;
    var write = new Cell(x, 5, z, Kind.WRITE, owner, List.of("other"), List.of(), null, null);
    var conflict =
        new Cell(
            x - 1, 5, z, Kind.CONFLICT, null, List.of(), List.of("floor", "other"), null, null);
    var clear = new Cell(x - 2, 5, z, Kind.CLEAR, null, List.of(), List.of(), null, null);
    var selected = new ArrayList<String>();
    view.onSelect(selected::add);
    view.setPlanCells(List.of(write, clear, conflict));
    assertEquals(5, view.layerY());
    assertEquals(Integer.MIN_VALUE, view.sectionZ());
    assertEquals(3, view.visible().size());
    assertEquals(write, view.visible().getFirst().planCell());
    assertEquals(conflict, view.visible().getLast().planCell());
    assertEquals("", view.visible().getLast().element());
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    assertTrue(selected.isEmpty());
    assertEquals(write, view.selectedPlanCell());
    assertEquals("floor", view.selected());
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    assertEquals(clear, view.selectedPlanCell());
    assertNull(view.selected());
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    assertEquals(conflict, view.selectedPlanCell());
    assertTrue(press(view, KeyEvent.VK_LEFT));
    assertEquals(clear, view.selectedPlanCell());
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    assertEquals(conflict, view.selectedPlanCell());
    assertNull(view.selected());
    view.setShown(Role.CONFLICT, false);
    assertNull(view.selectedPlanCell());
    assertEquals(2, view.visible().size());
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    assertEquals(write, view.selectedPlanCell());
    view.setLayerY(6);
    assertNull(view.selectedPlanCell());
    view.setLayerY(5);
    assertTrue(press(view, KeyEvent.VK_RIGHT));
    view.setSectionZ(0);
    view.setMode(SchematicView.Mode.ELEVATION);
    assertNull(view.selectedPlanCell());
    view.setPlanCells(List.of());
    assertTrue(view.visible().isEmpty());
    assertNull(view.selected());
  }

  private static Cell changed(int x, Kind kind, String from, String to) {
    var before = new PlanCells.Content("minecraft:" + from, Map.of(), null);
    var after = to == null ? null : new PlanCells.Content("minecraft:" + to, Map.of(), null);
    return new Cell(x, 5, 0, kind, null, List.of(), List.of(), before, after);
  }

  /// A saved plan is colored by what happens to the world, as the 3D view outlines it. The design's
  /// own marks say what it asks for and keep their colors.
  @Test
  void aSavedPlansCellsTakeTheColorOfTheirChange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = new SchematicView();
      view.setSize(400, 300);
      view.setPlanCells(
          List.of(
              changed(0, Kind.WRITE, "air", "stone"),
              changed(1, Kind.WRITE, "dirt", "stone"),
              changed(2, Kind.CONFIRM, "stone", "stone")));
      var image = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      view.paint(graphics);
      graphics.dispose();

      assertEquals(
          Set.of(PlanCellFiles.Kind.ADDED, PlanCellFiles.Kind.REPLACED), view.paintedChanges());
      var drawn = new HashSet<Integer>();
      for (int x = 0; x < 400; x++) for (int y = 0; y < 300; y++) drawn.add(image.getRGB(x, y));
      assertTrue(drawn.contains(StudioTheme.color("cad-plan-write").getRGB()));
      assertTrue(drawn.contains(StudioTheme.color("warning-text").getRGB()));
      assertFalse(drawn.contains(StudioTheme.color("danger-text").getRGB()));
    });
  }

  @Test
  void aComparablePlanKeepsAnEmptyCutEvenOutsideTheNewRange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = planView(writeCell(0, 0, 0), writeCell(0, 2, 2), writeCell(0, 4, 4));
      view.setLayerY(2);
      view.zoomIn();
      view.panBy(12, 9);
      var previous = view.shapePixel(0, 2, 2);

      view.setPlanCells(List.of(writeCell(0, 0, 0), writeCell(0, 4, 4)));
      assertEquals(2, view.layerY());
      assertTrue(view.visible().isEmpty());
      assertTrue(view.zoom() > 1);
      assertArrayEquals(previous, view.shapePixel(0, 2, 2), 0.01);

      view.setPlanCells(List.of(writeCell(0, 3, 3), writeCell(0, 4, 4)));
      assertArrayEquals(new int[] {3, 4}, view.yRange());
      assertEquals(2, view.layerY());
      assertTrue(view.visible().isEmpty());
      assertArrayEquals(previous, view.shapePixel(0, 2, 2), 0.01);
    });
  }

  @Test
  void anOverlappingPlanFitsACutWhoseCellsMovedAwayFromItsFrame() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = planView(writeCell(0, 0, 0), writeCell(1000, 4, 0));
      view.zoomIn();
      view.panBy(12, 9);
      var moved = writeCell(1000, 0, 0);
      view.setPlanCells(List.of(moved, writeCell(0, 4, 0)));

      assertEquals(0, view.layerY());
      assertEquals(1, view.zoom());
      assertFitted(view, moved);
    });
  }

  @Test
  void unrelatedPlansFitBothViewsEvenWhenTheirDrawingMarginsOverlap() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = planView(writeCell(0, 1, 1), writeCell(0, 5, 5));
      view.setLayerY(5);
      view.zoomIn();
      view.setMode(Mode.ELEVATION);
      view.setSectionZ(5);
      view.panBy(40, 10);

      var adjacent = writeCell(1, 1, 1);
      view.setPlanCells(List.of(adjacent, writeCell(1, 5, 5)));

      assertEquals(Mode.ELEVATION, view.mode());
      assertEquals(1, view.sectionZ());
      assertFitted(view, adjacent);
      view.setMode(Mode.PLAN);
      assertEquals(1, view.layerY());
      assertEquals(1, view.zoom());
      assertFitted(view, adjacent);
    });
  }

  @Test
  void anEmptyPlanRetiresBothFrames() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var first = writeCell(2, 3, 10);
      var last = writeCell(2, 7, 14);
      var view = planView(first, last);
      view.setLayerY(last.y());
      view.zoomIn();
      view.setMode(Mode.ELEVATION);
      view.setSectionZ(last.z());
      view.panBy(40, 10);

      view.setPlanCells(List.of());
      assertEquals(0, view.layerY());
      assertEquals(0, view.sectionZ());
      assertEquals(1, view.zoom());
      assertTrue(view.visible().isEmpty());

      view.setPlanCells(List.of(first, last));
      assertEquals(first.z(), view.sectionZ());
      assertFitted(view, first);
      view.setMode(Mode.PLAN);
      assertEquals(first.y(), view.layerY());
      assertEquals(1, view.zoom());
      assertFitted(view, first);
    });
  }

  @ParameterizedTest
  @ValueSource(ints = {Integer.MIN_VALUE, Integer.MAX_VALUE})
  void aRevisionRetainsACutAtEitherCoordinateLimit(int limit) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      boolean lowLimit = limit == Integer.MIN_VALUE;
      int inward = lowLimit ? 1 : -1;
      int outwardKeyInTop = lowLimit ? KeyEvent.VK_PAGE_DOWN : KeyEvent.VK_PAGE_UP;
      int inwardKeyInTop = lowLimit ? KeyEvent.VK_PAGE_UP : KeyEvent.VK_PAGE_DOWN;
      int adjacent = limit + inward;
      int farther = limit + 2 * inward;
      var anchor = writeCell(limit, limit, limit);
      var view = planView(anchor, writeCell(limit, farther, farther));
      view.setLayerY(limit);
      view.setSectionZ(limit);
      view.zoomIn();
      var top = view.shapePixel(limit, limit, limit);
      view.setMode(Mode.ELEVATION);
      view.panBy(12, -9);
      var side = view.shapePixel(limit, limit, limit);

      view.setPlanCells(List.of(anchor, writeCell(limit, adjacent, adjacent)));

      int[] range = {Math.min(limit, adjacent), Math.max(limit, adjacent)};
      assertArrayEquals(range, view.yRange());
      assertArrayEquals(range, view.zRange());
      assertEquals(limit, view.layerY());
      assertEquals(limit, view.sectionZ());
      assertArrayEquals(side, view.shapePixel(limit, limit, limit), 0.01);
      assertTrue(press(view, inwardKeyInTop));
      assertEquals(limit, view.sectionZ());
      view.setMode(Mode.PLAN);
      assertArrayEquals(top, view.shapePixel(limit, limit, limit), 0.01);
      assertTrue(press(view, outwardKeyInTop));
      assertEquals(limit, view.layerY());

      view.setPlanCells(
          List.of(writeCell(limit, adjacent, adjacent), writeCell(limit, farther, farther)));
      int[] shortenedRange = {Math.min(adjacent, farther), Math.max(adjacent, farther)};
      assertArrayEquals(shortenedRange, view.yRange());
      assertArrayEquals(shortenedRange, view.zRange());
      assertEquals(limit, view.layerY());
      assertTrue(view.visible().isEmpty());
      assertArrayEquals(top, view.shapePixel(limit, limit, limit), 0.01);
      assertTrue(press(view, outwardKeyInTop));
      assertEquals(limit, view.layerY());
      assertTrue(press(view, inwardKeyInTop));
      assertEquals(adjacent, view.layerY());

      view.setMode(Mode.ELEVATION);
      assertEquals(limit, view.sectionZ());
      assertTrue(view.visible().isEmpty());
      assertArrayEquals(side, view.shapePixel(limit, limit, limit), 0.01);
      assertTrue(press(view, inwardKeyInTop));
      assertEquals(limit, view.sectionZ());
      assertTrue(press(view, outwardKeyInTop));
      assertEquals(adjacent, view.sectionZ());
    });
  }

  private static Cell writeCell(int x, int y, int z) {
    return new Cell(x, y, z, Kind.WRITE, null, List.of(), List.of(), null, null);
  }

  private static SchematicView planView(Cell... cells) {
    var view = new SchematicView();
    view.setSize(320, 220);
    view.setPlanCells(List.of(cells));
    return view;
  }

  private static void assertFitted(SchematicView view, Cell cell) {
    int centerX = (Viewport.LABEL_WIDTH + view.getWidth()) / 2;
    int centerY = (Viewport.LABEL_HEIGHT + view.getHeight()) / 2;
    var center = view.markAt(centerX, centerY);
    assertNotNull(center);
    assertEquals(cell, center.planCell());
  }

  @Test
  void levelPickKeepsTheCellCoordinatesAsItFallsBackFromDesignToWorld() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = new SchematicView();
      view.setSize(420, 320);
      int x = Integer.MAX_VALUE, y = -35, z = Integer.MIN_VALUE;
      view.setSlice(
          new Box(x - 2, -40, z, x, -30, z + 2),
          Map.of("edge", List.of(new Run(y, z, x - 1, 2, "write", "stone"))),
          null);
      view.setMode(SchematicView.Mode.PLAN);
      view.setLayerY(y);
      view.doLayout();
      var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
      view.setWorld(
          List.of(
              new WorldPatch(Integer.MIN_VALUE, z, image, new int[] {90}),
              new WorldPatch(x, z, image),
              new WorldPatch(x, z, image, new int[] {Integer.MIN_VALUE}),
              new WorldPatch(x, z, image, new int[] {Integer.MIN_VALUE + 1}),
              new WorldPatch(x, z, image, new int[] {70})));
      var pixel = view.placementPixel(x, y, z);
      int px = (int) pixel[0], py = (int) pixel[1];
      assertEquals(new Point(x, y, z), view.levelCell(px, py, null));
      view.setShown(Role.WRITE, false);
      assertEquals(
          new Point(x, Integer.MIN_VALUE, z),
          view.levelCell(px, py, (wx, wz) -> fail("A loaded height should take precedence")));
      view.setWorldShown(false);
      assertEquals(new Point(x, -20, z), view.levelCell(px, py, (wx, wz) -> new Point(0, -20, 0)));
    });
  }

  private static boolean press(SchematicView view, int code) {
    var key = javax.swing.KeyStroke.getKeyStroke(code, 0);
    Object binding = view.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(key);
    if (binding == null) return false;
    var action = view.getActionMap().get(binding);
    if (action == null) return false;
    action.actionPerformed(
        new java.awt.event.ActionEvent(
            view, java.awt.event.ActionEvent.ACTION_PERFORMED, binding.toString()));
    return true;
  }

  @Test
  void limitedConflictInspectionExposesStatus() {
    var view = new SchematicView();
    view.setSite(
        List.of(),
        java.util.Map.of(),
        java.util.Collections.nCopies(Overlaps.INPUT_LIMIT + 1, "missing"));
    assertEquals(Overlaps.Status.LIMIT_EXCEEDED, view.conflictStatus());
  }

  @Test
  void emptySiteThenFirstBoxInitializesSliceAndClearsInvalidSelection() {
    var view = new SchematicView();
    view.setSite(List.of(), java.util.Map.of(), List.of());
    view.select("old");
    var box =
        new org.assemblyengine.studio.lsp.LanguageServer.Box(
            0, 3, Integer.MAX_VALUE - 2, 3, 9, Integer.MAX_VALUE);
    var element =
        new org.assemblyengine.studio.lsp.LanguageServer.Element(
            "new", "kind", "component", "path", 0, 0, box);
    view.setSite(List.of(element), java.util.Map.of(), List.of());
    assertEquals(9, view.layerY());
    assertEquals(Integer.MAX_VALUE - 1, view.sectionZ());
    assertNull(view.selected());
  }

  @Test
  void extremeRunsPaintAndHitWithoutWrapping() {
    StudioTheme.install(Theme.DARK);
    var view = new SchematicView();
    view.setSize(200, 120);
    var box =
        new org.assemblyengine.studio.lsp.LanguageServer.Box(
            Integer.MAX_VALUE - 2, 0, 0, Integer.MAX_VALUE, 0, 1);
    var element =
        new org.assemblyengine.studio.lsp.LanguageServer.Element(
            "wide", "kind", "component", "path", 0, 0, box);
    var run = new Run(0, 0, Integer.MAX_VALUE - 1, Integer.MAX_VALUE, "write", "stone");
    view.setSite(List.of(element), java.util.Map.of("wide", List.of(run)), List.of());
    var image =
        new java.awt.image.BufferedImage(200, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    view.paint(graphics);
    graphics.dispose();
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(Viewport.Extent.around(List.of(element)));
    var projected = viewport.project(run, viewport.cell());
    int x = (int) projected.x();
    int y = (int) projected.y();
    assertNotNull(view.markAt(x, y));
    assertNull(view.markAt(x, y + (int) viewport.cell()));
    assertTrue(projected.contains(x, y));
    assertTrue(!projected.contains(x, y + (int) viewport.cell()));
  }

  @Test
  void aRowLaidOverTheBottomKeepsFitsClearOfItAndNeverMovesTheGrid() {
    var view = new SchematicView();
    var box = new org.assemblyengine.studio.lsp.LanguageServer.Box(0, -64, 0, 8, -45, 19);
    // The notice row below the view: a taller row takes the same pixels from the view.
    int[] row = {0};
    int total = 250;
    view.overlaidBottom(() -> row[0]);
    for (var mode : SchematicView.Mode.values()) {
      row[0] = 88;
      view.setSize(420, total - row[0]);
      view.setMode(mode);
      view.fitBounds(box);
      var fitted = view.shapePixel(8, -64, 19);
      assertTrue(fitted[1] < view.getHeight(), "the fit clears the covered strip");
      assertTrue(view.drawingBounds().contains(fitted[0], fitted[1]));
      for (int covered : new int[] {0, 24, 47, 120}) {
        row[0] = covered;
        view.setSize(420, total - covered);
        assertArrayEquals(
            fitted,
            view.shapePixel(8, -64, 19),
            0.001,
            "a row of " + covered + " pixels moved the grid in " + mode);
      }
    }
  }

  @Test
  void aViewTheBuilderLeftComesBackAsTheyLeftIt() {
    var view = new SchematicView();
    var box = new org.assemblyengine.studio.lsp.LanguageServer.Box(0, -64, 0, 8, -45, 19);
    view.setSize(420, 250);
    view.setMode(SchematicView.Mode.PLAN);
    view.fitBounds(box);
    view.zoomAt(2, 200, 100);
    var top = view.shapePixel(4, -50, 7);
    view.setMode(SchematicView.Mode.ELEVATION);
    view.fitBounds(box);
    var side = view.shapePixel(4, -50, 7);
    view.setMode(SchematicView.Mode.PLAN);
    assertArrayEquals(top, view.shapePixel(4, -50, 7), 0.001);
    view.setMode(SchematicView.Mode.ELEVATION);
    assertArrayEquals(side, view.shapePixel(4, -50, 7), 0.001);
  }

  /// A pane that closes before the view stops hearing of its changes, even from inside one.
  @Test
  void aRemovedViewListenerHearsNoMoreChanges() {
    var view = new SchematicView();
    var heard = new ArrayList<String>();
    var removeSelf = new Runnable[1];
    removeSelf[0] =
        view.onViewChange(() -> {
          heard.add("once");
          removeSelf[0].run();
        });
    var removeOther = view.onViewChange(() -> heard.add("other"));
    view.setLayerBelow(true);
    assertEquals(List.of("once", "other"), heard);
    removeOther.run();
    view.setLayerBelow(false);
    assertEquals(List.of("once", "other"), heard);
  }

  @Test
  void aWideSliceFitsBothEndsWithoutChangingTheAvailableLayerRange() {
    var view = new SchematicView();
    view.setSize(200, 120);
    view.setLayerY(7);
    var box =
        new org.assemblyengine.studio.lsp.LanguageServer.Box(-100000, 3, -300, 100000, 9, 300);
    view.setSlice(
        box,
        java.util.Map.of(
            "west",
            List.of(new Run(7, 10, -90000, 1, "write", "stone")),
            "east",
            List.of(new Run(7, 10, 80000, 1, "write", "stone"))),
        null);
    var hit = new java.util.HashSet<String>();
    for (int x = Viewport.LABEL_WIDTH; x < 200; x++) {
      var mark = view.markAt(x, (Viewport.LABEL_HEIGHT + 120) / 2);
      if (mark != null) hit.add(mark.element());
    }
    assertEquals(java.util.Set.of("west", "east"), hit);
    assertArrayEquals(new int[] {3, 9}, view.yRange());
  }

  @Test
  void frameFindsRunFarAcrossCrossRangeExtent() {
    var view = new SchematicView();
    view.setSize(200, 120);
    var box =
        new org.assemblyengine.studio.lsp.LanguageServer.Box(
            Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 0, 0);
    var element =
        new org.assemblyengine.studio.lsp.LanguageServer.Element(
            "far", "kind", "component", "path", 0, 0, box);
    var run = new Run(0, 0, Integer.MAX_VALUE - 1, 2, "write", "stone");
    view.setSite(List.of(element), java.util.Map.of("far", List.of(run)), List.of());
    assertNull(view.markAt(124, 74));
    view.frame("far");
    assertNotNull(view.markAt(124, 74));
  }

  @Test
  void terrainPaintsBeneathTheMarksWithoutBecomingASelectableCell() {
    StudioTheme.install(Theme.DARK);
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(new Viewport.Extent(0, 3, 0, 0, 0, 2));
    var painter = new SchematicPainter(viewport);
    var tile = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    tile.setRGB(0, 0, 0xff846433);
    var blank = new SchematicPainter.Scene(List.of(), java.util.Map.of(), false, false, null, null);
    int x = Viewport.LABEL_WIDTH + 5, y = Viewport.LABEL_HEIGHT + 5;
    int background = paintScene(painter, blank).getRGB(x, y);
    var patches = List.of(new SchematicView.WorldPatch(0, 0, tile));
    painter.setWorld(patches);
    int terrain = paintScene(painter, blank).getRGB(x, y);
    assertTrue(background != terrain);
    painter.setWorldShown(false);
    assertEquals(background, paintScene(painter, blank).getRGB(x, y));
    painter.setWorldShown(true);
    assertEquals(terrain, paintScene(painter, blank).getRGB(x, y), "the projection is retained");
    var mark = new SchematicView.Mark("floor", Role.WRITE, new Run(0, 0, 0, 1, "write", "stone"));
    var marked =
        new SchematicPainter.Scene(List.of(mark), java.util.Map.of(), false, false, null, null);
    assertTrue(terrain != paintScene(painter, marked).getRGB(x, y));
    var view = new SchematicView();
    view.setWorld(patches);
    assertTrue(view.visible().isEmpty());
  }

  @Test
  void ordinaryWriteAndClearPaintTheirDistinctPatterns() {
    StudioTheme.install(Theme.DARK);
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(new Viewport.Extent(0, 3, 0, 0, 0, 2));
    var painter = new SchematicPainter(viewport);
    var write = new Run(0, 0, 0, 3, "write", "stone");
    var clear = new Run(0, 1, 0, 3, "clear", null);
    var marks =
        List.of(
            new SchematicView.Mark("write", Role.WRITE, write),
            new SchematicView.Mark("clear", Role.CLEAR, clear));
    var image =
        new java.awt.image.BufferedImage(200, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    graphics.setClip(0, 0, 200, 120);
    painter.paint(
        graphics, new SchematicPainter.Scene(marks, java.util.Map.of(), false, false, null, null));
    graphics.dispose();
    int x = Viewport.LABEL_WIDTH;
    int y = Viewport.LABEL_HEIGHT;
    int c = (int) viewport.cell();
    assertTrue(image.getRGB(x + c, y + 5) != image.getRGB(x + c + 1, y + 5));
    assertTrue(image.getRGB(x + 5, y + c + 5) != image.getRGB(x + 6, y + c + 5));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void wideRunOutlinesDrawRealEdgesWithoutClosingAtTheClip(Theme theme) {
    StudioTheme.install(theme);
    var viewport = new Viewport(() -> new Dimension(200, 120));
    viewport.setExtent(new Viewport.Extent(0, 3, 0, 0, 0, 2));
    var run = new Run(0, 1, 0, Integer.MAX_VALUE, "write", "stone");
    var mark = new SchematicView.Mark("long run", Role.WRITE, run);
    var scene = new SchematicPainter.Scene(List.of(mark), Map.of(), false, false, null, null);
    var painter = new SchematicPainter(viewport);
    var bounds = viewport.project(run, viewport.cell());
    int top = (int) bounds.y(), middle = top + 5;
    int ink = StudioTheme.color("cad-plan-write").getRGB();

    var left = paintScene(painter, scene);
    assertEquals(ink, left.getRGB((int) bounds.x(), middle));
    assertEquals(ink, left.getRGB(left.getWidth() - 1, top));
    assertNotEquals(ink, left.getRGB(left.getWidth() - 1, middle));

    int rightEdge = 160;
    viewport.panBy(rightEdge - (bounds.x() + bounds.width() - 1), 0);
    var right = paintScene(painter, scene);
    assertEquals(ink, right.getRGB(rightEdge, middle));
    assertEquals(ink, right.getRGB(Viewport.LABEL_WIDTH, top));
    assertNotEquals(ink, right.getRGB(Viewport.LABEL_WIDTH, middle));
  }

  @Test
  void decorationsStayAtTheirProjectedBounds() {
    StudioTheme.install(Theme.DARK);
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(new Viewport.Extent(Integer.MIN_VALUE, Integer.MAX_VALUE, 0, 0, 0, 2));
    var painter = new SchematicPainter(viewport);
    var far = new Run(0, 0, Integer.MAX_VALUE - 1, 2, "write", "stone");
    var farMarks =
        List.of(
            new SchematicView.Mark("far", Role.WRITE, far),
            new SchematicView.Mark("far", Role.CONFLICT, far));
    var empty =
        paintScene(
            painter,
            new SchematicPainter.Scene(List.of(), java.util.Map.of(), false, false, null, null));
    var offscreen =
        paintScene(
            painter,
            new SchematicPainter.Scene(farMarks, java.util.Map.of(), false, false, "far", null));
    for (int y = 0; y < 120; y++) {
      for (int x = 0; x < 200; x++) {
        assertEquals(empty.getRGB(x, y), offscreen.getRGB(x, y));
      }
    }

    viewport.setExtent(new Viewport.Extent(0, 3, 0, 0, 0, 2));
    var near = new Run(0, 1, 1, 1, "write", "stone");
    var nearMarks =
        List.of(
            new SchematicView.Mark("near", Role.WRITE, near),
            new SchematicView.Mark("near", Role.CONFLICT, near));
    var undecorated =
        paintScene(
            painter,
            new SchematicPainter.Scene(
                List.of(nearMarks.get(0)), java.util.Map.of(), false, false, null, null));
    var selected =
        paintScene(
            painter,
            new SchematicPainter.Scene(
                List.of(nearMarks.get(0)), java.util.Map.of(), false, false, "near", null));
    var conflict =
        paintScene(
            painter,
            new SchematicPainter.Scene(nearMarks, java.util.Map.of(), false, false, null, null));
    int x = Viewport.LABEL_WIDTH + (int) viewport.cell() - 3;
    int y = Viewport.LABEL_HEIGHT + (int) viewport.cell() - 3;
    assertTrue(undecorated.getRGB(x, y) != selected.getRGB(x, y));
    int ringX = Viewport.LABEL_WIDTH + (int) viewport.cell() + 5;
    int ringY = Viewport.LABEL_HEIGHT + (int) viewport.cell() - 6;
    assertTrue(undecorated.getRGB(ringX, ringY) != conflict.getRGB(ringX, ringY));
  }

  @Test
  void conflictCodeStaysReadableWhenItsRingIsNearTheRightEdge() {
    StudioTheme.install(Theme.DARK);
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(new Viewport.Extent(0, 3, 0, 0, 0, 2));
    var run = new Run(0, 1, 1, 1, "conflict", "stone");
    var projected = viewport.project(run, viewport.cell(), viewport.originX(), viewport.originY());
    int ringAt = 176;
    viewport.panBy(ringAt - projected.x(), 0);
    var image =
        paintScene(
            new SchematicPainter(viewport),
            new SchematicPainter.Scene(
                List.of(new SchematicView.Mark("near", Role.CONFLICT, run)),
                java.util.Map.of(),
                false,
                false,
                null,
                null));
    int tagFill = StudioTheme.color("danger-bg").getRGB();
    boolean tagLeftOfRing = false;
    for (int y = Viewport.LABEL_HEIGHT; y < image.getHeight() && !tagLeftOfRing; y++)
      for (int x = Viewport.LABEL_WIDTH; x < ringAt; x++)
        if (image.getRGB(x, y) == tagFill) {
          tagLeftOfRing = true;
          break;
        }
    assertTrue(tagLeftOfRing, "The code's tag moves to the clear side of the conflict ring");
  }

  private static java.awt.image.BufferedImage paintScene(
      SchematicPainter painter, SchematicPainter.Scene scene) {
    var image =
        new java.awt.image.BufferedImage(200, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    graphics.setClip(0, 0, 200, 120);
    painter.paint(graphics, scene);
    graphics.dispose();
    return image;
  }

  @Test
  void crossRangeExtentAndClearRunPaintAtSmallSize() {
    StudioTheme.install(Theme.DARK);
    var view = new SchematicView();
    view.setSize(200, 120);
    var box =
        new org.assemblyengine.studio.lsp.LanguageServer.Box(
            Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 0, 1);
    var element =
        new org.assemblyengine.studio.lsp.LanguageServer.Element(
            "wide", "kind", "component", "path", 0, 0, box);
    var clear = new Run(0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE, "clear", null);
    view.setSite(List.of(element), java.util.Map.of("wide", List.of(clear)), List.of());
    var image =
        new java.awt.image.BufferedImage(200, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    view.paint(graphics);
    graphics.dispose();
    var viewport = new Viewport(() -> new java.awt.Dimension(200, 120));
    viewport.setExtent(Viewport.Extent.around(List.of(element)));
    assertEquals(2, viewport.cell());
    assertEquals(4294967300L, viewport.columns());
    assertEquals(Integer.MIN_VALUE, viewport.cellAt(48, 28).x());
  }

  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  /// A view of the demo site's cells at 600 by 400, plan at Y 64.
  private static SchematicView view() {
    StudioTheme.install(Theme.DARK);
    var lsp = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")).lsp();
    var cells = new LinkedHashMap<String, List<Run>>();
    for (var e : lsp.elements()) {
      lsp.elementCells(e.name()).ifPresent(c -> cells.put(e.name(), c.runs()));
    }
    var view = new SchematicView();
    view.setSize(600, 400);
    view.setSite(lsp.elements(), cells, List.of("east_approach"));
    view.setLayerY(64);
    return view;
  }

  /// Moves the pointer to a point and returns what the view reports under it.
  private static SchematicView.Pointer pointAt(SchematicView view, int x, int y) {
    var seen = new SchematicView.Pointer[1];
    view.onPointer(p -> seen[0] = p);
    view.dispatchEvent(new MouseEvent(view, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false));
    return seen[0];
  }

  /// A point over one of an element's runs, found by moving the pointer across the view.
  private static int[] findRun(SchematicView view, String element) {
    for (int y = 30; y < 400; y += 3) {
      for (int x = 50; x < 600; x += 3) {
        var p = pointAt(view, x, y);
        if (p != null && p.mark() != null && p.mark().element().equals(element)) {
          return new int[] {x, y};
        }
      }
    }
    return null;
  }

  private static List<JCheckBoxMenuItem> roleChecks(JPopupMenu menu) {
    var out = new ArrayList<JCheckBoxMenuItem>();
    for (var c : menu.getComponents()) {
      if (c instanceof JCheckBoxMenuItem item) out.add(item);
    }
    return out;
  }

  private static List<String> texts(List<JCheckBoxMenuItem> items) {
    return items.stream().map(JMenuItem::getText).toList();
  }

  private static List<Boolean> checks(List<JCheckBoxMenuItem> items) {
    return items.stream().map(JMenuItem::isSelected).toList();
  }

  /// Top at Y 64 holding only the runs given, with adopted and held cells hidden as the window
  /// opens it.
  private static SchematicView sliceView(Run... runs) {
    StudioTheme.install(Theme.DARK);
    var view = new SchematicView();
    view.setSize(600, 400);
    view.setShown(Role.ADOPT, false);
    view.setShown(Role.HELD, false);
    view.setSlice(new Box(0, 64, 0, 15, 65, 15), Map.of("floor", List.of(runs)), null);
    view.setMode(SchematicView.Mode.PLAN);
    view.setLayerY(64);
    return view;
  }

  private static List<String> labels(JPopupMenu menu) {
    var out = new ArrayList<String>();
    for (var c : menu.getComponents()) {
      if (c instanceof JMenuItem item) {
        out.add(item.getText());
      }
    }
    return out;
  }

  @Test
  void focusedZoomAndStaleMenuUseCurrentActionAvailability() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      var blocked = new boolean[] {false};
      var statuses = new ArrayList<String>();
      view.bindActions(
          new ActionContext() {
            public void run(String id) {
              switch (id) {
                case "view.zoom-in" -> view.zoomIn();
                case "view.zoom-out" -> view.zoomOut();
                case "view.zoom-reset" -> view.fit();
              }
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {
              statuses.add(text);
            }

            public String unavailableReason(String id) {
              return blocked[0] ? "Closed" : null;
            }
          });
      var menu = view.menuAt(60, 40);
      var zoomIn =
          java.util.Arrays.stream(menu.getComponents())
              .filter(c -> c instanceof JMenuItem item && item.getText().equals("Zoom in"))
              .map(c -> (JMenuItem) c)
              .findFirst()
              .orElseThrow();
      view.getActionMap().get("EQUALS").actionPerformed(new ActionEvent(view, 0, ""));
      assertTrue(view.zoom() > 1);
      blocked[0] = true;
      double before = view.zoom();
      var unavailableMenu = view.menuAt(60, 40);
      var unavailableZoom =
          java.util.Arrays.stream(unavailableMenu.getComponents())
              .filter(c -> c instanceof JMenuItem item && item.getText().equals("Zoom in"))
              .map(c -> (JMenuItem) c)
              .findFirst()
              .orElseThrow();
      assertTrue(!unavailableZoom.isEnabled());
      assertEquals("Closed", unavailableZoom.getToolTipText());
      view.getActionMap().get("0").actionPerformed(new ActionEvent(view, 0, ""));
      zoomIn.doClick();
      assertEquals(before, view.zoom());
      assertEquals(List.of("Closed", "Closed"), statuses);
      blocked[0] = false;
      view.getActionMap().get("0").actionPerformed(new ActionEvent(view, 0, ""));
      assertEquals(1.0, view.zoom());
    });
  }

  @Test
  void zoomingKeepsTheCellUnderThePointer() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      var before = pointAt(view, 300, 150);
      view.zoomAt(2.0, 300, 150);
      var after = pointAt(view, 300, 150);
      assertEquals(before.x(), after.x());
      assertEquals(before.z(), after.z());
      assertTrue(view.zoom() > 1.9);
    });
  }

  @Test
  void framingAnElementZoomsInOnIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      view.frame("old_shed");
      assertTrue(view.zoom() > 1, "zoom " + view.zoom());
      view.fit();
      assertEquals(1.0, view.zoom());
    });
  }

  @Test
  void rightClickOnARunActsOnItsElement() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      var deck = findRun(view, "platform_deck");
      assertNotNull(deck, "no point over platform_deck");
      var labels = labels(view.menuAt(deck[0], deck[1]));
      assertTrue(labels.contains("Select platform_deck"), labels.toString());
      // Select tells the window as a click does, so a second item that only highlights is gone.
      assertTrue(labels.stream().noneMatch(l -> l.startsWith("Go to")), labels.toString());
      assertTrue(labels.contains("Frame platform_deck"), labels.toString());
      assertTrue(labels.contains("Show blocks to place"), labels.toString());
      assertTrue(labels.stream().anyMatch(l -> l.startsWith("Side at Z ")), labels.toString());
    });
  }

  @Test
  void aRunsMenuGroupsSelectionGoingToItTheViewThenCopies() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      var deck = findRun(view, "platform_deck");
      var groups = new ArrayList<List<String>>();
      groups.add(new ArrayList<>());
      for (var part : view.menuAt(deck[0], deck[1]).getComponents()) {
        if (part instanceof JPopupMenu.Separator) groups.add(new ArrayList<>());
        else if (part instanceof JMenuItem item) groups.getLast().add(item.getText());
      }
      assertEquals(List.of("Select platform_deck"), groups.get(0));
      assertEquals("Frame platform_deck", groups.get(1).get(0));
      assertTrue(groups.get(1).get(1).startsWith("Side at Z "), groups.toString());
      assertEquals(List.of("Zoom in", "Zoom out", "Fit to site"), groups.get(2));
      assertTrue(groups.get(3).getFirst().startsWith("Show "), groups.toString());
      var copies = groups.getLast();
      assertEquals("Copy element name", copies.get(0));
      assertTrue(copies.get(1).startsWith("Copy position ["), groups.toString());
      assertEquals(5, groups.size(), groups.toString());
    });
  }

  @Test
  void rightClickOnAnEmptyCellOffersTheView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      var labels = labels(view.menuAt(60, 40));
      assertTrue(labels.stream().noneMatch(l -> l.startsWith("Select")), labels.toString());
      assertTrue(labels.contains("Fit to site"), labels.toString());
      // The position is offered as a design file writes one, so it pastes as it is.
      assertTrue(
          labels.stream().anyMatch(l -> l.matches("Copy position \\[-?\\d+, -?\\d+, -?\\d+]")),
          labels.toString());
    });
  }

  @Test
  void aHiddenRoleLeavesTheSliceAndTheMenuOffersItBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      assertTrue(view.visible().stream().anyMatch(m -> m.role() == Role.WRITE));
      view.onRoleActionName(role -> role == Role.WRITE ? "Earthworks Fill" : role.displayName());
      view.setShown(Role.WRITE, false);

      assertTrue(view.visible().stream().noneMatch(m -> m.role() == Role.WRITE));
      var menu = view.menuAt(60, 40);
      for (var item : menu.getComponents()) {
        if (item instanceof javax.swing.JMenuItem toggle
            && "slice.toggle-write".equals(toggle.getClientProperty("studio.actionId"))) {
          assertEquals("Show Earthworks Fill", toggle.getText());
          toggle.doClick();
          assertTrue(view.isShown(Role.WRITE));
          return;
        }
      }
      fail("The hidden role should have its registered action in the menu.");
    });
  }

  /// Which element a click picks at each cell x of row 0, scanning the whole view.
  private static Map<Integer, String> pickedByX(Map<String, List<Run>> cells, List<String> names) {
    var floor = takenElement("floor");
    var gate = takenElement("gate");
    var view = new SchematicView();
    view.setSize(600, 400);
    view.setSite(
        names.stream().map(n -> n.equals("floor") ? floor : gate).toList(), cells, List.of());
    view.setLayerY(64);
    var picked = new java.util.TreeMap<Integer, String>();
    for (int y = 0; y < 400; y += 2) {
      for (int x = 0; x < 600; x += 2) {
        var p = pointAt(view, x, y);
        if (p == null || p.mark() == null) continue;
        assertTrue(p.mark().role() != Role.TAKEN, "a taken mark is never picked");
        picked.put(p.x(), p.mark().element());
      }
    }
    return picked;
  }

  private static org.assemblyengine.studio.lsp.LanguageServer.Element takenElement(String name) {
    return new org.assemblyengine.studio.lsp.LanguageServer.Element(
        name, "cells", "kernel", "site.ae", 0, 3, null, 0, 1);
  }

  @Test
  void aClickOnATakenCellPicksTheElementThatTookItWhateverTheRunOrder() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var kept = new Run(64, 0, 0, 2, "write", "minecraft:stone");
      var lost = new Run(64, 0, 2, 3, "write", "minecraft:stone", "gate");
      var took = new Run(64, 0, 2, 3, "write", "minecraft:air");
      // The taker listed first, the loser listed first, and a loser that lost its whole row.
      var takerFirst = new LinkedHashMap<String, List<Run>>();
      takerFirst.put("gate", List.of(took));
      takerFirst.put("floor", List.of(kept, lost));
      var loserFirst = new LinkedHashMap<String, List<Run>>();
      loserFirst.put("floor", List.of(kept, lost));
      loserFirst.put("gate", List.of(took));
      var wholeRow = new LinkedHashMap<String, List<Run>>();
      wholeRow.put("floor", List.of(new Run(64, 0, 2, 3, "write", "minecraft:stone", "gate")));
      wholeRow.put("gate", List.of(took));

      for (var cells : List.of(takerFirst, loserFirst)) {
        var picked = pickedByX(cells, List.of("floor", "gate"));
        assertEquals("floor", picked.get(0));
        assertEquals("floor", picked.get(1));
        assertEquals("gate", picked.get(2));
        assertEquals("gate", picked.get(4));
      }
      var picked = pickedByX(wholeRow, List.of("floor", "gate"));
      assertEquals(java.util.Set.of("gate"), new java.util.HashSet<>(picked.values()));
    });
  }

  @Test
  void aTakenRunGetsTheTakenRoleAndTheToggleHidesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var floor =
          new org.assemblyengine.studio.lsp.LanguageServer.Element(
              "floor", "cells", "kernel", "site.ae", 0, 3, null, 0, 1);
      var kept = new Run(64, 0, 0, 2, "write", "minecraft:stone");
      var lost = new Run(64, 0, 2, 3, "write", "minecraft:stone", "gate");
      var view = new SchematicView();
      view.setSize(600, 400);
      view.setSite(List.of(floor), Map.of("floor", List.of(kept, lost)), List.of());
      view.setLayerY(64);

      assertEquals(Role.WRITE, Role.of(kept));
      assertEquals(Role.TAKEN, Role.of(lost));
      assertTrue(view.isShown(Role.TAKEN));
      assertEquals(
          List.of(Role.WRITE, Role.TAKEN), view.visible().stream().map(m -> m.role()).toList());

      view.setShown(Role.TAKEN, false);
      assertEquals(List.of(Role.WRITE), view.visible().stream().map(m -> m.role()).toList());
      view.setShown(Role.TAKEN, true);
      assertEquals(2, view.visible().size());
    });
  }

  @Test
  void switchingToSideShowsTheSectionAndFitsTheView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = view();
      view.zoomAt(2.0, 300, 150);

      view.setMode(SchematicView.Mode.ELEVATION);

      assertEquals(SchematicView.Mode.ELEVATION, view.mode());
      assertEquals(1.0, view.zoom());
      assertTrue(view.visible().stream().allMatch(m -> m.run().z() == view.sectionZ()));
      var labels = labels(view.menuAt(60, 40));
      assertTrue(labels.stream().anyMatch(l -> l.startsWith("Top at Y ")), labels.toString());
    });
  }

  @Test
  void pointerOffTheCanvasReportsNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> assertNull(pointAt(view(), 10, 10)));
  }

  @Test
  void aDesignWithoutAdoptedOrHeldCellsIsOfferedNeither() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view =
          sliceView(new Run(64, 0, 0, 4, "clear", "air"), new Run(64, 1, 0, 4, "write", "stone"));
      var wanted = List.of("Show blocks to place", "Show blocks to clear");
      assertEquals(wanted, texts(roleChecks(view.menuAt(60, 40))));
      var run = findRun(view, "floor");
      assertNotNull(run, "no point over floor");
      assertEquals(wanted, texts(roleChecks(view.menuAt(run[0], run[1]))));
    });
  }

  @Test
  void adoptedAndHeldCellsKeepOneCheckedPlaceInTheMenu() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view =
          sliceView(
              new Run(64, 0, 0, 4, "held", "stone"),
              new Run(64, 1, 0, 4, "adopt", "stone"),
              new Run(64, 2, 0, 4, "write", "stone"));
      var wanted =
          List.of(
              "Show blocks to place",
              "Show blocks taken over from the world",
              "Show cells the engine left alone");
      var items = roleChecks(view.menuAt(60, 40));
      assertEquals(wanted, texts(items));
      assertEquals(List.of(true, false, false), checks(items));

      items.get(1).doClick(0);
      assertTrue(view.visible().stream().anyMatch(m -> m.role() == Role.ADOPT));
      items = roleChecks(view.menuAt(60, 40));
      assertEquals(wanted, texts(items));
      assertEquals(List.of(true, true, false), checks(items));

      items.get(1).doClick(0);
      assertTrue(view.visible().stream().noneMatch(m -> m.role() == Role.ADOPT));
      items = roleChecks(view.menuAt(60, 40));
      assertEquals(wanted, texts(items));
      assertEquals(List.of(true, false, false), checks(items));
    });
  }

  @Test
  void aRoleWithNothingInTheSliceStaysAndSaysSo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view =
          sliceView(new Run(64, 0, 0, 4, "write", "stone"), new Run(65, 0, 0, 4, "held", "stone"));
      var items = roleChecks(view.menuAt(60, 40));
      assertEquals(
          List.of("Show blocks to place", "Show cells the engine left alone (none in this layer)"),
          texts(items));
      assertTrue(items.get(1).isEnabled());

      view.onRolesBeyondSlice(() -> Set.of(Role.CLEAR));
      assertEquals(
          List.of(
              "Show blocks to place",
              "Show blocks to clear (none in this layer)",
              "Show cells the engine left alone (none in this layer)"),
          texts(roleChecks(view.menuAt(60, 40))));

      view.setMode(SchematicView.Mode.ELEVATION);
      view.setSectionZ(0);
      assertEquals(
          List.of(
              "Show blocks to place",
              "Show blocks to clear (none in this section)",
              "Show cells the engine left alone"),
          texts(roleChecks(view.menuAt(60, 40))));
    });
  }
}
