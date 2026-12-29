package org.assemblyengine.studio.artifacts;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// About the bytes of memory a listed cell keeps, from a measurement of plans of 92,416 cells: some
/// 200 bytes a cell, about 100 for each property and a byte for each character of its block data.
final class ListedSize {
  private ListedSize() {}

  /// A cell, with the names it lists. The cell shares its owner and block contents.
  static long cell(List<String> coOwners, List<String> elements) {
    long bytes = 64;
    for (String name : coOwners) bytes += 56 + name.length();
    for (String name : elements) bytes += 56 + name.length();
    return bytes;
  }

  /// A block content as a record keeps it, in the maps and strings it was parsed to.
  static long parsed(@Nullable Object value) {
    if (value instanceof String text) return 40 + text.length();
    if (!(value instanceof Map<?, ?> map)) return 16;
    long bytes = 150;
    for (var member : map.entrySet())
      bytes += 40 + parsed(member.getKey()) + parsed(member.getValue());
    return bytes;
  }

  /// An owner or a block content that is kept for the first time.
  static long of(Object value) {
    if (value instanceof PlanCells.Owner owner)
      return 64 + owner.element().length() + owner.role().length();
    var content = (PlanCells.Content) value;
    long bytes = 80 + content.block().length();
    if (content.payload() != null) bytes += content.payload().length();
    for (var property : content.properties().entrySet())
      bytes += 96 + property.getKey().length() + property.getValue().length();
    return bytes;
  }
}
