package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.event.MouseEvent;
import java.util.Objects;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Decides which layer of the 3D pane receives each pointer event, and keeps a left-button gesture
/// with the layer that took its press.
///
/// An element pick outranks a drawing tool, and a tool outranks the shape handles and outlines.
/// Between gestures the ranking is decided per event. A left press latches its owner, and the
/// drags, the release and the click of that gesture go to the same owner even if a pick, a tool
/// session or a tool's job begins or ends while the button is down; the change takes effect at the
/// next press. Without the latch a grip that took the press would never see its release and its
/// drag would neither commit nor end, and the click that finishes a pick could also place a drawing
/// point.
///
/// One exception keeps a pick modal: a pick that begins during a gesture takes that gesture's
/// release and click, and keeps them after the pick ends, so the click cannot reach the layer
/// below. Only the event thread asks.
final class PointerOwnership {
  /// Who receives an event first.
  enum Owner {
    /// An active pick, or a gesture that began while one was active.
    ELEMENT_PICK,
    TOOL_SESSION,
    SHAPES
  }

  // The component whose press began a gesture that belongs to the pick.
  @Nullable private Component pickGesture;
  // The component whose left press began the gesture in progress, and the layer that took it. Both
  // are null between gestures.
  @Nullable private Component gesture;
  @Nullable private Owner gestureOwner;

  /// Who receives `event`. The answer advances the latch, so ask once per event.
  Owner ownerOf(MouseEvent event, boolean picking, boolean toolSession) {
    if (pickOwns(event, picking)) {
      if (event.getID() == MouseEvent.MOUSE_PRESSED) gesture = null;
      return Owner.ELEMENT_PICK;
    }
    var ranked = toolSession ? Owner.TOOL_SESSION : Owner.SHAPES;
    if (!SwingUtilities.isLeftMouseButton(event)) return latched(event, ranked);
    return switch (event.getID()) {
      case MouseEvent.MOUSE_PRESSED -> {
        gesture = event.getComponent();
        gestureOwner = ranked;
        yield ranked;
      }
      case MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_RELEASED -> latched(event, ranked);
      case MouseEvent.MOUSE_CLICKED -> {
        var owner = latched(event, ranked);
        gesture = null;
        yield owner;
      }
      default -> ranked;
    };
  }

  // A drag with another button held still belongs to the left gesture in progress. A move with no
  // button down means that gesture ended without a click.
  private Owner latched(MouseEvent event, Owner ranked) {
    if (event.getID() == MouseEvent.MOUSE_MOVED) gesture = null;
    if (gesture == null || gesture != event.getComponent()) return ranked;
    // The press that latches a gesture names its owner with it.
    return Objects.requireNonNull(gestureOwner);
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
