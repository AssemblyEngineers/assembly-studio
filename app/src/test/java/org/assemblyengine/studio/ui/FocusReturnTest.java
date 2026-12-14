package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// A surface that comes and goes gives focus back to where it was before the surface took it, and a
/// click on its buttons never takes focus.
class FocusReturnTest {
  /// Keyboard focus with no window: it says who owns focus and grants it as a window would.
  private static final class Window extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    @Override
    public void grant(Component next) {
      var old = owner;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
    }
  }

  private final Window window = new Window();
  private final JPanel root = new JPanel();
  private final JTextField field = new JTextField();
  private final JPanel surface = new JPanel();
  private final JButton first = Buttons.secondary("First");
  private final JButton second = Buttons.secondary("Second");

  private void build() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
      surface.add(first);
      FocusReturn.install(surface);
      surface.add(second);
      root.add(field);
      root.add(surface);
    });
  }

  @AfterEach
  void restore() throws Exception {
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(null));
  }

  @Test
  void buttonsInTheSurfaceNeverTakeFocusOnClick() throws Exception {
    build();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(first.isRequestFocusEnabled());
      assertFalse(second.isRequestFocusEnabled(), "A button added later follows the surface");
      assertTrue(first.isFocusable(), "Tab still reaches the buttons");
    });
  }

  @Test
  void removingTheSurfaceGivesFocusBackWhereItCameFrom() throws Exception {
    build();
    SwingUtilities.invokeAndWait(() -> {
      window.grant(field);
      window.grant(first);
      // Tab within the surface keeps the place the builder came from.
      window.grant(second);
      root.remove(surface);
      assertSame(field, window.getFocusOwner());
    });
  }

  @Test
  void hidingThePartThatHoldsFocusGivesItBack() throws Exception {
    build();
    SwingUtilities.invokeAndWait(() -> {
      window.grant(field);
      window.grant(second);
      second.setVisible(false);
      // A window delivers this as the button leaves the screen; with no window, the test does.
      second.dispatchEvent(
          new HierarchyEvent(
              second,
              HierarchyEvent.HIERARCHY_CHANGED,
              second,
              surface,
              HierarchyEvent.SHOWING_CHANGED));
      assertSame(field, window.getFocusOwner());
    });
  }

  @Test
  void disablingTheButtonThatHoldsFocusGivesItBack() throws Exception {
    build();
    SwingUtilities.invokeAndWait(() -> {
      window.grant(field);
      window.grant(first);
      first.setEnabled(false);
      assertSame(field, window.getFocusOwner());
    });
  }

  @Test
  void aSurfaceFocusHasLeftChangesNothingWhenItCloses() throws Exception {
    build();
    var elsewhere = new JTextField();
    SwingUtilities.invokeAndWait(() -> {
      root.add(elsewhere);
      window.grant(field);
      window.grant(first);
      window.grant(elsewhere);
      root.remove(surface);
      assertSame(elsewhere, window.getFocusOwner());
    });
  }
}
