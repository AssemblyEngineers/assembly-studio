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
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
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

  private static void register(View3dPane pane, Viewport.Primitive primitive) {
    var overlay = new Viewport.Overlay(List.of(primitive));
    pane.moduleOverlay("sample", "work-limit", () -> overlay, Runnable::run);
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
