package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// End-to-end tests for free-space picking, 3D and slice box annotations, and the inline canvas
/// composer and reader popovers.
class AnnotationCanvasTest {
  @TempDir Path root;

  @Test
  void freeSpacePointAnnotationWorksWithoutAnyDefinedCells() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var fixture = open(new EmptyScene(), Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.moveTo(new Camera(40, 64, -20, 0.5, 0.6, 28));
        View3dPaneTest.layoutAfresh(fixture.pane);
        fixture.panel.run("annotations.add-by-click");
        assertTrue(fixture.pane.annotationCanvas().isActive());
        assertFalse(fixture.pane.annotationCanvas().isBoxMode());
        fixture.pane.click(300, 200);
        assertTrue(fixture.pane.annotationCanvas().isPopoverOpen());
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        assertNotNull(note);
        note.setText("Build the new entrance here.");
        named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0);
      });
      awaitState(
          () -> !fixture.pane.annotationCanvas().isPopoverOpen(), "free-space note saved", 5);
      var saved = Annotations.read(root);
      assertEquals(1, saved.size());
      assertTrue(saved.getFirst().at().isPresent());
      assertEquals(Optional.empty(), saved.getFirst().element());
      assertEquals("Build the new entrance here.", saved.getFirst().note());
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @Test
  void boxAnnotationByClickAndHeightPullIn3dSupportsInlineInspectAndEdit() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var fixture = open(new TestScene(), Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.moveTo(new Camera(16, 2, 6, Math.toRadians(145), Math.toRadians(40), 26));
        View3dPaneTest.layoutAfresh(fixture.pane);
        fixture.panel.run("annotations.add-box");
        assertTrue(fixture.pane.annotationCanvas().isActive());
        assertTrue(fixture.pane.annotationCanvas().isBoxMode());
        // Click corner 1, move to corner 2, click corner 2, pull height upward, click to confirm.
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 240, 230);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 240, 230);
        dispatch(fixture.pane, MouseEvent.MOUSE_MOVED, 360, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 360, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 360, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_MOVED, 360, 150);
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 360, 150);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 360, 150);
        assertTrue(fixture.pane.annotationCanvas().isPopoverOpen());
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        note.setText("Reserve this area for the locomotive shed.");
        named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0);
      });
      awaitState(() -> !fixture.pane.annotationCanvas().isPopoverOpen(), "box annotation saved", 5);
      var saved = Annotations.read(root);
      assertEquals(1, saved.size());
      var box = saved.getFirst().box().orElseThrow();
      assertTrue(
          box.width() > 1 || box.depth() > 1, "box spans multiple cells horizontally: " + box);
      assertTrue(box.height() > 1, "box height pull extends vertically: " + box);
      assertEquals("Reserve this area for the locomotive shed.", saved.getFirst().note());

      // Open the saved box inline from the canvas, flip into inline edit, update text and save.
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.annotationCanvas().inspect(saved.getFirst());
        assertTrue(fixture.pane.annotationCanvas().isPopoverOpen());
        var header = named(fixture.pane, "annotationReadHeader", JLabel.class);
        assertTrue(header.getText().contains("Box"));
        named(fixture.pane, "annotationReadEdit", JButton.class).doClick(0);
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        assertEquals("Reserve this area for the locomotive shed.", note.getText());
        note.setText("Updated shed footprint.");
        named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0);
      });
      awaitState(
          () -> !fixture.pane.annotationCanvas().isPopoverOpen(), "inline box edit saved", 5);
      var edited = Annotations.read(root).getFirst();
      assertEquals("Updated shed footprint.", edited.note());
      assertEquals(Optional.of(box), edited.box());
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @Test
  void boxAndPointAnnotationsWorkDirectlyInTopAndSideSliceViews() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var fixture = open(new TestScene(), Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.setMode(ViewMode.PLAN);
        View3dPaneTest.layoutAfresh(fixture.pane);
        fixture.panel.run("annotations.add-box");
        assertEquals(ViewMode.PLAN, fixture.pane.mode(), "Top view is kept when annotating");
        var slice = fixture.pane.sliceView();
        dispatch(slice, MouseEvent.MOUSE_PRESSED, 180, 140);
        dispatch(slice, MouseEvent.MOUSE_DRAGGED, 260, 210);
        dispatch(slice, MouseEvent.MOUSE_RELEASED, 260, 210);
        assertTrue(fixture.pane.annotationCanvas().isPopoverOpen());
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        note.setText("Top-view box zone.");
        named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0);
      });
      awaitState(() -> !fixture.pane.annotationCanvas().isPopoverOpen(), "top box saved", 5);
      var first = Annotations.read(root).getFirst();
      assertTrue(first.box().isPresent());
      assertEquals("Top-view box zone.", first.note());

      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.setMode(ViewMode.ELEVATION);
        View3dPaneTest.layoutAfresh(fixture.pane);
        fixture.panel.run("annotations.add-by-click");
        assertEquals(ViewMode.ELEVATION, fixture.pane.mode(), "Side view is kept when annotating");
        var slice = fixture.pane.sliceView();
        dispatch(slice, MouseEvent.MOUSE_PRESSED, 220, 170);
        dispatch(slice, MouseEvent.MOUSE_RELEASED, 220, 170);
        assertTrue(fixture.pane.annotationCanvas().isPopoverOpen());
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        note.setText("Side-view height marker.");
        named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0);
      });
      awaitState(() -> !fixture.pane.annotationCanvas().isPopoverOpen(), "side point saved", 5);
      var all = Annotations.read(root);
      assertEquals(2, all.size());
      assertTrue(all.get(1).at().isPresent());
      assertEquals("Side-view height marker.", all.get(1).note());
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void canvasAnnotationScreenshotsInAllThemes(Theme theme) throws Exception {
    Path siteDir = root.resolve("shot-" + theme.id());
    Files.createDirectories(siteDir);
    Files.writeString(siteDir.resolve("site.ae"), "site = {}\n");
    var fixture = open(siteDir, new TestScene(), theme);
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.moveTo(new Camera(16, 2, 6, Math.toRadians(145), Math.toRadians(38), 26));
        View3dPaneTest.layoutAfresh(fixture.pane);
      });
      View3dPaneTest.awaitFrame(fixture.pane);

      // 1. Live 3D box draft + bottom mode bar
      SwingUtilities.invokeAndWait(() -> {
        fixture.panel.run("annotations.add-box");
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 220, 240);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 220, 240);
        dispatch(fixture.pane, MouseEvent.MOUSE_MOVED, 350, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 350, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 350, 210);
        dispatch(fixture.pane, MouseEvent.MOUSE_MOVED, 350, 145);
        View3dPaneTest.layoutAfresh(fixture.pane);
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(fixture.pane), "annotation-canvas-box-draft-" + theme.id());

      // 2. Inline composer popover anchored beside the box
      SwingUtilities.invokeAndWait(() -> {
        dispatch(fixture.pane, MouseEvent.MOUSE_PRESSED, 350, 145);
        dispatch(fixture.pane, MouseEvent.MOUSE_RELEASED, 350, 145);
        var note = named(fixture.pane, "annotationPopoverNote", JTextArea.class);
        note.setText("Build the new platform canopy over this bay.");
        View3dPaneTest.layoutAfresh(fixture.pane);
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(fixture.pane), "annotation-canvas-compose-" + theme.id());

      // Save the box note, then capture the inline reader callout over the saved 3D box.
      SwingUtilities.invokeAndWait(
          () -> named(fixture.pane, "annotationPopoverSave", JButton.class).doClick(0));
      awaitState(() -> !fixture.pane.annotationCanvas().isPopoverOpen(), "saved shot note", 5);
      var saved = AnnotationsTestHooks.refresh(fixture.panel).get(5, TimeUnit.SECONDS);
      assertEquals(1, saved.size());
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.annotationCanvas().inspect(saved.getFirst());
        View3dPaneTest.layoutAfresh(fixture.pane);
      });
      View3dPaneTest.write(
          View3dPaneTest.paint(fixture.pane), "annotation-canvas-read-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  private CanvasFixture open(SceneSource base, Theme theme) throws Exception {
    return open(root, base, theme);
  }

  private CanvasFixture open(Path siteDir, SceneSource base, Theme theme) throws Exception {
    var ref = new AtomicReference<CanvasFixture>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var layered = new LayeredScene(base);
      var pane = View3dPaneTest.sized(layered);
      var site = DemoSite.openLocal(siteDir);
      var panelRef = new AnnotationsPanel[1];
      ActionContext actions =
          new ActionContext() {
            @Override
            public void run(String id) {
              panelRef[0].run(id);
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}
          };
      panelRef[0] = new AnnotationsPanel(site, layered.annotations(), pane, actions);
      ref.set(new CanvasFixture(site, layered, pane, panelRef[0]));
    });
    AnnotationsTestHooks.refresh(ref.get().panel).get(5, TimeUnit.SECONDS);
    return ref.get();
  }

  private static void dispatch(Component target, int id, int x, int y) {
    int modifiers =
        id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED
            ? MouseEvent.BUTTON1_DOWN_MASK
            : 0;
    int button = id == MouseEvent.MOUSE_MOVED ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1;
    target.dispatchEvent(
        new MouseEvent(target, id, System.currentTimeMillis(), modifiers, x, y, 1, false, button));
  }

  private static <T> T named(Component root, String name, Class<T> type) {
    if (type.isInstance(root) && name.equals(root.getName())) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private record EmptyScene() implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private record CanvasFixture(
      DemoSite site, LayeredScene layers, View3dPane pane, AnnotationsPanel panel)
      implements AutoCloseable {
    @Override
    public void close() {
      panel.close();
      pane.close();
      layers.close();
      site.lsp().close();
    }
  }
}
