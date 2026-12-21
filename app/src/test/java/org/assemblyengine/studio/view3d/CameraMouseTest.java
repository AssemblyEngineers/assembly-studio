package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.actions.ViewControls.Effect;
import org.junit.jupiter.api.Test;

/// The pointer's camera mapping, and that the words Studio shows for it are true of it.
final class CameraMouseTest {
  // Stands in for the menu shortcut key, which a headless toolkit cannot name.
  private static final int SHORTCUT = InputEvent.META_DOWN_MASK;

  private final JPanel view = new JPanel();
  private final List<String> moves = new ArrayList<>();
  private final List<Double> factors = new ArrayList<>();
  private final CameraMouse mouse =
      new CameraMouse(
          new CameraMouse.Target() {
            public void pan(double dx, double dy) {
              moves.add(dx != 0 && dy == 0 ? "pan-sideways" : "pan");
            }

            public void orbit(double yaw, double pitch) {
              moves.add("orbit");
            }

            public void zoom(double factor) {
              moves.add(factor > 1 ? "zoom-in" : "zoom-out");
            }

            public void zoomAt(double factor, int x, int y) {
              moves.add((factor > 1 ? "zoom-in" : "zoom-out") + " at " + x + "," + y);
              factors.add(factor);
            }

            public void focus() {}

            public void click(int x, int y) {
              moves.add("click");
            }

            public void menu(int x, int y) {
              moves.add("menu");
            }
          },
          () -> SHORTCUT);

  /// Journey runs 1 and 2 found the controls only by trying. Every row Help and the hint give for
  /// the 3D view is sent through the real handler here, so a row that is not true fails.
  @Test
  void everyControlHelpListsForThe3dViewDoesWhatItSays() {
    for (boolean mac : new boolean[] {true, false}) {
      int listed = 0;
      for (var row : ViewControls.all(mac)) {
        if (row.views().equals(ViewControls.SLICE)) continue;
        for (String control : row.control().split(", | or ")) {
          moves.clear();
          perform(control.strip());
          assertEquals(List.of(word(row.effect())), distinct(moves), row + " as " + control);
          listed++;
        }
      }
      assertTrue(listed >= 7, "the 3D rows were walked: " + listed);
    }
  }

  @Test
  void theHintNamesTheSameControlsAsTheList() {
    for (boolean mac : new boolean[] {true, false}) {
      String hint = ViewControls.sceneHint(mac);
      for (String sentence : hint.split("\\. ?")) {
        String[] parts = sentence.split(" to ");
        assertEquals(2, parts.length, sentence);
        for (String control : parts[0].split(" or ")) {
          moves.clear();
          perform(Character.toUpperCase(control.charAt(0)) + control.substring(1));
          assertEquals(List.of(parts[1]), distinct(moves), sentence);
        }
      }
    }
  }

  /// While walking, the hint names the same controls Help does, and Shift-scroll and Option-scroll
  /// are looks there. `WalkNavigationTest` holds what the pane does with them.
  @Test
  void theWalkHintNamesTheSameControlsAsTheWalkingRows() {
    for (boolean mac : new boolean[] {true, false}) {
      var rows =
          ViewControls.all(mac).stream()
              .filter(row -> row.views().equals(ViewControls.WALKING))
              .toList();
      int checked = 0;
      for (String sentence : ViewControls.walkHint(mac).split("\\. ?")) {
        if (sentence.startsWith("Escape")) continue;
        String[] parts = sentence.split(" to ");
        assertEquals(2, parts.length, sentence);
        var row = rows.stream().filter(r -> r.control().equals(parts[0])).findFirst().orElseThrow();
        String verb = parts[1].split(" ")[0];
        assertTrue(
            row.result()
                .toLowerCase(java.util.Locale.ROOT)
                .startsWith(verb.equals("move") ? "moves" : "looks"),
            sentence + " against " + row);
        moves.clear();
        perform(parts[0]);
        assertEquals(List.of(word(row.effect())), distinct(moves), sentence);
        checked++;
      }
      assertEquals(4, checked, "drag, scroll, shift-scroll and option-scroll");
    }
  }

  @Test
  void theMiddleButtonOrbitsThoughHelpDoesNotListIt() {
    dragWith(MouseEvent.BUTTON2, 0);
    assertEquals(List.of("orbit"), distinct(moves));
  }

  @Test
  void aPointerThatBarelyMovesIsAClickAndNeverACameraMove() {
    press(MouseEvent.BUTTON1, 0, 10, 10);
    drag(MouseEvent.BUTTON1, 0, 12, 11);
    release(MouseEvent.BUTTON1, 0, 12, 11);
    assertEquals(List.of("click"), moves);
    moves.clear();
    // A secondary press that does not move orbits nothing. It asks for the view's menu.
    press(MouseEvent.BUTTON3, 0, 10, 10);
    release(MouseEvent.BUTTON3, 0, 10, 10);
    assertEquals(List.of("menu"), moves);
  }

  /// Journey run 6: a plain scroll flew the camera into the ground. It zooms at the pointer, with
  /// the shortcut key or without, and Option with scroll pans up or down as plain scroll did.
  @Test
  void scrollingTowardTheViewZoomsInAtThePointerAndAwayZoomsOut() {
    wheel(0, -1);
    wheel(0, 1);
    wheel(SHORTCUT, -1);
    wheel(SHORTCUT | InputEvent.SHIFT_DOWN_MASK, -1);
    assertEquals(
        List.of("zoom-in at 50,50", "zoom-out at 50,50", "zoom-in at 50,50", "zoom-in at 50,50"),
        moves);
    moves.clear();
    wheel(InputEvent.ALT_DOWN_MASK, 1);
    assertEquals(List.of("pan"), moves);
  }

  /// The secondary button orbits when dragged, so only a press that stays put opens the menu.
  @Test
  void aRightDragOrbitsWithoutOpeningTheMenu() {
    dragWith(MouseEvent.BUTTON3, 0);
    assertEquals(List.of("orbit"), distinct(moves));
  }

  /// A trackpad's two-finger scroll comes as fractions of a notch, and each zooms by its fraction,
  /// so a slow stroke zooms smoothly and the whole stroke as much as one notch.
  @Test
  void aTrackpadsFractionalScrollZoomsByItsFraction() {
    for (int i = 0; i < 10; i++) wheel(0, 0, -0.1);
    assertEquals(10, factors.size());
    double total = 1;
    for (double factor : factors) {
      assertTrue(factor > 1 && factor < 1.011, "a tenth of a notch is a tenth of the zoom");
      total *= factor;
    }
    assertEquals(1.1, total, 1e-9);
  }

  private void perform(String control) {
    switch (control) {
      case "Drag" -> dragWith(MouseEvent.BUTTON1, 0);
      case "Right-drag" -> dragWith(MouseEvent.BUTTON3, 0);
      case "Option-drag", "Alt-drag" -> dragWith(MouseEvent.BUTTON1, InputEvent.ALT_DOWN_MASK);
      case "Scroll" -> wheel(0, 1);
      case "Option-scroll", "Alt-scroll" -> wheel(InputEvent.ALT_DOWN_MASK, 1);
      case "Shift-scroll" -> wheel(InputEvent.SHIFT_DOWN_MASK, 1);
      case "Command-scroll", "Ctrl-scroll" -> wheel(SHORTCUT, -1);
      // A pinch arrives through the macOS gesture classes and calls the same zoom the scroll
      // does; `View3dPaneTest` holds that route.
      case "Pinch" -> moves.add("zoom-in");
      case "Click" -> {
        press(MouseEvent.BUTTON1, 0, 10, 10);
        release(MouseEvent.BUTTON1, 0, 10, 10);
      }
      case "Right-click" -> {
        press(MouseEvent.BUTTON3, 0, 10, 10);
        release(MouseEvent.BUTTON3, 0, 10, 10);
      }
      default -> fail("No way to perform " + control);
    }
  }

  private static String word(Effect effect) {
    return switch (effect) {
      case PAN -> "pan";
      case PAN_SIDEWAYS -> "pan-sideways";
      case ORBIT -> "orbit";
      case ZOOM -> "zoom";
      case SELECT -> "click";
      case MENU -> "menu";
    };
  }

  private static List<String> distinct(List<String> moves) {
    return moves.stream().map(move -> move.startsWith("zoom") ? "zoom" : move).distinct().toList();
  }

  private void dragWith(int button, int modifiers) {
    press(button, modifiers, 100, 100);
    drag(button, modifiers, 130, 120);
    drag(button, modifiers, 160, 140);
    release(button, modifiers, 160, 140);
  }

  private static int held(int button) {
    return switch (button) {
      case MouseEvent.BUTTON1 -> InputEvent.BUTTON1_DOWN_MASK;
      case MouseEvent.BUTTON2 -> InputEvent.BUTTON2_DOWN_MASK;
      default -> InputEvent.BUTTON3_DOWN_MASK;
    };
  }

  private void press(int button, int modifiers, int x, int y) {
    mouse.mousePressed(event(MouseEvent.MOUSE_PRESSED, button, modifiers | held(button), x, y));
  }

  private void drag(int button, int modifiers, int x, int y) {
    mouse.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, button, modifiers | held(button), x, y));
  }

  private void release(int button, int modifiers, int x, int y) {
    mouse.mouseReleased(event(MouseEvent.MOUSE_RELEASED, button, modifiers, x, y));
  }

  private MouseEvent event(int id, int button, int modifiers, int x, int y) {
    return new MouseEvent(view, id, 0, modifiers, x, y, 1, false, button);
  }

  private void wheel(int modifiers, int rotation) {
    wheel(modifiers, rotation, rotation);
  }

  private void wheel(int modifiers, int rotation, double precise) {
    mouse.mouseWheelMoved(
        new MouseWheelEvent(
            view,
            MouseEvent.MOUSE_WHEEL,
            0,
            modifiers,
            50,
            50,
            50,
            50,
            0,
            false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL,
            1,
            rotation,
            precise));
  }
}
