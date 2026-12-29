package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Objects;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCells.Content;

/// Says in words what a plan does to one cell, such as "Smooth stone replaces grass block".
final class PlanChangeText {
  private PlanChangeText() {}

  static String of(Change change) {
    // Only a removed cell has no block after.
    return switch (change.kind()) {
      case ADDED -> sentence(name(Objects.requireNonNull(change.to()))) + " added";
      // A design can clear a cell without knowing of any block there.
      case REMOVED ->
          PlanCellFiles.isAir(change.from())
              ? "Cell cleared"
              : sentence(name(change.from())) + " removed";
      case REPLACED -> replaced(change.from(), Objects.requireNonNull(change.to()));
    };
  }

  /// The two blocks, or for one block that stays, the properties that differ. A cell whose block
  /// and properties both stay changes only its stored contents, such as a chest's.
  private static String replaced(Content from, Content to) {
    if (!from.block().equals(to.block())) return sentence(name(to)) + " replaces " + name(from);
    var names = new TreeSet<>(from.properties().keySet());
    names.addAll(to.properties().keySet());
    var differing = new ArrayList<String>();
    for (var name : names) {
      var was = from.properties().getOrDefault(name, "not set");
      var is = to.properties().getOrDefault(name, "not set");
      if (!was.equals(is)) differing.add(words(name) + " " + words(was) + " to " + words(is));
    }
    var block = sentence(name(to));
    return differing.isEmpty()
        ? block + " with changed contents"
        : block + ", " + String.join(", ", differing);
  }

  private static String name(Content block) {
    return words(block.block().substring(block.block().indexOf(':') + 1));
  }

  private static String words(String id) {
    return id.replace('_', ' ');
  }

  private static String sentence(String words) {
    return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }
}
