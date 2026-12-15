package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SelectionObstruction;
import org.assemblyengine.studio.view3d.View3dPane.Shown;

/// A Show in view request and its undo are scoped to one workspace and one selection reference.
sealed interface SelectionReveal {
  String NO_LONGER_HIDDEN = "The selection is no longer hidden by those settings.";

  Target target();

  /// The saved snapshot and displayed bounds can change without a new element or member address.
  record Target(
      String element, Path file, ShapeId address, Shape shape, String snapshot, Shown shown) {}

  record View(Camera camera, Integer cut, boolean designShown) {}

  record Request(Target target, SelectionObstruction obstruction, Camera beforeShow, Camera framed)
      implements SelectionReveal {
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

  record Restore(Target target, View before, View after) implements SelectionReveal {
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

  static String revealedMessage(View before, View after) {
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
