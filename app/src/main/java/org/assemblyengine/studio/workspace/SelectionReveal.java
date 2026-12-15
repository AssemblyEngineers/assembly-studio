package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SelectionObstruction;
import org.assemblyengine.studio.view3d.View3dPane.Shown;

/// Owns the reveal request and its undo for one workspace. Offers only describe changes. A request
/// begins when the builder asks to frame the selection, and survives only while its selection
/// reference stays current.
final class SelectionReveal {
  static final String REVEAL = "view.reveal-selection";
  static final String RESTORE = "view.restore-reveal";
  static final String NO_LONGER_HIDDEN = "The selection is no longer hidden by those settings.";

  private State state;

  sealed interface State permits Request, Restore {
    Target target();
  }

  sealed interface InlineAction permits Offer, Restore {
    String message();

    String label();

    String id();
  }

  /// The saved snapshot and displayed bounds can change without a new element or member address.
  record Target(
      String element, Path file, ShapeId address, Shape shape, String snapshot, Shown shown) {}

  record View(Camera camera, Integer cut, boolean designShown) {}

  record Offer(Target target, SelectionObstruction obstruction) implements InlineAction {
    @Override
    public String message() {
      return obstruction.message();
    }

    @Override
    public String label() {
      return obstruction.revealLabel();
    }

    @Override
    public String id() {
      return REVEAL;
    }
  }

  record Request(Target target, SelectionObstruction obstruction, Camera beforeShow, Camera framed)
      implements State {
    SelectionObstruction remaining(SelectionObstruction current) {
      return current == null ? null : current.remainingFrom(obstruction);
    }

    Restore revealed(View before, View after) {
      // Framing belongs to Show in view. The cut and layer belong to the later Reveal.
      return new Restore(
          target,
          new View(beforeShow, before.cut(), before.designShown()),
          new View(framed, after.cut(), after.designShown()));
    }
  }

  record Restore(Target target, View before, View after) implements State, InlineAction {
    @Override
    public String message() {
      return revealedMessage(before, after);
    }

    @Override
    public String label() {
      return "Restore view";
    }

    @Override
    public String id() {
      return RESTORE;
    }

    View restore(View current) {
      // A setting that the builder changed again is now theirs.
      return new View(
          restore(before.camera(), after.camera(), current.camera()),
          restore(before.cut(), after.cut(), current.cut()),
          restore(before.designShown(), after.designShown(), current.designShown()));
    }

    private static <T> T restore(T before, T after, T current) {
      return Objects.equals(after, current) ? before : current;
    }
  }

  void remember(State next) {
    state = next;
  }

  boolean retire(Target current) {
    if (state == null || state.target().equals(current)) return false;
    state = null;
    return true;
  }

  boolean owns(State expected, Target current) {
    return state == expected && expected.target().equals(current);
  }

  boolean take(State expected, Target current) {
    if (!owns(expected, current)) return false;
    // Applying a change can report new visibility synchronously. The old action is spent.
    state = null;
    return true;
  }

  Request request(Target current) {
    return state instanceof Request request && owns(request, current) ? request : null;
  }

  Restore restore(Target current) {
    return state instanceof Restore restore && owns(restore, current) ? restore : null;
  }

  InlineAction inline(Target target, SelectionObstruction hidden, View view) {
    var restore = restore(target);
    if (restore != null && !restore.restore(view).equals(view)) return restore;
    if (hidden == null || !hidden.selection().name().equals(target.element())) return null;
    return new Offer(target, hidden);
  }

  Request framedFor(Offer offer) {
    var request = request(offer.target());
    // A prior Show can supply the camera only if its request covers everything the link names.
    // Newly hidden settings need their own explicit offer.
    var hidden = offer.obstruction();
    return request != null && hidden.equals(request.remaining(hidden)) ? request : null;
  }

  private static String revealedMessage(View before, View after) {
    boolean raised = !Objects.equals(before.cut(), after.cut());
    if (before.designShown() != after.designShown())
      return raised
          ? "Design layer shown and cutaway raised to Y " + after.cut() + "."
          : "Design layer shown.";
    return raised ? "Cutaway raised to Y " + after.cut() + "." : NO_LONGER_HIDDEN;
  }

  static String restoredMessage(View before, View after) {
    boolean cut = !Objects.equals(before.cut(), after.cut());
    if (before.designShown() != after.designShown())
      return cut
          ? "Design layer hidden again and cutaway back at Y " + after.cut() + "."
          : "Design layer hidden again.";
    return cut ? "Cutaway back at Y " + after.cut() + "." : "Previous camera restored.";
  }
}
