package org.assemblyengine.studio.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.IllegalComponentStateException;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.junit.jupiter.api.Test;

class SchematicMouseTest {
  @Test
  void onlyLeftDragPansAndLeftClickSelects() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = new SchematicView();
      var point = populated(view);
      var mouse = new SchematicMouse(view);
      var selected = new String[1];
      view.onSelect(name -> selected[0] = name);

      press(view, mouse, MouseEvent.BUTTON1, false, point.x, point.y);
      drag(view, mouse, point.x + 25, point.y + 18, MouseEvent.BUTTON1_DOWN_MASK);
      release(view, mouse, MouseEvent.BUTTON1, false, point.x + 25, point.y + 18);
      assertNull(selected[0]);
      var afterLeftPan = findMark(view);
      assertEquals(point.x + 25, afterLeftPan.x);
      assertEquals(point.y + 18, afterLeftPan.y);

      view.fit();
      point = findMark(view);
      press(view, mouse, MouseEvent.BUTTON3, false, point.x, point.y);
      drag(view, mouse, point.x + 20, point.y + 20, MouseEvent.BUTTON3_DOWN_MASK);
      try {
        release(view, mouse, MouseEvent.BUTTON3, true, point.x + 20, point.y + 20);
      } catch (IllegalComponentStateException expectedWhenNotShowing) {
        // A popup cannot be displayed by this unattached test component.
      }
      assertEquals(point, findMark(view));
      press(view, mouse, MouseEvent.BUTTON2, false, point.x, point.y);
      drag(view, mouse, point.x + 20, point.y + 20, MouseEvent.BUTTON2_DOWN_MASK);
      release(view, mouse, MouseEvent.BUTTON2, false, point.x + 20, point.y + 20);
      assertEquals(point, findMark(view));
      assertNull(selected[0]);

      press(view, mouse, MouseEvent.BUTTON1, false, 20, 20);
      release(view, mouse, MouseEvent.BUTTON1, false, 20, 20);
      assertNull(selected[0]);
      view.fit();
      point = findMark(view);
      press(view, mouse, MouseEvent.BUTTON1, false, point.x, point.y);
      release(view, mouse, MouseEvent.BUTTON1, false, point.x, point.y);
      assertEquals("element", selected[0]);
    });
  }

  @Test
  void popupGestureClearsEarlierDragAndDoesNotResume() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = new SchematicView();
      view.setSize(240, 160);
      populated(view);
      var mouse = new SchematicMouse(view);
      var point = findMark(view);

      press(view, mouse, MouseEvent.BUTTON3, false, point.x, point.y);
      drag(view, mouse, point.x + 20, point.y + 20, MouseEvent.BUTTON3_DOWN_MASK);
      try {
        release(view, mouse, MouseEvent.BUTTON3, true, point.x + 20, point.y + 20);
      } catch (IllegalComponentStateException expectedWhenNotShowing) {
        // A popup cannot be displayed by this unattached test component.
      }
      assertEquals(point, findMark(view));

      press(view, mouse, MouseEvent.BUTTON1, false, point.x, point.y);
      drag(view, mouse, point.x + 30, point.y + 20, MouseEvent.BUTTON1_DOWN_MASK);
      var afterLeftPan = findMark(view);
      try {
        release(view, mouse, MouseEvent.BUTTON3, true, afterLeftPan.x, afterLeftPan.y);
      } catch (IllegalComponentStateException expectedWhenNotShowing) {
        // A popup cannot be displayed by this unattached test component.
      }
      drag(view, mouse, afterLeftPan.x + 55, afterLeftPan.y + 45, MouseEvent.BUTTON1_DOWN_MASK);

      assertEquals(afterLeftPan, findMark(view));
    });
  }

  @Test
  void popupOnPressDoesNotStartControlClickDrag() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = new SchematicView();
      var point = populated(view);
      var mouse = new SchematicMouse(view);
      press(view, mouse, MouseEvent.BUTTON1, false, point.x, point.y);
      drag(view, mouse, point.x + 30, point.y + 20, MouseEvent.BUTTON1_DOWN_MASK);
      var afterLeftPan = findMark(view);
      try {
        press(view, mouse, MouseEvent.BUTTON1, true, afterLeftPan.x, afterLeftPan.y);
      } catch (IllegalComponentStateException expectedWhenNotShowing) {
        // A popup cannot be displayed by this unattached test component.
      }
      drag(view, mouse, afterLeftPan.x + 55, afterLeftPan.y + 45, MouseEvent.BUTTON1_DOWN_MASK);
      assertEquals(afterLeftPan, findMark(view));
    });
  }

  private static void press(
      SchematicView view, SchematicMouse mouse, int button, boolean popup, int x, int y) {
    mouse.mousePressed(event(view, MouseEvent.MOUSE_PRESSED, button, popup, x, y));
  }

  private static void release(
      SchematicView view, SchematicMouse mouse, int button, boolean popup, int x, int y) {
    mouse.mouseReleased(event(view, MouseEvent.MOUSE_RELEASED, button, popup, x, y));
  }

  private static void drag(SchematicView view, SchematicMouse mouse, int x, int y, int modifiers) {
    mouse.mouseDragged(
        event(view, MouseEvent.MOUSE_DRAGGED, MouseEvent.NOBUTTON, false, x, y, modifiers));
  }

  private static MouseEvent event(
      SchematicView view, int id, int button, boolean popup, int x, int y) {
    return event(view, id, button, popup, x, y, popup ? MouseEvent.CTRL_DOWN_MASK : 0);
  }

  private static MouseEvent event(
      SchematicView view, int id, int button, boolean popup, int x, int y, int modifiers) {
    modifiers |= popup ? MouseEvent.CTRL_DOWN_MASK : 0;
    return new MouseEvent(view, id, System.currentTimeMillis(), modifiers, x, y, 1, popup, button);
  }

  private static Point populated(SchematicView view) {
    view.setSize(240, 160);
    var box = new Box(0, 0, 0, 2, 0, 2);
    var element = new Element("element", "kind", "component", "path", 0, 0, box);
    view.setSite(
        List.of(element),
        Map.of("element", List.of(new Run(0, 0, 0, 2, "write", "stone"))),
        List.of());
    view.fit();
    return findMark(view);
  }

  private static Point findMark(SchematicView view) {
    for (int y = 0; y < view.getHeight(); y++) {
      for (int x = 0; x < view.getWidth(); x++) {
        if (view.markAt(x, y) != null) return new Point(x, y);
      }
    }
    throw new AssertionError("Expected the schematic mark to be hittable");
  }
}
