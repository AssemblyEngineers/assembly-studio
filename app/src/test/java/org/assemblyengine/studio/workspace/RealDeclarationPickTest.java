package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealDeclarationPickTest {
  private static final Path DESIGN = Path.of("platform_east.ae");
  private static final String PREFIX = "platform_east_leg_";
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";

  @TempDir Path temporary;

  @Test
  void aWorldFreeRailYardSelectsAnUnselectedLegInTheWorkspace() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "pinned Engine runtime is required");
    var root = materializeYard();
    var site = DemoSite.openLocal(root);
    var session = (LanguageServerSession) site.lsp();
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(root, true);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(site, file -> {}, theme -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      connect(session, engine, root);
      var pane = edt(() -> WorkspaceTestSupport.component(view, View3dPane.class));
      awaitState(
          () -> new SliceSource.Extent(34, 63, 99, 42, 70, 107).equals(pane.outlinesExtent()),
          "all five declared outlines",
          30);
      var inspector = edt(() -> WorkspaceTestSupport.component(view, ElementInspector.class));
      SwingUtilities.invokeAndWait(() -> view.reveal(PREFIX + "nw"));
      awaitState(() -> (PREFIX + "nw").equals(inspector.shownElement()), "the first leg", 30);
      awaitState(pane::hasSceneDeclarationsToPick, "current declaration addresses", 30);
      SwingUtilities.invokeAndWait(() -> pickFrontLeg(view, pane));
      awaitState(() -> (PREFIX + "se").equals(inspector.shownElement()), "the picked leg", 30);
      SwingUtilities.invokeAndWait(() -> pickInSlices(view, pane));
      awaitState(() -> (PREFIX + "ne").equals(inspector.shownElement()), "the side's leg", 30);
      SwingUtilities.invokeAndWait(() -> pickAtTargetAndCheckCellPriority(view, pane));
      checkRetainedDeclarations(view, pane, session);
      assertNull(session.context().orElseThrow().snapshot());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void connect(LanguageServerSession session, Path engine, Path root)
      throws Exception {
    session.connect(List.of(engine.toString(), "serve"), root);
    EngineWaits.awaitResponsive(session, 30);
    session
        .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select(REGISTRY))
        .get(30, TimeUnit.SECONDS);
  }

  private static void pickFrontLeg(WorkspaceView view, View3dPane pane) {
    view.setSize(1440, 900);
    layout(view);
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    tree.expandPath(tree.getSelectionPath());
    Point point = project(pane, 42.5, 65.5, 107.5);
    assertTrue(pane.editBounds().contains(point), point.toString());
    verifyPointerPriority(view, pane, point);
    pane.cutAbove(69);
    var camera = pane.camera();
    click(pane, point);
    assertSelected(view, "se", 21);
    assertEquals(camera, pane.camera());
    assertEquals(69, pane.cutLevel());
  }

  private static void verifyPointerPriority(WorkspaceView view, View3dPane pane, Point point) {
    assertSelected(view, "nw", 6);
    var camera = pane.camera();
    mouse(pane, MouseEvent.MOUSE_PRESSED, point, MouseEvent.BUTTON1);
    var dragged = new Point(point.x + 20, point.y + 12);
    mouse(pane, MouseEvent.MOUSE_DRAGGED, dragged, MouseEvent.NOBUTTON);
    mouse(pane, MouseEvent.MOUSE_RELEASED, dragged, MouseEvent.BUTTON1);
    assertNotEquals(camera, pane.camera());
    assertSelected(view, "nw", 6);
    pane.moveTo(camera);

    var claimed = new AtomicBoolean(true);
    pane.onPickClaim(ray -> claimed.get());
    click(pane, point);
    assertSelected(view, "nw", 6);
    claimed.set(false);

    var references = new AtomicInteger();
    var registration =
        pane.pickElement(
            "Pick a reference.", name -> true, name -> references.incrementAndGet(), () -> {});
    click(pane, point);
    registration.close();
    assertEquals(0, references.get());
    assertSelected(view, "nw", 6);

    pane.toggleOutlines();
    click(pane, point);
    assertSelected(view, "nw", 6);
    pane.toggleOutlines();
  }

  private static void pickInSlices(WorkspaceView view, View3dPane pane) {
    pane.setMode(ViewMode.PLAN);
    layout(view);
    var slice = view.previewSlice();
    slice.setLayerY(67);
    click(slice, slicePoint(slice, 34.5, 67.5, 107.5));
    assertSelected(view, "sw", 16);
    assertEquals(67, slice.layerY());

    pane.setMode(ViewMode.ELEVATION);
    layout(view);
    slice.setSectionZ(99);
    click(slice, slicePoint(slice, 42.5, 64.5, 99.5));
    assertSelected(view, "ne", 11);
    assertEquals(99, slice.sectionZ());

    var formerLeg = slicePoint(slice, 34.5, 67.5, 99.5);
    pane.showPlanCells(List.of());
    click(slice, formerLeg);
    assertSourceAndTree(view, "ne", 11);
    pane.clearPlanCells();
  }

  private static void pickAtTargetAndCheckCellPriority(WorkspaceView view, View3dPane pane) {
    pane.setMode(ViewMode.SCENE);
    layout(view);
    pane.moveTo(pane.camera().lookingAt(42.5, 65.5, 107.5));
    view.run("scene.select-at-target");
    assertSelected(view, "se", 21);

    var southwest = project(pane, 34.5, 67.5, 107.5);
    click(pane, southwest);
    assertSelected(view, "sw", 16);
    view.run("scene.select-at-target");

    var cell = new DesignLayer.Picked(42, 65, 107, List.of("existing_cell"), null, false, false);
    var scenePicks = new AtomicInteger();
    pane.elementPickSource(() -> List.of(cell.owner()), ray -> Optional.of(cell));
    pane.onScenePick((ray, keep) -> scenePicks.incrementAndGet());
    click(pane, southwest);
    assertEquals(1, scenePicks.get());
    assertSelected(view, "se", 21);
    pane.elementPickSource(List::of, ray -> Optional.empty());
  }

  private static void checkRetainedDeclarations(
      WorkspaceView view, View3dPane pane, LanguageServerSession session) throws Exception {
    long bound = session.completedDesignCheck().orElseThrow().compile();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel().selectedEditor().area();
      editor.insert(
          """
          cells platform_east_leg_sw {
            box = { min = [36, 60, 104] max = [36, 64, 104] }
            block = "minecraft:stone"
          }

          """,
          0);
    });
    EngineWaits.await(
        session,
        () ->
            session
                    .completedDesignCheck()
                    .filter(check -> check.compile() > bound && !check.bound())
                    .isPresent()
                && !session.checkingDesign(),
        "a refused source check");
    awaitState(pane::hasSceneDeclarationsToPick, "addresses from the edited source", 30);
    SwingUtilities.invokeAndWait(() -> {
      click(pane, project(pane, 42.5, 64.5, 99.5));
      assertSourceAndTree(view, "ne", 16);
      click(pane, project(pane, 34.5, 67.5, 107.5));
      assertSourceAndTree(view, "ne", 16);
    });
  }

  private static void assertSelected(WorkspaceView view, String leg, int line) {
    assertEquals(PREFIX + leg, view.previewSlice().selected());
    assertSourceAndTree(view, leg, line);
  }

  private static void assertSourceAndTree(WorkspaceView view, String leg, int line) {
    assertEquals(DESIGN + ":" + line, view.caretPlace());
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    var selected = SiteTreeTest.item(tree.getSelectionPath()).declaration();
    assertNotNull(selected);
    assertEquals(DESIGN, selected.file());
    assertEquals(PREFIX + leg, selected.name());
  }

  private static Point slicePoint(SchematicView view, double x, double y, double z) {
    var point = view.shapePixel(x, y, z);
    var pixel = new Point((int) point[0], (int) point[1]);
    assertTrue(view.drawingBounds().contains(pixel), pixel.toString());
    return pixel;
  }

  private static void click(Component component, Point point) {
    mouse(component, MouseEvent.MOUSE_PRESSED, point, MouseEvent.BUTTON1);
    mouse(component, MouseEvent.MOUSE_RELEASED, point, MouseEvent.BUTTON1);
  }

  private static void mouse(Component component, int event, Point point, int button) {
    int modifiers = event == MouseEvent.MOUSE_RELEASED ? 0 : InputEvent.BUTTON1_DOWN_MASK;
    component.dispatchEvent(
        new MouseEvent(component, event, 0, modifiers, point.x, point.y, 1, false, button));
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static Point project(View3dPane pane, double x, double y, double z) {
    int width = pane.getWidth(), height = pane.getHeight();
    var matrix = pane.camera().viewProjection((double) width / height);
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    double clipX = matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12];
    double clipY = matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13];
    return new Point((int) ((1 + clipX / w) * width / 2), (int) ((1 - clipY / w) * height / 2));
  }

  private Path materializeYard() throws Exception {
    var root = Files.createDirectory(temporary.resolve("Rail yard")).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        """
        site yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [255, 319, 255] }
        }
        """);
    var filename = REGISTRY + ".json";
    var registry =
        Path.of("app/src/test/resources/contracts/plan-directory/one-box/.ae/registry")
            .resolve(filename);
    Files.copy(
        TestEngine.projectRoot().resolve(registry),
        Files.createDirectories(root.resolve(".ae/registry")).resolve(filename));
    Files.writeString(
        root.resolve(DESIGN),
        """
        cells platform_east {
          box = { min = [34, 70, 99] max = [42, 70, 107] }
          block = "minecraft:stone"
        }

        cells platform_east_leg_nw {
          box = { min = [34, 66, 99] max = [34, 69, 99] }
          block = "minecraft:stone"
        }

        cells platform_east_leg_ne {
          box = { min = [42, 63, 99] max = [42, 69, 99] }
          block = "minecraft:stone"
        }

        cells platform_east_leg_sw {
          box = { min = [34, 66, 107] max = [34, 69, 107] }
          block = "minecraft:stone"
        }

        cells platform_east_leg_se {
          box = { min = [42, 64, 107] max = [42, 69, 107] }
          block = "minecraft:stone"
        }
        """);
    return root;
  }
}
