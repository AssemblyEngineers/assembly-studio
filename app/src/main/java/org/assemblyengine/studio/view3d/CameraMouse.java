package org.assemblyengine.studio.view3d;

import java.awt.Point;
import java.awt.Toolkit;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.function.IntSupplier;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Turns the pointer into camera moves, with the schematic's mapping and orbit added.
///
/// A drag with the primary button pans, as in the schematic. Scroll zooms at the pointer, as in
/// most 3D and map tools, where the schematic's scroll pans: a builder who scrolled here without
/// the menu shortcut key flew the camera into the ground. Scroll with the shortcut key, the way it
/// zoomed before, zooms the same. Shift and scroll pans sideways, and Option (Alt) and scroll pans
/// up or down, as plain scroll did. Orbit is a drag with the secondary or middle button, or a
/// primary-button drag with Option held, for a trackpad with no middle button. `ViewControls` says
/// the same to the builder, in the view's hint and in Help, and `CameraMouseTest` holds the two
/// together.
final class CameraMouse extends MouseAdapter {
  // One notch of scroll pans this many pixels, as in the schematic.
  private static final double SCROLL_PAN_PIXELS = 16;

  // One notch of scroll zooms by this factor, as in the schematic.
  private static final double SCROLL_ZOOM_BASE = 1.1;

  // A drag of this many pixels turns the view by one radian.
  private static final double ORBIT_PIXELS_PER_RADIAN = 200;

  /// What the mouse asks of the view.
  interface Target {
    /// Slides the world across the view by these pixels, as the schematic's pan does.
    void pan(double dx, double dy);

    /// Moves the view by a Shift or Option scroll, in pixels. A view that walks looks around with
    /// it, so the two are named apart from a drag's pan even where both do the same today.
    default void scrollPan(double dx, double dy) {
      pan(dx, dy);
    }

    /// Turns the camera around its target.
    void orbit(double yaw, double pitch);

    /// Zooms by a factor above 1 to go in.
    void zoom(double factor);

    /// Zooms by a factor above 1 to go in, toward what is under this spot, in pixels of the
    /// component.
    default void zoomAt(double factor, int x, int y) {
      zoom(factor);
    }

    /// Takes keyboard focus, so the camera keys work once the pointer has been used here.
    void focus();

    /// The primary button went down and up on one spot, in pixels of the component.
    void click(int x, int y);

    /// As [#click(int,int)], telling how many clicks this one makes with those just before it.
    default void click(int x, int y, int count) {
      click(x, y);
    }

    /// The secondary button went down and up on one spot, in pixels of the component. Dragging with
    /// it orbits, so only a press that does not move asks for the menu.
    default void menu(int x, int y) {}
  }

  private enum Drag {
    NONE,
    PAN,
    ORBIT
  }

  // A pointer that stays within this many pixels of where it went down is still clicking, so a hand
  // that shakes a little neither moves the camera nor turns a click into a drag.
  private static final int CLICK_SLOP_PIXELS = 4;

  private final Target target;
  private final IntSupplier shortcutMask;
  private @Nullable Point last;
  private @Nullable Point pressed;
  private boolean dragged;
  private Drag drag = Drag.NONE;

  CameraMouse(Target target) {
    this(target, () -> Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx());
  }

  /// @param shortcutMask the menu shortcut key, with which a scroll zooms whatever else is held,
  ///   read at each scroll. A test names it, since a headless toolkit has no menu shortcut key to
  ///   ask for.
  CameraMouse(Target target, IntSupplier shortcutMask) {
    this.target = target;
    this.shortcutMask = shortcutMask;
  }

  @Override
  public void mousePressed(MouseEvent e) {
    target.focus();
    last = e.getPoint();
    pressed = e.getPoint();
    dragged = false;
    boolean orbit =
        SwingUtilities.isRightMouseButton(e)
            || SwingUtilities.isMiddleMouseButton(e)
            || (SwingUtilities.isLeftMouseButton(e) && e.isAltDown());
    drag = orbit ? Drag.ORBIT : SwingUtilities.isLeftMouseButton(e) ? Drag.PAN : Drag.NONE;
  }

  @Override
  public void mouseDragged(MouseEvent e) {
    if (last == null || pressed == null || drag == Drag.NONE) return;
    if (!dragged) {
      if (Math.abs(e.getX() - pressed.x) <= CLICK_SLOP_PIXELS
          && Math.abs(e.getY() - pressed.y) <= CLICK_SLOP_PIXELS) return;
      dragged = true;
    }
    int dx = e.getX() - last.x;
    int dy = e.getY() - last.y;
    last = e.getPoint();
    if (drag == Drag.PAN) {
      target.pan(dx, dy);
    } else {
      // Dragging right swings the camera around so the world turns with the pointer.
      target.orbit(dx / ORBIT_PIXELS_PER_RADIAN, dy / ORBIT_PIXELS_PER_RADIAN);
    }
  }

  @Override
  public void mouseReleased(MouseEvent e) {
    boolean click = drag == Drag.PAN && !dragged;
    boolean menu = drag == Drag.ORBIT && !dragged && SwingUtilities.isRightMouseButton(e);
    last = null;
    pressed = null;
    drag = Drag.NONE;
    if (click) target.click(e.getX(), e.getY(), e.getClickCount());
    if (menu) target.menu(e.getX(), e.getY());
  }

  @Override
  public void mouseWheelMoved(MouseWheelEvent e) {
    // A trackpad gives a fraction of a notch at a time, so its zoom is as smooth as its scroll.
    double rotation = e.getPreciseWheelRotation();
    // The shortcut key comes first: with it, scroll zoomed before plain scroll did.
    // The key is asked for only when one is held: a plain scroll needs no toolkit to read.
    int held = e.getModifiersEx();
    boolean zoomKey = held != 0 && (held & shortcutMask.getAsInt()) != 0;
    if (!zoomKey && e.isShiftDown()) {
      target.scrollPan(-rotation * SCROLL_PAN_PIXELS, 0);
    } else if (!zoomKey && e.isAltDown()) {
      target.scrollPan(0, -rotation * SCROLL_PAN_PIXELS);
    } else {
      target.zoomAt(Math.pow(SCROLL_ZOOM_BASE, -rotation), e.getX(), e.getY());
    }
  }
}
