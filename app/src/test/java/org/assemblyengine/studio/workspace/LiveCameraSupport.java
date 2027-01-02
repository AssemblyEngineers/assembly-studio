package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.io.TempDir;

/// A copied Earthworks workspace whose views can be compared before and after an edit. Its tests
/// are in several classes because Gradle gives a whole class to one process.
abstract class LiveCameraSupport {
  static final Dimension WINDOW = new Dimension(1440, 900);

  /// A yaw that turns a camera placed far out at positive X and Z away from the site at the origin.
  /// Facing the site, a far camera can still show it as a speck in a corner of a tall preview.
  static final double AWAY_FROM_SITE = 2 + Math.PI;

  /// World points in Area 1 and the pad, used as the fixed marks in every view.
  static final double[][] MARKS = {{5.5, -60, 5.5}, {9.5, -58, 9.5}, {6.5, -62, 8.5}};

  @TempDir Path temporary;

  static final class Focus extends DefaultKeyboardFocusManager {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void grant(Component next) {
      grant(next, FocusEvent.Cause.UNKNOWN);
    }

    void grant(Component next, FocusEvent.Cause cause) {
      var old = owner;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old, cause));
    }

    void pressEscape(Component target) {
      grant(target);
      var key = new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
      assertTrue(
          getKeyEventDispatchers().stream()
              .anyMatch(dispatcher -> dispatcher.dispatchKeyEvent(key)),
          "The workspace did not route Escape.");
    }

    void pressReturn(Component target, boolean binding) {
      grant(target);
      var key = new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
      if (binding)
        assertTrue(SwingUtilities.processKeyBindings(key), "The canvas has no Return binding.");
      else
        assertTrue(
            getKeyEventDispatchers().stream()
                .anyMatch(dispatcher -> dispatcher.dispatchKeyEvent(key)),
            "The workspace did not route Return.");
    }

    boolean routesReturn(Component target) {
      grant(target);
      var key = new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
      return getKeyEventDispatchers().stream().anyMatch(d -> d.dispatchKeyEvent(key));
    }
  }

  record Earthwork(
      WorkspaceView view,
      Focus window,
      LanguageServerSession engine,
      StandIns standIns,
      DemoSite model) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }
  }

  /// Where the fixed marks stand on screen, and how big the drawing is.
  record Frame(ViewMode mode, List<double[]> pixels, Rectangle area, Camera camera) {
    void assertSame(Frame before, String after) {
      assertEquals(before.mode, mode, after + ": the view changed");
      assertEquals(before.area, area, after + ": the drawing area was resized");
      assertEquals(before.camera, camera, after + ": the camera moved");
      for (int i = 0; i < pixels.size(); i++) {
        var mark = MARKS[i];
        var was = before.pixels.get(i);
        var now = pixels.get(i);
        assertArrayEquals(
            was,
            now,
            0.01,
            () ->
                after
                    + ": "
                    + Arrays.toString(mark)
                    + " moved from "
                    + Arrays.toString(was)
                    + " to "
                    + Arrays.toString(now));
      }
    }
  }

  record Fixture(Path site, StudioPreferences preferences, Path executable) {}

  Fixture fixture() throws Exception {
    return fixture(EarthworksSite.copyAsBuiltTo(temporary.resolve("site")));
  }

  /// A `site.ae` folder, for a test that converts it itself.
  Fixture siteFixture() throws Exception {
    return fixture(EarthworksSite.copyTo(temporary.resolve("site")));
  }

  private Fixture fixture(EarthworksSite fixture) throws Exception {
    var site = fixture.site();
    var preferences = fixture.preferences(temporary.resolve("state"));
    return new Fixture(site, preferences, fixture.engine());
  }

  Earthwork openWorkspace(Theme theme, Fixture fixture) throws Exception {
    return openWorkspace(
        Theme.DARK,
        fixture,
        engine -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")));
  }

  /// Opens the fixture's site and waits until `opened` holds of its engine.
  Earthwork openWorkspace(Theme theme, Fixture fixture, Predicate<LanguageServerSession> opened)
      throws Exception {
    return openWorkspace(Theme.DARK, fixture, opened, view -> {});
  }

  /// Opens the fixture's site, hands the window to `made` on the event thread as soon as it is
  /// built, and waits until `opened` holds of its engine.
  Earthwork openWorkspace(
      Theme theme,
      Fixture fixture,
      Predicate<LanguageServerSession> opened,
      Consumer<WorkspaceView> made)
      throws Exception {
    var site = fixture.site();
    var ae = fixture.executable();
    if (Files.exists(site.resolve("site.ae"))) WorldServeFixture.convert(ae, site);
    var model = DemoSite.openWorld(WorldServeFixture.scope(ae, site).inspection());
    var window = new Focus();
    var standIns = new StandIns();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var mutations = new MutationRuns();
          var workspace =
              WorkspaceView.of(model)
                  .changeTheme(t -> {})
                  .preferences(fixture.preferences())
                  .mutationRuns(mutations)
                  .prompts(standIns.prompts())
                  .deliveries(standIns.deliveries())
                  .build();
          InspectorTestHooks.focusRequest(workspace.elementInspector(), window::grant);
          made.accept(workspace);
          return workspace;
        });
    var engine = (LanguageServerSession) model.lsp();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    await(
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        () -> "The fixture engine did not become ready: " + engine.state());
    try (var snapshots = Files.list(site.resolve(".ae-world/snapshots"));
        var registries = Files.list(site.resolve(".ae-world/registry"))) {
      engine
          .setContext(
              LanguageContext.Change.select(selector(snapshots.toList())),
              LanguageContext.Change.select(selector(registries.toList())))
          .get(60, TimeUnit.SECONDS);
    }
    await(() -> opened.test(engine));
    return new Earthwork(view, window, engine, standIns, model);
  }

  Earthwork open(Theme theme) throws Exception {
    var live = openWorkspace(Theme.DARK, fixture());
    var view = live.view();
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("bay.grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    await(() -> edt(() -> view.elementInspector().currentAddress() != null));
    layoutWindow(view);
    return live;
  }

  static void layoutWindow(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      layoutWorkspace(view);
    });
  }

  static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  static void show(WorkspaceView view, ViewMode mode) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(mode);
      layoutWorkspace(view);
    });
    await(
        () -> edt(() -> previewReady(view, mode)),
        () -> "Waiting for a frame in " + mode + ": " + edt(() -> previewState(view)));
    SwingUtilities.invokeAndWait(() -> layoutWorkspace(view));
  }

  static void layoutWorkspace(WorkspaceView view) {
    // A detached Swing tree does not run the window's layout passes for wrapped rows.
    for (int pass = 0; pass < 6; pass++) layout(view);
  }

  static boolean previewReady(WorkspaceView view, ViewMode mode) {
    var pane = view.view3dPane();
    return pane.mode() == mode
        && switch (mode) {
          // A restored camera is already placed, even before automatic framing. The opening
          // card can still hide that pose until the world is ready.
          case SCENE ->
              pane.rememberCamera()
                  && pane.outlinesExtent() != null
                  && !pane.editBounds().isEmpty()
                  && PreviewTestHooks.previewProgress(view.localScene()) == null;
          case PLAN -> sliceReady(pane, SchematicView.Mode.PLAN);
          case ELEVATION -> sliceReady(pane, SchematicView.Mode.ELEVATION);
          default -> throw new IllegalArgumentException("No camera frame in " + mode);
        };
  }

  static boolean sliceReady(View3dPane pane, SchematicView.Mode mode) {
    var slice = pane.sliceView();
    var saved = pane.rememberSlice(mode);
    return slice.mode() == mode
        && saved != null
        && saved.frame() != null
        && !slice.drawingBounds().isEmpty();
  }

  static String previewState(WorkspaceView view) {
    var pane = view.view3dPane();
    var slice = pane.sliceView();
    return """
    mode=%s, camera=%s, automatically framed=%s, moved or restored=%s
    outlines=%s, scene bounds=%s
    slice=%s %s, drawing bounds=%s
    world progress=%s, status=%s\
    """
        .formatted(
            pane.mode(),
            pane.camera(),
            pane.cameraFramed(),
            pane.cameraMoved(),
            pane.outlinesExtent(),
            pane.editBounds(),
            slice.mode(),
            pane.rememberSlice(slice.mode()),
            slice.drawingBounds(),
            PreviewTestHooks.previewProgress(view.localScene()),
            view.statusBar().message());
  }

  static Frame frame(WorkspaceView view) throws Exception {
    return edt(() -> {
      var pane = view.view3dPane();
      var mode = pane.mode();
      var pixels = new ArrayList<double[]>();
      if (mode == ViewMode.SCENE) {
        var matrix = pane.viewProjection();
        for (var mark : MARKS) {
          double w = matrix[3] * mark[0] + matrix[7] * mark[1] + matrix[11] * mark[2] + matrix[15];
          pixels.add(
              new double[] {
                ((matrix[0] * mark[0] + matrix[4] * mark[1] + matrix[8] * mark[2] + matrix[12]) / w
                        + 1)
                    * pane.getWidth()
                    / 2,
                (1
                        - (matrix[1] * mark[0]
                                + matrix[5] * mark[1]
                                + matrix[9] * mark[2]
                                + matrix[13])
                            / w)
                    * pane.getHeight()
                    / 2
              });
        }
        return new Frame(mode, pixels, pane.getBounds(), pane.camera());
      }
      var slice = pane.sliceView();
      for (var mark : MARKS) pixels.add(slice.shapePixel(mark[0], mark[1], mark[2]));
      // Notice rows lie over the drawing's bottom strip, so its height may change: where the
      // drawing starts and how wide it is may not.
      var area = SwingUtilities.convertRectangle(slice, slice.drawingBounds(), view);
      area.height = 0;
      return new Frame(mode, pixels, area, null);
    });
  }

  /// The frame holds for a while after something happened: the engine's reply and the form's
  /// rebuild arrive after the event itself.
  static void holds(WorkspaceView view, Frame before, String after) throws Exception {
    long started = System.nanoTime();
    for (int sample = 0; sample <= 8; sample++) {
      if (sample > 0) Thread.sleep(250);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 3; pass++) layout(view);
      });
      var current = frame(view);
      long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      current.assertSame(before, after + " (" + elapsed + " ms into the frame check)");
    }
  }

  static void pickMember(Earthwork live, ShapeId id) throws Exception {
    var view = live.view();
    var inspector = view.elementInspector();
    SwingUtilities.invokeAndWait(() ->
        assertTrue(
            inspector.revealAddress(id),
            () -> "Could not reveal " + id + ": " + inspectorState(live)));
    // The form selects the address immediately and queues focus until after layout. Observe both
    // on the next turn so a focus callback cannot change the address after the test acts on it.
    await(
        () ->
            edt(() -> {
              var owner = live.window().getFocusOwner();
              return id.equals(inspector.currentAddress())
                  && owner != null
                  && SwingUtilities.isDescendingFrom(owner, inspector);
            }),
        () ->
            "Waiting for the Inspector to select and focus "
                + id
                + ": "
                + edt(() -> inspectorState(live)));
  }

  static String inspectorState(Earthwork live) {
    var view = live.view();
    var inspector = view.elementInspector();
    var members = inspector.currentMembers();
    var focus = live.window().getFocusOwner();
    return "element=%s, address=%s, focus=%s, editor=%s, engine=%s, status=%s"
        .formatted(
            members == null ? null : members.members().element().name(),
            inspector.currentAddress(),
            focus == null ? null : focus.getClass().getSimpleName() + "[" + focus.getName() + "]",
            view.editorPanel().currentFile(),
            live.engine().state(),
            view.statusBar().message());
  }

  static Point drawingCanvasPoint(WorkspaceView view) {
    var slice = view.view3dPane().sliceView();
    var bounds = slice.drawingBounds();
    return new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
  }

  static void assertDrawingStripStaysReserved(
      WorkspaceView view, DrawingPrompt prompt, Point target) throws Exception {
    var preview = view.view3dPane();
    var slice = preview.sliceView();
    SwingUtilities.invokeAndWait(() -> {
      var at = target;
      var stripBefore =
          SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), slice);
      var inPreview = SwingUtilities.convertPoint(slice, at, preview);
      assertSame(slice, SwingUtilities.getDeepestComponentAt(preview, inPreview.x, inPreview.y));
      assertNotNull(slice.placementCell(at.x, at.y));
      assertTrue(slice.contains(at), "The point is in the drawable component.");
      var stripInPreview =
          SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), preview);
      assertFalse(stripInPreview.contains(inPreview), "The point is not under the strip.");
      slice.dispatchEvent(
          new MouseEvent(slice, MouseEvent.MOUSE_MOVED, 1, 0, at.x, at.y, 0, false));
      var after = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), slice);
      assertEquals(stripBefore, after, "The reserved strip stays anchored at the bottom.");
      int moved = prompt.getY();
      var cancel = find(prompt, AbstractButton.class, "tools.cancel");
      var overCancel =
          SwingUtilities.convertPoint(
              cancel, cancel.getWidth() / 2, cancel.getHeight() / 2, preview);
      assertSame(cancel, SwingUtilities.getDeepestComponentAt(preview, overCancel.x, overCancel.y));
      cancel.dispatchEvent(new MouseEvent(cancel, MouseEvent.MOUSE_ENTERED, 1, 0, 2, 2, 0, false));
      assertEquals(moved, prompt.getY(), "Cancel does not move on hover.");
    });
  }

  static void awaitNudge(Earthwork live, String action, ViewMode mode) throws Exception {
    var view = live.view();
    // An arrow can reach the grip's limit without a write. Wait for the next editable grip
    // and an idle editor, which cover both a completed edit and a move that stayed at the limit.
    await(
        () -> edt(() -> view.unavailableReason(action) == null && !view.editorPanel().isBusy()),
        () ->
            action
                + " did not become ready in "
                + mode
                + ": "
                + edt(() ->
                    view.unavailableReason(action)
                        + ", editor busy="
                        + view.editorPanel().isBusy()
                        + ", "
                        + inspectorState(live)));
  }

  static String shownTexts(Container root) {
    var out = new StringBuilder();
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
        out.append(label.getName()).append('=').append(label.getText()).append("; ");
      if (child instanceof JTextComponent text && !text.getText().isEmpty())
        out.append(text.getName()).append('=').append(text.getText()).append("; ");
      if (child instanceof Container inner) out.append(shownTexts(inner));
    }
    return out.toString();
  }

  /// The preview notice gives new elements priority over the selection row. When a cutaway hides
  /// the framed selection, the message names the cutaway. Reveal lifts it without moving the
  /// camera. Restore view restores both the cutaway and the camera from before Show in view.
  static void revealsWhatACutawayHides(WorkspaceView view) throws Exception {
    var pane = view.view3dPane();
    var selected = edt(pane::selectionShown);
    assertNotNull(selected);
    int below = selected.bottom() - 1;
    var before = new org.assemblyengine.studio.view3d.Camera[1];
    SwingUtilities.invokeAndWait(() -> {
      pane.cutAbove(below);
      before[0] = pane.camera();
      view.run("view.show-selection");
      assertNull(view.unavailableReason("view.reveal-selection"));
      assertNotNull(view.unavailableReason("view.restore-reveal"));
    });
    var said = edt(() -> statusText(view));
    assertTrue(
        said.contains(
            "The 3D cutaway at Y "
                + below
                + " hides "
                + selected.name()
                + ", which starts at Y "
                + selected.bottom()),
        said);
    SwingUtilities.invokeAndWait(() -> view.run("view.reveal-selection"));
    assertEquals(CutRegion.above(selected.top()), edt(pane::cutRegion));
    SwingUtilities.invokeAndWait(() -> view.run("view.restore-reveal"));
    assertEquals(CutRegion.above(below), edt(pane::cutRegion));
    assertEquals(before[0], edt(pane::camera));
    SwingUtilities.invokeAndWait(() -> pane.cutAbove(null));
  }

  static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    texts(view.statusBar(), text);
    return text.toString();
  }

  static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null)
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }

  static String outOfView(WorkspaceView view) throws Exception {
    return edt(() -> {
      var notice = view.view3dPane().newElementsNotice();
      if (notice != null) return notice;
      return named(view.view3dPane(), "previewOutOfView") instanceof JTextArea label
          ? label.getText()
          : null;
    });
  }

  static void assertDistantMarkerHasShowAction(WorkspaceView view) throws Exception {
    // A new element can be inside the camera frame and still be too small to see.
    SwingUtilities.invokeAndWait(
        () -> view.view3dPane().moveTo(new Camera(3, -64, 3, 2, 0.5, 4000)));
    await(
        () -> "The new element bay.marker is too far away to see".equals(outOfView(view)),
        () ->
            "No notice for a new element too small to see: "
                + outOfView(view)
                + " / "
                + edt(view.view3dPane()::camera));
    SwingUtilities.invokeAndWait(() ->
        assertEquals(
            View3dPane.SHOW_NEW_ELEMENT,
            ((AbstractButton) named(view.view3dPane(), "previewShowNewElements")).getText()));
    SwingUtilities.invokeAndWait(() -> {
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    ReviewScreenshotTest.shootEveryTheme("camera-new-element-too-far", view, WINDOW);
  }

  static final String MARKER =
      """

      cells marker {
        box = { min = [2, -64, 2] max = [4, -64, 4] }
        block = "minecraft:stone"
      }
      """;

  static void showAgentPostsFromFarAway(WorkspaceView view, Camera far) throws Exception {
    // Frame selection is for the selected element; only the notice's own command frames the new
    // elements.
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Frame selection", view.paletteActionName(Actions.get("view.show-selection")));
      assertNull(view.unavailableReason("view.show-new-elements"));
      assertEquals(
          View3dPane.SHOW_NEW_ELEMENTS,
          view.paletteActionName(Actions.get("view.show-new-elements")));
    });
    SwingUtilities.invokeAndWait(() -> {
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    ReviewScreenshotTest.shootEveryTheme("camera-agent-new-elements-too-far", view, WINDOW);
    pressNotice(view, View3dPane.SHOW_NEW_ELEMENTS);
    // The button frames the posts in the 3D view; it does not open the plan in Top.
    await(
        () -> edt(() -> view.view3dPane().camera().distance()) < 100,
        () ->
            "Show the new elements left the camera at "
                + edt(view.view3dPane()::camera)
                + " in "
                + edt(view.view3dPane()::mode));
    assertEquals(ViewMode.SCENE, edt(view.view3dPane()::mode));
    assertBoxInView(view, 12, -64, 2, 12, -62, 2, "east_post");
    assertBoxInView(view, 12, -64, 12, 12, -62, 12, "west_post");
    await(() -> outOfView(view) == null, () -> "Still named once shown: " + outOfView(view));
    // Once seen, they are elements like the others, however far the builder goes.
    SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
    await(() -> outOfView(view) == null, () -> "Seen elements named again: " + outOfView(view));
  }

  static void prepareMarkerMove(Earthwork live, Fixture fixture) throws Exception {
    var view = live.view();
    SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
    layoutWindow(view);
    await(() -> edt(view.view3dPane()::cameraFramed));
    SwingUtilities.invokeAndWait(() -> {
      live.standIns()
          .moveBlock
          .set((request, blocked, io, mover) ->
              NewDesignFileDialog.moveScaffold(
                      new NewDesignFile.Names(live.model()),
                      request.suggested(),
                      request.existing(),
                      request.unsaved(),
                      request.problem(),
                      blocked,
                      io,
                      mover)
                  .primaryButton()
                  .doClick());
      view.editorPanel().open(Path.of("bay/assembly.ae"));
    });
    await(() -> edt(() -> view.caretPlace().startsWith("bay/assembly.ae:")));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(MARKER));
  }

  static void openAgentPosts(WorkspaceView view, Fixture fixture, boolean createPlan)
      throws Exception {
    await(
        () -> edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()) == null,
        () ->
            "The workspace never allowed an agent turn: "
                + edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    Files.writeString(
        fixture.site().resolve("bay/posts.ae"),
        """
        cells east_post {
          box = { min = [12, -64, 2] max = [12, -62, 2] }
          block = "minecraft:stone"
        }

        cells west_post {
          box = { min = [12, -64, 12] max = [12, -62, 12] }
          block = "minecraft:stone"
        }
        """);
    if (createPlan) {
      makePlan(fixture);
    }
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    await(
        () -> edt(() -> view.proposals().isOpen()),
        () -> "The agent's changes were not opened for review");
  }

  static void awaitAgentPlan(Earthwork live) throws Exception {
    var view = live.view();
    // Let the engine report the posts and the selected plan settle during review.
    await(
        () ->
            live.engine().designCurrent()
                && live.engine().elements().stream()
                        .filter(e -> e.name().endsWith("_post") && e.box() != null)
                        .count()
                    == 2,
        () -> "The engine did not report the posts: " + live.engine().elements());
    await(
        () ->
            edt(() ->
                view.view3dPane().outlinesExtent() != null
                    && view.view3dPane().outlinesExtent().maxX() >= 12
                    && view.selectedPlanId() != null),
        () ->
            "The posts' outlines or the plan did not arrive: "
                + edt(view.view3dPane()::outlinesExtent)
                + " / "
                + edt(view::selectedPlanId));
    SwingUtilities.invokeAndWait(() -> {});
  }

  static void keepAgentPosts(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    await(
        () -> edt(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "Keep did not finish");
  }

  /// Waits for a current check that reports `present` and not `absent`, and for the window to have
  /// taken it.
  static void awaitReported(Earthwork live, List<String> present, List<String> absent)
      throws Exception {
    await(
        () -> {
          var engine = live.engine();
          if (!engine.designCurrent()) return false;
          var names = engine.elements().stream().map(LanguageServer.Element::name).toList();
          return names.containsAll(present) && absent.stream().noneMatch(names::contains);
        },
        () ->
            "The engine did not report "
                + present
                + " without "
                + absent
                + ": "
                + live.engine().elements().stream().map(LanguageServer.Element::name).toList());
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
  }

  /// Whether the middle of the 3D view says that the site is out of view.
  static boolean siteOutOfViewShown(WorkspaceView view) {
    var state = named(view.view3dPane(), "previewSiteOutOfView");
    return state != null && shownIn(view.view3dPane(), state);
  }

  /// Whether `part` and every container between it and `root` are visible.
  static boolean shownIn(Component root, Component part) {
    for (var at = part; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == root) return true;
    }
    return false;
  }

  /// Makes a plan of the fixture's design with the real engine, as an agent would.
  static void makePlan(Fixture fixture) throws Exception {
    var site = fixture.site();
    String snapshot, registry;
    try (var snapshots = Files.list(site.resolve(".ae-world/snapshots"));
        var registries = Files.list(site.resolve(".ae-world/registry"))) {
      snapshot =
          snapshots
              .map(path -> path.getFileName().toString())
              .filter(name -> name.endsWith(".json"))
              .findFirst()
              .orElseThrow()
              .substring(0, 12);
      registry = registries.findFirst().orElseThrow().getFileName().toString().substring(0, 12);
    }
    var ae = fixture.preferences().enginePath().orElseThrow();
    var process =
        new ProcessBuilder(
                ae.toString(),
                "--json",
                "plan",
                "--snapshot",
                snapshot,
                "--registry",
                registry,
                "--assembly",
                "bay")
            .directory(site.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      var output = new String(process.getInputStream().readAllBytes());
      assertTrue(process.waitFor(120, TimeUnit.SECONDS), "ae plan did not finish");
      assertEquals(0, process.exitValue(), output);
    } finally {
      process.destroyForcibly();
    }
  }

  /// The box from `min` to `max` inclusive lies whole in the 3D view and is big enough to see.
  static void assertBoxInView(
      WorkspaceView view, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String name)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = view.view3dPane();
      int w = pane.getWidth(), h = pane.getHeight();
      var m = pane.camera().viewProjection((double) w / h, pane.isWalking());
      double left = w, right = 0, top = h, bottom = 0;
      for (int corner = 0; corner < 8; corner++) {
        int x = (corner & 1) == 0 ? minX : maxX + 1;
        int y = (corner & 2) == 0 ? minY : maxY + 1;
        int z = (corner & 4) == 0 ? minZ : maxZ + 1;
        double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
        double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
        double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
        assertTrue(
            depth > 0 && px > 0 && px < w && py > 0 && py < h,
            name
                + " corner "
                + x
                + ", "
                + y
                + ", "
                + z
                + " is outside the view at "
                + px
                + ", "
                + py
                + ": "
                + pane.camera());
        left = Math.min(left, px);
        right = Math.max(right, px);
        top = Math.min(top, py);
        bottom = Math.max(bottom, py);
      }
      int least = StudioTheme.px("icon-sm");
      assertTrue(
          right - left >= least || bottom - top >= least,
          name + " is too small to see: " + (right - left) + " by " + (bottom - top));
    });
  }

  /// Presses the out of view notice's button once it shows with `label`. At Distance 4000 the
  /// world's loading notice takes the row for a while, and the button comes back after it.
  static void pressNotice(WorkspaceView view, String label) throws Exception {
    await(
        () ->
            edt(() -> {
              for (int pass = 0; pass < 3; pass++) layout(view);
              if (!(named(view.view3dPane(), "previewShowNewElements") instanceof AbstractButton b)
                  || !label.equals(b.getText())
                  || !b.isVisible()) return false;
              return clickIfReady(view, b);
            }),
        () -> "No " + label + " button: " + outOfView(view));
  }

  /// Moves the marker out of bay/assembly.ae with its finding's Move block while the camera is far
  /// out, and waits for the notice that names it as new and too far away to see.
  void moveTheMarkerFromFarAway(Earthwork live, Camera far, int move) throws Exception {
    var view = live.view();
    await(
        () ->
            live.engine().diagnostics().stream()
                .anyMatch(d -> d.code().equals("AE2002") && d.file().equals("bay/assembly.ae")),
        () ->
            "Move "
                + move
                + ": no finding for the block in bay/assembly.ae: "
                + live.engine().diagnostics());
    SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
    // The finding can arrive before its buffer version is confirmed. Click the enabled
    // action in the same event as the hit test so a new check cannot invalidate it. A button
    // blocked for a design check stays enabled so that its reason can be read, and a click on it
    // does nothing, so wait until it is not blocked.
    await(
        () ->
            edt(() -> {
              for (int pass = 0; pass < 3; pass++) layout(view);
              return named(view.view3dPane(), "designMessageAction") instanceof AbstractButton b
                  && DesignMessages.MOVE_BLOCK.equals(b.getActionCommand())
                  && b.isEnabled()
                  && !Buttons.isBlocked(b)
                  && clickIfReady(view, b);
            }),
        () ->
            "Move "
                + move
                + ": Move block was never ready: "
                + edt(() ->
                    named(view.view3dPane(), "designMessageAction") instanceof AbstractButton b
                        ? b.getText()
                            + " visible="
                            + b.isVisible()
                            + " enabled="
                            + b.isEnabled()
                            + " "
                            + b.getToolTipText()
                        : "none")
                + " / "
                + edt(() -> shownTexts(view.view3dPane()))
                + " / "
                + live.engine().diagnostics());

    await(
        () -> "The new element bay.marker is too far away to see".equals(outOfView(view)),
        () ->
            "Move "
                + move
                + ": no notice for the moved block: "
                + outOfView(view)
                + " / "
                + edt(view.view3dPane()::camera)
                + " / elements "
                + live.engine().elements().stream()
                    .map(e -> e.name() + "@" + e.path() + "=" + e.box())
                    .toList()
                + " / selected "
                + edt(view::selectedElementForTest)
                + " / bay/assembly.ae "
                + edt(() ->
                    view.editorPanel().openDesignText(Path.of("bay/assembly.ae")).orElse("closed"))
                + " / bay/marker.ae tab "
                + edt(() ->
                    view.editorPanel().openDesignText(Path.of("bay/marker.ae")).orElse("closed")));
  }

  record NavigationFrames(Frame top, Frame side, Frame scene, Camera camera) {}

  static void editPadWithoutReframing(Earthwork live, NavigationFrames frames, ShapeId pad)
      throws Exception {
    var view = live.view();
    var inspector = view.elementInspector();
    var preview = view.view3dPane();
    var top = frames.top();
    var side = frames.side();
    var camera = frames.camera();
    pickMember(live, pad);
    SwingUtilities.invokeAndWait(() -> view.run("inspector.pickLevel"));
    await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
    assertView(view, top, camera, -56, 8, pad, "Start Pick pad level");
    show(view, ViewMode.ELEVATION);
    assertView(view, side, camera, -56, 8, pad, "Top to Side during the pick");
    show(view, ViewMode.PLAN);
    assertView(view, top, camera, -56, 8, pad, "Side to Top during the pick");
    show(view, ViewMode.ELEVATION);
    SwingUtilities.invokeAndWait(() -> clickCell(view, 5, -61, 8));
    awaitLevel(view, -61);
    assertView(view, side, camera, -56, 8, pad, "Finish the level pick");
    show(view, ViewMode.PLAN);
    assertView(view, top, camera, -56, 8, pad, "Top after the pick");

    SwingUtilities.invokeAndWait(() -> {
      var level = assertInstanceOf(JTextField.class, named(inspector, "field-pads-0-level"));
      live.window().grant(level);
      level.setText("-60");
      level.postActionEvent();
    });
    awaitLevel(view, -60);
    assertView(view, top, camera, -56, 8, pad, "Pad level edit");

    var edit = edt(() -> MenuBars.build(view).getMenu(1));
    var canvas = preview.sliceView();
    SwingUtilities.invokeAndWait(() -> live.window().grant(canvas));
    for (var redo : List.of(false, true)) {
      var action = redo ? "edit.redo" : "edit.undo";
      SwingUtilities.invokeAndWait(() -> {
        for (var listener : edit.getMenuListeners()) listener.menuSelected(new MenuEvent(edit));
        var item = find(edit.getPopupMenu(), AbstractButton.class, action);
        assertNotNull(item);
        assertTrue(item.isEnabled(), item::getToolTipText);
        item.doClick(0);
      });
      awaitLevel(view, redo ? -60 : -61);
      assertView(view, top, camera, -56, 8, pad, action);
      assertSame(canvas, edt(live.window()::getFocusOwner), action + " returns to the preview");
    }
  }

  static void showSolveStopInView(
      Earthwork live, NavigationFrames frames, ShapeId area, ShapeId pad) throws Exception {
    var view = live.view();
    var inspector = view.elementInspector();
    var preview = view.view3dPane();
    var top = frames.top();
    var side = frames.side();
    var scene = frames.scene();
    var camera = frames.camera();
    // Move Pad 1 to the edge of Area 1, which makes the real solver stop on that address.
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      var from = "[6, -64, 6]";
      int at = source.getText().indexOf(from);
      assertTrue(at >= 0);
      source.replaceRange("[4, -64, 6]", at, at + from.length());
      view.reveal("bay.grade");
    });
    pickMember(live, area);
    var solve = "extension.earthworks.action.solve";
    await(() -> edt(() -> view.unavailableReason(solve) == null));
    SwingUtilities.invokeAndWait(() -> view.run(solve));
    SolvePreviewSteps.start(view);
    await(() ->
        edt(() ->
            pad.equals(inspector.currentAddress())
                && named(inspector, "designMessageSecondary") instanceof AbstractButton));
    SwingUtilities.invokeAndWait(() -> {
      preview.sliceView().panBy(300, 0);
      var showStop = named(inspector, "designMessageSecondary");
      assertNotNull(showStop);
      live.window().grant(showStop);
      click(view, showStop);
      // The native UI can return focus to the previous row after acting on a notice.
      var priorFocus = named(inspector, "shape-areas-0-box");
      assertNotNull(priorFocus);
      live.window().grant(priorFocus, FocusEvent.Cause.ACTIVATION);
    });
    int shownY = edt(preview.sliceView()::layerY);
    assertEquals(-60, shownY, "Show in view brings the stop to its layer");
    var shown = frame(view);
    assertNotEquals(top.pixels().getFirst()[0], shown.pixels().getFirst()[0]);
    assertView(view, shown, camera, shownY, 8, pad, "Show stop in view");
    ReviewScreenshotTest.shootEveryTheme("view-invariant-show-stop", view, WINDOW);
    show(view, ViewMode.ELEVATION);
    assertView(view, side, camera, shownY, 8, pad, "Side after a stop shown in Top");
    show(view, ViewMode.SCENE);
    assertView(view, scene, camera, shownY, 8, pad, "3D after a stop shown in Top");
    show(view, ViewMode.PLAN);
    assertView(view, shown, camera, shownY, 8, pad, "Top retains the frame requested");
  }

  /// Area 1 of the fixture's grade.ae, 4, -64, 4 to 10, -56, 10, whole and large in the 3D view.
  static void assertAreaFilled(WorkspaceView view, String when) throws Exception {
    assertAreaFilled(view, null, when);
  }

  /// Area 1 whole and large in the 3D view as `camera` shows it, or as the view's camera does when
  /// it is null.
  static void assertAreaFilled(WorkspaceView view, Camera camera, String when) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = view.view3dPane();
      int w = pane.getWidth(), h = pane.getHeight();
      var shown = camera == null ? pane.camera() : camera;
      var m = shown.viewProjection((double) w / h, false);
      double left = w, right = 0, top = h, bottom = 0;
      for (int corner = 0; corner < 8; corner++) {
        int x = (corner & 1) == 0 ? 4 : 11;
        int y = (corner & 2) == 0 ? -64 : -55;
        int z = (corner & 4) == 0 ? 4 : 11;
        double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
        double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
        double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
        assertTrue(
            depth > 0 && px > 0 && px < w && py > 0 && py < h,
            "Area 1 corner "
                + x
                + ", "
                + y
                + ", "
                + z
                + " is clipped "
                + when
                + " at "
                + px
                + ", "
                + py);
        left = Math.min(left, px);
        right = Math.max(right, px);
        top = Math.min(top, py);
        bottom = Math.max(bottom, py);
      }
      // Measure the scene area alone because the tool column does not affect the camera's fit.
      // At 1440 pixels the initial frame fits the whole design and Area 1 still fills over half
      // of the portrait scene along one axis.
      var scene = pane.editBounds();
      double fill = Math.max((right - left) / scene.width, (bottom - top) / scene.height);
      assertTrue(
          fill >= 0.55,
          "Area 1 fills only "
              + fill
              + " of the "
              + w
              + " by "
              + h
              + " 3D view "
              + when
              + ": "
              + shown);
    });
  }

  /// World coordinates of a design extent, or of the ground plane when both heights match.
  record PreviewExtent(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  static void assertNarrowPreviewContains(WorkspaceView view, PreviewExtent... boxes)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = view.view3dPane();
      int w = pane.getWidth(), h = pane.getHeight();
      assertTrue(w < h, "The 3D pane should be narrow for this case: " + w + " by " + h);
      var shown = pane.editBounds();
      int margin = StudioTheme.px("space-8");
      shown.grow(-margin, -margin);
      var m = pane.camera().viewProjection((double) w / h, pane.isWalking());
      for (var box : boxes) {
        for (int corner = 0; corner < 8; corner++) {
          boolean upper = (corner & 2) != 0;
          if (upper && box.minY() == box.maxY()) continue;
          int x = (corner & 1) == 0 ? box.minX() : box.maxX();
          int y = upper ? box.maxY() : box.minY();
          int z = (corner & 4) == 0 ? box.minZ() : box.maxZ();
          double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
          double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
          double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
          assertTrue(
              depth > 0 && shown.contains(px, py),
              "Corner "
                  + x
                  + ", "
                  + y
                  + ", "
                  + z
                  + " is at "
                  + px
                  + ", "
                  + py
                  + ", outside "
                  + shown
                  + " at "
                  + pane.camera());
        }
      }
    });
  }

  static final String SECOND_AREA =
      "} },\n    { box = { min = [12, -64, 5] max = [15, -54, 9] } }\n  ]";

  static void shapeSlice(WorkspaceView view, String axis, int at, int x, int y) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var preview = view.view3dPane();
      setCut(preview, axis, at);
      preview.sliceView().zoomIn();
      preview.sliceView().panBy(x, y);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  static void assertBothAreasFramed(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = view.view3dPane();
      int w = pane.getWidth(), h = pane.getHeight();
      var m = pane.camera().viewProjection((double) w / h, pane.isWalking());
      double left = w, right = 0;
      for (var box : new int[][] {{4, -64, 4, 11, -55, 11}, {12, -64, 5, 16, -53, 10}})
        for (int corner = 0; corner < 8; corner++) {
          int x = box[(corner & 1) == 0 ? 0 : 3];
          int y = box[(corner & 2) == 0 ? 1 : 4];
          int z = box[(corner & 4) == 0 ? 2 : 5];
          double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
          double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
          double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
          left = Math.min(left, px);
          right = Math.max(right, px);
          assertTrue(
              depth > 0 && px > 0 && px < w && py > 0 && py < h,
              "Box corner " + x + ", " + y + ", " + z + " clipped at " + px + ", " + py);
        }
      assertTrue(right - left > w / 5.0, "The fitted work areas should remain readable");
    });
  }

  static void assertView(
      WorkspaceView view, Frame before, Camera camera, int y, int z, ShapeId address, String action)
      throws Exception {
    holds(view, before, action);
    SwingUtilities.invokeAndWait(() -> {
      var preview = view.view3dPane();
      assertEquals(camera, preview.camera(), action + ": camera");
      assertEquals(y, preview.sliceView().layerY(), action + ": Top's layer");
      assertEquals(z, preview.sliceView().sectionZ(), action + ": Side's section");
      assertEquals(address, view.elementInspector().currentAddress(), action + ": address");
    });
  }

  static void awaitLevel(WorkspaceView view, int level) throws Exception {
    await(
        () ->
            edt(() ->
                named(view.elementInspector(), "field-pads-0-level") instanceof JTextField field
                    && field.getText().trim().equals(Integer.toString(level))),
        () -> "Pad level did not become " + level + ": " + edt(view.statusBar()::message));
  }

  static void clickCell(WorkspaceView view, int x, int y, int z) {
    var slice = view.view3dPane().sliceView();
    var pixel = slice.placementPixel(x, y, z);
    var bounds = slice.drawingBounds();
    assertTrue(
        bounds.contains((int) pixel[0], (int) pixel[1]),
        () ->
            "Cell "
                + x
                + ", "
                + y
                + ", "
                + z
                + " maps to "
                + Arrays.toString(pixel)
                + " outside "
                + bounds);
    clickAt(slice, (int) pixel[0], (int) pixel[1]);
  }

  static void setCut(Container root, String axis, int at) {
    var slider = find(root, JSlider.class, axis);
    assertNotNull(slider);
    slider.setValue(at);
    assertEquals(at, slider.getValue());
  }

  static <T extends JComponent> T find(Component component, Class<T> type, String id) {
    if (type.isInstance(component)) {
      var control = type.cast(component);
      if (id.equals(control.getClientProperty("studio.actionId"))
          || control.getAccessibleContext() != null
              && id.equals(control.getAccessibleContext().getAccessibleName())) return control;
    }
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = find(child, type, id);
        if (found != null) return found;
      }
    return null;
  }

  static void click(Container root, Component button) {
    assertNotNull(button);
    layout(root);
    layout(root);
    assertTrue(clickIfReady(root, button), () -> button.getName() + " is not clickable");
  }

  static boolean clickIfReady(Container root, Component button) {
    if (!button.isVisible() || button.getWidth() <= 0 || button.getHeight() <= 0) return false;
    var point =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    if (hit == null || (hit != button && !SwingUtilities.isDescendingFrom(hit, button)))
      return false;
    var local = SwingUtilities.convertPoint(root, point, hit);
    clickAt(hit, local.x, local.y);
    return true;
  }

  static void clickAt(Component hit, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  interface Condition {
    boolean ready() throws Exception;
  }

  interface Message {
    String text() throws Exception;
  }

  static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      // Give the engine and the event thread a turn between observations.
      Thread.sleep(20);
    }
  }

  static void await(Condition condition) throws Exception {
    await(condition, () -> "The workspace did not show the expected state.");
  }
}
