package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Contributions;

/// The changes a builder makes to a kit other than painting, each for [KitDocument#change], and the
/// text of a new kit. Each says what the engine must then read, so that an edit placed wrongly is
/// refused and the text stays as it was.
public final class KitChanges {
  /// The name of a kit, a section or a role, as the language spells one.
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*+");

  /// A block as a kit writes one, such as `minecraft:lantern[hanging=false]`.
  private static final Pattern BLOCK =
      Pattern.compile(
          "[a-z0-9_.-]++:[a-z0-9_./-]++"
              + "(?:\\[[a-z0-9_]++=[a-z0-9_]++(?:,[a-z0-9_]++=[a-z0-9_]++)*+])?+");

  private KitChanges() {}

  public static boolean isName(String text) {
    return NAME.matcher(text).matches();
  }

  public static boolean isBlock(String text) {
    return BLOCK.matcher(text).matches();
  }

  /// The text of a kit with nothing in it.
  public static String emptyKit(String name) {
    return KitSource.empty(name);
  }

  /// A kit's text with its kit entry renamed, or empty when it has none.
  public static Optional<String> copiedKit(String text, String name) {
    return KitSource.named(text, name);
  }

  /// A section of empty cells, after the others.
  ///
  /// @param at the cell on the path, counted from 0 at the top left
  public static Function<KitDocument.InText, KitDocument.Rewrite> newSection(
      String name, int width, int height, KitDetails.Spot at, int bay) {
    return before -> {
      if (index(before, name) >= 0) return taken(name);
      var empty = Collections.nCopies(width * height, "");
      var added = new Contributions.Section(name, width, height, bay, empty);
      return rewrite(
          before,
          KitSource.newSection(before.text(), name, width, height, at.column(), at.row(), bay),
          new KitDocument.Subject("section", null, name),
          (sections, spots) -> {
            sections.add(added);
            spots.add(at);
          });
    };
  }

  /// A copy of the section `source`, `width` by `height`, after it. Each cell keeps its place from
  /// the cell on the path: added columns go half to each side, the odd one to the right, and added
  /// rows to the bottom, all empty. A smaller size drops cells from the same sides.
  public static Function<KitDocument.InText, KitDocument.Rewrite> duplicateSection(
      String source, String name, int width, int height) {
    return before -> {
      int from = index(before, source);
      if (from < 0) return missing(source);
      if (index(before, name) >= 0) return taken(name);
      var section = before.grids().kit().sections().get(from);
      var at = before.grids().details().spots().get(from);
      var moved = moved(section, at, width, height);
      if (moved.isEmpty()) return KitDocument.Rewrite.refused(cutOff(source, at));
      int left = left(section.width(), width);
      return rewrite(
          before,
          KitSource.duplicate(before.text(), source, name, width, height, left),
          new KitDocument.Subject("section", null, name),
          (sections, spots) -> {
            sections.add(from + 1, resized(section, name, width, height));
            spots.add(from + 1, moved.get());
          });
    };
  }

  /// Where the cell on the path stands in a copy of `section` of another size, or empty when that
  /// size cuts it off.
  public static Optional<KitDetails.Spot> moved(
      Contributions.Section section, KitDetails.Spot at, int width, int height) {
    int column = at.column() + left(section.width(), width);
    return column >= 0 && column < width && at.row() < height
        ? Optional.of(new KitDetails.Spot(column, at.row()))
        : Optional.empty();
  }

  /// Why a copy of `section` can't be a size that cuts off the cell on its path.
  ///
  /// @param at that cell, counted from 0 at the top left
  public static String cutOff(String section, KitDetails.Spot at) {
    return "This size cuts off the cell the path runs through, in column "
        + (at.column() + 1)
        + ", row "
        + (at.row() + 1)
        + " of "
        + section
        + ".";
  }

  /// The painted cells of `section` that a copy of this size leaves out.
  public static long lost(Contributions.Section section, int width, int height) {
    return painted(section) - painted(resized(section, section.name(), width, height));
  }

  public static Function<KitDocument.InText, KitDocument.Rewrite> renameSection(
      String section, String name) {
    return before -> {
      int at = index(before, section);
      if (at < 0) return missing(section);
      if (index(before, name) >= 0) return taken(name);
      return rewrite(
          before,
          KitSource.rename(before.text(), section, name),
          new KitDocument.Subject("section", section, name),
          (sections, spots) -> sections.set(at, renamed(sections.get(at), name)));
    };
  }

  public static Function<KitDocument.InText, KitDocument.Rewrite> deleteSection(String section) {
    return before -> {
      int at = index(before, section);
      if (at < 0) return missing(section);
      return rewrite(
          before,
          KitSource.delete(before.text(), section),
          new KitDocument.Subject("section", section, null),
          (sections, spots) -> {
            sections.remove(at);
            spots.remove(at);
          });
    };
  }

  /// A role after the others, with `block` as a kit writes it.
  public static Function<KitDocument.InText, KitDocument.Rewrite> addRole(
      String name, String block) {
    return before -> {
      var details = before.grids().details();
      if (details.paints().stream().anyMatch(paint -> paint.name().equals(name)))
        return KitDocument.Rewrite.refused(
            "The kit already has a role or a brace called " + name + ".");
      var edits = KitSource.addRole(before.text(), name, block);
      var kit = KitSource.kitName(before.text());
      if (edits.isEmpty() || kit.isEmpty()) return unplaced();
      int roles = (int) details.paints().stream().filter(paint -> !paint.brace()).count();
      var sections = before.grids().kit().sections();
      return KitDocument.Rewrite.of(
          edits.get(),
          after -> {
            var paints = new ArrayList<>(after.details().paints());
            if (paints.size() != details.paints().size() + 1) return false;
            var added = paints.remove(roles);
            return paints.equals(details.paints())
                && added.name().equals(name)
                && !added.brace()
                && EngineKits.Block.written(added.blocks().getFirst())
                    .equals(EngineKits.Block.written(block))
                && after.kit().sections().equals(sections)
                && after.details().legend().equals(details.legend())
                && after.details().spots().equals(details.spots());
          },
          new KitDocument.Subject("kit", kit.get(), kit.get()));
    };
  }

  private interface Sections {
    void change(List<Contributions.Section> sections, List<KitDetails.Spot> spots);
  }

  /// A change to the sections alone, whose paints and legend stay.
  private static KitDocument.Rewrite rewrite(
      KitDocument.InText before,
      Optional<List<KitPainting.Edit>> edits,
      KitDocument.Subject subject,
      Sections change) {
    if (edits.isEmpty()) return unplaced();
    var details = before.grids().details();
    var sections = new ArrayList<>(before.grids().kit().sections());
    var spots = new ArrayList<>(details.spots());
    change.change(sections, spots);
    return KitDocument.Rewrite.of(
        edits.get(),
        after ->
            after.kit().sections().equals(sections)
                && after.details().spots().equals(spots)
                && after.details().paints().equals(details.paints())
                && after.details().legend().equals(details.legend()),
        subject);
  }

  private static int index(KitDocument.InText before, String section) {
    var sections = before.grids().kit().sections();
    for (int at = 0; at < sections.size(); at++)
      if (sections.get(at).name().equals(section)) return at;
    return -1;
  }

  /// The columns a copy gains before the first one, or loses there when negative.
  static int left(int from, int to) {
    return (to - from) / 2;
  }

  private static Contributions.Section resized(
      Contributions.Section section, String name, int width, int height) {
    int left = left(section.width(), width);
    var cells = new ArrayList<String>(width * height);
    for (int row = 0; row < height; row++)
      for (int column = 0; column < width; column++) {
        int from = column - left;
        boolean had = from >= 0 && from < section.width() && row < section.height();
        cells.add(had ? section.cell(from, row) : "");
      }
    return new Contributions.Section(name, width, height, section.bay(), cells);
  }

  private static long painted(Contributions.Section section) {
    return section.cells().stream().filter(cell -> !cell.isEmpty()).count();
  }

  private static Contributions.Section renamed(Contributions.Section section, String name) {
    return new Contributions.Section(
        name, section.width(), section.height(), section.bay(), section.cells());
  }

  private static KitDocument.Rewrite taken(String name) {
    return KitDocument.Rewrite.refused("The kit already has a section called " + name + ".");
  }

  private static KitDocument.Rewrite missing(String name) {
    return KitDocument.Rewrite.refused("The kit no longer has a section called " + name + ".");
  }

  private static KitDocument.Rewrite unplaced() {
    return KitDocument.Rewrite.refused("Studio couldn’t place this in the kit’s text.");
  }
}
