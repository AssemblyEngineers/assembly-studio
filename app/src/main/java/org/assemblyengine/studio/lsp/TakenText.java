package org.assemblyengine.studio.lsp;

import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;

/// The sentence that tells an author an element lost cells to later elements in its file.
///
/// The inspector shows it and the editor's gutter mark carries it, so both say the same thing.
public final class TakenText {
  private TakenText() {}

  /// The sentence for `element`, or an empty string when it lost no cells.
  public static String sentence(Element element) {
    var taken = element.taken();
    if (taken.isEmpty()) return "";
    long total = element.takenCells();
    if (taken.size() == 1) {
      return "Lost "
          + cells(total)
          + " to "
          + taken.getFirst().by()
          + ", a later element in this file.";
    }
    return "Lost " + cells(total) + " to later elements in this file: " + takers(taken) + ".";
  }

  private static String takers(List<Taken> taken) {
    var parts = taken.stream().map(t -> t.by() + " (" + cells(t.cells()) + ")").toList();
    if (parts.size() == 2) return parts.get(0) + " and " + parts.get(1);
    return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
  }

  private static String cells(long count) {
    return count + (count == 1 ? " cell" : " cells");
  }
}
