package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/// What the engine says of a kit beyond its grids: the blocks of its paints, its legend and where
/// each section stands on its path. The records of [Kit] hold none of these.
///
/// @param paints one for each fill of the kit, in the same order
/// @param legend the letters in file order
/// @param spots one for each section, in the same order
public record KitDetails(List<Paint> paints, List<Letter> legend, List<Spot> spots) {
  /// The legend takes a letter from `a` to `z`, so a kit paints with no more paints than that.
  static final int LETTERS = 26;

  /// A partial height, kept as the engine's exact fraction, and the block as the kit writes it.
  public record Variant(String height, String block) {}

  /// A role with its full block and any partial heights, or a brace with its flat, gentle, diagonal
  /// and steep blocks. Only the full block of a role paints a cell.
  public record Paint(String name, boolean brace, List<String> blocks, List<Variant> variants) {
    public Paint(String name, boolean brace, List<String> blocks) {
      this(name, brace, blocks, List.of());
    }

    public Paint {
      blocks = List.copyOf(blocks);
      variants = List.copyOf(variants);
    }

    /// The paint's one block, or empty for a brace whose block changes with the slope.
    Optional<String> block() {
      return blocks.stream().distinct().count() == 1
          ? Optional.of(blocks.getFirst())
          : Optional.empty();
    }
  }

  public record Letter(String letter, String paint) {}

  /// The cell of a section that lies on the path, counted from 0 at the top left.
  public record Spot(int column, int row) {}

  public KitDetails {
    paints = List.copyOf(paints);
    legend = List.copyOf(legend);
    spots = List.copyOf(spots);
  }

  /// The first letter the legend gives `paint`, which is the one the engine writes for it.
  Optional<String> letter(String paint) {
    return legend.stream()
        .filter(letter -> letter.paint().equals(paint))
        .map(Letter::letter)
        .findFirst();
  }

  /// The paints of `kit`'s cells that the legend has no letter for, in the order their cells are
  /// met, which is the order the engine serves them in.
  List<String> unlettered(Kit kit) {
    var used = new LinkedHashSet<String>();
    for (var section : kit.sections())
      for (var cell : section.cells())
        if (!cell.isEmpty() && letter(cell).isEmpty()) used.add(cell);
    return List.copyOf(used);
  }

  /// How many letters the legend has left to give.
  int free() {
    return LETTERS - legend.size();
  }

  /// The letters of `this`, read from the painted text, that `before` did not have.
  List<Letter> added(KitDetails before) {
    return legend.subList(before.legend().size(), legend.size());
  }

  /// Whether `this` is what painting `painted` over a kit of `before` leaves: the same paints and
  /// spots, the letters it had, and one more for each paint that needed one.
  boolean follows(KitDetails before, Kit painted) {
    int had = before.legend().size();
    if (!paints.equals(before.paints()) || !spots.equals(before.spots())) return false;
    if (legend.size() < had || !legend.subList(0, had).equals(before.legend())) return false;
    var given = new ArrayList<String>();
    for (var letter : added(before)) given.add(letter.paint());
    var needed = before.unlettered(painted);
    return given.size() == needed.size() && Set.copyOf(needed).equals(new HashSet<>(given));
  }
}
