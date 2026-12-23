package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Html;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The pane's side of overlays: clicks, the pointer, the layer switches and what the two commands
/// open. The camera looks along z at the origin, which is the middle of the view.
class OverlayPaneTest {
  private static final String LAYER = "sample/work-limit";

  @TempDir Path temp;

  @Test
  void aClickOnAPickableCallsItAndChoosesNothingBehindIt() throws Exception {
    var camera = new Camera(7.5, -59, 7.5, 0.4, 0.9, 30);
    var members = new CompletableFuture<Object>();
    var events = new ArrayList<String>();
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), ignored -> {}, camera);
      view.setSize(520, 460);
      View3dPaneTest.layoutAfresh(view);
      view.refreshDesign(View3dPaneTest.declaring(members), temp, List.of(Path.of("design.ae")));
      view.onDeclarationPick(pick -> events.add("declaration " + pick.name()));
      pane.set(view);
    });
    members.complete(View3dPaneTest.membersReply());
    SwingUtilities.invokeAndWait(() -> {});
    var view = pane.get();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var item =
            new Viewport.Pickable(
                List.of(line(point(5.5, -59, 7.5), point(9.5, -59, 7.5))),
                "Show it",
                () -> events.add("picked"));
        var registration =
            view.showProposalOverlay(
                new Viewport.Overlay(List.of(item)),
                task -> {
                  events.add("guard");
                  task.run();
                });
        paint(view);
        view.click(view.getWidth() / 2, view.getHeight() / 2);
        assertEquals(List.of("guard", "picked"), events);

        events.clear();
        registration.close();
        paint(view);
        view.click(view.getWidth() / 2, view.getHeight() / 2);
        assertEquals(List.of("declaration platform"), events, "the click was over the platform");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void thePointerShowsThatAnItemCanBePickedAndNamesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        register(
            pane,
            new Viewport.Pickable(
                List.of(line(point(-3, 0, 0), point(3, 0, 0))), "Show the support", () -> {}));
        settle();
        paint(pane);
        move(pane, 320, 240);
        assertEquals(Cursor.HAND_CURSOR, pane.getCursor().getType());
        assertEquals("Show the support", pane.getToolTipText());
        move(pane, 320, 120);
        assertNotEquals(Cursor.HAND_CURSOR, pane.getCursor().getType());
        assertNull(pane.getToolTipText());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aLayerSwitchedOffIsNotDrawnKeepsItsRowAndAnswersNothing() throws Exception {
    var pane = new AtomicReference<View3dPane>();
    var switched = new AtomicInteger();
    var picks = new AtomicInteger();
    var baseline = new AtomicReference<BufferedImage>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane.set(pane());
      baseline.set(paint(pane.get()));
      pane.get().onOverlaySwitch(switched::incrementAndGet);
      assertEquals(
          "No extension has added an overlay.", pane.get().overlayLayersUnavailableReason());
      register(
          pane.get(),
          new Viewport.Pickable(
              List.of(line(point(-3, 0, 0), point(3, 0, 0))), "Show it", picks::incrementAndGet));
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNull(pane.get().overlayLayersUnavailableReason());
        settle();
        assertNotEquals(baseline.get().getRGB(320, 240), paint(pane.get()).getRGB(320, 240));
        assertNull(pane.get().overlayPickUnavailableReason());
      });
      SwingUtilities.invokeAndWait(() -> {
        var box = box(pane.get());
        assertNotNull(box, "the key has a check box for the layer");
        assertEquals("Work limit", box.getAccessibleContext().getAccessibleName());
        assertEquals("Hide Work limit", box.getToolTipText());
        assertTrue(box.isSelected());
        assertTrue(box.isFocusable());
        box.doClick();
        assertEquals(1, switched.get());
        assertEquals(Set.of(LAYER), pane.get().hiddenOverlays());
        assertEquals(baseline.get().getRGB(320, 240), paint(pane.get()).getRGB(320, 240));
        assertEquals(
            "Nothing in this view can be picked.", pane.get().overlayPickUnavailableReason());
        pane.get().click(320, 240);
        assertEquals(0, picks.get());
      });
      SwingUtilities.invokeAndWait(() -> {
        var box = box(pane.get());
        assertTrue(box.isVisible(), "the row stays, so the layer can be switched on again");
        assertFalse(box.isSelected());
        assertEquals("Show Work limit", box.getToolTipText());
        box.doClick();
        assertEquals(Set.of(), pane.get().hiddenOverlays());
        paint(pane.get());
        pane.get().click(320, 240);
        assertEquals(1, picks.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> pane.get().close());
    }
  }

  @Test
  void theCommandOpensTheSameSwitchesAndARememberedOneStaysOff() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var baseline = paint(pane);
        // Restored before the module registers, as at a site's opening.
        pane.restoreHiddenOverlays(Set.of(LAYER));
        register(pane, line(point(-3, 0, 0), point(3, 0, 0)));
        settle();
        assertEquals(baseline.getRGB(320, 240), paint(pane).getRGB(320, 240));
        var shown = new ArrayList<JPopupMenu>();
        pane.menuDisplayForTest((menu, x, y) -> shown.add(menu));
        pane.chooseOverlayLayers();
        var item = (JCheckBoxMenuItem) shown.getFirst().getComponent(0);
        assertEquals("Work limit", item.getText());
        assertFalse(item.isSelected());
        item.doClick();
        assertEquals(Set.of(), pane.hiddenOverlays());
        assertNotEquals(baseline.getRGB(320, 240), paint(pane).getRGB(320, 240));
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void theKeyboardListHoldsWhatTheViewDraws() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var picked = new AtomicInteger();
        register(
            pane,
            new Viewport.Pickable(
                List.of(line(point(-3, 0, 0), point(3, 0, 0))),
                "In view",
                picked::incrementAndGet));
        pane.showProposalOverlay(
            new Viewport.Overlay(
                List.of(
                    new Viewport.Pickable(
                        List.of(line(point(-3, 0, 40), point(3, 0, 40))),
                        "Behind the camera",
                        () -> {}))),
            Runnable::run);
        settle();
        paint(pane);
        var listed = pane.overlayPicks();
        assertEquals(
            List.of("In view"), listed.stream().map(pick -> pick.item().description()).toList());
        assertEquals("Work limit", listed.getFirst().layer());
        listed.getFirst().run();
        assertEquals(1, picked.get());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aNarrowViewsKeyGivesALayersNameItsRoom() throws Exception {
    var layer = new AtomicReference<ExtensionOverlayLayer>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var overlays = new ExtensionOverlayLayer(() -> {}, ignored -> {});
      var overlay = new Viewport.Overlay(List.of(line(point(-3, 0, 0), point(3, 0, 0))));
      overlays.layer("sample", "clearance-height", () -> overlay, Runnable::run);
      layer.set(overlays);
    });
    SwingUtilities.invokeAndWait(() -> {
      var image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      try {
        // A third of this drawing is narrower than the check box and the name together.
        var drawing = new Rectangle(0, 0, 300, 480);
        layer.get().paint(g, new Camera(0, 0, 0, Math.PI, 0, 20), false, 640, 480, drawing);
        layer
            .get()
            .paintChrome(
                g,
                drawing,
                new Rectangle(),
                List.of(),
                new Rectangle(),
                new Dimension(640, 480),
                List.of(),
                false,
                true,
                ignored -> {});
        var row = layer.get().switchRows().getFirst();
        int name = g.getFontMetrics(StudioTheme.font("ui-caption")).stringWidth("Clearance height");
        assertTrue(
            row.bounds().width >= ExtensionOverlayLayer.switchSize() + name,
            "the row " + row.bounds().width + " holds the box and a name of " + name);
      } finally {
        g.dispose();
        layer.get().close();
      }
    });
  }

  // Plants: a slice click or hover that is not wired; a right click that picks; a key, or rulers,
  // with an item answering through them; a hand or tooltip left behind over another tool's own.
  @Test
  void inTopAClickAndThePointerAnswerOnlyOnTheDrawing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var picked = new AtomicInteger();
        // It fills the plane, so it also lies under the rulers and the key.
        var description = "<html><b>Support</b>";
        register(
            pane, new Viewport.Pickable(List.of(floor()), description, picked::incrementAndGet));
        openTop(pane);
        var slice = pane.sliceView();
        var drawing = slice.drawingBounds();
        var inside = new java.awt.Point((int) drawing.getCenterX(), (int) drawing.getCenterY());
        slice.setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        slice.setToolTipText("Before the pointer came");

        move(slice, inside);
        assertEquals(Cursor.HAND_CURSOR, slice.getCursor().getType());
        assertEquals(Html.literal(description), slice.getToolTipText());
        assertTrue(slice.getToolTipText().contains("&lt;b&gt;"), "the description is shown as is");
        button(slice, inside, MouseEvent.BUTTON1);
        assertEquals(1, picked.get());
        button(slice, inside, MouseEvent.BUTTON3);
        assertEquals(1, picked.get(), "a right click does not pick");

        var ruler = new java.awt.Point(drawing.x / 2, inside.y);
        move(slice, ruler);
        assertEquals(Cursor.CROSSHAIR_CURSOR, slice.getCursor().getType(), "what was there");
        assertEquals("Before the pointer came", slice.getToolTipText());
        button(slice, ruler, MouseEvent.BUTTON1);
        assertEquals(1, picked.get(), "the rulers are not the drawing");

        var key = SwingUtilities.convertPoint(pane, onTheKey(pane), slice);
        assertTrue(drawing.contains(key), "the key floats over the drawing");
        move(slice, key);
        assertNotEquals(Cursor.HAND_CURSOR, slice.getCursor().getType());
        button(slice, key, MouseEvent.BUTTON1);
        assertEquals(1, picked.get(), "the key covers what is under it");

        move(slice, inside);
        slice.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        slice.setToolTipText("A tool's own");
        move(slice, ruler);
        assertEquals(Cursor.MOVE_CURSOR, slice.getCursor().getType(), "set since, so it stays");
        assertEquals("A tool's own", slice.getToolTipText());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void inThreeDimensionsARightClickAndTheKeyDoNotPick() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var picked = new AtomicInteger();
        // It faces the camera and fills the view, so it lies under the key too.
        register(
            pane, new Viewport.Pickable(List.of(wall()), "Everywhere", picked::incrementAndGet));
        var menus = new ArrayList<JPopupMenu>();
        pane.attachActions(noActions());
        pane.menuDisplayForTest((menu, x, y) -> menus.add(menu));
        settle();
        paint(pane);
        settle();
        paint(pane);
        var middle = new java.awt.Point(320, 240);
        button(pane, middle, MouseEvent.BUTTON1);
        assertEquals(1, picked.get());
        button(pane, middle, MouseEvent.BUTTON3);
        assertEquals(1, menus.size(), "the right click opens the view's menu");
        assertEquals(1, picked.get(), "and does not pick");
        var key = onTheKey(pane);
        move(pane, key.x, key.y);
        assertNotEquals(Cursor.HAND_CURSOR, pane.getCursor().getType());
        pane.click(key.x, key.y);
        assertEquals(1, picked.get(), "the key covers what is under it");
      } finally {
        pane.close();
      }
    });
  }

  // Plant: design outlines painted over a module's label.
  @Test
  void theDesignsOutlinesPassUnderALabel() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = HandleLayerTest.pane();
      try {
        var shapes = new ElementShapes();
        new HandleLayer(
                pane,
                shapes,
                ElementShapes::fallbackName,
                path -> "",
                (member, value, unchanged, done) -> {})
            .show(
                new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0)),
                DesignOutlineScreenshotTest.earthwork(),
                false);
        // Top: the west edge of the design's area runs down through both padding rows.
        pane.setMode(ViewMode.PLAN);
        var view = pane.sliceView();
        view.setSize(560, 300);
        view.setLayerY(3);
        var edge = view.shapePixel(2, 3, 5);
        int x = (int) Math.round(edge[0]);
        int y = (int) Math.round(edge[1]);
        var plain = paint(view);
        var sliceInk = inkAround(plain, x, y);
        int outline = StudioTheme.color("cad-role-1").getRGB();
        assertTrue(
            sliceInk.stream().anyMatch(at -> plain.getRGB(at.x, at.y) == outline),
            "the area's outline crosses where the label goes");
        var label = register(pane, label(2, 3, 5));
        settle();
        assertSurface(paint(view), sliceInk);
        label.close();

        pane.setMode(ViewMode.SCENE);
        var corner = HandleLayerTest.pixel(pane, 7, 3, 5);
        var sceneInk = inkAround(paint((javax.swing.JComponent) pane), corner[0], corner[1]);
        register(pane, label(7, 3, 5));
        settle();
        assertSurface(paint((javax.swing.JComponent) pane), sceneInk);
      } finally {
        pane.close();
      }
    });
  }

  // Where lines cross the two padding rows of a label centered here, above and below its text.
  private static List<java.awt.Point> inkAround(BufferedImage image, int x, int y) {
    var graphics = image.createGraphics();
    int half;
    try {
      half =
          graphics.getFontMetrics(StudioTheme.font("ui-caption")).getHeight() / 2
              + StudioTheme.px("space-4");
    } finally {
      graphics.dispose();
    }
    var ink = new ArrayList<java.awt.Point>();
    for (int row : new int[] {y - half + 2, y + half - 3}) {
      var colors = new java.util.HashMap<Integer, Integer>();
      for (int at = x - 24; at <= x + 24; at++)
        colors.merge(image.getRGB(at, row), 1, Integer::sum);
      int ground =
          colors.entrySet().stream()
              .max(java.util.Map.Entry.comparingByValue())
              .orElseThrow()
              .getKey();
      for (int at = x - 24; at <= x + 24; at++)
        if (image.getRGB(at, row) != ground) ink.add(new java.awt.Point(at, row));
    }
    assertFalse(ink.isEmpty(), "a line of the design crosses where the label goes");
    return ink;
  }

  private static void assertSurface(BufferedImage image, List<java.awt.Point> where) {
    int surface = StudioTheme.color("surface-raised").getRGB();
    for (var point : where)
      assertEquals(surface, image.getRGB(point.x, point.y), "a line crosses the label at " + point);
  }

  private static BufferedImage paint(javax.swing.JComponent view) {
    var image = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      view.paint(g);
    } finally {
      g.dispose();
    }
    return image;
  }

  // Plants: a pick that goes through while a tool, an element pick or a note owns the click.
  @Test
  void aToolAnElementPickAndAnArmedNoteTakeTheClickFirst() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      var session = ToolLayerTest.overlaySession(List.of());
      try {
        var picked = new AtomicInteger();
        register(
            pane, new Viewport.Pickable(List.of(wall()), "Everywhere", picked::incrementAndGet));
        var noting = new java.util.concurrent.atomic.AtomicBoolean();
        pane.onAnnotationLocationClick(noting::get, ray -> {});
        settle();
        paint(pane);
        new ToolLayer(pane, session);
        assertNull(pane.overlayPickUnavailableReason());

        var pick = pane.pickElement("Pick a platform", name -> true, name -> {}, () -> {});
        assertTakenBy("an element pick", pane, picked);
        pick.close();
        ToolLayerTest.beginOverlay(session);
        assertNotNull(session.session(), session.message());
        assertTakenBy("a tool", pane, picked);
        session.cancel();
        noting.set(true);
        assertTakenBy("an armed note", pane, picked);
        noting.set(false);
        paint(pane);
        pane.click(320, 240);
        assertEquals(1, picked.get(), "and with none of them it picks");
      } finally {
        session.close();
        pane.close();
      }
    });
  }

  private static void assertTakenBy(String owner, View3dPane pane, AtomicInteger picked) {
    paint(pane);
    assertEquals("Nothing in this view can be picked.", pane.overlayPickUnavailableReason(), owner);
    move(pane, 320, 240);
    assertNotEquals(Cursor.HAND_CURSOR, pane.getCursor().getType(), owner);
    pane.click(320, 240);
    assertEquals(0, picked.get(), owner);
  }

  // Top at layer 0, ranged by a floor of cells a preview shaded, so the drawing has an extent.
  private static void openTop(View3dPane pane) {
    var cells =
        new Viewport.Overlay(
            List.of(new Viewport.ShadedColumn(point(0, 0, 0), point(8, 1, 8), "accent")));
    pane.revealProposalOverlay(new View3dPane.ProposalSlices(cells, cells));
    pane.setMode(ViewMode.PLAN);
    View3dPaneTest.layoutAfresh(pane);
    pane.sliceView().setLayerY(0);
    settle();
    paint(pane);
    // The check boxes are placed after the pass that painted the key.
    settle();
    paint(pane);
  }

  // A point on the layer's row of the key, in the pane's coordinates. An event sent to the view
  // there is one that fell through the key.
  private static java.awt.Point onTheKey(View3dPane pane) {
    var box = box(pane);
    assertNotNull(box, "the key has a check box for the layer");
    var bounds = SwingUtilities.convertRectangle(box.getParent(), box.getBounds(), pane);
    return new java.awt.Point((int) bounds.getCenterX(), (int) bounds.getCenterY());
  }

  private static ActionContext noActions() {
    return new ActionContext() {
      @Override
      public void run(String id) {}

      @Override
      public String commandLine(String id) {
        return null;
      }

      @Override
      public void status(String text) {}
    };
  }

  private static Viewport.Shape floor() {
    return new Viewport.Shape(
        List.of(
            point(-500, .5, -500), point(500, .5, -500), point(500, .5, 500), point(-500, .5, 500)),
        "accent");
  }

  private static Viewport.Shape wall() {
    return new Viewport.Shape(
        List.of(point(-60, -60, 0), point(60, -60, 0), point(60, 60, 0), point(-60, 60, 0)),
        "accent");
  }

  private static void move(java.awt.Component on, java.awt.Point at) {
    on.dispatchEvent(new MouseEvent(on, MouseEvent.MOUSE_MOVED, 0, 0, at.x, at.y, 0, false));
  }

  private static void button(java.awt.Component on, java.awt.Point at, int button) {
    int held =
        button == MouseEvent.BUTTON1
            ? java.awt.event.InputEvent.BUTTON1_DOWN_MASK
            : java.awt.event.InputEvent.BUTTON3_DOWN_MASK;
    on.dispatchEvent(
        new MouseEvent(on, MouseEvent.MOUSE_PRESSED, 0, held, at.x, at.y, 1, false, button));
    on.dispatchEvent(
        new MouseEvent(on, MouseEvent.MOUSE_RELEASED, 0, 0, at.x, at.y, 1, false, button));
  }

  private static Registration register(View3dPane pane, Viewport.Primitive primitive) {
    var overlay = new Viewport.Overlay(List.of(primitive));
    return pane.moduleOverlay("sample", 0, "work-limit", () -> overlay, Runnable::run);
  }

  private static Viewport.Label label(double x, double y, double z) {
    return new Viewport.Label(point(x, y, z), "Clearance", "accent", "ui-caption");
  }

  // Lets the queued read of the module's supplier run before going on.
  private static void settle() {
    var boundary = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    SwingUtilities.invokeLater(boundary::exit);
    boundary.enter();
  }

  private static View3dPane pane() {
    var pane = new View3dPane(new TestScene(), text -> {}, new Camera(0, 0, 0, Math.PI, 0, 20));
    pane.setSize(640, 480);
    View3dPaneTest.layoutAfresh(pane);
    return pane;
  }

  private static BufferedImage paint(View3dPane pane) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      pane.paint(g);
    } finally {
      g.dispose();
    }
    return image;
  }

  private static void move(View3dPane pane, int x, int y) {
    pane.dispatchEvent(new MouseEvent(pane, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false));
  }

  private static JCheckBox box(Container container) {
    for (Component child : container.getComponents()) {
      if (("overlayLayer " + LAYER).equals(child.getName())) return (JCheckBox) child;
      if (child instanceof Container nested) {
        var found = box(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Workspace.Point point(double x, double y, double z) {
    return new Workspace.Point(x, y, z);
  }

  private static Viewport.Line line(Workspace.Point from, Workspace.Point to) {
    return new Viewport.Line(from, to, "accent", "stroke-selection");
  }
}
