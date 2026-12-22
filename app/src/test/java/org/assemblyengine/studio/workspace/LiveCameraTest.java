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
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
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
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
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
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The builder controls the camera. Projecting fixed world points before and after an edit detects
/// any unexpected reframing, panning or resize under the pointer.
class LiveCameraTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);

  /// A yaw that turns a camera placed far out at positive X and Z away from the site at the origin.
  /// Facing the site, a far camera can still show it as a speck in a corner of a tall preview.
  private static final double AWAY_FROM_SITE = 2 + Math.PI;

  /// World points in Area 1 and the pad, used as the fixed marks in every view.
  private static final double[][] MARKS = {{5.5, -60, 5.5}, {9.5, -58, 9.5}, {6.5, -62, 8.5}};

  @TempDir Path temporary;

  private static final class Focus extends DefaultKeyboardFocusManager {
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

  private record Earthwork(
      WorkspaceView view, Focus window, LanguageServerSession engine, StandIns standIns) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }
  }

  /// Where the fixed marks stand on screen, and how big the drawing is.
  private record Frame(ViewMode mode, List<double[]> pixels, Rectangle area, Camera camera) {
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

  private record Fixture(Path site, StudioPreferences preferences) {}

  private Fixture fixture() throws Exception {
    var fixture = EarthworksSite.copyTo(temporary.resolve("site"));
    var site = fixture.site();
    var preferences = fixture.preferences(temporary.resolve("state"));
    return new Fixture(site, preferences);
  }

  private Earthwork openWorkspace(Theme theme, Fixture fixture) throws Exception {
    return openWorkspace(
        Theme.DARK,
        fixture,
        engine -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")));
  }

  /// Opens the fixture's site and waits until `opened` holds of its engine.
  private Earthwork openWorkspace(
      Theme theme, Fixture fixture, Predicate<LanguageServerSession> opened) throws Exception {
    return openWorkspace(Theme.DARK, fixture, opened, view -> {});
  }

  /// Opens the fixture's site, hands the window to `made` on the event thread as soon as it is
  /// built, and waits until `opened` holds of its engine.
  private Earthwork openWorkspace(
      Theme theme,
      Fixture fixture,
      Predicate<LanguageServerSession> opened,
      Consumer<WorkspaceView> made)
      throws Exception {
    var site = fixture.site();
    var model = DemoSite.openLocal(site);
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
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
        var registries = Files.list(site.resolve(".ae/registry"))) {
      engine
          .setContext(
              LanguageContext.Change.select(selector(snapshots.toList())),
              LanguageContext.Change.select(selector(registries.toList())))
          .get(60, TimeUnit.SECONDS);
    }
    await(() -> opened.test(engine));
    return new Earthwork(view, window, engine, standIns);
  }

  private Earthwork open(Theme theme) throws Exception {
    var live = openWorkspace(Theme.DARK, fixture());
    var view = live.view();
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    await(() -> edt(() -> view.elementInspector().currentAddress() != null));
    layoutWindow(view);
    return live;
  }

  private static void layoutWindow(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      layoutWorkspace(view);
    });
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  private static void show(WorkspaceView view, ViewMode mode) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(mode);
      layoutWorkspace(view);
    });
    await(
        () -> edt(() -> previewReady(view, mode)),
        () -> "Waiting for a frame in " + mode + ": " + edt(() -> previewState(view)));
    SwingUtilities.invokeAndWait(() -> layoutWorkspace(view));
  }

  private static void layoutWorkspace(WorkspaceView view) {
    // A detached Swing tree does not run the window's layout passes for wrapped rows.
    for (int pass = 0; pass < 6; pass++) layout(view);
  }

  private static boolean previewReady(WorkspaceView view, ViewMode mode) {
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

  private static boolean sliceReady(View3dPane pane, SchematicView.Mode mode) {
    var slice = pane.sliceView();
    var saved = pane.rememberSlice(mode);
    return slice.mode() == mode
        && saved != null
        && saved.frame() != null
        && !slice.drawingBounds().isEmpty();
  }

  private static String previewState(WorkspaceView view) {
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

  private static Frame frame(WorkspaceView view) throws Exception {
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
  private static void holds(WorkspaceView view, Frame before, String after) throws Exception {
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

  private static void pickMember(Earthwork live, ShapeId id) throws Exception {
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

  private static String inspectorState(Earthwork live) {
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

  @Test
  void pickingAPadLevelKeepsTheFrameInEveryView() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.ELEVATION, ViewMode.PLAN, ViewMode.SCENE)) {
        show(view, mode);
        var pad = new ShapeId("pads", 0, "level");
        pickMember(live, pad);
        var before = frame(view);
        SwingUtilities.invokeAndWait(() -> view.run("inspector.pickLevel"));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        holds(view, before, "Pick pad level in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-pick-level-" + mode.name().toLowerCase(), view, WINDOW);
        SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
        holds(view, before, "Cancel pick in " + mode);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void everyDrawingPromptKeepsTheFrameInTopAndSide() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        pickMember(live, new ShapeId("areas", 0, "box"));
        var before = frame(view);
        for (var action : List.of("inspector.redraw", "inspector.changeHeight")) {
          SwingUtilities.invokeAndWait(() -> {
            assertNull(view.unavailableReason(action), action + " in " + mode);
            view.run(action);
          });
          await(
              () -> edt(() -> view.unavailableReason("tools.cancel") == null),
              () -> action + " did not start in " + mode + ": " + edt(() -> inspectorState(live)));
          holds(view, before, action + " in " + mode);
          SwingUtilities.invokeAndWait(() -> {
            assertNull(view.unavailableReason("tools.cancel"), "Cancel " + action + " in " + mode);
            view.run("tools.cancel");
          });
          holds(view, before, "Cancel " + action + " in " + mode);
        }
        SwingUtilities.invokeAndWait(
            () -> click(view, named(view.elementInspector(), "add-areas")));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        holds(view, before, "Add area started in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-add-area-" + mode.name().toLowerCase(), view, WINDOW);
        SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
        holds(view, before, "Add area cancelled in " + mode);
      }
    } finally {
      live.close();
    }
  }

  private static Point drawingCanvasPoint(WorkspaceView view) {
    var slice = view.view3dPane().sliceView();
    var bounds = slice.drawingBounds();
    return new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
  }

  @Test
  void escapeCancelsFromTheSliderAndPreviewButRevertsTypedCoordinatesFirst() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      String before = edt(view.editorPanel()::currentText);
      SwingUtilities.invokeAndWait(() -> {
        var preview = view.view3dPane();
        var canvas = preview.sliceView();
        var slider = find(preview, JSlider.class, "Layer Y");
        assertNotNull(slider);
        view.run("inspector.redraw");
        assertNotNull(LiveSelectionTest.drawingPrompt(preview));
        live.window().pressEscape(slider);
        assertNotNull(view.unavailableReason("tools.cancel"));

        view.run("inspector.redraw");
        live.window().grant(canvas);
        live.window()
            .redispatchEvent(
                canvas, new KeyEvent(canvas, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, '1'));
        var field = find(preview, JTextField.class, "Drawing point X, Y, Z in blocks");
        assertNotNull(field);
        assertEquals("1", field.getText());
        live.window().pressEscape(field);
        assertTrue(field.getText().isEmpty());
        assertNull(view.unavailableReason("tools.cancel"), "The draft is still active.");
        live.window().pressEscape(canvas);
        assertNotNull(view.unavailableReason("tools.cancel"));
        assertEquals(before, view.editorPanel().currentText(), "Escape does not write.");
      });
    } finally {
      live.close();
    }
  }

  @Test
  void returnFinishesAreaOnlyAtHeightFromCanvasAndPrompt() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var preview = view.view3dPane();
      var slice = preview.sliceView();
      int index = 0;
      for (String origin : List.of("canvas", "clicked", "prompt", "pane")) {
        final int expectedIndex = ++index;
        SwingUtilities.invokeAndWait(
            () -> click(view, named(view.elementInspector(), "add-areas")));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        SwingUtilities.invokeAndWait(() -> {
          var prompt = LiveSelectionTest.drawingPrompt(preview);
          var button = find(prompt, AbstractButton.class, "tools.cancel");
          assertNotNull(button);
          Component target =
              origin.equals("prompt") ? button : origin.equals("pane") ? preview : slice;
          var session = view.toolsForTest().session();
          assertEquals(0, session.drawing().size());
          live.window().pressReturn(target, origin.equals("canvas"));
          assertEquals(0, session.drawing().size(), "Return cannot finish before the first corner");
          assertNotNull(session.hostDraft());
          clickCell(view, 9, slice.layerY(), 13);
          assertEquals(1, session.drawing().size());
          live.window().pressReturn(target, origin.equals("canvas"));
          assertEquals(
              1, session.drawing().size(), "Return cannot finish before the second corner");
          assertNotNull(session.hostDraft());
          clickCell(view, 11, slice.layerY(), 11);
          assertTrue(session.heightStep(), "The second corner opens the height step");
          if (origin.equals("clicked")) clickCell(view, 11, slice.layerY(), 11);
          assertNull(view.unavailableReason("tools.commit"), origin);
          live.window().pressReturn(target, origin.equals("canvas"));
        });
        await(
            () ->
                new ShapeId("areas", expectedIndex, "box")
                    .equals(edt(() -> view.elementInspector().currentAddress())),
            () -> "Return did not finish Area from " + origin);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void returnInDrawingTextFieldPlacesPointInsteadOfFinishing() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> click(view, named(view.elementInspector(), "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      SwingUtilities.invokeAndWait(() -> {
        var session = view.toolsForTest().session();
        view.run("tools.draw");
        var field =
            find(
                view.view3dPane(),
                JTextField.class,
                session.drawingFootprint()
                    ? "Drawing point X, Z in blocks"
                    : "Drawing point X, Y, Z in blocks");
        assertNotNull(field);
        field.setText(
            session.drawingFootprint()
                ? "11, 13"
                : "11, " + view.view3dPane().sliceView().layerY() + ", 13");
        assertFalse(live.window().routesReturn(field), "The field owns Return");
        assertTrue(
            SwingUtilities.processKeyBindings(
                new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n')));
        assertEquals(1, session.drawing().size(), "Return placed the typed point");
        assertNotNull(session.hostDraft(), "Return did not finish the drawing");
      });
    } finally {
      live.close();
    }
  }

  @Test
  void addingAnAreaInTopKeepsTheFrameThroughEveryStep() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var before = frame(view);
      SwingUtilities.invokeAndWait(() -> click(view, named(view.elementInspector(), "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      holds(view, before, "Add area started");
      var preview = view.view3dPane();
      var slice = preview.sliceView();
      var prompt = edt(() -> LiveSelectionTest.drawingPrompt(preview));
      SwingUtilities.invokeAndWait(() -> {
        var target = drawingCanvasPoint(view);
        var cell = slice.placementPixel(9, slice.layerY(), 13);
        slice.panBy(target.x - cell[0], target.y - cell[1]);
        layout(view);
      });
      var positioned = frame(view);
      var target = edt(() -> drawingCanvasPoint(view));
      assertDrawingStripStaysReserved(view, prompt, target);
      holds(view, positioned, "The reserved drawing strip stays put");
      ReviewScreenshotTest.shootEveryTheme("camera-drawing-strip-reserved", view, WINDOW);
      var placed =
          edt(() -> {
            var at = target;
            var cell = slice.placementCell(at.x, at.y);
            assertNotNull(cell);
            clickAt(slice, at.x, at.y);
            assertFalse(
                SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), slice)
                    .contains(at),
                "The placed point remains in the drawable view above the strip.");
            return cell;
          });
      holds(view, positioned, "The first corner was placed in the drawable view");
      ReviewScreenshotTest.shootEveryTheme("camera-drawing-strip-placed", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> clickCell(view, 11, slice.layerY(), 11));
      holds(view, positioned, "Second corner placed");
      ReviewScreenshotTest.shootEveryTheme("camera-add-area-height", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> view.run("tools.commit"));
      await(
          () ->
              new ShapeId("areas", 1, "box")
                  .equals(edt(() -> view.elementInspector().currentAddress())),
          () ->
              "The new area never became current: "
                  + edt(() -> view.elementInspector().currentAddress()));
      holds(view, positioned, "Add area finished");
      var written =
          edt(() ->
              view.elementInspector().currentMembers().members().members().stream()
                  .filter(member -> member.name().equals("areas"))
                  .findFirst()
                  .orElseThrow()
                  .written()
                  .orElseThrow()
                  .value());
      var row = assertInstanceOf(MemberValue.RecordsValue.class, written).rows().getLast();
      var box = assertInstanceOf(MemberValue.BoxValue.class, row.get("box")).span();
      assertEquals(placed.x(), box.min().x(), "The saved corner uses the selected drawable cell.");
      assertEquals(placed.z(), box.max().z());
      ReviewScreenshotTest.shootEveryTheme("camera-add-area-finished", view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static void assertDrawingStripStaysReserved(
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

  @Test
  void editWithKeysKeepsTheFrameInEveryView() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        pickMember(live, new ShapeId("areas", 0, "box"));
        var before = frame(view);
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("inspector.editWithKeys"));
          view.run("inspector.editWithKeys");
        });
        holds(view, before, "Edit with keys in " + mode);
        // Arrow keys move the focused grip and write the design.
        var written = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
        SwingUtilities.invokeAndWait(() -> {
          // The focus the real window hands the canvas when the grip takes it.
          live.window()
              .grant(mode == ViewMode.SCENE ? view.view3dPane() : view.view3dPane().sliceView());
        });
        // Enough nudges to carry a corner well past where it stood: a view that reframes to keep
        // the shape in sight would move now.
        // The grip's span is spent in one direction, so each view takes its own.
        var push = mode == ViewMode.PLAN ? "handles.left" : "handles.right";
        awaitNudge(live, push, mode);
        for (int nudge = 0; nudge < 6; nudge++) {
          SwingUtilities.invokeAndWait(() -> view.run(push));
          awaitNudge(live, push, mode);
        }
        await(
            () ->
                !written.equals(
                    edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText())),
            () -> "The arrow key wrote nothing in " + mode);
        holds(view, before, "Arrow keys in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-edit-keys-" + mode.name().toLowerCase(), view, WINDOW);
      }
    } finally {
      live.close();
    }
  }

  private static void awaitNudge(Earthwork live, String action, ViewMode mode) throws Exception {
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

  @Test
  void aViewFramesTheDesignOnFirstArrivalAndMovingTheSliceKeepsItThere() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        var first = frame(view);
        // The first frame holds the design: the marks are on the drawing.
        SwingUtilities.invokeAndWait(() -> {
          var slice = view.view3dPane().sliceView();
          for (var pixel : first.pixels())
            assertTrue(
                slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]),
                mode + " opens on the design: " + Arrays.toString(pixel));
        });
        // The layer or section is the builder's to move; the grid stays.
        SwingUtilities.invokeAndWait(() -> {
          var slice = view.view3dPane().sliceView();
          if (mode == ViewMode.PLAN) slice.setLayerY(slice.layerY() - 2);
          else slice.setSectionZ(slice.sectionZ() + 2);
        });
        holds(view, first, "Moving the slice in " + mode);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void topKeepsTheSiteGridInViewWhenBermIsSelected() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      await(() ->
          edt(() -> {
            var address = view.elementInspector().currentAddress();
            return address != null && "points".equals(address.member());
          }));
      await(() -> edt(() -> named(view.view3dPane(), "previewSolvingElements") != null));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
        var slice = view.view3dPane().sliceView();
        var bounds = slice.drawingBounds();
        var frame = slice.rememberSlice(SchematicView.Mode.PLAN, true).frame();
        assertNotNull(frame);
        for (double x : new double[] {frame.minX(), frame.maxX() + 1.0}) {
          for (double z : new double[] {frame.minZ(), frame.maxZ() + 1.0}) {
            var pixel = slice.shapePixel(x, -60, z);
            assertTrue(
                bounds.contains(pixel[0], pixel[1]),
                "Grid corner " + x + ", " + z + " is outside " + bounds);
          }
        }
      });
      ReviewScreenshotTest.shootEveryTheme("berm-top-grid", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void fitIsTheOneWayBackToTheWholeDesign() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var opened = frame(view);
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().sliceView().zoomIn();
        view.view3dPane().sliceView().zoomIn();
      });
      var zoomed = frame(view);
      assertNotEquals(opened.pixels().get(1)[0], zoomed.pixels().get(1)[0], "the builder zoomed");
      // Nothing but the builder moves a frame they made.
      pickMember(live, new ShapeId("pads", 0, "box"));
      holds(view, zoomed, "Another shape after a zoom");
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.unavailableReason("view.zoom-reset"));
        view.run("view.zoom-reset");
        // Fit installs the slice framing in the command's EDT turn.
        assertEquals(1.0, view.view3dPane().sliceView().zoom(), "Fit reset the slice zoom");
        layoutWorkspace(view);
      });
      var fitted = frame(view);
      assertNotEquals(zoomed.pixels().get(1)[0], fitted.pixels().get(1)[0], "Fit reframed");
      SwingUtilities.invokeAndWait(() -> {
        var slice = view.view3dPane().sliceView();
        for (var pixel : fitted.pixels())
          assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
      });
      holds(view, fitted, "After Fit");
    } finally {
      live.close();
    }
  }

  private static String shownTexts(Container root) {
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
  private static void revealsWhatACutawayHides(WorkspaceView view) throws Exception {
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

  private static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    texts(view.statusBar(), text);
    return text.toString();
  }

  private static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null)
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }

  private static String outOfView(WorkspaceView view) throws Exception {
    return edt(() -> {
      var notice = view.view3dPane().newElementsNotice();
      if (notice != null) return notice;
      return named(view.view3dPane(), "previewOutOfView") instanceof JTextArea label
          ? label.getText()
          : null;
    });
  }

  /// An element made since the site opened, such as by Move block or the agent, is placed where its
  /// design says, often out of the frame the builder holds. Nothing moves the camera to it, but the
  /// notice names it as new, with a button that frames it.
  @Test
  void aNewElementOutOfViewIsNamedAsNewWithAWayToIt() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      layoutWindow(view);
      await(() -> edt(view.view3dPane()::cameraFramed));
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      Files.writeString(
          fixture.site().resolve("marker.ae"),
          """
          cells marker {
            box = { min = [2, -64, 2] max = [4, -64, 4] }
            block = "minecraft:stone"
          }
          """);
      live.engine().watchedFilesChanged();
      await(() -> live.engine().elements().stream().anyMatch(e -> e.name().equals("marker")));
      // The site's list of files learns of the new file a little after the engine does.
      await(
          () ->
              edt(() -> {
                view.reveal("marker");
                var members = view.elementInspector().currentMembers();
                return members != null && members.members().element().name().equals("marker");
              }),
          () -> "Marker was not selected: " + outOfView(view));
      assertDistantMarkerHasShowAction(view);
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      await(
          () -> "The new element marker is out of view".equals(outOfView(view)),
          () ->
              "No new element notice: "
                  + outOfView(view)
                  + " / "
                  + edt(view.view3dPane()::selectionOutOfView)
                  + " / "
                  + live.engine().elements().stream()
                      .filter(e -> e.name().equals("marker"))
                      .findFirst()
                      .map(e -> String.valueOf(e.box()))
                      .orElse("none")
                  + " / "
                  + edt(view.view3dPane()::camera)
                  + " / "
                  + edt(() -> shownTexts(view.view3dPane())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      ReviewScreenshotTest.shootEveryTheme("camera-new-element-out-of-view", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var button = (AbstractButton) named(view.view3dPane(), "previewShowNewElements");
        assertEquals(View3dPane.SHOW_NEW_ELEMENT, button.getText());
        // The menu, palette and button agree on the singular action label.
        var command = Actions.get("view.show-new-elements");
        assertEquals(button.getText(), view.actionName(command));
        assertEquals(button.getText(), view.paletteActionName(command));
        click(view, button);
      });
      await(() -> outOfView(view) == null, () -> "Show the new element left the notice");
      // Once seen, it is an element like the others.
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      await(
          () -> outOfView(view) != null && !outOfView(view).startsWith("The new element"),
          () -> "Still new after it was shown: " + outOfView(view));
      // Grade was there when the site opened, so it is never new.
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      await(
          () -> outOfView(view) != null && !outOfView(view).startsWith("The new element"),
          () -> "Grade named new: " + outOfView(view));
      // An element the builder has seen is left alone however far away they take the camera.
      SwingUtilities.invokeAndWait(() -> view.reveal("marker"));
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(3, -64, 3, 2, 0.5, 4000)));
      await(
          () -> outOfView(view) == null, () -> "A seen element named far away: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  private static void assertDistantMarkerHasShowAction(WorkspaceView view) throws Exception {
    // A new element can be inside the camera frame and still be too small to see.
    SwingUtilities.invokeAndWait(
        () -> view.view3dPane().moveTo(new Camera(3, -64, 3, 2, 0.5, 4000)));
    await(
        () -> "The new element marker is too far away to see".equals(outOfView(view)),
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

  private static final String MARKER =
      """

      cells marker {
        box = { min = [2, -64, 2] max = [4, -64, 4] }
        block = "minecraft:stone"
      }
      """;

  /// A repeated Move block and unselected agent additions each get a notice that frames them.
  @Test
  void everyMovedBlockAndTheAgentsNewElementsAreNamedAndShownFromFarAway() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      prepareMarkerMove(live, fixture);
      for (int move = 1; move <= 2; move++) {
        int which = move;
        moveTheMarkerFromFarAway(live, far, which);
        pressNotice(view, View3dPane.SHOW_NEW_ELEMENT);
        await(
            () -> edt(() -> view.view3dPane().camera().distance()) < 100,
            () -> "Show the new element left the camera at " + edt(view.view3dPane()::camera));
        await(
            () -> outOfView(view) == null,
            () -> "Move " + which + ": the shown element is still named: " + outOfView(view));
        if (which == 1) {
          // Undo puts the block back in site.ae, unsaved, ready to be moved a second time.
          var undone = edt(() -> view.editorPanel().replayDesign(false)).get(20, TimeUnit.SECONDS);
          assertEquals(Optional.empty(), undone);
          await(() -> !Files.exists(fixture.site().resolve("marker.ae")));
          await(
              () ->
                  edt(() ->
                      named(view.view3dPane(), "designMessageAction") instanceof AbstractButton b
                          && b.getText().equals("Move block…")),
              () ->
                  "Undo left the repair offering "
                      + edt(() ->
                          named(view.view3dPane(), "designMessageAction")
                                  instanceof AbstractButton b
                              ? b.getText()
                              : "nothing"));
        }
      }

      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
      openAgentPosts(view, fixture, true);
      awaitAgentPlan(live);
      keepAgentPosts(view);
      // Keep preserves the selection and reports the agent's unseen elements.
      assertEquals("marker", edt(view::selectedElementForTest));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The agent's new elements were not named: " + outOfView(view));
      // Move the caret away from marker before clearing its selection so the plan stands alone.
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("site.ae")));
      await(() -> edt(() -> view.caretPlace().startsWith("site.ae:")));
      SwingUtilities.invokeAndWait(() -> view.selectElementForTest(null));
      await(
          () -> edt(view::selectedPlanId) != null && edt(view::selectedElementForTest) == null,
          () ->
              "Studio didn’t select the agent’s plan alone: "
                  + edt(view::selectedPlanId)
                  + " / "
                  + edt(view::selectedElementForTest));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The agent's new elements were not named with a plan selected: " + outOfView(view));
      showAgentPostsFromFarAway(view, far);
    } finally {
      live.close();
    }
  }

  private static void showAgentPostsFromFarAway(WorkspaceView view, Camera far) throws Exception {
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

  private static void prepareMarkerMove(Earthwork live, Fixture fixture) throws Exception {
    var view = live.view();
    SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
    layoutWindow(view);
    await(() -> edt(view.view3dPane()::cameraFramed));
    SwingUtilities.invokeAndWait(() -> {
      live.standIns()
          .moveBlock
          .set((request, blocked, io, mover) ->
              NewDesignFileDialog.moveScaffold(
                      fixture.site(),
                      request.suggested(),
                      request.existing(),
                      request.unsaved(),
                      request.problem(),
                      blocked,
                      io,
                      mover)
                  .primaryButton()
                  .doClick());
      view.editorPanel().open(Path.of("site.ae"));
    });
    await(() -> edt(() -> view.caretPlace().startsWith("site.ae:")));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(MARKER));
  }

  private static void openAgentPosts(WorkspaceView view, Fixture fixture, boolean createPlan)
      throws Exception {
    await(
        () -> edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()) == null,
        () ->
            "The workspace never allowed an agent turn: "
                + edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()));
    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    Files.writeString(
        fixture.site().resolve("posts.ae"),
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

  private static void awaitAgentPlan(Earthwork live) throws Exception {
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

  private static void keepAgentPosts(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    await(
        () -> edt(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy()),
        () -> "Keep did not finish");
  }

  /// Undo clears the moved block's notice even while the engine still holds its last good check.
  /// Keeping an agent proposal then counts only the agent's additions.
  @Test
  void undoOfMoveBlockEndsItsNoticeAndKeepCountsOnlyTheAgentsElements() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      prepareMarkerMove(live, fixture);
      moveTheMarkerFromFarAway(live, far, 1);
      SwingUtilities.invokeAndWait(() -> {
        JMenu viewMenu = null;
        var bar = MenuBars.build(view);
        for (int i = 0; i < bar.getMenuCount(); i++)
          if ("View".equals(bar.getMenu(i).getText())) viewMenu = bar.getMenu(i);
        assertNotNull(viewMenu);
        JMenu preview = null;
        for (var part : viewMenu.getMenuComponents())
          if (part instanceof JMenu child && "Preview".equals(child.getText())) preview = child;
        assertNotNull(preview);
        for (var listener : preview.getMenuListeners())
          listener.menuSelected(new MenuEvent(preview));
        var item = find(preview.getPopupMenu(), JMenuItem.class, "view.show-new-elements");
        assertNotNull(item);
        assertEquals(
            View3dPane.SHOW_NEW_ELEMENT,
            item.getText(),
            "The View menu named the command for more than one");
      });
      var undone = edt(() -> view.editorPanel().replayDesign(false)).get(20, TimeUnit.SECONDS);
      assertEquals(Optional.empty(), undone);
      await(() -> !Files.exists(fixture.site().resolve("marker.ae")));
      await(
          () -> outOfView(view) == null,
          () ->
              "Undo left the notice for a block that is gone: "
                  + outOfView(view)
                  + " / elements "
                  + live.engine().elements().stream().map(e -> e.name() + "@" + e.path()).toList()
                  + " / current "
                  + live.engine().designCurrent());

      // Redo puts back an element the builder already saw, so it stays out of the notice.
      var redone = edt(() -> view.editorPanel().replayDesign(true)).get(20, TimeUnit.SECONDS);
      assertEquals(Optional.empty(), redone);
      awaitReported(live, List.of("grade", "marker"), List.of());
      var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> view.editorPanel().saveAll(saved::complete));
      assertNull(saved.get(20, TimeUnit.SECONDS).error(), "the design was not saved");
      await(() -> !edt(() -> view.editorPanel().isBusy()));
      awaitReported(live, List.of("grade", "marker"), List.of());
      assertNull(outOfView(view), "Redo named the block again");

      openAgentPosts(view, fixture, false);
      keepAgentPosts(view);
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "Keep did not name only the agent’s 2 elements: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  /// Repairing a file the engine could not read at open or renaming an existing element preserves
  /// its identity for new-element notices.
  @Test
  void elementsThereAtOpenAreNotNewAfterAFileInErrorIsFixedOrOneIsRenamed() throws Exception {
    var fixture = fixture();
    var site = fixture.site();
    var grade = Files.readString(site.resolve("grade.ae"));
    Files.writeString(site.resolve("grade.ae"), grade + "\ncells broken {\n");
    Files.writeString(site.resolve("marker.ae"), MARKER.strip() + "\n");
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine ->
                engine.diagnostics().stream()
                    .anyMatch(d -> d.error() && d.file().endsWith("grade.ae")));
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      layoutWindow(view);
      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
      // The builder fixes grade.ae: its elements were there all along.
      Files.writeString(site.resolve("grade.ae"), grade);
      awaitReported(live, List.of("grade", "marker"), List.of());
      // The builder renames marker: it is the same element.
      Files.writeString(
          site.resolve("marker.ae"), MARKER.strip().replace("marker", "beacon") + "\n");
      awaitReported(live, List.of("grade", "beacon"), List.of("marker"));
      assertNull(outOfView(view), "an element that was there before is named as new");
      // Only an element that was not there before is new.
      Files.writeString(
          site.resolve("posts.ae"),
          """
          cells east_post {
            box = { min = [12, -64, 2] max = [12, -62, 2] }
            block = "minecraft:stone"
          }
          """);
      await(
          () -> "The new element east_post is too far away to see".equals(outOfView(view)),
          () -> "Not only the new element was named: " + outOfView(view));
      // A new element written where a deleted one started, as the agent writes one in place of a
      // block, is new: it is not the same thing renamed.
      Files.writeString(
          site.resolve("marker.ae"),
          """
          cells tower {
            box = { min = [2, -64, 2] max = [2, -60, 2] }
            block = "minecraft:stone"
          }
          """);
      awaitReported(live, List.of("grade", "tower"), List.of("beacon"));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The element written in place of another was not named new: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  /// Waits for a current check that reports `present` and not `absent`, and for the window to have
  /// taken it.
  private static void awaitReported(Earthwork live, List<String> present, List<String> absent)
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

  /// Panning off site preserves the builder's camera until Fit to site brings the site back.
  @Test
  void aViewTakenOffTheSiteSaysSoAndFitsTheSiteBack() throws Exception {
    var live = openWorkspace(Theme.DARK, fixture());
    var view = live.view();
    try {
      layoutWindow(view);
      await(() -> edt(view.view3dPane()::cameraFramed));
      assertNull(outOfView(view), "the site is in view when it opens");
      var away = new Camera(1000, -64, 1000, AWAY_FROM_SITE, 0.5, 100);
      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(away));
      await(
          () -> edt(() -> siteOutOfViewShown(view)),
          () ->
              "Nothing said the site was out of view: "
                  + edt(() -> shownTexts(view.view3dPane()))
                  + " / "
                  + edt(view.view3dPane()::camera));
      assertEquals(away, edt(view.view3dPane()::camera), "nothing moved the camera back");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      ReviewScreenshotTest.shootEveryTheme("camera-site-out-of-view", view, WINDOW);
      // The empty view offers Fit to site while the status row keeps the camera distance.
      assertFalse(
          edt(() ->
              named(view.view3dPane(), "previewOutOfView") instanceof JTextArea row
                  && shownIn(view.view3dPane(), row)),
          "The row under the view says it as well");
      var fit = (AbstractButton) edt(() -> named(view.view3dPane(), "previewFitToSite"));
      assertEquals("view.zoom-reset", edt(() -> fit.getClientProperty("studio.actionId")));
      assertEquals("Fit to site", edt(fit::getText));
      await(
          () ->
              edt(() -> {
                for (int pass = 0; pass < 3; pass++) layout(view);
                return clickIfReady(view, fit);
              }),
          () -> "Fit to site could not be clicked");
      await(
          () -> !edt(() -> siteOutOfViewShown(view)) && outOfView(view) == null,
          () ->
              "Fit to site left the notice: "
                  + outOfView(view)
                  + " / "
                  + edt(() -> siteOutOfViewShown(view))
                  + " / "
                  + edt(view.view3dPane()::camera));
      assertTrue(
          edt(() ->
              Math.hypot(view.view3dPane().camera().x() - 8, view.view3dPane().camera().z() - 8))
              < 64);
    } finally {
      live.close();
    }
  }

  /// Whether the middle of the 3D view says that the site is out of view.
  private static boolean siteOutOfViewShown(WorkspaceView view) {
    var state = named(view.view3dPane(), "previewSiteOutOfView");
    return state != null && shownIn(view.view3dPane(), state);
  }

  /// Whether `part` and every container between it and `root` are visible.
  private static boolean shownIn(Component root, Component part) {
    for (var at = part; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == root) return true;
    }
    return false;
  }

  /// Makes a plan of the fixture's design with the real engine, as an agent would.
  private static void makePlan(Fixture fixture) throws Exception {
    var site = fixture.site();
    String snapshot, registry;
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
        var registries = Files.list(site.resolve(".ae/registry"))) {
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
                ae.toString(), "--json", "plan", "--snapshot", snapshot, "--registry", registry)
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
  private static void assertBoxInView(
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
  private static void pressNotice(WorkspaceView view, String label) throws Exception {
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

  /// Moves the marker out of site.ae with its finding's Move block while the camera is far out, and
  /// waits for the notice that names it as new and too far away to see.
  private void moveTheMarkerFromFarAway(Earthwork live, Camera far, int move) throws Exception {
    var view = live.view();
    await(
        () ->
            live.engine().diagnostics().stream()
                .anyMatch(d -> d.code().equals("AE2002") && d.file().equals("site.ae")),
        () ->
            "Move "
                + move
                + ": no finding for the block in site.ae: "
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
        () -> "The new element marker is too far away to see".equals(outOfView(view)),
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
                + " / site.ae "
                + edt(() -> view.editorPanel().openDesignText(Path.of("site.ae")).orElse("closed"))
                + " / marker.ae tab "
                + edt(() ->
                    view.editorPanel().openDesignText(Path.of("marker.ae")).orElse("closed")));
  }

  @Test
  void aSelectionOutOfViewIsSaidAndNeverChased() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.SCENE)) {
        show(view, mode);
        var area = new ShapeId("areas", 0, "box");
        pickMember(live, area);
        assertNull(outOfView(view), "In sight in " + mode + ": " + outOfView(view));
        // The builder looks somewhere else.
        SwingUtilities.invokeAndWait(() -> {
          if (mode == ViewMode.SCENE)
            view.view3dPane()
                .moveTo(
                    new org.assemblyengine.studio.view3d.Camera(
                        400, 0, 400, AWAY_FROM_SITE, 0.5, 20));
          else view.view3dPane().sliceView().panBy(5000, 0);
        });
        var panned = frame(view);
        await(
            () -> "Area 1 is out of view".equals(outOfView(view)),
            () -> "No notice in " + mode + ": " + outOfView(view));
        // Another shape is named for what it is.
        pickMember(live, new ShapeId("pads", 0, "box"));
        await(
            () -> "Pad 1 is out of view".equals(outOfView(view)),
            () -> "Pad 1 in " + mode + ": " + outOfView(view));
        pickMember(live, area);
        await(
            () -> "Area 1 is out of view".equals(outOfView(view)),
            () -> "Selecting Area 1 again in " + mode + ": " + outOfView(view));
        SwingUtilities.invokeAndWait(() -> layoutWorkspace(view));
        frame(view).assertSame(panned, "Changing the selection out of view in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-out-of-view-" + mode.name().toLowerCase(), view, WINDOW);
        var away = frame(view);
        // Selecting moved nothing; only Show in view does, from the notice's own button.
        SwingUtilities.invokeAndWait(() -> {
          var button = named(view.view3dPane(), "previewShowSelection");
          assertNotNull(button);
          assertNull(view.unavailableReason("view.show-selection"), "The notice has an action");
          click(view, button);
        });
        await(() -> outOfView(view) == null, () -> "Show in view left the notice in " + mode);
        var shown = frame(view);
        assertNotEquals(
            away.pixels().get(0)[0], shown.pixels().get(0)[0], "Show in view moved " + mode);
        if (mode != ViewMode.SCENE)
          SwingUtilities.invokeAndWait(() -> {
            var slice = view.view3dPane().sliceView();
            for (var pixel : shown.pixels().subList(0, 2))
              assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
          });
        holds(view, shown, "After Show in view in " + mode);
        if (mode == ViewMode.SCENE) revealsWhatACutawayHides(view);
        // Out again, then back by the builder's own pan: the notice clears when it is in view.
        if (mode != ViewMode.SCENE) {
          SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().panBy(5000, 0));
          await(() -> outOfView(view) != null, () -> "No notice again in " + mode);
          SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().panBy(-5000, 0));
          await(() -> outOfView(view) == null, () -> "The notice stayed in " + mode);
        }
      }
    } finally {
      live.close();
    }
  }

  @Test
  void switchingViewsBringsEachBackToTheFrameItHad() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      pickMember(live, new ShapeId("areas", 0, "box"));
      var top = frame(view);
      show(view, ViewMode.ELEVATION);
      var side = frame(view);
      show(view, ViewMode.SCENE);
      var scene = frame(view);
      show(view, ViewMode.PLAN);
      holds(view, top, "Back to Top");
      show(view, ViewMode.ELEVATION);
      holds(view, side, "Back to Side");
      show(view, ViewMode.SCENE);
      holds(view, scene, "Back to 3D");
      // A pick in the Inspector changes the current shape and nothing else.
      show(view, ViewMode.PLAN);
      pickMember(live, new ShapeId("pads", 0, "box"));
      holds(view, top, "Another shape in Top");
      show(view, ViewMode.SCENE);
      pickMember(live, new ShapeId("areas", 0, "box"));
      holds(view, scene, "Another shape in 3D");
    } finally {
      live.close();
    }
  }

  @Test
  void onlyTheBuilderMovesTheViewAndCurrentAddress() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var inspector = view.elementInspector();
    var preview = view.view3dPane();
    var pad = new ShapeId("pads", 0, "level");
    var area = new ShapeId("areas", 0, "box");
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Layer Y", -56));
      var top = frame(view);
      await(
          () ->
              edt(() -> {
                layout(view);
                var nearest = find(preview, AbstractButton.class, "view.nearest-design-layer");
                return nearest != null && clickIfReady(view, nearest);
              }),
          () -> "The empty layer did not offer Show nearest design layer.");
      assertNotEquals(-56, edt(preview.sliceView()::layerY), "Nearest layer must move the cut");
      holds(view, top, "Nearest layer changes the cut but not the frame");
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Layer Y", -56));

      show(view, ViewMode.ELEVATION);
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Section Z", 8));
      var side = frame(view);
      show(view, ViewMode.SCENE);
      var camera = edt(preview::camera);
      var scene = frame(view);
      show(view, ViewMode.PLAN);
      assertView(view, top, camera, -56, 8, area, "3D back to Top");
      show(view, ViewMode.SCENE);
      assertView(view, scene, camera, -56, 8, area, "Top to 3D");
      show(view, ViewMode.PLAN);
      assertView(view, top, camera, -56, 8, area, "Top to 3D and straight back");

      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      await(() ->
          edt(() -> {
            var id = inspector.currentAddress();
            return id != null && "points".equals(id.member());
          }));
      var berm = edt(inspector::currentAddress);
      assertView(view, top, camera, -56, 8, berm, "Select berm");
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      await(() -> area.equals(edt(inspector::currentAddress)));
      assertView(view, top, camera, -56, 8, area, "Select grade again");

      var frames = new NavigationFrames(top, side, scene, camera);
      editPadWithoutReframing(live, frames, pad);

      SwingUtilities.invokeAndWait(() -> click(view, named(inspector, "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      SwingUtilities.invokeAndWait(() -> {
        clickCell(view, 9, -56, 11);
        clickCell(view, 11, -56, 13);
        view.run("tools.commit");
      });
      var added = new ShapeId("areas", 1, "box");
      await(() -> added.equals(edt(inspector::currentAddress)));
      assertView(view, top, camera, -56, 8, added, "Finish Add area");
      ReviewScreenshotTest.shootEveryTheme("view-invariant-after-drawing", view, WINDOW);

      showSolveStopInView(live, frames, area, pad);
    } finally {
      live.close();
    }
  }

  private record NavigationFrames(Frame top, Frame side, Frame scene, Camera camera) {}

  private static void editPadWithoutReframing(Earthwork live, NavigationFrames frames, ShapeId pad)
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

  private static void showSolveStopInView(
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
      view.reveal("grade");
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

  /// The initial camera fits the grade to the visible pane even when a berm has unbound points high
  /// above the surveyed ground.
  @Test
  void theFirst3DViewOfTheUntouchedFixtureFillsTheFrame() throws Exception {
    // Every camera the 3D view takes, from the moment the window is built, with whether the
    // design's outlines were there when it took it.
    var cameras = new CopyOnWriteArrayList<Camera>();
    var withoutOutlines = new CopyOnWriteArrayList<Camera>();
    var live =
        openWorkspace(
            Theme.DARK,
            fixture(),
            engine -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
            workspace ->
                workspace
                    .view3dPane()
                    .onCameraChange(camera -> {
                      cameras.add(camera);
                      if (workspace.view3dPane().outlinesExtent() == null)
                        withoutOutlines.add(camera);
                    }));
    var view = live.view();
    try {
      // Outlines may arrive before layout. Wait for that order so an early rough fit fails here.
      await(() -> edt(view.view3dPane()::outlinesExtent) != null);
      layoutWindow(view);
      assertEquals(ViewMode.SCENE, edt(view.view3dPane()::mode), "A new site opens on 3D");
      await(() -> edt(view.view3dPane()::cameraFramed));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      await(() -> edt(view.view3dPane()::outlinesExtent) != null);
      // A small snapshot can arrive first. With a design, every initial fit uses the outlines.
      assertEquals(List.of(), withoutOutlines, "the view was framed before the design's outlines");
      assertFalse(cameras.isEmpty(), "the view was never framed");
      for (var camera : cameras) assertAreaFilled(view, camera, "at " + camera);
      assertAreaFilled(view, "first");
      var first = edt(view.view3dPane()::camera);
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      await(() -> edt(() -> view.elementInspector().currentAddress() != null));
      layoutWindow(view);
      assertEquals(first, edt(view.view3dPane()::camera), "Selecting grade reframed the view");
      assertAreaFilled(view, "after selecting grade");
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-fresh-fixture", view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Area 1 of the fixture's grade.ae, 4, -64, 4 to 10, -56, 10, whole and large in the 3D view.
  private static void assertAreaFilled(WorkspaceView view, String when) throws Exception {
    assertAreaFilled(view, null, when);
  }

  @Test
  void reopeningRestoresTheFirstAutomaticCameraWithoutAUserMove() throws Exception {
    var fixture = fixture();
    var initial = openWorkspace(Theme.DARK, fixture);
    Camera placed;
    try {
      var view = initial.view();
      layoutWindow(view);
      await(() -> edt(() -> previewReady(view, ViewMode.SCENE)));
      var pane = view.view3dPane();
      placed = edt(pane::camera);
      assertFalse(edt(pane::cameraMoved));
    } finally {
      initial.close();
    }
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);

    var reopened = openWorkspace(Theme.DARK, fixture);
    try {
      var pane = reopened.view().view3dPane();
      layoutWindow(reopened.view());
      assertTrue(edt(pane::cameraMoved), "the restored pose has builder authority");
      assertEquals(placed, edt(pane::camera));
    } finally {
      reopened.close();
    }
  }

  /// Area 1 whole and large in the 3D view as `camera` shows it, or as the view's camera does when
  /// it is null.
  private static void assertAreaFilled(WorkspaceView view, Camera camera, String when)
      throws Exception {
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

  @Test
  void theFirst3DVisitFramesBothWorkAreas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        var text = source.getText();
        int at = text.indexOf("} }\n  ]");
        assertTrue(at >= 0);
        source.replaceRange(SECOND_AREA, at, at + "} }\n  ]".length());
      });
      await(() -> edt(() -> named(view.elementInspector(), "shape-areas-1-box")) != null);
      show(view, ViewMode.SCENE);
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      assertBothAreasFramed(view);
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-whole-design", view, WINDOW);
      var framed = frame(view);
      show(view, ViewMode.PLAN);
      show(view, ViewMode.SCENE);
      holds(view, framed, "Returning does not reframe a 3D view the builder has seen");
    } finally {
      live.close();
    }
  }

  @Test
  void reopeningRestoresAllFramesBothCutsAndTheDesignAddress() throws Exception {
    var fixture = fixture();
    var file = fixture.site().resolve("grade.ae");
    var text = Files.readString(file);
    assertTrue(text.contains("} }\n  ]"));
    Files.writeString(file, text.replace("} }\n  ]", SECOND_AREA));
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var pad = new ShapeId("pads", 0, "level");
    Frame scene;
    Frame top;
    Frame side;
    Camera camera;
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      await(() -> edt(() -> named(view.elementInspector(), "shape-areas-1-box")) != null);
      layoutWindow(view);
      assertEquals(ViewMode.SCENE, edt(view.view3dPane()::mode), "A new site opens on 3D");
      await(() -> edt(view.view3dPane()::cameraFramed));
      assertBothAreasFramed(view);
      pickMember(live, pad);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().caret(6, 13);
        view.run("camera.pan-right");
        view.run("camera.zoom-in");
      });
      camera = edt(view.view3dPane()::camera);
      scene = frame(view);
      show(view, ViewMode.PLAN);
      shapeSlice(view, "Layer Y", -56, 31, 16);
      top = frame(view);
      show(view, ViewMode.ELEVATION);
      shapeSlice(view, "Section Z", 8, -27, 12);
      side = frame(view);
      assertView(view, side, camera, -56, 8, pad, "Before closing");
    } finally {
      live.close();
    }
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);

    var reopened =
        openWorkspace(
            Theme.DARK,
            new Fixture(
                fixture.site(),
                new StudioPreferences(temporary.resolve("state/preferences.properties"))));
    var restored = reopened.view();
    try {
      await(() -> pad.equals(edt(restored.elementInspector()::currentAddress)));
      layoutWindow(restored);
      assertView(restored, side, camera, -56, 8, pad, "Reopened in Side");
      assertEquals(
          "grade",
          edt(() -> restored.elementInspector().currentMembers().members().element().name()));
      assertEquals(Path.of("grade.ae"), edt(restored.editorPanel()::currentFile));
      assertEquals(6, edt(restored.editorPanel()::caretLine));
      assertEquals(11, edt(restored.editorPanel()::caretColumn));
      assertEquals(
          List.of("site.ae", "grade.ae"),
          edt(() ->
              restored.editorPanel().places().open().stream().map(tab -> tab.file()).toList()));
      ReviewScreenshotTest.shootEveryTheme("view-reopened-side", restored, WINDOW);
      show(restored, ViewMode.PLAN);
      assertView(restored, top, camera, -56, 8, pad, "Reopened Top frame");
      show(restored, ViewMode.SCENE);
      assertView(restored, scene, camera, -56, 8, pad, "Reopened 3D frame");
    } finally {
      reopened.close();
    }
  }

  /// Restoring a selection without a saved camera fits the whole design inside the usable pane.
  @Test
  void aSelectionPutBackWithNoSavedCameraFramesTheWholeDesign() throws Exception {
    var fixture = fixture();
    Files.writeString(
        fixture.site().resolve("east.ae"),
        "cells east {\n  box = { min = [13, -60, 13] max = [15, -60, 15] }\n"
            + "  block = \"minecraft:stone\"\n}\n");
    SiteStateStore.open(fixture.preferences().siteStatesDirectory(), fixture.site())
        .save(
            SiteState.empty()
                .withView(
                    new SiteState.View(
                        null,
                        null,
                        ViewMode.SCENE.name(),
                        false,
                        null,
                        null,
                        null,
                        new SiteState.Selection("east.ae", "east", null, -1, null)))
                .withTabs(
                    new SiteState.Tabs(
                        List.of(new SiteState.OpenTab("east.ae", 1, 1)), "east.ae")));
    var narrow = new Dimension(1280, 900);
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine -> engine.elements().stream().anyMatch(e -> e.name().equals("east")),
            workspace -> {
              workspace.setSize(narrow);
              for (int pass = 0; pass < 6; pass++) layout(workspace);
            });
    var view = live.view();
    try {
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentMembers() != null
                      && "east"
                          .equals(
                              view.elementInspector().currentMembers().members().element().name())),
          () -> "The selection was not put back");
      await(() -> edt(view.view3dPane()::cameraFramed));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      assertFalse(edt(view.view3dPane()::cameraMoved), "The first view was placed as a move");
      assertNarrowPreviewContains(
          view,
          new PreviewExtent(4, -64, 4, 11, -55, 11),
          new PreviewExtent(13, -60, 13, 16, -59, 16));
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-restored-selection", view, narrow);
    } finally {
      live.close();
    }
  }

  /// With an empty design, the first camera fits the whole snapshot in the usable preview.
  @Test
  void theFirstViewOfAFreshSiteShowsItsWholeRegion() throws Exception {
    var fixture = fixture();
    // A fresh site has only site.ae: no design file and nothing solved for one.
    Files.delete(fixture.site().resolve("grade.ae"));
    Files.delete(fixture.site().resolve("data/solved/grade.solved"));
    try (var store = Files.walk(fixture.site().resolve("data/stores"))) {
      for (var file : store.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
    var narrow = new Dimension(1280, 900);
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine -> true,
            workspace -> {
              workspace.setSize(narrow);
              for (int pass = 0; pass < 6; pass++) layout(workspace);
            });
    var view = live.view();
    try {
      await(
          () -> live.engine().designCurrent() && live.engine().elements().isEmpty(),
          () ->
              "The engine did not check the empty design: "
                  + live.engine().state()
                  + " / "
                  + live.engine().elementsSnapshot()
                  + " / "
                  + live.engine().elements()
                  + " / "
                  + live.engine().diagnostics()
                  + " / "
                  + live.engine().completedDesignCheck());
      await(
          () -> edt(view.view3dPane()::cameraFramed),
          () ->
              "The first view was not framed: "
                  + edt(view.view3dPane()::camera)
                  + " / "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      assertFalse(edt(view.view3dPane()::cameraMoved), "The first view was placed as a move");
      assertNarrowPreviewContains(view, new PreviewExtent(0, -60, 0, 16, -60, 16));
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-fresh-site", view, narrow);
    } finally {
      live.close();
    }
  }

  /// World coordinates of a design extent, or of the ground plane when both heights match.
  private record PreviewExtent(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  private static void assertNarrowPreviewContains(WorkspaceView view, PreviewExtent... boxes)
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

  private static final String SECOND_AREA =
      "} },\n    { box = { min = [12, -64, 5] max = [15, -54, 9] } }\n  ]";

  private static void shapeSlice(WorkspaceView view, String axis, int at, int x, int y)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var preview = view.view3dPane();
      setCut(preview, axis, at);
      preview.sliceView().zoomIn();
      preview.sliceView().panBy(x, y);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  private static void assertBothAreasFramed(WorkspaceView view) throws Exception {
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

  private static void assertView(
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

  private static void awaitLevel(WorkspaceView view, int level) throws Exception {
    await(
        () ->
            edt(() ->
                named(view.elementInspector(), "field-pads-0-level") instanceof JTextField field
                    && field.getText().trim().equals(Integer.toString(level))),
        () -> "Pad level did not become " + level + ": " + edt(view.statusBar()::message));
  }

  private static void clickCell(WorkspaceView view, int x, int y, int z) {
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

  private static void setCut(Container root, String axis, int at) {
    var slider = find(root, JSlider.class, axis);
    assertNotNull(slider);
    slider.setValue(at);
    assertEquals(at, slider.getValue());
  }

  private static <T extends JComponent> T find(Component component, Class<T> type, String id) {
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

  private static void click(Container root, Component button) {
    assertNotNull(button);
    layout(root);
    layout(root);
    assertTrue(clickIfReady(root, button), () -> button.getName() + " is not clickable");
  }

  private static boolean clickIfReady(Container root, Component button) {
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

  private static void clickAt(Component hit, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      // Give the engine and the event thread a turn between observations.
      Thread.sleep(20);
    }
  }

  private static void await(Condition condition) throws Exception {
    await(condition, () -> "The workspace did not show the expected state.");
  }
}
