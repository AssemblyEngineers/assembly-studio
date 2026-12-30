package org.assemblyengine.studio.workspace.annotations;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.view3d.AnnotationCanvas;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TextureAtlas;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HorizontalPathAnnotationsTest {
  private static final String FILE = "paths/south.ae";
  private static final ShapeId PATH = new ShapeId("waypoints", -1, null);
  private static final ShapeId POINT = new ShapeId("waypoints", 1, null);
  private static final MemberValue.PositionsValue WRITTEN =
      new MemberValue.PositionsValue(
          List.of(
              new Point(0, Long.MAX_VALUE, 4),
              new Point(8, Long.MIN_VALUE, 8),
              new Point(7, 92, 8)));

  @TempDir Path root;

  @Test
  void closingTheWindowRetainsQueuedAnnotationWritesUntilTheyFinish() throws Exception {
    var fixture = open(false);
    var release = new CompletableFuture<Void>();
    try {
      var saved =
          edt(() -> {
            fixture.panel.holdWorkerForTest(release);
            var write = fixture.panel.addAt(new Annotation.Position(1, 2, 3), "Check the bend.");
            fixture.panel.close();
            return write;
          });
      assertFalse(fixture.panel.writerShutdown().isDone());
      release.complete(null);
      fixture.panel.writerShutdown().get(5, TimeUnit.SECONDS);
      assertEquals("Check the bend.", saved.get(5, TimeUnit.SECONDS).note());
    } finally {
      release.complete(null);
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @Test
  void anOrdinaryPointListKeepsItsAuthoredElevation() {
    var points = new MemberValue.PositionsValue(List.of(new Point(1, 54, 2), new Point(3, -37, 4)));
    var shape = new ElementShapes.Shape(PATH, "Waypoints", 1, points, false, false, 0, false);
    assertEquals(
        Optional.of(new Annotation.Position(1, 54, 2)), AnnotationsPanel.shapePosition(shape));
  }

  @Test
  void aNewPinUsesTheSelectedRowAndTheSavedWorldPlaneAndKeepsThatPosition() throws Exception {
    var fixture = open(true);
    try {
      var shape = edt(() -> fixture.shapes.currentShape().orElseThrow());
      assertSame(WRITTEN, shape.value());
      // Only the center column has a saved ground face. Proposed grade is one block higher.
      awaitState(
          () -> fixture.scene.footprintHeight(shape).equals(OptionalLong.of(-60)), "ground", 5);
      var note = submitAfterReselecting(fixture);
      assertEquals(Optional.of(new Annotation.Position(8, -60, 8)), note.at());
      assertEquals(Optional.of("south"), note.element());
      assertEquals(Optional.of(FILE), note.file());
      assertEquals(
          Optional.of(new Annotation.MemberAddress(POINT, "Waypoint 2")), note.memberAddress());

      SwingUtilities.invokeAndWait(() -> {
        fixture.world.use(null);
        fixture.scene.pointerSceneChanged();
        assertTrue(fixture.scene.footprintHeight(shape).isEmpty());
        assertEquals(List.of("0", "", "4"), coordinates(fixture.panel.addForm(new JTextArea())));
        fixture.panel.select(note.id());
        assertEquals(note, fixture.panel.selectedNote());
        assertEquals(1, fixture.layers.annotations().count());
        assertEquals(-60.0, fixture.scene.camera().y());
      });
      assertEquals(List.of(note), Annotations.read(root));
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }

    var reopened = open(false);
    try {
      assertEquals(Annotations.read(root), reopened.panel.refresh().get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            Optional.of(new Annotation.Position(8, -60, 8)),
            reopened.panel.notes().getFirst().at());
        assertEquals(1, reopened.layers.annotations().count());
      });
    } finally {
      SwingUtilities.invokeAndWait(reopened::close);
    }
  }

  private static Annotation submitAfterReselecting(PathNotes fixture) throws Exception {
    var draft = edt(() -> fixture.panel.addForm(new JTextArea("Check the bend.")));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of("8", "-60", "8"), coordinates(draft));
      assertEquals("south › Waypoint 2", draft.introText().getText());
      fixture.shapes.select(PATH, fixture);
      var wholePath = fixture.panel.addForm(new JTextArea());
      assertEquals(List.of("0", "-60", "4"), coordinates(wholePath));
      draft.primaryButton().doClick(0);
    });
    awaitState(draft::dismissed, "saved annotation", 5);
    return edt(() -> fixture.panel.notes().getFirst());
  }

  @Test
  void aMissingPlaneRequiresYWhileAnExplicitPinUsesItsPickedPosition() throws Exception {
    var fixture = open(false);
    try {
      var draft = edt(() -> fixture.panel.addForm(new JTextArea("Check the bend.")));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("8", "", "8"), coordinates(draft));
        assertEquals(
            "south › Waypoint 2. Saved ground height is unavailable. Enter Y for the note.",
            draft.introText().getText());
        draft.primaryButton().doClick(0);
        assertFalse(draft.dismissed());
        var y = field(draft, 1);
        assertEquals("error", y.getClientProperty("JComponent.outline"));
        assertEquals(
            "Enter a whole number for Y, such as 64.",
            y.getAccessibleContext().getAccessibleDescription());
        assertNull(field(draft, 0).getClientProperty("JComponent.outline"));
        assertNull(field(draft, 2).getClientProperty("JComponent.outline"));
        assertEquals(List.of("8", "", "8"), coordinates(draft));
        assertTrue(fixture.panel.notes().isEmpty());
      });
      ReviewScreenshotTest.shootEveryTheme(
          "annotation-missing-ground", draft, edt(draft::getPreferredSize));
      SwingUtilities.invokeAndWait(() -> {
        field(draft, 1).setText("-64");
        draft.primaryButton().doClick(0);
      });
      awaitState(draft::dismissed, "annotation with an entered height", 5);
      var entered = Annotations.read(root).getFirst();
      assertEquals(Optional.of(new Annotation.Position(8, -64, 8)), entered.at());
      assertEquals(POINT, entered.memberAddress().orElseThrow().part());

      var picked = new Annotation.Position(9, -42, 11);
      placePin(fixture, picked);
      var saved = Annotations.read(root).getLast();
      assertEquals(Optional.of(picked), saved.at());
      assertEquals(Optional.of("south"), saved.element());
      assertEquals(POINT, saved.memberAddress().orElseThrow().part());
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  private static void placePin(PathNotes fixture, Annotation.Position picked) throws Exception {
    int surface = picked.y() + 1;
    var design = List.of(topFace("pin", picked.x(), surface, picked.z()));
    SwingUtilities.invokeAndWait(() -> {
      fixture.panel.designPicker(ray ->
          Optional.ofNullable(
                  WorldCellPick.pick(ray, fixture.scene.cutRegion(), fixture.world.designMeshes()))
              .map(WorldCellPick.Hit::cell)
              .map(cell ->
                  new AnnotationCanvas.DesignPick(
                      new Annotation.Position(
                          Math.toIntExact(cell.x()),
                          Math.toIntExact(cell.y()),
                          Math.toIntExact(cell.z())),
                      Optional.of("south"))));
      fixture.world.use(new GroundScene(List.of(), design));
      fixture.scene.moveTo(new Camera(picked.x() + 0.5, surface, picked.z() + 0.5, 0, 0.8, 12));
      View3dPaneTest.layoutAfresh(fixture.scene);
    });
    View3dPaneTest.awaitCurrentSceneFrame(fixture.scene);
    SwingUtilities.invokeAndWait(() -> {
      fixture.panel.run("annotations.add-by-click");
      assertTrue(fixture.scene.annotationCanvas().isActive());
      assertTrue(fixture.scene.editBounds().contains(300, 200));
      fixture.scene.click(300, 200);
      assertTrue(fixture.scene.annotationCanvas().isPopoverOpen());
      var coords = named(fixture.scene, "annotationPopoverCoords", JLabel.class);
      assertEquals("X 9  Y -42  Z 11", coords.getText());
      var target = named(fixture.scene, "annotationPopoverTarget", JLabel.class);
      assertEquals("On south › Waypoint 2", target.getText());
      var note = named(fixture.scene, "annotationPopoverNote", JTextArea.class);
      note.setText("Check here.");
      named(fixture.scene, "annotationPopoverSave", JButton.class).doClick(0);
    });
    awaitState(
        () -> !fixture.scene.annotationCanvas().isPopoverOpen(), "saved picked annotation", 5);
  }

  private static <T> T named(java.awt.Component root, String name, Class<T> type) {
    if (type.isInstance(root) && name.equals(root.getName())) return type.cast(root);
    if (root instanceof java.awt.Container container) {
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private PathNotes open(boolean withGround) throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      return new PathNotes(root, withGround);
    });
  }

  private static List<String> coordinates(DialogScaffold form) {
    return List.of(field(form, 0).getText(), field(form, 1).getText(), field(form, 2).getText());
  }

  private static JTextField field(DialogScaffold dialog, int axis) {
    var form = WorkspaceTestSupport.component(dialog, FormLayout.Form.class);
    return (JTextField) form.fieldAt(axis, 0);
  }

  private static TileMesh topFace(String key, int y) {
    return topFace(key, 4, y, 6);
  }

  private static TileMesh topFace(String key, int x, int y, int z) {
    // A whole-block upward face in the Engine's vertex layout.
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    for (var corner :
        List.of(
            new Point(x, y, z),
            new Point(x, y, z + 1),
            new Point(x + 1, y, z + 1),
            new Point(x + 1, y, z))) {
      vertices.putShort((short) (corner.x() * VertexLayout.UNITS));
      vertices.putShort((short) (corner.y() * VertexLayout.UNITS));
      vertices.putShort((short) (corner.z() * VertexLayout.UNITS));
      vertices.putInt(0).putShort((short) VertexLayout.FLAG_UNTEXTURED).putInt(-1);
    }
    return new TileMesh(key, 0, vertices.flip(), 1, new Bounds(0, 0, y - 1, y));
  }

  private record GroundScene(List<TileMesh> meshes, List<TileMesh> designMeshes)
      implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static WorkspaceClient.Members retainedPath() {
    var member =
        new Member(
            PATH.member(),
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(WRITTEN, new Range(new Position(1, 14), new Position(1, 76)))));
    var facts =
        new WorkspaceClient.MemberFacts(
            Optional.of("Waypoints"),
            Optional.of("Waypoint"),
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
            Optional.empty(),
            true);
    return new WorkspaceClient.Members(
        new Retained(1, "a".repeat(64), Map.of(FILE, 1), true),
        new WorkspaceClient.ElementRef("south", "trail", "example"),
        List.of(member),
        Map.of(),
        Map.of(member.name(), facts),
        List.of());
  }

  private static final class PathNotes implements AutoCloseable {
    private final DemoSite site;
    private final SwitchingScene world = new SwitchingScene(null);
    private final LayeredScene layers = new LayeredScene(world);
    private final View3dPane scene = new View3dPane(layers, message -> {});
    private final ElementShapes shapes = new ElementShapes();
    private final AnnotationsPanel panel;

    PathNotes(Path root, boolean withGround) {
      site = DemoSite.openLocal(root);
      scene.setSize(600, 400);
      if (withGround)
        world.use(new GroundScene(List.of(topFace("saved", -60)), List.of(topFace("grade", -59))));
      var reply = retainedPath();
      var handles =
          new HandleLayer(
              scene,
              shapes,
              path -> "",
              (member, value, unchanged, done) -> fail("Read-only source"));
      handles.show(new WorkspaceClient.ElementTarget(FILE, new Position(0, 0)), reply, true);
      shapes.select(POINT, this);
      shapes.hover(PATH, this);
      panel = new AnnotationsPanel(site, layers.annotations(), scene, NO_ACTIONS);
      panel.selection(() ->
          shapes
              .current()
              .map(part ->
                  new Annotations.Target(
                      reply.element().name(),
                      Optional.of(FILE),
                      Optional.of(
                          new Annotation.MemberAddress(part, MemberNames.address(reply, part))))));
      panel.addressedShape(
          part -> shapes.current().filter(part::equals).flatMap(id -> shapes.currentShape()));
    }

    @Override
    public void close() {
      panel.close();
      scene.close();
      layers.close();
      site.lsp().close();
    }
  }

  private static final ActionContext NO_ACTIONS =
      new ActionContext() {
        @Override
        public void run(String id) {
          fail("Unexpected action: " + id);
        }

        @Override
        public String commandLine(String id) {
          return null;
        }

        @Override
        public void status(String text) {}
      };
}
