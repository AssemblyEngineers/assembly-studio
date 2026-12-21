package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import javax.swing.JLayeredPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class CanvasHintsTest {
  @Test
  void aNarrowRoomBesideThePaletteTakesTheShortHintOnOneCenteredLine() {
    var wide = layOut(1200, 0);
    assertEquals(ViewControls.sceneHint(), wide.getText());
    int oneLine = wide.getHeight();

    // A palette takes the canvas's first 124 pixels, leaving too little for the whole hint.
    int left = 124;
    var narrow = layOut(left + 340, left);
    assertNotEquals(ViewControls.sceneHint(), narrow.getText());
    assertEquals(oneLine, narrow.getHeight(), "the short hint keeps to one line");
    assertEquals(
        ViewControls.sceneHint(), narrow.getAccessibleContext().getAccessibleDescription());
    double middle = left + 340 / 2.0;
    assertEquals(middle, narrow.getX() + narrow.getWidth() / 2.0, 1);
    assertTrue(narrow.getX() >= left);
  }

  @Test
  void aRoomTooNarrowForEveryOneLineFormWrapsTheShortestForm() {
    int oneLine = layOut(1200, 0).getHeight();
    // A narrow pane beside a labeled tool rail leaves about this much room.
    var wrapped = layOut(150, 0);
    assertEquals("Right-drag to orbit. Scroll to zoom.", wrapped.getText());
    assertTrue(wrapped.getHeight() > oneLine, "the shortest form wraps rather than disappearing");
    assertTrue(wrapped.getWidth() <= 150 - 2 * 8);
  }

  @Test
  void aRoomTooNarrowForEveryFormShowsNoHint() {
    assertTrue(layOut(60, 0).getBounds().isEmpty());
  }

  private static JTextArea layOut(int width, int left) {
    StudioTheme.install(Theme.DARK);
    var canvas = new JLayeredPane();
    canvas.setSize(width, 400);
    var hints = new CanvasHints();
    hints.mountOn(canvas);
    hints.showCamera(true);
    hints.layout(canvas, left, 40, 8, 0);
    for (Component child : canvas.getComponents())
      if ("previewCameraHint".equals(child.getName())) return (JTextArea) child;
    throw new AssertionError("no camera hint");
  }
}
