package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.function.BooleanSupplier;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// A window opened with `showCard` is the rounded card a sheet is, without being a sheet: it does
/// not block its window and keeps its title for the window list. Both move when their heading is
/// dragged, and neither shows what is behind it while it repaints.
class DialogScaffoldCardWindowTest {
  private JFrame owner;
  private JDialog window;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (window != null) window.dispose();
      if (owner != null) owner.dispose();
    });
  }

  private static DialogScaffold named(String heading) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading(heading);
    scaffold.intro("Choose how this window looks.");
    return scaffold;
  }

  private void openOwner() {
    StudioTheme.install(Theme.DARK);
    owner = new JFrame("Window");
    owner.setBounds(160, 120, 900, 640);
    owner.setVisible(true);
  }

  @Test
  void aCardWindowIsAModelessCardWithTheSheetsEdgeAndShadow() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    SwingUtilities.invokeAndWait(() -> {
      openOwner();
      var scaffold = named("Preferences");
      window = scaffold.showCard(owner, "Preferences");
      assertEquals("Preferences", window.getTitle());
      assertEquals(Dialog.ModalityType.MODELESS, window.getModalityType());
      assertNull(window.getRootPane().getClientProperty("apple.awt.documentModalSheet"));
      if (!scaffold.drawsCard()) {
        // Without a see-through window it is the ordinary titled window.
        assertFalse(window.isUndecorated());
        return;
      }
      assertTrue(window.isUndecorated());
      assertFalse(scaffold.isOpaque());
      assertEquals(Boolean.FALSE, window.getRootPane().getClientProperty("Window.shadow"));
      assertEquals(
          Elevation.frame("shadow-dialog", "radius-pane").getBorderInsets(window.getRootPane()),
          window.getRootPane().getBorder().getBorderInsets(window.getRootPane()));
    });
  }

  @Test
  void anOrdinaryWindowStillNeedsAHeadingThatDiffersFromItsTitle() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    SwingUtilities.invokeAndWait(() -> {
      openOwner();
      assertThrows(
          IllegalArgumentException.class,
          () -> named("Preferences").showWindow(owner, "Preferences"));
      assertThrows(
          IllegalArgumentException.class, () -> named("Preferences").show(owner, "Preferences"));
      var titled = named("Preferences").showWindow(owner, "Window settings");
      assertFalse(titled.isUndecorated(), "an ordinary window keeps its title bar");
      titled.dispose();
    });
  }

  @Test
  void draggingTheHeadingMovesTheCardAndTheBodyDoesNot() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var scaffold = new DialogScaffold[1];
    SwingUtilities.invokeAndWait(() -> {
      openOwner();
      scaffold[0] = named("Preferences");
      window = scaffold[0].showCard(owner, "Preferences");
    });
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (!window.isShowing()) {
      if (System.nanoTime() > deadline) throw new AssertionError("The window never showed.");
      Thread.sleep(10);
    }
    SwingUtilities.invokeAndWait(() -> {
      // A titled window is moved by its own title bar.
      if (!scaffold[0].drawsCard()) return;
      var heading = find(scaffold[0], "dialogHeading");
      var start = window.getLocation();
      drag(heading, 30, 20);
      assertEquals(new Point(start.x + 30, start.y + 20), window.getLocation());

      var moved = window.getLocation();
      drag(scaffold[0].introText(), 40, 40);
      assertEquals(moved, window.getLocation(), "text in the body does not move the card");
    });
  }

  /// A sheet the person dragged stays put when its content changes and when its window moves, even
  /// where it hangs outside that window.
  @Test
  void aDraggedSheetStaysWhereItWasPut() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var scaffold = new DialogScaffold[1];
    var body = new JPanel();
    SwingUtilities.invokeAndWait(() -> {
      openOwner();
      body.setPreferredSize(new Dimension(300, 80));
      scaffold[0] = named("Apply the plan?");
      scaffold[0].body(body);
      window = scaffold[0].show(owner, "Apply");
    });
    awaitTrue(() -> window.isShowing(), "The sheet never showed.");
    var put = new Point[1];
    SwingUtilities.invokeAndWait(() -> {
      if (!scaffold[0].drawsCard()) return;
      var start = window.getLocation();
      drag(find(scaffold[0], "dialogHeading"), 30, 20);
      assertEquals(new Point(start.x + 30, start.y + 20), window.getLocation());
      // The card's own margin, below the heading, moves it too.
      drag(scaffold[0], new Point(4, scaffold[0].getHeight() / 2), owner.getX() - start.x, 0);
      put[0] = window.getLocation();
      assertTrue(put[0].x < owner.getX() + 60, "the sheet is at its window's edge");
    });
    if (put[0] == null) return;
    SwingUtilities.invokeAndWait(() -> {
      body.setPreferredSize(new Dimension(300, 140));
      body.revalidate();
      scaffold[0].fit();
      assertEquals(put[0], window.getLocation(), "a refit keeps it");
      owner.setLocation(owner.getX() + 90, owner.getY() + 10);
    });
    awaitTrue(() -> owner.getX() == 250, "The window never moved.");
    SwingUtilities.invokeAndWait(
        () -> assertEquals(put[0], window.getLocation(), "a move of its window keeps it"));
  }

  /// Swing's own see-through window first fills the area with clear pixels on the screen, so each
  /// step of a progress rail showed what was behind the window. Content must go straight from the
  /// old pixels to the new ones.
  @Test
  void repaintingACardNeverClearsTheScreenFirst() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var shown = new DialogScaffold[1];
    SwingUtilities.invokeAndWait(() -> {
      openOwner();
      shown[0] = named("Applying");
      window = shown[0].show(owner, "Apply");
    });
    // A window paints its content only once it is on the screen.
    awaitTrue(() -> window.isShowing(), "The sheet never showed.");
    SwingUtilities.invokeAndWait(() -> {
      if (!shown[0].drawsCard()) return;
      var screen = new BufferedImage(1200, 900, BufferedImage.TYPE_INT_ARGB);
      var under = new ArrayList<Integer>();
      // The root pane paints its border before anything inside it, so the border sees what the
      // window itself did to the screen.
      window
          .getRootPane()
          .setBorder(
              new EmptyBorder(window.getRootPane().getInsets()) {
                @Override
                public void paintBorder(
                    Component root, Graphics graphics, int x, int y, int width, int height) {
                  under.add(screen.getRGB(window.getWidth() / 2, window.getHeight() / 2));
                }
              });
      var graphics = screen.createGraphics();
      graphics.setColor(Color.RED);
      graphics.fillRect(0, 0, screen.getWidth(), screen.getHeight());
      under.clear();
      window.paint(graphics);
      graphics.dispose();
      assertFalse(under.isEmpty(), "the card was painted");
      for (int pixel : under) assertEquals(Color.RED.getRGB(), pixel, "the old pixels are kept");
      assertNotEquals(
          Color.RED.getRGB(), screen.getRGB(window.getWidth() / 2, window.getHeight() / 2));
    });
  }

  private static void awaitTrue(BooleanSupplier state, String problem) throws Exception {
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (!state.getAsBoolean()) {
      if (System.nanoTime() > deadline) throw new AssertionError(problem);
      Thread.sleep(10);
    }
  }

  /// Presses `component`, drags it by `dx`, `dy` on the screen and lets go, as the pointer would.
  private static void drag(Component component, int dx, int dy) {
    drag(component, new Point(4, 4), dx, dy);
  }

  private static void drag(Component component, Point at, int dx, int dy) {
    var screen = new Point(at);
    SwingUtilities.convertPointToScreen(screen, component);
    send(component, MouseEvent.MOUSE_PRESSED, at, screen, InputEvent.BUTTON1_DOWN_MASK);
    var to = new Point(at.x + dx, at.y + dy);
    var toScreen = new Point(screen.x + dx, screen.y + dy);
    send(component, MouseEvent.MOUSE_DRAGGED, to, toScreen, InputEvent.BUTTON1_DOWN_MASK);
    send(component, MouseEvent.MOUSE_RELEASED, to, toScreen, 0);
  }

  private static void send(Component component, int id, Point at, Point screen, int modifiers) {
    component.dispatchEvent(
        new MouseEvent(
            component,
            id,
            System.currentTimeMillis(),
            modifiers,
            at.x,
            at.y,
            screen.x,
            screen.y,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
