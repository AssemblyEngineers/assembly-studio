package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// A window opened with `showCard` is the rounded card a sheet is, without being a sheet: it does
/// not block its window, keeps its title for the window list and moves when its heading is dragged.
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
      assertEquals(moved, window.getLocation(), "only the title row moves the card");
    });
  }

  /// Presses `component`, drags it by `dx`, `dy` on the screen and lets go, as the pointer would.
  private static void drag(Component component, int dx, int dy) {
    var at = new Point(4, 4);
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
