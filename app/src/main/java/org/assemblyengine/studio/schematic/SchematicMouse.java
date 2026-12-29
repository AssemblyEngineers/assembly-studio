package org.assemblyengine.studio.schematic;

import java.awt.Point;
import java.awt.Toolkit;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import org.jspecify.annotations.Nullable;

/// Turns the pointer into view changes: hover, click to select, drag to pan, scroll to pan, the
/// menu shortcut key and scroll to zoom, and the right-click menu.
///
/// A press followed by a release without a drag between is a click. A drag that moved the view is
/// not, so panning never changes the selection.
final class SchematicMouse extends MouseAdapter {
  // One notch of scroll pans this many pixels.
  private static final double SCROLL_PAN_PIXELS = 16;

  // One notch of scroll zooms by this factor.
  private static final double SCROLL_ZOOM_BASE = 1.1;

  private final SchematicView view;
  private @Nullable Point dragFrom;
  private boolean dragged;

  SchematicMouse(SchematicView view) {
    this.view = view;
  }

  @Override
  public void mouseMoved(MouseEvent e) {
    view.pointerAt(e.getX(), e.getY());
  }

  @Override
  public void mouseExited(MouseEvent e) {
    view.pointerLeft();
  }

  @Override
  public void mousePressed(MouseEvent e) {
    view.requestFocusInWindow();
    if (e.isPopupTrigger()) {
      clearDrag();
      view.showMenu(e.getX(), e.getY());
      return;
    }

    if (e.getButton() != MouseEvent.BUTTON1) {
      clearDrag();
      return;
    }

    dragFrom = e.getPoint();
    dragged = false;
  }

  @Override
  public void mouseDragged(MouseEvent e) {
    if (dragFrom == null) {
      return;
    }

    view.panBy(e.getX() - dragFrom.x, e.getY() - dragFrom.y);
    dragFrom = e.getPoint();
    dragged = true;
  }

  @Override
  public void mouseReleased(MouseEvent e) {
    if (e.isPopupTrigger()) {
      clearDrag();
      view.showMenu(e.getX(), e.getY());
      return;
    }

    if (dragFrom != null && !dragged && e.getButton() == MouseEvent.BUTTON1) view.chooseAt(e);
    clearDrag();
  }

  private void clearDrag() {
    dragFrom = null;
    dragged = false;
  }

  @Override
  public void mouseWheelMoved(MouseWheelEvent e) {
    double rotation = e.getPreciseWheelRotation();
    int shortcut = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    if ((e.getModifiersEx() & shortcut) != 0) {
      view.zoomAt(Math.pow(SCROLL_ZOOM_BASE, -rotation), e.getX(), e.getY());
    } else if (e.isShiftDown()) {
      view.panBy(-rotation * SCROLL_PAN_PIXELS, 0);
    } else {
      view.panBy(0, -rotation * SCROLL_PAN_PIXELS);
    }
  }
}
