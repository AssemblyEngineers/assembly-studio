package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.event.MouseEvent;
import javax.swing.SwingUtilities;

/// Decides which layer of the 3D pane receives each pointer event, and keeps an element pick that
/// ends mid-gesture from handing that gesture's release to the next layer.
///
/// An element pick outranks a drawing tool, and a tool outranks the shape handles and outlines. The
/// ranking is decided per event. The one gesture that is latched is a left press made while a pick
/// was active: its release and click stay with the pick even if the pick ended in between, so the
/// click that finishes a pick cannot also place a drawing point. A press made with no pick active
/// clears the latch, so a pick that begins before the release owns the release only. Only the event
/// thread asks.
final class PointerOwnership {
  /// Who receives an event first.
  enum Owner {
    /// An active pick, or a gesture that began while one was active.
    ELEMENT_PICK,
    TOOL_SESSION,
    SHAPES
  }

  // The component whose press began a gesture that belongs to the pick.
  private Component pickGesture;

  Owner ownerOf(MouseEvent event, boolean picking, boolean toolSession) {
    if (pickOwns(event, picking)) return Owner.ELEMENT_PICK;
    return toolSession ? Owner.TOOL_SESSION : Owner.SHAPES;
  }

  /// Whether the pick owns `event`. The release can finish a pick before Swing sends the click that
  /// would place a drawing point. The answer advances the latch, so ask once per event.
  boolean pickOwns(MouseEvent event, boolean picking) {
    if (!SwingUtilities.isLeftMouseButton(event)) return picking;
    int type = event.getID();
    var source = event.getComponent();
    if (type == MouseEvent.MOUSE_PRESSED || (type == MouseEvent.MOUSE_RELEASED && picking))
      pickGesture = picking ? source : null;
    boolean owned = picking || pickGesture == source;
    if (type == MouseEvent.MOUSE_CLICKED) pickGesture = null;
    return owned;
  }
}
