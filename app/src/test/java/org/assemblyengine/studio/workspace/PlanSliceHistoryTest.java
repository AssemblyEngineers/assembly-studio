package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.plan.ArtifactBrowserTest.named;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanCells.Cell;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.preview.DemoSlices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanSliceHistoryTest {
  private static final String DETAILS = "scene.plan-cell-details";
  private static final String COPY_POSITION = "view.copy-position";
  private static final int POST_SECTION = 99;
  private static final int CANOPY_LAYER = 88;
  private static final int POST_X = 10;

  @TempDir Path temporary;

  @Test
  void historyKeepsBothFramesThroughRevisionsAndRestoresTheWorkingDesign() throws Exception {
    var site = demoSite("first");
    var older = writePlan(site, 66, CANOPY_LAYER);
    var revised = writePlan(site, 70, CANOPY_LAYER);
    var original = PlanInspection.inspect(site, older);
    assertEquals(31, original.cells().cells().size(), original.reason());
    var revision = PlanInspection.inspect(site, revised);
    assertEquals(27, revision.cells().cells().size(), revision.reason());

    var view = open(site);
    try {
      var copied = new ArrayList<String>();
      var design = onEdt(() -> frameDesign(view));
      selectPlan(view, older);
      var side =
          onEdt(() -> {
            var frame = framePlan(view, POST_SECTION);
            assertSelectedCell(view, view.previewSlice().visible().getFirst().planCell());
            view.clipboard(copied::add);
            pointAtSelectedCell(view.previewSlice());
            MenuBars.dispatch(view, COPY_POSITION);
            assertEquals(List.of("[10, 66, 99]"), copied);
            return frame;
          });
      selectPlan(view, revised);
      var top =
          onEdt(() -> {
            assertEquals(POST_SECTION, slider(view).getValue());
            assertPlanFrame(view, ViewMode.ELEVATION, "post", side);
            assertEquals(70, lowestVisibleLayer(view));
            assertNoPlanCell(view);
            assertFalse(view.view3dPane().readoutText().contains("Y 66"));
            assertNotNull(view.unavailableReason(COPY_POSITION));
            MenuBars.dispatch(view, COPY_POSITION);
            assertEquals(List.of("[10, 66, 99]"), copied);
            assertTarget(view, revised, revision.version());
            selectWithArrow(view.previewSlice());
            assertEquals(70, view.previewSlice().selectedPlanCell().y());
            assertSelectedCell(view, view.previewSlice().visible().getFirst().planCell());
            view.run("scene.mode-plan");
            return framePlan(view, CANOPY_LAYER);
          });
      selectPlan(view, older);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(CANOPY_LAYER, slider(view).getValue());
        assertPlanFrame(view, ViewMode.PLAN, "canopy", top);
        view.run("scene.mode-elevation");
        assertEquals(POST_SECTION, slider(view).getValue());
        assertPlanFrame(view, ViewMode.ELEVATION, "post", side);
        assertEquals(66, lowestVisibleLayer(view));
        assertEquals(design, workingSlices(view));
        view.run("view.zoom-reset");
        assertEquals(1, view.previewSlice().zoom());
        assertEquals(POST_SECTION, slider(view).getValue());
        assertTarget(view, older, original.version());
        assertEquals(design, workingSlices(view));
        selectWithArrow(view.previewSlice());
        pointAtSelectedCell(view.previewSlice());
        assertNull(view.unavailableReason(COPY_POSITION));
        view.reveal("east_approach");
        assertNull(view.unavailableReason("go.select-element-in-preview"));
        view.run("go.select-element-in-preview");
        assertTrue(!view.previewData().isPlanShowing());
        assertNoPlanCell(view);
        assertNotNull(view.unavailableReason(COPY_POSITION));
        assertEquals(design, workingSlices(view));
        assertTrue(
            view.previewSlice().visible().stream().allMatch(mark -> mark.planCell() == null));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aShorterPlanKeepsTheInspectedLayerUntilTheKeyboardJump() throws Exception {
    var site = demoSite("site");
    var older = writePlan(site, 66, CANOPY_LAYER);
    int raisedCanopy = CANOPY_LAYER + 1;
    var revised = writePlan(site, 70, raisedCanopy);
    var view = open(site);
    try {
      selectPlan(view, revised);
      var top =
          onEdt(() -> {
            view.run("scene.mode-plan");
            WorkspaceModesTest.layoutAll(view);
            return framePlan(view, raisedCanopy);
          });
      selectPlan(view, older);
      SwingUtilities.invokeAndWait(() -> {
        WorkspaceModesTest.layoutAll(view);
        assertEquals(ViewMode.PLAN, view.view3dPane().mode());
        assertEquals(raisedCanopy, view.previewSlice().layerY());
        assertEquals(raisedCanopy, slider(view).getValue());
        assertTrue(view.previewSlice().visible().isEmpty());
        assertFrame(view.previewSlice(), top);
        assertTrue(
            hasVisibleText(
                view.view3dPane(), "No planned cells at Y 89. The nearest are at Y 88."));
        assertTrue(hasVisibleText(view.view3dPane(), "Jump to Y 88"));
      });
      ReviewScreenshotTest.shootEveryTheme(
          "plan-history-empty-cut", view, new Dimension(1200, 800));
      SwingUtilities.invokeAndWait(() -> {
        String nearest = "view.nearest-changed-layer";
        assertNull(view.unavailableReason(nearest));
        CommandPaletteTest.chooseWithoutShortcut(view, nearest);
        assertEquals(CANOPY_LAYER, slider(view).getValue());
        assertEquals(CANOPY_LAYER, view.previewSlice().layerY());
        assertEquals(9, view.previewSlice().visible().size());
        assertTrue(
            view.previewSlice().visible().stream()
                .allMatch(mark -> mark.element().equals("canopy")));
        assertNotNull(view.unavailableReason(nearest));
        assertFalse(hasVisibleText(view.view3dPane(), "Jump to Y 88"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void selectionFollowsTheSavedPlanAcrossViewAndWorldSnapshotChanges() throws Exception {
    var site = demoSite("site");
    var plan = writePlan(site, 66, CANOPY_LAYER);
    var view = open(site);
    try {
      selectPlan(view, plan);
      SwingUtilities.invokeAndWait(() -> {
        var pane = view.view3dPane();
        var slice = view.previewSlice();
        view.run("scene.mode-elevation");
        slider(view).setValue(POST_SECTION);
        view.run("scene.mode-plan");
        slider(view).setValue(66);
        var cell = slice.visible().getFirst().planCell();
        cellMouseEvent(slice, cell, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1);
        cellMouseEvent(slice, cell, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1);
        assertSelectedCell(view, cell);

        view.run("scene.mode-elevation");
        assertSelectedCell(view, cell);
        pointAtSelectedCell(slice);
        assertNull(view.unavailableReason(COPY_POSITION));

        view.run("scene.mode-3d");
        assertEquals(cell, slice.selectedPlanCell());
        assertFalse(cellDetails(pane).isVisible());
        assertNotNull(view.unavailableReason(DETAILS));
        assertFalse(pane.readoutText().contains("Owner: post"));
        assertNull(view.unavailableReason(COPY_POSITION), "A view switch keeps the last position");
        view.run("scene.mode-plan");
        assertSelectedCell(view, cell);

        // Replacing the live snapshot's source leaves the saved plan's claims intact.
        pane.pickNote(null);
        pane.useSlices(new DemoSlices());
        assertSelectedCell(view, cell);
        assertNotNull(view.unavailableReason(COPY_POSITION));
        view.run("view.zoom-in");
        slice.panBy(12, 8);
        assertSelectedCell(view, cell);

        slider(view).setValue(67);
        assertNoPlanCell(view);
        selectWithArrow(slice);
        assertEquals(67, slice.selectedPlanCell().y());
        view.run("slice.toggle-write");
        assertNoPlanCell(view);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void openingAnotherSiteStartsWithItsOwnPlanFrame() throws Exception {
    var firstSite = demoSite("first");
    var secondSite = demoSite("second");
    var firstPlan = writePlan(firstSite, 66, CANOPY_LAYER);
    var secondPlan = writePlan(secondSite, 70, CANOPY_LAYER);
    var first = open(firstSite);
    try {
      selectPlan(first, firstPlan);
      var side =
          onEdt(() -> {
            first.run("scene.mode-elevation");
            return framePlan(first, POST_SECTION);
          });
      var second = open(secondSite);
      try {
        selectPlan(second, secondPlan);
        SwingUtilities.invokeAndWait(() -> {
          second.run("scene.mode-elevation");
          assertEquals(100, slider(second).getValue());
          assertEquals(1, second.previewSlice().zoom());
          assertPlanFrame(first, ViewMode.ELEVATION, "post", side);
        });
      } finally {
        SwingUtilities.invokeAndWait(second::dispose);
      }
    } finally {
      SwingUtilities.invokeAndWait(first::dispose);
    }
  }

  private Path demoSite(String name) throws IOException {
    return WorkspaceTestSupport.copyDemoSite(
        Files.createDirectory(temporary.resolve(name)), "neotrains-east");
  }

  @AfterEach
  void unlinkDemoRecordings() throws IOException {
    try (var paths = Files.walk(temporary, 2)) {
      for (var link : paths.filter(Files::isSymbolicLink).toList()) Files.delete(link);
    }
  }

  private static WorkspaceView open(Path site) throws Exception {
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(DemoSite.open(site));
        });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(1200, 800);
      view.run("view.plan");
      WorkspaceModesTest.layoutAll(view);
      view.previewSlice().setSize(640, 500);
    });
    return view;
  }

  private static void selectPlan(WorkspaceView view, String id) throws Exception {
    var rows = onEdt(() -> named(view.planPane(), JList.class, "planRecords"));
    awaitState(() -> rowIndex(rows, id) >= 0, "the plan history row for " + id);
    SwingUtilities.invokeAndWait(() -> {
      rows.clearSelection();
      rows.setSelectedIndex(rowIndex(rows, id));
    });
    awaitState(() -> view.previewData().isPlan(id), "plan cells from history for " + id);
  }

  private static int rowIndex(JList<?> rows, String id) {
    for (int index = 0; index < rows.getModel().getSize(); index++) {
      if (PlanTestHooks.isRow(rows.getModel().getElementAt(index), id)) return index;
    }
    return -1;
  }

  private static JSlider slider(WorkspaceView view) {
    return named(view.view3dPane(), JSlider.class, "previewCutSlider");
  }

  private static boolean hasVisibleText(Component component, String text) {
    if (!component.isVisible()) return false;
    if (component instanceof JLabel label) return text.equals(label.getText());
    if (component instanceof JButton button) return text.equals(button.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) if (hasVisibleText(child, text)) return true;
    return false;
  }

  private static JButton cellDetails(Container parent) {
    for (var child : parent.getComponents()) {
      if (child instanceof JButton button
          && DETAILS.equals(button.getClientProperty("studio.actionId"))) return button;
      if (child instanceof Container nested) {
        var found = cellDetails(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void assertSelectedCell(WorkspaceView view, Cell expected) {
    var pane = view.view3dPane();
    assertNotNull(expected);
    assertEquals(expected, view.previewSlice().selectedPlanCell());
    assertTrue(cellDetails(pane).isVisible());
    assertNull(view.unavailableReason(DETAILS));
    assertTrue(pane.readoutText().contains(SchematicView.planCellDescription(expected)));
  }

  private static void assertNoPlanCell(WorkspaceView view) {
    assertNull(view.previewSlice().selectedPlanCell());
    assertFalse(cellDetails(view.view3dPane()).isVisible());
    assertNotNull(view.unavailableReason(DETAILS));
    assertFalse(view.view3dPane().readoutText().contains("Owner: post"));
  }

  private static void pointAtSelectedCell(SchematicView slice) {
    var selected = slice.selectedPlanCell();
    assertNotNull(selected);
    cellMouseEvent(slice, selected, MouseEvent.MOUSE_MOVED, MouseEvent.NOBUTTON);
  }

  private static void cellMouseEvent(SchematicView slice, Cell cell, int eventId, int button) {
    var pixel = slice.placementPixel(cell.x(), cell.y(), cell.z());
    slice.dispatchEvent(
        new MouseEvent(slice, eventId, 0, 0, (int) pixel[0], (int) pixel[1], 0, false, button));
  }

  private static void selectWithArrow(SchematicView slice) {
    slice.getActionMap().get("RIGHT").actionPerformed(null);
  }

  private record WorkingSlices(SiteState.Slice top, SiteState.Slice side) {}

  private static WorkingSlices workingSlices(WorkspaceView view) {
    return new WorkingSlices(
        view.view3dPane().rememberSlice(Mode.PLAN),
        view.view3dPane().rememberSlice(Mode.ELEVATION));
  }

  private static WorkingSlices frameDesign(WorkspaceView view) {
    view.run("scene.mode-plan");
    slider(view).setValue(slider(view).getMinimum());
    view.run("view.zoom-in");
    view.previewSlice().panBy(18, -10);
    view.run("scene.mode-elevation");
    slider(view).setValue(slider(view).getMaximum());
    view.run("view.zoom-in");
    view.previewSlice().panBy(-14, 9);
    return workingSlices(view);
  }

  private record Frame(double zoom, double[] post, double[] canopy) {
    static Frame capture(SchematicView slice) {
      return new Frame(
          slice.zoom(),
          slice.shapePixel(POST_X, 76, POST_SECTION),
          slice.shapePixel(POST_X + 2, CANOPY_LAYER, POST_SECTION + 2));
    }
  }

  private static Frame framePlan(WorkspaceView view, int cut) {
    slider(view).setValue(cut);
    view.run("view.zoom-in");
    var slice = view.previewSlice();
    slice.panBy(21, -15);
    selectWithArrow(slice);
    assertNotNull(slice.selectedPlanCell());
    return Frame.capture(slice);
  }

  private static void assertPlanFrame(
      WorkspaceView view, ViewMode mode, String element, Frame expected) {
    assertEquals(mode, view.view3dPane().mode());
    assertEquals(mode == ViewMode.PLAN ? Mode.PLAN : Mode.ELEVATION, view.previewSlice().mode());
    assertFrame(view.previewSlice(), expected);
    assertTrue(
        view.previewSlice().visible().stream().anyMatch(mark -> mark.element().equals(element)));
  }

  private static void assertFrame(SchematicView slice, Frame expected) {
    var actual = Frame.capture(slice);
    assertEquals(expected.zoom(), actual.zoom());
    assertArrayEquals(expected.post(), actual.post(), 0.01);
    assertArrayEquals(expected.canopy(), actual.canopy(), 0.01);
  }

  private static void assertTarget(WorkspaceView view, String id, String version) {
    assertEquals(id, view.selectedPlanId());
    var target = view.commandTarget(CommandForm.APPLY, id);
    assertEquals(id, target.id());
    assertEquals(version, target.version());
  }

  private static int lowestVisibleLayer(WorkspaceView view) {
    return view.previewSlice().visible().stream()
        .mapToInt(mark -> mark.run().y())
        .min()
        .orElseThrow();
  }

  private static String writePlan(Path site, int postBase, int canopyLayer) throws Exception {
    var catalog = Files.createDirectories(site.resolve(".ae/plans"));
    var folder = Files.createTempDirectory(catalog, "plan");
    var registry =
        Files.copy(
            OneBoxPlanFixture.directory().resolve("registry.json"),
            folder.resolve("registry.json"));
    var positions = new ArrayList<List<Integer>>();
    for (int y = postBase; y < canopyLayer; y++) positions.add(List.of(POST_X, y, POST_SECTION));
    for (int z = POST_SECTION; z <= POST_SECTION + 2; z++)
      for (int x = POST_X; x <= POST_X + 2; x++) positions.add(List.of(x, canopyLayer, z));
    var order = folder.resolve("order.json");
    Files.writeString(
        order, Json.encode(Map.of("units", positions.stream().map(List::of).toList())));
    // These positions all lie in one chunk. The order follows the contract's Y, Z, X order.
    var changes = Files.createDirectory(folder.resolve("cells")).resolve("c.0.6.json");
    Files.writeString(
        changes, Json.encode(positions.stream().map(at -> write(at, canopyLayer)).toList()));
    var manifest =
        new TreeMap<>(
            Json.object(Json.read(OneBoxPlanFixture.directory().resolve("manifest.json"))));
    manifest.put("elements", List.of("canopy", "post"));
    manifest.put(
        "files",
        new TreeMap<>(
            Map.of(
                "cells/c.0.6.json",
                fingerprint(changes),
                "order.json",
                fingerprint(order),
                "registry.json",
                fingerprint(registry))));
    var identity = new TreeMap<>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    String id =
        "p-" + digest(Json.encode(identity).getBytes(StandardCharsets.UTF_8)).substring(0, 16);
    manifest.put("plan_id", id);
    Files.writeString(folder.resolve("manifest.json"), Json.encode(manifest));
    Files.move(folder, catalog.resolve(id));
    return id;
  }

  private static Map<String, Object> write(List<Integer> at, int canopyLayer) {
    var element = at.get(1) == canopyLayer ? "canopy" : "post";
    return new TreeMap<>(
        Map.of(
            "at", at,
            "kind", "write",
            "owner", new TreeMap<>(Map.of("element", element, "role", "core:base")),
            "from", new TreeMap<>(Map.of("block", "minecraft:air", "properties", Map.of())),
            "to", new TreeMap<>(Map.of("block", "minecraft:stone", "properties", Map.of()))));
  }

  private static String fingerprint(Path file) throws Exception {
    return "sha256:" + digest(Files.readAllBytes(file));
  }

  private static String digest(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }
}
