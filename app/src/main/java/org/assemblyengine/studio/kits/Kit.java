package org.assemblyengine.studio.kits;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/// The grids of a kit, as Studio shows and paints them. The engine reads them out of the kit's text
/// and writes a painted grid back into it.
///
/// @param fills the paints in palette order, with unique ids
/// @param sections the grids in editor order, using only those paints or empty cells
public record Kit(List<Fill> fills, List<Section> sections) {
  public Kit {
    fills = List.copyOf(fills);
    sections = List.copyOf(sections);
    var ids = new HashSet<String>();
    for (var fill : fills)
      if (!ids.add(fill.id())) throw new IllegalArgumentException("Two fills share " + fill.id());
    for (var section : sections)
      for (var cell : section.cells())
        if (!cell.isEmpty() && !ids.contains(cell))
          throw new IllegalArgumentException(
              "The section " + section.name() + " uses " + cell + ", which is no fill.");
  }

  /// One paint of the palette.
  ///
  /// @param id what a cell painted with it holds. The empty string is an empty cell, never a paint
  /// @param label the name in the palette
  /// @param colorToken the theme color its cells are drawn in
  public record Fill(String id, String label, String colorToken) {
    public Fill {
      Objects.requireNonNull(id);
      Objects.requireNonNull(colorToken);
      if (id.isEmpty()) throw new IllegalArgumentException("The empty fill is Studio's.");
      if (label == null || label.isBlank())
        throw new IllegalArgumentException("A fill needs a label.");
    }
  }

  /// The grid of one cross-section.
  ///
  /// @param name the name shown in the editor
  /// @param bay the cells along the line that one repeat takes in the 3D preview
  /// @param cells the paint ids row by row from the top left, with the empty string for an empty
  ///   cell
  public record Section(String name, int width, int height, int bay, List<String> cells) {
    public Section {
      if (name == null || name.isBlank())
        throw new IllegalArgumentException("A section needs a name.");
      if (width < 1 || height < 1 || bay < 1)
        throw new IllegalArgumentException("The section " + name + " needs a size of at least 1.");
      cells = List.copyOf(cells);
      if (cells.size() != width * height)
        throw new IllegalArgumentException(
            "The section " + name + " needs " + width * height + " cells.");
    }

    /// The paint id of the cell at a column from the left and a row from the top, counted from 0.
    public String cell(int column, int row) {
      return cells.get(row * width + column);
    }
  }
}
