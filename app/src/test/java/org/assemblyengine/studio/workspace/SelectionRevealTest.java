package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TextureAtlas;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SelectionRevealTest {
  private static final String SHOW = "view.show-selection";
  private static final String REVEAL = "view.reveal-selection";
  private static final String RESTORE = "view.restore-reveal";
  private static final String NO_GROUND = "Saved ground height unavailable. Edit points in Top.";
  private static final String FILE = "design.ae";
  private static final String SNAPSHOT = "c".repeat(64);
  private static final String PATH = "bend";
  private static final String BOX = "platform";
  private static final ShapeId VERTICES = new ShapeId("vertices", -1, null);
  private static final Camera AWAY = new Camera(400, 25, 400, 2 + Math.PI, 0.5, 20);
  private static final Span SPAN = new Span(new Point(4, -61, 4), new Point(10, -58, 10));
  private static final MemberValue.PositionsValue POINTS =
      new MemberValue.PositionsValue(List.of(new Point(4, 23, 4), new Point(10, -35, 10)));

  @TempDir Path root;

  @Test
  void thePathRevealsAtItsSavedTopFaceAndRestoresOnlyItsCutAndCamera() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.ground(-60);
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        var shared = "The 3D cutaway at Y -62 hides bend at Y -60.";
        assertEquals(shared, label(pane, "previewOutOfView"));
        assertEquals(shared + " Use Show in view first.", view.unavailableReason(REVEAL));
        var show = viewMenuItem(view, SHOW);
        assertTrue(show.isEnabled());
        show.doClick(0);
        var framed = pane.camera();
        assertNotEquals(AWAY, framed);
        assertTrue(Math.abs(framed.y() + 60) <= 1);
        assertEquals(-62, pane.cutLevel());
        assertEquals(shared, label(view.statusBar(), "statusMessage"));
        assertTrue(viewMenuItem(view, REVEAL).isEnabled());
        view.statusBar().runAction(REVEAL);
        assertEquals(-61, pane.cutLevel());
        assertEquals(framed, pane.camera());
        assertFalse(view.localScene().designShown());
        assertEquals("The selection is already in view.", view.unavailableReason(SHOW));
        assertTrue(viewMenuItem(view, RESTORE).isEnabled());
        viewMenuItem(view, RESTORE).doClick(0);
        assertEquals(-62, pane.cutLevel());
        assertEquals(AWAY, pane.camera());
        assertFalse(view.localScene().designShown());
        assertEquals(POINTS, view.shapesForTest().currentShape().orElseThrow().value());
        assertEquals(PATH, view.selectedElementForTest());
        assertEquals(VERTICES, view.shapesForTest().current().orElseThrow());
        view.run("scene.mode-elevation");
        view.previewSlice().setSectionZ(30);
        view.run(SHOW);
        assertEquals(10, view.previewSlice().sectionZ());
        assertEquals(AWAY, pane.camera());
      });
    }
  }

  @Test
  void missingGroundOffersTopAndHiddenOutlinesHaveTheirOwnReason() throws Exception {
    try (var fixture = open(PATH)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        assertEquals(NO_GROUND, viewMenuItem(view, SHOW).getToolTipText());
        assertEquals(NO_GROUND, view.unavailableReason(REVEAL));
        assertTrue(pane.readoutText().contains(NO_GROUND), pane.readoutText());
        view.run(SHOW);
        assertEquals(NO_GROUND, label(view.statusBar(), "statusMessage"));
        assertEquals(AWAY, pane.camera());
        view.run("scene.toggle-outlines");
        assertEquals("Design outlines are hidden.", view.unavailableReason(SHOW));
        assertEquals("Design outlines are hidden.", view.unavailableReason(REVEAL));
        view.run("scene.mode-plan");
        assertEquals("Design outlines are hidden.", view.unavailableReason(SHOW));
        view.run("scene.toggle-outlines");
        view.previewSlice().setLayerY(37);
        view.previewSlice().panBy(5000, 0);
        assertNull(view.unavailableReason(SHOW));
        view.run(SHOW);
        assertEquals(37, view.previewSlice().layerY());
        assertTrue(view.previewSlice().hasOutlineInSlice());
        assertEquals(AWAY, pane.camera());
        view.run("scene.mode-elevation");
        assertEquals(NO_GROUND, view.unavailableReason(SHOW));
      });
    }
  }

  @Test
  void pendingRevealExpiresWhenTheElementOrAddressChanges() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.ground(-60);
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        pane.cutAbove(-62);
        view.run(SHOW);
        assertNull(view.unavailableReason(REVEAL));
        view.shapesForTest().select(new ShapeId("vertices", 1, null), this);
        view.shapesForTest().select(VERTICES, this);
        assertNotNull(view.unavailableReason(REVEAL));
        assertFalse(view.statusBar().hasAction(REVEAL));

        view.run(SHOW);
        assertNull(view.unavailableReason(REVEAL));
        view.selectElementForTest(BOX);
        view.run(REVEAL);
        assertEquals(-62, pane.cutLevel(), "a request for bend cannot reveal platform");
        assertNotNull(view.unavailableReason(RESTORE));
      });
    }
  }

  @Test
  void aReplacementReferenceAtTheSameHeightCannotReviveRestore() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.ground(-60);
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane().cutAbove(-62);
        fixture.view().run(SHOW);
        fixture.view().run(REVEAL);
        assertNull(fixture.view().unavailableReason(RESTORE));
      });
      var framed = onEdt(fixture.pane()::camera);
      SwingUtilities.invokeAndWait(() -> fixture.world().use(null));
      fixture.ground(-60);
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(fixture.view().unavailableReason(RESTORE));
        fixture.view().run(RESTORE);
        assertEquals(-61, fixture.pane().cutLevel());
        assertEquals(framed, fixture.pane().camera());
      });
    }
  }

  @Test
  void aBoxRevealsItsWholeVolumeAndRestoresTheCameraCutAndLayer() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        view.run(SHOW);
        var framed = pane.camera();
        assertNotEquals(AWAY, framed);
        assertEquals(
            "The design layer is hidden and the 3D cutaway at Y -62 is below platform.",
            label(view.statusBar(), "statusMessage"));
        view.run(REVEAL);
        assertEquals(-58, pane.cutLevel());
        assertTrue(view.localScene().designShown());
        assertEquals(framed, pane.camera());
        view.run(RESTORE);
        assertEquals(-62, pane.cutLevel());
        assertFalse(view.localScene().designShown());
        assertEquals(AWAY, pane.camera());
      });
    }
  }

  @Test
  void aBoxKeepsAnAlreadyVisibleCutAndALaterCameraMove() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        view.run(SHOW);
        pane.cutAbove(-61);
        assertEquals(
            "The design layer is hidden, including the cells for platform.",
            label(view.statusBar(), "statusMessage"));
        view.run(REVEAL);
        assertEquals(-61, pane.cutLevel());
        assertTrue(view.localScene().designShown());
        var manual = AWAY.lookingAt(20, -59, 20);
        pane.moveTo(manual);
        view.run(RESTORE);
        assertEquals(-61, pane.cutLevel());
        assertFalse(view.localScene().designShown());
        assertEquals(manual, pane.camera());
      });
    }
  }

  private static JMenuItem viewMenuItem(WorkspaceView view, String id) {
    var bar = MenuBars.build(view);
    for (var component : bar.getComponents()) {
      if (!(component instanceof JMenu menu) || !"View".equals(menu.getText())) continue;
      for (var item : menu.getMenuComponents())
        if (item instanceof JMenuItem command
            && id.equals(command.getClientProperty("studio.actionId"))) return command;
    }
    throw new AssertionError("Missing View command " + id);
  }

  private static String label(Component root, String name) {
    return ((JLabel) named(root, name)).getText();
  }

  private Fixture open(String name) throws Exception {
    var site = root.toRealPath();
    Files.writeString(site.resolve("site.ae"), "site sample {}\n");
    Files.writeString(
        site.resolve(FILE),
        """
        trail bend {
          vertices = [[4, 23, 4], [10, -35, 10]]
        }
        volume platform {
          region = { min = [4, -61, 4] max = [10, -58, 10] }
        }
        """);
    var constructor =
        DemoSite.class.getDeclaredConstructor(
            Path.class, LanguageServer.class, boolean.class, List.class);
    constructor.setAccessible(true);
    var demo =
        constructor.newInstance(
            site, language(), false, List.of(Path.of("site.ae"), Path.of(FILE)));
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var workspace = new WorkspaceView(demo, path -> {}, StudioTheme::switchTo, null, null);
          workspace.setSize(1440, 900);
          layout(workspace);
          workspace.view3dPane().moveTo(AWAY);
          return workspace;
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.reveal(name));
      awaitState(
          () ->
              name.equals(view.selectedElementForTest())
                  && view.shapesForTest()
                      .currentShape()
                      .filter(shape -> shape.horizontalPath() == name.equals(PATH))
                      .isPresent(),
          "the selected member of " + name);
      var scene = LocalScene.class.getDeclaredField("scene");
      scene.setAccessible(true);
      return new Fixture(view, (SwitchingScene) scene.get(view.localScene()));
    } catch (Exception | AssertionError failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static LanguageServer language() {
    var elements =
        List.of(
            new LanguageServer.Element(PATH, "trail", "example", FILE, 0, 2, null),
            new LanguageServer.Element(
                BOX,
                "volume",
                "example",
                FILE,
                3,
                5,
                new LanguageServer.Box(4, -61, 4, 10, -58, 10)));
    var versions = Map.of(FILE, 1, "site.ae", 1);
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elements", "shownElements" -> elements;
                  case "elementVersions", "fileVersions" -> versions;
                  case "elementsSnapshot" -> Optional.of(SNAPSHOT);
                  case "request", "backgroundRequest" ->
                      reply((String) args[0], (Map<?, ?>) args[1]);
                  default -> method.invoke(unavailable, args);
                });
  }

  private static CompletableFuture<Object> reply(String method, Map<?, ?> params) {
    if (!method.equals("ae/workspace/members"))
      return CompletableFuture.failedFuture(new UnsupportedOperationException(method));
    var start = (Map<?, ?>) params.get("start");
    boolean path = ((Number) start.get("line")).intValue() == 0;
    return CompletableFuture.completedFuture(
        Map.of(
            "compile",
            1L,
            "snapshot",
            SNAPSHOT,
            "stale",
            false,
            "versions",
            Map.of(FILE, 1L, "site.ae", 1L),
            "element",
            Map.of(
                "name",
                path ? PATH : BOX,
                "kind",
                path ? "trail" : "volume",
                "component",
                "example"),
            "members",
            List.of(member(path))));
  }

  private static Map<String, Object> member(boolean path) {
    MemberValue value = path ? POINTS : new MemberValue.BoxValue(SPAN);
    var member = new HashMap<String, Object>();
    member.put("name", path ? "vertices" : "region");
    member.put("type", path ? "POSITIONS" : "BOX");
    member.put("presence", "required");
    member.put("words", null);
    member.put("fields", null);
    long line = path ? 1L : 4L;
    member.put(
        "range",
        Map.of(
            "start", Map.of("line", line, "character", path ? 13L : 11L),
            "end", Map.of("line", line, "character", path ? 39L : 54L)));
    member.put("value", value.toJson());
    if (path) member.put("footprint", true);
    return member;
  }

  private static TileMesh topFace(String key, int y) {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    for (var corner :
        List.of(new Point(7, y, 7), new Point(7, y, 8), new Point(8, y, 8), new Point(8, y, 7))) {
      vertices.putShort((short) (corner.x() * VertexLayout.UNITS));
      vertices.putShort((short) (corner.y() * VertexLayout.UNITS));
      vertices.putShort((short) (corner.z() * VertexLayout.UNITS));
      vertices.putInt(0).putShort((short) VertexLayout.FLAG_UNTEXTURED).putInt(-1);
    }
    return new TileMesh(key, 0, vertices.flip(), 1, new Bounds(0, 0, y - 1, y));
  }

  private record Terrain(List<TileMesh> meshes, List<TileMesh> designMeshes)
      implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private record Fixture(WorkspaceView view, SwitchingScene world) implements AutoCloseable {
    View3dPane pane() {
      return view.view3dPane();
    }

    void ground(int face) throws Exception {
      SwingUtilities.invokeAndWait(() ->
          world.use(
              new Terrain(
                  List.of(topFace("saved", face)), List.of(topFace("proposed", face + 1)))));
      awaitState(
          () -> {
            var shown = pane().selectionShown();
            return shown != null && shown.horizontalPath() && shown.bottom() == face;
          },
          "the saved ground face");
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }
}
