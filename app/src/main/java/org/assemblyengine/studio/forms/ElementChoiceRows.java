package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// The rows of one single element setting in the form's current tree. A module's pictures can turn
/// them from a list into tiles and back, so they are built on their own and can be replaced while
/// every other control keeps its focus, its place and what was typed in it.
final class ElementChoiceRows {
  private final Member member;
  private final ShapeId address;
  private final Consumer<Consumer<JComponent>> build;
  private List<JComponent> rows = List.of();

  /// @param build makes the setting's rows from its current value, handing each to its argument
  ElementChoiceRows(Member member, ShapeId address, Consumer<Consumer<JComponent>> build) {
    this.member = member;
    this.address = address;
    this.build = build;
  }

  Member member() {
    return member;
  }

  ShapeId address() {
    return address;
  }

  void build(Consumer<JComponent> add) {
    var built = new ArrayList<JComponent>();
    build.accept(row -> {
      built.add(row);
      add.accept(row);
    });
    rows = built;
  }

  /// Builds the rows again just ahead of the old ones and returns the old ones. The caller takes
  /// them out once focus has moved off them.
  ///
  /// @param place readies each new row for the place it takes
  List<JComponent> rebuild(Consumer<JComponent> place) {
    var old = rows;
    var parent = parent();
    int[] at = {parent.getComponentZOrder(old.getFirst())};
    build(row -> {
      place.accept(row);
      parent.add(row, at[0]++);
    });
    return old;
  }

  Container parent() {
    return rows.getFirst().getParent();
  }

  /// The list or the tiles.
  @Nullable JComponent control() {
    return (JComponent)
        find(rows, part -> part instanceof PicturePicker || part instanceof ReferenceList);
  }

  /// The control called `name` in these rows, or null.
  @Nullable JComponent named(String name) {
    return (JComponent) find(rows, part -> name.equals(part.getName()));
  }

  boolean holds(@Nullable Component component) {
    return component != null
        && rows.stream().anyMatch(row -> SwingUtilities.isDescendingFrom(component, row));
  }

  int height() {
    return rows.stream().mapToInt(Component::getHeight).sum();
  }

  private static @Nullable Component find(
      List<? extends Component> parts, java.util.function.Predicate<Component> wanted) {
    for (var part : parts) {
      if (wanted.test(part)) return part;
      if (part instanceof Container container) {
        var found = find(List.of(container.getComponents()), wanted);
        if (found != null) return found;
      }
    }
    return null;
  }
}
