package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealDeclarationPickTest {
  private static final Path DESIGN = Path.of("bay/platform_east.ae");
  private static final String PREFIX = "bay.platform_east_leg_";
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String OUTLINES_ONLY =
      "Showing design outlines. No compiled cells are shown.";
  private static final Path POSTS = Path.of("bay/yard_posts.ae");
  private static final String POSTS_SOURCE =
      """
      # Accès 🚧
      cells west_post { box = { min = [48, 64, 107] max = [48, 69, 107] } block = "minecraft:stone" } \
      cells east_post { box = { min = [54, 64, 107] max = [54, 69, 107] } block = "minecraft:stone" }
      """;

  @TempDir Path temporary;

  @Test
  void aPickInAClosedTabRevealsTheSecondDeclarationOnTheLine() throws Exception {
    var view = openYardWithPosts();
    try {
      SwingUtilities.invokeAndWait(() -> pickEastPostFromClosedTab(view));
      awaitState(() -> !view.editorPanel().opening(), "the picked source read", 30);
      SwingUtilities.invokeAndWait(() -> {
        var editor = view.editorPanel();
        assertEquals(POSTS, editor.currentFile());
        int start = POSTS_SOURCE.indexOf("cells east_post");
        assertEquals(2, editor.caretLine());
        assertEquals(start - POSTS_SOURCE.indexOf('\n'), editor.caretColumn());
        assertEquals(start, editor.selectedEditor().area().getCaretPosition());
        assertEquals("bay.east_post", view.previewSlice().selected());
        assertEquals("bay.east_post", InspectorTestHooks.shownElement(view.elementInspector()));
      });
      awaitMembers(view, "bay.east_post");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aNewerCaretChoiceSupersedesADeclarationPickReadingItsSource() throws Exception {
    var view = openYardWithPosts();
    try {
      SwingUtilities.invokeAndWait(() -> {
        pickEastPostFromClosedTab(view);
        // The disk result cannot reach Swing until this newer caret choice has taken effect.
        var area = view.editorPanel().selectedEditor().area();
        area.setCaretPosition(area.getText().indexOf("cells platform_east_leg_ne"));
        assertSelected(view, "ne", 11);
      });
      awaitState(() -> !view.editorPanel().opening(), "the superseded source read", 30);
      SwingUtilities.invokeAndWait(() -> {
        assertSelected(view, "ne", 11);
        assertEquals(1, view.editorPanel().caretColumn());
        assertEquals(PREFIX + "ne", InspectorTestHooks.shownElement(view.elementInspector()));
      });
      awaitMembers(view, PREFIX + "ne");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openYardWithPosts() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "pinned Engine runtime is required");
    var root = materializeYard();
    Files.writeString(root.resolve(POSTS.getFileName()), POSTS_SOURCE);
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var view = openWorkspace(site, engine);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      selectBlockList((LanguageServerSession) site.lsp());
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN));
      awaitState(() -> DESIGN.equals(view.editorPanel().currentFile()), "the platform tab", 30);
      awaitState(
          () ->
              view.view3dPane().hasSceneDeclarationsToPick()
                  && new SliceSource.Extent(34, 63, 99, 54, 70, 107)
                      .equals(view.view3dPane().outlinesExtent()),
          "the yard and both posts are pickable",
          30);
      awaitState(() -> listed(view, PREFIX + "ne") != null, "the Site tree lists the platform", 30);
      // The file's row opens by itself only when its elements arrive after the file is opened.
      SwingUtilities.invokeAndWait(() ->
          WorkspaceTestSupport.component(view, JTree.class)
              .expandPath(listed(view, PREFIX + "ne").getParentPath()));
      return view;
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  /// The tree fills in after the preview does, and only then can a pick select a row in it.
  private static TreePath listed(WorkspaceView view, String name) {
    var model = WorkspaceTestSupport.component(view, JTree.class).getModel();
    return listed(model, new TreePath(model.getRoot()), name);
  }

  private static TreePath listed(TreeModel model, TreePath path, String name) {
    var node = path.getLastPathComponent();
    var item = SiteTreeTest.item(path);
    if (item != null && item.declaration() != null && name.equals(item.declaration().name()))
      return path;
    for (int i = 0; i < model.getChildCount(node); i++) {
      var found = listed(model, path.pathByAddingChild(model.getChild(node, i)), name);
      if (found != null) return found;
    }
    return null;
  }

  private static void pickEastPostFromClosedTab(WorkspaceView view) {
    var editor = view.editorPanel();
    assertEquals(DESIGN, editor.currentFile());
    assertFalse(editor.hasTab(POSTS));
    view.setSize(WINDOW);
    layout(view);
    var pane = view.view3dPane();
    pane.moveTo(new Camera(54.5, 66.5, 107.5, 0, 0.25, 20));
    var pixel = project(pane, 54.5, 66.5, 107.5);
    assertTrue(pane.editBounds().contains(pixel), pixel.toString());
    click(pane, pixel);
    assertTrue(editor.opening(), "the picked declaration needs a source read");
    assertEquals("bay.east_post", view.previewSlice().selected());
    assertEquals("bay.east_post", InspectorTestHooks.shownElement(view.elementInspector()));
  }

  @Test
  void aWorldFreeRailYardSelectsAnUnselectedLegInTheWorkspace() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "pinned Engine runtime is required");
    var root = materializeYard();
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var view = openWorkspace(site, engine);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      selectBlockList(session);
      var pane = edt(() -> WorkspaceTestSupport.component(view, View3dPane.class));
      awaitState(
          () -> new SliceSource.Extent(34, 63, 99, 42, 70, 107).equals(pane.outlinesExtent()),
          "all five declared outlines",
          30);
      var inspector = edt(() -> WorkspaceTestSupport.component(view, ElementInspector.class));
      SwingUtilities.invokeAndWait(() -> view.reveal(PREFIX + "nw"));
      awaitState(
          () -> (PREFIX + "nw").equals(InspectorTestHooks.shownElement(inspector)),
          "the first leg",
          30);
      awaitState(pane::hasSceneDeclarationsToPick, "current declaration addresses", 30);
      SwingUtilities.invokeAndWait(() -> pickFrontLeg(view, pane));
      awaitState(
          () -> (PREFIX + "se").equals(InspectorTestHooks.shownElement(inspector)),
          "the picked leg",
          30);
      SwingUtilities.invokeAndWait(() -> pickInSlices(view, pane));
      awaitState(
          () -> (PREFIX + "ne").equals(InspectorTestHooks.shownElement(inspector)),
          "the side's leg",
          30);
      SwingUtilities.invokeAndWait(() -> pickAtTargetAndKeepWorldFreeOutlinesPickable(view, pane));
      checkRetainedDeclarations(view, pane, session);
      assertNull(session.context().orElseThrow().snapshot());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anArmedAnnotationKeepsTheSelectedDeclarationOnAnOutlineClick() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "pinned Engine runtime is required");
    var root = materializeYard();
    WorldServeFixture.convert(engine, root);
    var world = WorldServeFixture.scope(engine, root).inspection();
    var site = DemoSite.openWorld(world);
    var view = openWorkspace(site, engine);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      selectBlockList((LanguageServerSession) site.lsp());
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN));
      WorkspaceTestSupport.awaitLoaded(view);
      var pane = edt(view::view3dPane);
      awaitState(pane::hasSceneDeclarationsToPick, "current declaration addresses", 30);
      SwingUtilities.invokeAndWait(() -> selectNorthwestInScene(view, pane));
      awaitMembers(view, PREFIX + "nw");
      awaitState(pane::hasSceneDeclarationsToPick, "declaration addresses in the open design", 30);
      var draft = new AtomicReference<DialogScaffold>();
      SwingUtilities.invokeAndWait(() -> checkArmedOutlineClick(view, pane, draft));
      ReviewScreenshotTest.shootEveryTheme("annotation-outline-fallback", view, WINDOW);
      SwingUtilities.invokeAndWait(
          () -> checkCoordinateFallbackAndReturnToScene(view, pane, draft));
      assertTrue(new Annotations(root, world.format()).read().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void checkArmedOutlineClick(
      WorkspaceView view, View3dPane pane, AtomicReference<DialogScaffold> draft) {
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    tree.expandPath(tree.getSelectionPath());
    view.reveal(PREFIX + "nw");
    view.run("view.annotations");
    layout(view);
    var panel = WorkspaceTestSupport.component(view, AnnotationsPanel.class);
    AnnotationsTestHooks.addPromptForTest(panel, draft::set);
    assertSelected(view, "nw", 6);
    var member = view.elementInspector().currentAddress();
    assertNotNull(member);
    assertFalse(pane.canPickSceneCells());
    assertNull(view.unavailableReason("annotations.add-by-click"));
    view.run("annotations.add-by-click");
    layout(view);
    var otherLeg = project(pane, 42.5, 65.5, 107.5);
    assertTrue(pane.editBounds().contains(otherLeg), otherLeg.toString());
    click(pane, otherLeg);
    assertSelected(view, "nw", 6);
    assertEquals(member, view.elementInspector().currentAddress());
    assertTrue(
        pane.annotationCanvas().isPopoverOpen(),
        "clicking in empty space opens the inline canvas composer without changing selection");
    assertNull(draft.get(), "canvas annotation uses the inline popover instead of a modal dialog");
  }

  private static void checkCoordinateFallbackAndReturnToScene(
      WorkspaceView view, View3dPane pane, AtomicReference<DialogScaffold> draft) {
    var panel = WorkspaceTestSupport.component(view, AnnotationsPanel.class);
    var coords = (JButton) visible(panel, c -> "annotations.add-at".equals(c.getName()));
    assertNotNull(coords);
    pane.annotationCanvas().cancel();
    assertFalse(pane.annotationCanvas().isPopoverOpen());

    view.run("annotations.add-by-click");
    assertTrue(pane.annotationCanvas().isActive());
    coords.doClick();
    assertNotNull(draft.get(), "the coordinate action opens the form");
    assertFalse(pane.annotationCanvas().isActive());

    view.run("annotations.add-by-click");
    assertTrue(pane.annotationCanvas().isActive());
    view.run("scene.mode-plan");
    assertTrue(
        pane.annotationCanvas().isActive(), "switching to Top keeps canvas annotate mode active");
    view.run("annotations.add-by-click");
    assertFalse(pane.annotationCanvas().isActive());
    view.run("scene.mode-3d");
    layout(view);
    click(pane, project(pane, 42.5, 65.5, 107.5));
    assertSelected(view, "se", 21);
  }

  @Test
  void aWorldFreeRailYardDescribesTheOutlinesAndRevealsOnlyOnRequest() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "pinned Engine runtime is required");
    var root = materializeYard();
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var view = openWorkspace(site, engine);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      selectBlockList(session);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN));
      WorkspaceTestSupport.awaitLoaded(view);
      var pane = edt(view::view3dPane);
      awaitState(pane::hasSceneDeclarationsToPick, "current declaration addresses", 30);
      SwingUtilities.invokeAndWait(() -> selectNorthwestInScene(view, pane));
      awaitMembers(view, PREFIX + "nw");
      awaitState(pane::hasSceneDeclarationsToPick, "declaration addresses in the open design", 30);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(DESIGN + ":6", view.caretPlace());
        pickSouthwestInTop(view);
      });
      awaitMembers(view, PREFIX + "sw");
      SwingUtilities.invokeAndWait(() -> assertOutlineOnly(pane));
      ReviewScreenshotTest.shootEveryTheme("rail-yard-top-outlines", view, WINDOW);
      checkSideReveal(view, pane);
      SwingUtilities.invokeAndWait(() -> checkTopReveal(view));
      assertNull(session.context().orElseThrow().snapshot());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openWorkspace(DemoSite site, Path engine) throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(site.root(), true);
    preferences.setEnginePath(engine);
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      return WorkspaceView.of(site).changeTheme(theme -> {}).preferences(preferences).build();
    });
  }

  private static void selectNorthwestInScene(WorkspaceView view, View3dPane pane) {
    view.run("view.inspector");
    view.setSize(WINDOW);
    layout(view);
    var camera = new Camera(34.5, 67.5, 99.5, 0, 0.25, 20);
    pane.moveTo(camera);
    var pixel = project(pane, 34.5, 67.5, 99.5);
    assertTrue(pane.editBounds().contains(pixel), pixel.toString());
    click(pane, pixel);
    assertEquals(camera, pane.camera());
  }

  private static void pickSouthwestInTop(WorkspaceView view) {
    view.run("scene.mode-plan");
    layout(view);
    var slice = view.previewSlice();
    slice.setLayerY(66);
    slice.setSectionZ(103);
    click(slice, slicePoint(slice, 34.5, 66.5, 107.5));
    assertEquals(PREFIX + "sw", slice.selected());
    assertEquals(66, slice.layerY());
  }

  private static void checkSideReveal(WorkspaceView view, View3dPane pane) throws Exception {
    var deck =
        edt(() -> {
          view.run("scene.mode-elevation");
          layout(view);
          var slice = view.previewSlice();
          assertEquals(103, slice.sectionZ());
          var deckPixel = slicePoint(slice, 38.5, 70.5, 103.5);
          click(slice, deckPixel);
          assertEquals("bay.platform_east", slice.selected());
          assertOutlineOnly(pane);
          view.reveal(PREFIX + "nw");
          return deckPixel;
        });
    awaitMembers(view, PREFIX + "nw");
    ReviewScreenshotTest.shootEveryTheme("rail-yard-side-selection-outside", view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.previewSlice();
      var camera = pane.camera();
      assertEquals(103, slice.sectionZ());
      assertEquals(deck, slicePoint(slice, 38.5, 70.5, 103.5));
      assertSelectionReveal(view, "is outside Z 103. Show it at Z 99.");
      assertEquals(99, slice.sectionZ());
      slicePoint(slice, 34, 66, 99);
      slicePoint(slice, 35, 70, 100);
      assertEquals(66, slice.layerY());
      assertEquals(camera, pane.camera());
      assertEquals(PREFIX + "nw", slice.selected());
      assertNull(selectionAction(pane));
      assertOutlineOnly(pane);
    });
    ReviewScreenshotTest.shootEveryTheme("rail-yard-side-selection-revealed", view, WINDOW);
  }

  private static void checkTopReveal(WorkspaceView view) {
    var pane = view.view3dPane();
    var slice = view.previewSlice();
    var camera = pane.camera();
    view.run("scene.mode-plan");
    layout(view);
    assertEquals(66, slice.layerY());
    slice.setLayerY(70);
    assertTrue(slice.hasOutlineInSlice(), "The deck is still on this layer");

    view.run("scene.toggle-outlines");
    assertFalse(slice.hasOutlineInSlice());
    assertNull(selectionAction(pane));
    assertNotNull(visibleLabel(pane, "Design outlines are hidden. No compiled cells are shown."));
    assertEquals("Design outlines are hidden.", view.unavailableReason("view.show-selection"));
    view.run("view.show-selection");
    assertEquals(70, slice.layerY());
    assertFalse(pane.outlinesShown());

    view.run("scene.toggle-outlines");
    assertEquals(70, slice.layerY());
    assertSelectionReveal(view, "is outside Y 70. Show it at Y 69.");
    assertEquals(69, slice.layerY());
    slicePoint(slice, 34, 69, 99);
    slicePoint(slice, 35, 70, 100);
    assertEquals(99, slice.sectionZ());
    assertEquals(camera, pane.camera());
    assertEquals(PREFIX + "nw", slice.selected());
    assertNull(selectionAction(pane));
    assertOutlineOnly(pane);
  }

  private static void awaitMembers(WorkspaceView view, String name) throws Exception {
    awaitState(
        () -> {
          var members = view.elementInspector().currentMembers();
          return members != null && name.equals(members.members().element().name());
        },
        "Inspector members for " + name,
        30);
  }

  private static void assertOutlineOnly(View3dPane pane) {
    assertTrue(pane.sliceView().hasOutlineInSlice());
    assertTrue(pane.sliceView().visible().isEmpty());
    assertNotNull(visibleLabel(pane, OUTLINES_ONLY), OUTLINES_ONLY);
    assertNull(visibleLabel(pane, "The shapes make no cells."));
  }

  private static void assertSelectionReveal(WorkspaceView view, String direction) {
    var pane = view.view3dPane();
    layout(view);
    var notice = (JTextArea) visible(pane, c -> "previewOutOfView".equals(c.getName()));
    assertNotNull(notice, direction);
    assertTrue(notice.getText().endsWith(direction), notice.getText());
    var button = selectionAction(pane);
    assertNotNull(button);
    assertEquals("view.show-selection", button.getClientProperty("studio.actionId"));
    assertTrue(button.isFocusable());
    assertTrue(button.getWidth() > 0);
    assertEquals(button.getSize(), button.getVisibleRect().getSize());
    assertNull(view.unavailableReason("view.show-selection"));
    button.doClick(0);
  }

  private static JButton selectionAction(View3dPane pane) {
    return (JButton) visible(pane, c -> "previewShowSelection".equals(c.getName()));
  }

  private static Component visibleLabel(View3dPane pane, String text) {
    return visible(pane, c -> c instanceof JLabel label && text.equals(label.getText()));
  }

  private static Component visible(Component component, Predicate<Component> matches) {
    if (!component.isVisible()) return null;
    if (matches.test(component)) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var match = visible(child, matches);
        if (match != null) return match;
      }
    return null;
  }

  private static void selectBlockList(LanguageServerSession session) throws Exception {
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
    assertTrue(pane.hasSceneDeclarationsToPick());
    assertFalse(pane.canPickSceneCells());
    var meshClaims = new AtomicInteger();
    pane.onPickClaim(ray -> {
      meshClaims.incrementAndGet();
      return true;
    });
    click(pane, point);
    assertEquals(0, meshClaims.get(), "a visible declaration does not need a mesh claim");
    assertSelected(view, "se", 21);
    assertEquals(camera, pane.camera());
    assertEquals(CutRegion.above(69), pane.cutRegion());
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

  private static void pickAtTargetAndKeepWorldFreeOutlinesPickable(
      WorkspaceView view, View3dPane pane) {
    pane.moveTo(pane.camera().lookingAt(42.5, 65.5, 107.5));
    assertNotNull(view.unavailableReason("scene.select-at-target"));
    assertSelected(view, "ne", 11);
    view.run("scene.select-at-target");
    assertSelected(view, "ne", 11);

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
    assertEquals(0, scenePicks.get(), "a cell source needs a published drawing");
    assertSelected(view, "sw", 16);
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
    var matrix = pane.camera().viewProjection((double) width / height, pane.isWalking());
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
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    var filename = REGISTRY + ".json";
    var registry =
        Path.of("app/src/test/resources/contracts/plan-directory/one-box/.ae/registry")
            .resolve(filename);
    Files.copy(
        TestEngine.projectRoot().resolve(registry),
        Files.createDirectories(root.resolve(".ae/registry")).resolve(filename));
    Files.writeString(
        root.resolve(DESIGN.getFileName()),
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
