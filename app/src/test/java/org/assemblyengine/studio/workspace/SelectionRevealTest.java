package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SelectionRevealTest {
  private static final String SHOW = "view.show-selection";
  private static final String REVEAL = "view.reveal-selection";
  private static final String RESTORE = "view.restore-reveal";
  private static final String NO_GROUND = "Saved ground height unavailable. Edit points in Top.";
  private static final String FILE = "design.ae";
  private static final String SNAPSHOT = "c".repeat(64);
  private static final String PATH = "bend";
  private static final String BOX = "platform";
  private static final String FOUNDATION = "foundation";
  private static final String BURIED = "scene.toggle-see-through";
  private static final Dimension NARROW = new Dimension(250, 520);
  private static final String COMBINED = "Show design and raise cutaway";
  private static final ShapeId VERTICES = new ShapeId("vertices", -1, null);
  // The outline is off screen, but the origin tile is still within streaming range.
  private static final Camera AWAY = new Camera(70, 25, 70, 2 + Math.PI, 0.5, 20);
  private static final Span SPAN = new Span(new Point(4, -61, 4), new Point(10, -58, 10));
  private static final Span FOUNDATION_SPAN = new Span(new Point(7, -62, 7), new Point(7, -62, 7));
  private static final MemberValue.PositionsValue POINTS =
      new MemberValue.PositionsValue(List.of(new Point(4, 23, 4), new Point(10, -35, 10)));

  @TempDir Path root;

  @Test
  void thePathRevealsAtItsSavedTopFaceAndRestoresOnlyItsCutAndCamera() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.loadGround();
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        var shared = "The 3D cutaway at Y -62 hides bend at Y -60.";
        assertEquals(shared, previewText(pane).getText());
        assertInlineAction(pane, REVEAL, "Reveal above cutaway");
        assertEquals(AWAY, pane.camera());
        assertEquals(shared + " Use Frame selection first.", view.unavailableReason(REVEAL));
        var show = viewMenuItem(view, SHOW);
        assertTrue(show.isEnabled());
        show.doClick(0);
        var framed = pane.camera();
        assertNotEquals(AWAY, framed);
        assertTrue(Math.abs(framed.y() + 60) <= 1);
        assertEquals(CutRegion.above(-62), pane.cutRegion());
        assertEquals(shared, label(view.statusBar(), "statusMessage"));
        assertTrue(viewMenuItem(view, REVEAL).isEnabled());
        view.statusBar().runAction(REVEAL);
        assertEquals(CutRegion.above(-61), pane.cutRegion());
        assertEquals(framed, pane.camera());
        assertFalse(view.localScene().designShown());
        assertEquals("The selection is already in view.", view.unavailableReason(SHOW));
        assertTrue(viewMenuItem(view, RESTORE).isEnabled());
        viewMenuItem(view, RESTORE).doClick(0);
        assertEquals(CutRegion.above(-62), pane.cutRegion());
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
  void aCutShowInViewMovedInSideCanBePutBackUnlessTheBuilderMovedItAgain() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.loadGround();
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.run("scene.mode-elevation");
        view.previewSlice().setSectionZ(30);
        view.run(SHOW);
        assertEquals(10, view.previewSlice().sectionZ());
        assertEquals("Side moved to Z 10.", label(view.statusBar(), "statusMessage"));
        assertTrue(viewMenuItem(view, RESTORE).isEnabled());
        viewMenuItem(view, RESTORE).doClick(0);
        assertEquals(30, view.previewSlice().sectionZ());
        assertEquals("Side back at Z 30.", label(view.statusBar(), "statusMessage"));
        assertEquals("Nothing was revealed to put back.", view.unavailableReason(RESTORE));

        view.previewSlice().setSectionZ(30);
        view.run(SHOW);
        view.previewSlice().setSectionZ(12);
        view.run(RESTORE);
        assertEquals(12, view.previewSlice().sectionZ(), "a cut the builder set since is theirs");
      });
    }
  }

  /// Go to (reveal) and a pick in the Inspector select an element in every pane without moving the
  /// camera or the cut, and the Site tree follows without opening folders the builder closed.
  @Test
  void goToAndTheInspectorSelectWithoutMovingTheCameraOrTheTree() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        assertEquals(AWAY, pane.camera(), "Go to selected the element and left the camera");
        assertEquals(BOX, view.selectedElementForTest());
        var tree = siteTree(view);
        var row =
            (SiteTree.Item)
                ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent())
                    .getUserObject();
        assertEquals(BOX, row.text());
        var cut = pane.cutRegion();

        var shapes = view.shapesForTest();
        shapes.select(shapes.shapes().getFirst().id(), this);
        assertEquals(AWAY, pane.camera(), "an Inspector pick does not move the camera");
        assertEquals(cut, pane.cutRegion());
        assertEquals(BOX, view.selectedElementForTest());
        assertEquals(
            row,
            ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent())
                .getUserObject());
        assertFalse(tree.isFocusOwner());
      });
    }
  }

  private static JTree siteTree(WorkspaceView view) {
    return treeNamed(view, "Site tree");
  }

  private static JTree treeNamed(Component component, String accessibleName) {
    if (component instanceof JTree tree
        && accessibleName.equals(tree.getAccessibleContext().getAccessibleName())) return tree;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = treeNamed(child, accessibleName);
        if (found != null) return found;
      }
    return null;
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
      fixture.loadGround();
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
        var framed = pane.camera();
        var button = assertInlineAction(pane, REVEAL, "Reveal above cutaway");
        space(button, "pressed SPACE");
        view.selectElementForTest(BOX);
        space(button, "released SPACE");
        view.run(REVEAL);
        assertView(fixture, framed, -62, true);
        assertFalse(view.statusBar().hasAction(RESTORE));
        assertNotNull(view.unavailableReason(RESTORE));
      });
    }
  }

  @Test
  void aReplacementReferenceAtTheSameHeightCannotReviveRestore() throws Exception {
    try (var fixture = open(PATH)) {
      fixture.loadGround();
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane().cutAbove(-62);
        fixture.view().run(SHOW);
        fixture.view().run(REVEAL);
        assertNull(fixture.view().unavailableReason(RESTORE));
      });
      var framed = onEdt(fixture.pane()::camera);
      fixture.reloadGround();
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(fixture.view().unavailableReason(RESTORE));
        fixture.view().run(RESTORE);
        assertEquals(CutRegion.above(-61), fixture.pane().cutRegion());
        assertEquals(framed, fixture.pane().camera());
      });
    }
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void revealingOnlyTheHiddenDesignLayerDrawsTheSelectedFaceAndRestoresTheView() throws Exception {
    try (var fixture = open(BOX)) {
      var view = fixture.view();
      var pane = fixture.pane();
      fixture.showGround();
      awaitState(
          () ->
              !view.sceneLayers().meshes().isEmpty()
                  && !view.sceneLayers().designMeshes().isEmpty(),
          "the saved ground face and the selected design face");
      SwingUtilities.invokeAndWait(() -> {
        // Framing beside the floating tool palette slides the face off the center ray this test
        // follows, so the palette is hidden and the face is framed on the lens's center.
        view.workspaceToolbar().previewTools().setVisible(false);
        view.run("scene.toggle-design");
        assertFalse(view.localScene().designShown());
        assertNull(pane.cutRegion());
        layout(view);
        View3dPaneTest.startHeadless(pane);
      });
      View3dPaneTest.awaitFrame(pane);
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      int original = centerPixel(View3dPaneTest.paint(pane));

      var framed =
          onEdt(() -> {
            viewMenuItem(view, SHOW).doClick(0);
            assertFalse(view.localScene().designShown());
            assertNotEquals(AWAY, pane.camera());
            layout(view);
            return pane.camera();
          });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      int hidden = centerPixel(View3dPaneTest.paint(pane));
      SwingUtilities.invokeAndWait(() -> {
        pressSpace(assertInlineAction(pane, REVEAL, "Show design layer"));
        assertTrue(view.localScene().designShown());
        assertEquals(framed, pane.camera());
        assertNull(pane.cutRegion());
        layout(view);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      var face = WorldCellPick.pick(framed.targetRay(), null, view.sceneLayers().designMeshes());
      assertNotNull(face, "Show in view points at the selected design face");
      assertEquals(new Point(7, Terrain.SAVED_FACE, 7), face.cell());
      var revealed = View3dPaneTest.paint(pane);
      assertNotEquals(hidden, centerPixel(revealed), "the design face reaches the center ray");
      ReviewScreenshotTest.writeCapture("selection-layer-revealed", Theme.DARK, revealed);

      SwingUtilities.invokeAndWait(() -> {
        pressSpace(assertInlineAction(pane, RESTORE, "Restore view"));
        assertEquals(AWAY, pane.camera());
        assertNull(pane.cutRegion());
        assertFalse(view.localScene().designShown());
        assertTrue(view.sceneLayers().designMeshes().isEmpty());
        assertEquals(BOX, view.selectedElementForTest());
        layout(view);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      assertEquals(
          original, centerPixel(View3dPaneTest.paint(pane)), "the original view is drawn again");
    }
  }

  private static int centerPixel(BufferedImage image) {
    return image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aBoxRevealsItsWholeVolumeAndRestoresInTheSameNarrowNotice(Theme theme) throws Exception {
    try (var fixture = open(BOX, theme)) {
      var view = fixture.view();
      var pane = fixture.pane();
      SwingUtilities.invokeAndWait(() -> {
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        assertView(fixture, AWAY, -62, false);
        assertEquals(
            "The design layer is hidden and the 3D cutaway at Y -62 is below platform.",
            previewText(pane).getText());
        assertFalse(view.statusBar().hasAction(REVEAL));
      });
      captureNotice(theme, pane, "selection-reveal", REVEAL, COMBINED);
      var button = onEdt(() -> assertInlineAction(pane, REVEAL, COMBINED));
      var reparented = new AtomicLong();
      SwingUtilities.invokeAndWait(() -> {
        button.addHierarchyListener(event -> {
          if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0)
            reparented.incrementAndGet();
        });
        pressSpace(button);
        var framed = pane.camera();
        assertNotEquals(AWAY, framed);
        assertView(fixture, framed, -58, true);
        assertTrue(view.statusBar().hasAction(RESTORE));
        view.statusBar().message(null);
        assertSame(button, assertInlineAction(pane, RESTORE, "Restore view"));
        assertEquals(
            "Design layer shown and cutaway raised to Y -58.", previewText(pane).getText());
      });
      captureNotice(theme, pane, "selection-restore", RESTORE, "Restore view");
      SwingUtilities.invokeAndWait(() -> {
        pressSpace(button);
        assertView(fixture, AWAY, -62, false);
        assertSame(button, assertInlineAction(pane, REVEAL, COMBINED));
        assertEquals(0L, reparented.get(), "the link must keep its place in the focus order");
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void buriedCellsOfferTheExistingToggleAtBothWindowWidths(Theme theme) throws Exception {
    try (var fixture = open(FOUNDATION, theme)) {
      var view = fixture.view();
      var pane = fixture.pane();
      var camera = new Camera(7.5, -61.5, 7.5, 2, 0.5, 9);
      SwingUtilities.invokeAndWait(() -> pane.moveTo(camera));
      assertNull(onEdt(() -> named(pane, "previewTerrainNotice")));
      fixture.showGround();
      awaitBuried(pane);
      for (int width : List.of(960, 1440))
        ReviewScreenshotTest.shoot(
            "buried-selection-" + width,
            theme,
            view,
            new Dimension(width, 900),
            () -> assertBuriedNoticeFits(pane));
      verifyTerrainNoticeAfterThemeSwitch(fixture, theme);
      verifyElementSeeThrough(fixture, camera);
      verifyBuriedToggle(fixture, camera);
    }
  }

  // The pointer of the live preview, from the Engine's design cells and the saved ground over them.
  // The ground's face covers the foundation's cell from one block up.
  @Test
  void thePointerReadsTheBuriedCellThatSeeThroughShows() throws Exception {
    try (var fixture = open(FOUNDATION)) {
      var view = fixture.view();
      var pane = fixture.pane();
      var ground = new Point(7, Terrain.SAVED_FACE - 1, 7);
      var buried = new Point(7, -62, 7);
      fixture.terrain().serveBuriedCell();
      fixture.terrain().answerCells();
      fixture.showGround();
      awaitState(() -> !view.sceneLayers().meshes().isEmpty(), "the saved ground face");
      SwingUtilities.invokeAndWait(() -> {
        pane.moveTo(new Camera(7.5, -61.5, 7.5, 0, Math.toRadians(89), 20));
        layout(view);
        View3dPaneTest.startHeadless(pane);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      awaitState(() -> ground.equals(pointedAtCenter(pane)), "the ground over the cell");

      var whole = cameraMoves(pane);

      SwingUtilities.invokeAndWait(() -> view.run("scene.see-through-selection"));
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      awaitState(() -> buried.equals(pointedAtCenter(pane)), "the cell seen through the ground");
      assertEquals(whole, cameraMoves(pane), "zooming and walking still go by the ground");
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      awaitState(() -> buried.equals(pointedAtCenter(pane)), "back where it was");

      SwingUtilities.invokeAndWait(() -> view.run("scene.see-through-selection"));
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      awaitState(() -> ground.equals(pointedAtCenter(pane)), "the ground once it is whole again");
    }
  }

  // Where zooming at the middle of the view and walking from there each put the camera. The view
  // is left where it was.
  private static List<Camera> cameraMoves(View3dPane pane) throws Exception {
    var moved = new ArrayList<Camera>();
    var home = new Camera[1];
    SwingUtilities.invokeAndWait(() -> {
      home[0] = pane.camera();
      pointedAtCenter(pane);
      pane.zoomAt(0.5, pane.getWidth() / 2, pane.getHeight() / 2);
      moved.add(pane.camera());
      pane.moveTo(home[0]);
    });
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      pointedAtCenter(pane);
      pane.walkFromHere();
      moved.add(pane.camera());
      pane.leaveWalk();
      pane.moveTo(home[0]);
    });
    return moved;
  }

  // The cell under the middle of the view, found before returning. Call on the event thread.
  private static Point pointedAtCenter(View3dPane pane) {
    pane.dispatchEvent(
        new MouseEvent(
            pane,
            MouseEvent.MOUSE_MOVED,
            System.currentTimeMillis(),
            0,
            pane.getWidth() / 2,
            pane.getHeight() / 2,
            0,
            false));
    pane.restPointerForTest();
    return pane.pointedCell().orElse(null);
  }

  private static void awaitBuried(View3dPane pane) throws Exception {
    awaitState(() -> named(pane, "previewToggleBuriedCells") != null, "the buried cells toggle");
  }

  private static JButton buriedToggle(View3dPane pane, String label) {
    var button = (JButton) named(pane, "previewToggleBuriedCells");
    assertNotNull(button);
    assertEquals(label, button.getText());
    assertEquals(BURIED, button.getClientProperty("studio.actionId"));
    assertTrue(button.isFocusable());
    return button;
  }

  private static void assertBuriedNoticeFits(View3dPane pane) {
    var text = (JTextArea) named(pane, "previewTerrainNotice");
    assertEquals("Selected cells are below terrain.", text.getText());
    assertEquals(text.getText(), text.getAccessibleContext().getAccessibleName());
    assertEquals(StudioTheme.color("text-secondary"), text.getForeground());
    assertEquals(text.getSize(), text.getVisibleRect().getSize());
    assertTrue(text.getHeight() >= text.getPreferredSize().height);
    var button = buriedToggle(pane, "Show buried cells");
    assertEquals(StudioTheme.color("accent-text"), button.getForeground());
    assertTrue(button.getWidth() >= button.getPreferredSize().width);
    assertEquals(button.getSize(), button.getVisibleRect().getSize());
  }

  private static void verifyTerrainNoticeAfterThemeSwitch(Fixture fixture, Theme initial)
      throws Exception {
    var pane = fixture.pane();
    SwingUtilities.invokeAndWait(() -> {
      fixture.view().run("scene.mode-plan");
      assertNull(named(pane, "previewTerrainNotice"));
      StudioTheme.switchTo(initial == Theme.LIGHT ? Theme.DARK : Theme.LIGHT);
      fixture.view().run("scene.mode-3d");
    });
    try {
      awaitBuried(pane);
      SwingUtilities.invokeAndWait(() -> {
        var text = (JTextArea) named(pane, "previewTerrainNotice");
        assertEquals(StudioTheme.color("text-secondary"), text.getForeground());
        var action = buriedToggle(pane, "Show buried cells");
        assertEquals(StudioTheme.color("accent-text"), action.getForeground());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.switchTo(initial);
        StudioTheme.refreshTree(fixture.view());
      });
    }
  }

  // Seeing through to the selection answers the question the row asks, and turning it off asks it
  // again. The command comes before the element's cells, as with a live Engine, and the window has
  // to hand them to the preview when they arrive.
  private static void verifyElementSeeThrough(Fixture fixture, Camera camera) throws Exception {
    var pane = fixture.pane();
    awaitBuried(pane);
    SwingUtilities.invokeAndWait(() -> {
      fixture.view().run("scene.see-through-selection");
      assertTrue(pane.seesThroughToSelection());
      assertFalse(pane.isSeeThrough(), "nothing is dimmed yet, so nothing is claimed");
      var text = (JTextArea) named(pane, "previewTerrainNotice");
      assertEquals("Selected cells are below terrain.", text.getText());
      fixture.terrain().answerCells();
    });
    awaitState(pane::isSeeThrough, "see-through once the element's cells arrive");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(camera, pane.camera());
      var text = (JTextArea) named(pane, "previewTerrainNotice");
      assertEquals("Terrain in front of foundation is partly transparent.", text.getText());
      pressSpace(buriedToggle(pane, "Hide buried cells"));
      assertFalse(pane.isSeeThrough());
    });
    awaitBuried(pane);
    SwingUtilities.invokeAndWait(() -> {
      var text = (JTextArea) named(pane, "previewTerrainNotice");
      assertEquals("Selected cells are below terrain.", text.getText());
    });
  }

  private static void verifyBuriedToggle(Fixture fixture, Camera camera) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = fixture.view();
      var pane = fixture.pane();
      pressSpace(buriedToggle(pane, "Show buried cells"));
      assertTrue(pane.isSeeThrough());
      assertEquals(camera, pane.camera());
      view.reveal(BOX);
      pressSpace(buriedToggle(pane, "Hide buried cells"));
      assertFalse(pane.isSeeThrough());
      assertNull(named(pane, "previewToggleBuriedCells"));
      view.reveal(FOUNDATION);
    });
    awaitBuried(fixture.pane());
    verifySelectionPriority(fixture);
  }

  private static void verifySelectionPriority(Fixture fixture) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = fixture.view();
      var pane = fixture.pane();
      pane.showPlanCells(List.of());
      assertNull(named(pane, "previewToggleBuriedCells"));
      pane.clearPlanCells();
      view.run("scene.mode-plan");
      assertNull(named(pane, "previewToggleBuriedCells"));
      view.run("scene.mode-3d");
      pane.cutAbove(-63);
      view.localScene().showLayers(true, false);
      assertInlineAction(pane, REVEAL, COMBINED).doClick(0);
      var restore = assertInlineAction(pane, RESTORE, "Restore view");
      assertNull(named(pane, "previewToggleBuriedCells"));
      restore.doClick(0);
      view.localScene().showLayers(true, true);
      pane.cutAbove(null);
    });
    awaitBuried(fixture.pane());
    SwingUtilities.invokeAndWait(() -> {
      fixture.view().localScene().showLayers(false, true);
      assertNull(named(fixture.pane(), "previewToggleBuriedCells"));
    });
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
        var framed = pane.camera();
        var button = assertInlineAction(pane, REVEAL, COMBINED);
        space(button, "pressed SPACE");
        pane.cutAbove(-61);
        assertEquals(
            "The design layer is hidden, including the cells for platform.",
            label(view.statusBar(), "statusMessage"));
        assertSame(button, assertInlineAction(pane, REVEAL, "Show design layer"));
        space(button, "released SPACE");
        assertView(fixture, framed, -61, false);
        button.doClick(0);
        assertView(fixture, framed, -61, true);
        var manual = AWAY.lookingAt(20, -59, 20);
        pane.moveTo(manual);
        assertInlineAction(pane, RESTORE, "Restore view").doClick(0);
        assertView(fixture, manual, -61, false);
      });
    }
  }

  @Test
  void aVisibilityCallbackCannotLeaveANewRevealRequestDuringRestore() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-62);
        var button = assertInlineAction(pane, REVEAL, COMBINED);
        pressSpace(button);
        assertSame(button, assertInlineAction(pane, RESTORE, "Restore view"));

        var calledDuringRestore = new AtomicBoolean();
        pane.addPropertyChangeListener(
            "selectionVisibility",
            event -> {
              if (CutRegion.above(-62).equals(pane.cutRegion())
                  && view.localScene().designShown()
                  && calledDuringRestore.compareAndSet(false, true)) {
                assertSame(button, assertInlineAction(pane, RESTORE, "Restore view"));
                view.run(SHOW);
              }
            });
        pressSpace(button);

        assertTrue(calledDuringRestore.get(), "the cut publishes before the layer is hidden");
        assertView(fixture, AWAY, -62, false);
        assertSame(button, assertInlineAction(pane, REVEAL, COMBINED));
        assertEquals(
            "The design layer is hidden and the 3D cutaway at Y -62 is below platform."
                + " Use Frame selection first.",
            view.unavailableReason(REVEAL));
        assertFalse(view.statusBar().hasAction(REVEAL));
      });
    }
  }

  @Test
  void aSelectionChangeWhileShowingTheLayerRetiresTheOldReveal() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        view.localScene().showLayers(true, false);
        pane.cutAbove(-63);
        var button = assertInlineAction(pane, REVEAL, COMBINED);
        pane.addPropertyChangeListener(
            "selectionVisibility",
            event -> {
              if (view.localScene().designShown() && BOX.equals(view.selectedElementForTest()))
                view.selectElementForTest(FOUNDATION);
            });

        pressSpace(button);

        assertEquals(FOUNDATION, view.selectedElementForTest());
        assertTrue(view.localScene().designShown());
        assertEquals(
            CutRegion.above(-63), pane.cutRegion(), "the old selection's cut must not be applied");
        assertFalse(view.statusBar().hasAction(RESTORE));
        assertNotNull(view.unavailableReason(RESTORE));
      });
    }
  }

  @Test
  void closingTheSelectionViewSubscriptionStopsAllThreeNotifications() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane();
        var view = fixture.view();
        var visibilityChanges = new AtomicLong();
        var viewChanges = new AtomicLong();
        var workspaceListeners = pane.getPropertyChangeListeners("selectionVisibility").length;
        var unsubscribe =
            pane.observeSelectionView(
                visibilityChanges::incrementAndGet, viewChanges::incrementAndGet);

        view.localScene().showLayers(true, false);
        assertTrue(visibilityChanges.get() > 0);
        pane.moveTo(AWAY.lookingAt(20, -59, 20));
        assertEquals(1, viewChanges.get(), "camera");
        pane.cutAbove(-62);
        assertEquals(2, viewChanges.get(), "cut");

        unsubscribe.run();
        var delivered = visibilityChanges.get();
        view.localScene().showLayers(true, true);
        pane.moveTo(AWAY);
        pane.cutAbove(null);
        assertEquals(delivered, visibilityChanges.get());
        assertEquals(2, viewChanges.get());

        view.dispose();
        assertEquals(
            workspaceListeners - 1, pane.getPropertyChangeListeners("selectionVisibility").length);
      });
    }
  }

  @Test
  void aStatusRevealCannotChangeASettingHiddenAfterShowInView() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var view = fixture.view();
        var pane = fixture.pane();
        pane.cutAbove(-62);
        view.run(SHOW);
        var framed = pane.camera();
        view.localScene().showLayers(true, false);
        assertInlineAction(pane, REVEAL, COMBINED);
        view.statusBar().runAction(REVEAL);
        assertView(fixture, framed, -58, false);
        view.statusBar().runAction(RESTORE);
        assertView(fixture, AWAY, -62, false);
      });
    }
  }

  @Test
  void restoreTracksWhatRemainsAfterTheBuilderChangesTheView() throws Exception {
    try (var fixture = open(BOX)) {
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane();
        pane.cutAbove(-62);
        assertInlineAction(pane, REVEAL, "Reveal above cutaway").doClick(0);
        var framed = pane.camera();
        pane.cutAbove(-57);
        assertInlineAction(pane, RESTORE, "Restore view");
        pane.moveTo(AWAY);
        assertEquals(
            "There are no earlier view settings to restore.",
            fixture.view().unavailableReason(RESTORE));
        var button = (JButton) named(pane, "previewShowSelection");
        if (button != null) assertEquals(SHOW, button.getClientProperty("studio.actionId"));
        pane.moveTo(framed);
        assertInlineAction(pane, RESTORE, "Restore view").doClick(0);
        assertView(fixture, AWAY, -57, true);
      });
    }
  }

  private static JTextArea previewText(View3dPane pane) {
    return (JTextArea) named(pane, "previewOutOfView");
  }

  private static JButton assertInlineAction(View3dPane pane, String id, String label) {
    var button = (JButton) named(pane, "previewShowSelection");
    assertNotNull(button);
    assertEquals(id, button.getClientProperty("studio.actionId"));
    assertEquals(label, button.getText());
    assertEquals(label, button.getAccessibleContext().getAccessibleName());
    assertTrue(button.isFocusable());
    return button;
  }

  private static void captureNotice(
      Theme theme, View3dPane pane, String image, String id, String label) throws Exception {
    ReviewScreenshotTest.shoot(
        image,
        theme,
        pane,
        NARROW,
        () -> {
          var action = assertInlineAction(pane, id, label);
          assertTrue(
              action.getWidth() >= action.getPreferredSize().width,
              () ->
                  label
                      + " is "
                      + action.getWidth()
                      + " wide, needs "
                      + action.getPreferredSize().width);
          assertEquals(action.getSize(), action.getVisibleRect().getSize());
          var text = previewText(pane);
          assertEquals(text.getText(), text.getAccessibleContext().getAccessibleName());
          assertTrue(text.getHeight() >= text.getPreferredSize().height);
          assertEquals(text.getSize(), text.getVisibleRect().getSize());
        });
  }

  private static void pressSpace(JButton button) {
    space(button, "pressed SPACE");
    space(button, "released SPACE");
  }

  private static void space(JButton button, String key) {
    var binding = button.getInputMap().get(KeyStroke.getKeyStroke(key));
    assertNotNull(binding);
    button.getActionMap().get(binding).actionPerformed(new ActionEvent(button, 0, key));
  }

  private static void assertView(Fixture fixture, Camera camera, int cut, boolean design) {
    assertEquals(camera, fixture.pane().camera());
    assertEquals(CutRegion.above(cut), fixture.pane().cutRegion());
    assertEquals(design, fixture.view().localScene().designShown());
  }

  private static JMenuItem viewMenuItem(WorkspaceView view, String id) {
    var bar = MenuBars.build(view);
    for (var component : bar.getComponents()) {
      if (!(component instanceof JMenu menu) || !"View".equals(menu.getText())) continue;
      for (var part : menu.getMenuComponents()) {
        if (!(part instanceof JMenu preview) || !"Preview".equals(preview.getText())) continue;
        for (var item : preview.getMenuComponents())
          if (item instanceof JMenuItem command
              && id.equals(command.getClientProperty("studio.actionId"))) return command;
      }
    }
    throw new AssertionError("Missing View › Preview command " + id);
  }

  private static String label(Component root, String name) {
    return ((JLabel) named(root, name)).getText();
  }

  private Fixture open(String name) throws Exception {
    return open(name, Theme.DARK);
  }

  private Fixture open(String name, Theme theme) throws Exception {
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
        volume foundation {
          region = { min = [7, -62, 7] max = [7, -62, 7] }
        }
        """);
    var terrain = new Terrain(site);
    terrain.writeFiles();
    var local =
        DemoSiteFixture.localWithFakeLanguage(
            site, language(terrain), List.of(Path.of("site.ae"), Path.of(FILE)));
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          var workspace = new WorkspaceView(local);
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
      return new Fixture(view, terrain);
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

  private static LanguageServer language(Terrain terrain) {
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
                new LanguageServer.Box(4, -61, 4, 10, -58, 10)),
            new LanguageServer.Element(
                FOUNDATION,
                "volume",
                "example",
                FILE,
                6,
                8,
                new LanguageServer.Box(7, -62, 7, 7, -62, 7)));
    var versions = Map.of(FILE, 1, "site.ae", 1);
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "context", "chosenContext" -> Optional.ofNullable(terrain.context);
                  case "onChange" -> terrain.listen((Runnable) args[0]);
                  case "elementCells" -> terrain.elementCells((String) args[0]);
                  case "elements", "shownElements" -> elements;
                  case "elementVersions", "fileVersions" -> versions;
                  case "elementsSnapshot" -> Optional.of(SNAPSHOT);
                  case "request", "backgroundRequest" ->
                      reply((String) args[0], (Map<?, ?>) args[1], terrain);
                  default -> method.invoke(unavailable, args);
                });
  }

  private static CompletableFuture<Object> reply(String method, Map<?, ?> params, Terrain terrain) {
    return switch (method) {
      case "ae/workspace/members" -> CompletableFuture.completedFuture(members(params));
      case "ae/tool/list" -> CompletableFuture.completedFuture(Map.of("tools", List.of()));
      case "ae/scene/tiles" -> CompletableFuture.completedFuture(terrain.tiles(params));
      case "ae/scene/designCells" -> terrain.designCells(params);
      default -> CompletableFuture.failedFuture(new UnsupportedOperationException(method));
    };
  }

  private static Map<String, Object> members(Map<?, ?> params) {
    var start = (Map<?, ?>) params.get("start");
    int line = ((Number) start.get("line")).intValue();
    boolean path = line == 0;
    var name = path ? PATH : line == 6 ? FOUNDATION : BOX;
    return Map.of(
        "compile",
        1L,
        "snapshot",
        SNAPSHOT,
        "stale",
        false,
        "versions",
        Map.of(FILE, 1L, "site.ae", 1L),
        "element",
        Map.of("name", name, "kind", path ? "trail" : "volume", "component", "example"),
        "members",
        List.of(member(name, line + 1L)));
  }

  private static Map<String, Object> member(String name, long line) {
    boolean path = name.equals(PATH);
    MemberValue value =
        path ? POINTS : new MemberValue.BoxValue(name.equals(FOUNDATION) ? FOUNDATION_SPAN : SPAN);
    var member = new HashMap<String, Object>();
    member.put("name", path ? "vertices" : "region");
    member.put("type", path ? "POSITIONS" : "BOX");
    member.put("presence", "required");
    member.put("words", null);
    member.put("fields", null);
    member.put(
        "range",
        Map.of(
            "start", Map.of("line", line, "character", path ? 13L : 11L),
            "end", Map.of("line", line, "character", path ? 39L : 54L)));
    member.put("value", value.toJson());
    if (path) member.put("footprint", true);
    return member;
  }

  /// Serves one tile in each layer. The path crosses both faces at (7, 7), so using the higher
  /// design face as its reference would be observable.
  private static final class Terrain {
    private static final String WORLD_SNAPSHOT = "a".repeat(64);
    private static final int SAVED_FACE = -60;
    private static final String SAVED_TILE = "b".repeat(64);
    private static final String PROPOSED_TILE = "d".repeat(64);
    private final Path site;
    private final AtomicLong cellReplies = new AtomicLong();
    private volatile LanguageContext context;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean cellsAnswered;
    private volatile boolean buriedCell;

    Terrain(Path site) {
      this.site = site;
    }

    Runnable listen(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    Optional<LanguageServer.ElementCells> elementCells(String name) {
      if (!cellsAnswered || !name.equals(FOUNDATION)) return Optional.empty();
      var runs = List.of(new LanguageServer.Run(-62, 7, 7, 1, "write", "minecraft:stone"));
      return Optional.of(
          new LanguageServer.ElementCells(name, Map.of(FILE, 1, "site.ae", 1), runs));
    }

    // Puts the foundation's one cell, two blocks under the ground's face, in the design's cells.
    void serveBuriedCell() {
      buriedCell = true;
    }

    // As a live Engine does when a read it was asked for comes back.
    void answerCells() {
      cellsAnswered = true;
      listeners.forEach(Runnable::run);
    }

    void writeFiles() throws IOException {
      Files.createDirectories(site.resolve(".ae/snapshots"));
      Files.createDirectories(site.resolve(".ae/scene/tiles"));
      Files.createDirectories(site.resolve(".ae/scene/cells"));
      Files.writeString(
          site.resolve(".ae/snapshots/" + WORLD_SNAPSHOT + ".json"),
          """
          {"box":{"count_x":4,"count_z":4,"cx":0,"cz":0},"chunks":[]}
          """);
      writeFace(SAVED_TILE, Layer.WORLD, SAVED_FACE);
      writeFace(PROPOSED_TILE, Layer.DESIGN, SAVED_FACE + 1);
    }

    private void writeFace(String key, Layer layer, int y) throws IOException {
      var vertices = new ArrayList<Integer>();
      for (var corner :
          List.of(new Point(7, y, 7), new Point(7, y, 8), new Point(8, y, 8), new Point(8, y, 7))) {
        vertices.add((int) corner.x() * VertexLayout.UNITS);
        vertices.add((int) corner.y() * VertexLayout.UNITS);
        vertices.add((int) corner.z() * VertexLayout.UNITS);
        vertices.add(0);
        vertices.add(0);
      }
      Files.writeString(
          site.resolve(tilePath(key)),
          """
          {"assets":null,"count":1,"detail":0,"layer":"%s","tx":0,"tz":0,
           "unit":64,"unknown":0,"textures":[],
           "quads":{"marks":[%d],"shades":[0],"textures":[-1],"tints":[16777215],
                    "translucent":[0],"vertices":%s}}
          """
              .formatted(layer.word(), layer == Layer.WORLD ? 0 : 1, Json.encode(vertices)));
    }

    private static String tilePath(String key) {
      return ".ae/scene/tiles/" + key + ".json";
    }

    Map<String, Object> tiles(Map<?, ?> params) {
      var layers = Json.array(params.get("layers"));
      var layer = layers.contains("world") ? Layer.WORLD : Layer.DESIGN;
      var key = layer == Layer.WORLD ? SAVED_TILE : PROPOSED_TILE;
      var region = Json.object(params.get("region"));
      var min = Json.array(region.get("min"));
      var max = Json.array(region.get("max"));
      boolean includesOrigin =
          (long) min.get(0) <= 0
              && (long) max.get(0) >= 0
              && (long) min.get(2) <= 0
              && (long) max.get(2) >= 0;
      var tile =
          Map.of(
              "built",
              false,
              "detail",
              0L,
              "key",
              "sha256:" + key,
              "layer",
              layer.word(),
              "path",
              tilePath(key),
              "quads",
              1L,
              "tx",
              0L,
              "tz",
              0L);
      var reply = new HashMap<String, Object>();
      reply.put("assets", null);
      reply.put("compile", params.get("compile"));
      reply.put("stale", false);
      reply.put("tiles", includesOrigin ? List.of(tile) : List.of());
      reply.put("versions", layer == Layer.DESIGN ? Map.of(FILE, 1L, "site.ae", 1L) : Map.of());
      return reply;
    }

    // Selection reveal uses the outline and top faces, so the cell index is empty in any region
    // unless a test asks for the buried cell.
    CompletableFuture<Object> designCells(Map<?, ?> params) {
      var runs = buriedCell ? List.of(buriedRun()) : List.of();
      var content = Json.encode(Map.of("region", params.get("region"), "runs", runs));
      // Give concurrent requests separate files so a reader never sees a partially rewritten reply.
      var path = ".ae/scene/cells/%064x.json".formatted(cellReplies.incrementAndGet());
      try {
        Files.writeString(site.resolve(path), content);
        return CompletableFuture.completedFuture(
            Map.of(
                "built",
                true,
                "compile",
                params.get("compile"),
                "path",
                path,
                "runs",
                0L,
                "stale",
                false,
                "versions",
                Map.of(FILE, 1L, "site.ae", 1L)));
      } catch (IOException failure) {
        return CompletableFuture.failedFuture(failure);
      }
    }
  }

  private static Map<String, Object> buriedRun() {
    return Map.of(
        "x",
        7L,
        "y",
        -62L,
        "z",
        7L,
        "length",
        1L,
        "role",
        "write",
        "owner",
        FOUNDATION,
        "block",
        "minecraft:stone",
        "held",
        false,
        "in_place",
        false,
        "properties",
        Map.of());
  }

  private record Fixture(WorkspaceView view, Terrain terrain) implements AutoCloseable {
    View3dPane pane() {
      return view.view3dPane();
    }

    void loadGround() throws Exception {
      showGround();
      awaitGround();
    }

    void showGround() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        terrain.context =
            new LanguageContext(
                1, new LanguageContext.Input(Terrain.WORLD_SNAPSHOT, "client"), null);
        view.localScene().reconcile();
      });
    }

    void reloadGround() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        view.localScene().retry();
        assertNull(
            pane().selectionShown(), "the reference is lost while the same snapshot reloads");
      });
      awaitGround();
    }

    private void awaitGround() throws Exception {
      awaitState(
          () -> {
            var shown = pane().selectionShown();
            return shown != null
                && shown.horizontalPath()
                && shown.bottom() == Terrain.SAVED_FACE
                && !view.sceneLayers().designMeshes().isEmpty();
          },
          "the saved ground face and the higher design tile");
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
