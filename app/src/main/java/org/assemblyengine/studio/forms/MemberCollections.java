package org.assemblyengine.studio.forms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.jspecify.annotations.Nullable;

/// Immutable edits to collection values. Existing rows and their field order are preserved.
final class MemberCollections {
  private MemberCollections() {}

  static MemberValue.RecordsValue setField(
      MemberValue.RecordsValue records, int index, String field, @Nullable MemberValue value) {
    var rows = new ArrayList<>(records.rows());
    var row = new LinkedHashMap<>(rows.get(index));
    if (value == null) row.remove(field);
    else row.put(field, value);
    rows.set(index, row);
    return new MemberValue.RecordsValue(rows);
  }

  static MemberValue editRow(
      @Nullable MemberValue value,
      int index,
      boolean add,
      Map<String, MemberValue> defaults,
      List<String> elements) {
    // Only a written list offers to add or remove a row.
    return switch (Objects.requireNonNull(value)) {
      case MemberValue.RecordsValue records -> {
        var rows = new ArrayList<>(records.rows());
        if (add) rows.add(defaults);
        else rows.remove(index);
        yield new MemberValue.RecordsValue(rows);
      }
      case MemberValue.ElementsValue references -> {
        var names = new ArrayList<>(references.names());
        if (add) names.add(elements.isEmpty() ? "" : elements.getFirst());
        else names.remove(index);
        yield new MemberValue.ElementsValue(names);
      }
      case MemberValue.PositionsValue positions -> {
        var points = new ArrayList<>(positions.points());
        if (add) points.add(new Point(0, 0, 0));
        else points.remove(index);
        yield new MemberValue.PositionsValue(points);
      }
      default -> throw new IllegalStateException("Not a list");
    };
  }

  static MemberValue.PositionsValue setCoordinate(
      List<Point> points, int index, int axis, long value) {
    var point = points.get(index);
    var next = new ArrayList<>(points);
    next.set(
        index,
        new Point(
            axis == 0 ? value : point.x(),
            axis == 1 ? value : point.y(),
            axis == 2 ? value : point.z()));
    return new MemberValue.PositionsValue(next);
  }

  static boolean isList(@Nullable MemberValue value) {
    return value instanceof MemberValue.RecordsValue
        || value instanceof MemberValue.ElementsValue
        || value instanceof MemberValue.PositionsValue;
  }

  /// Whether a row's required field still waits for the person.
  static boolean empty(@Nullable MemberValue value) {
    return !complete(value)
        || value instanceof MemberValue.PropertiesValue properties
            && properties.entries().isEmpty();
  }

  static boolean complete(@Nullable MemberValue value) {
    return switch (value) {
      case null -> false;
      case MemberValue.TextValue text -> !text.text().isBlank();
      case MemberValue.ElementsValue refs -> refs.names().stream().noneMatch(String::isBlank);
      case MemberValue.RecordsValue records ->
          records.rows().stream()
              .allMatch(row -> row.values().stream().allMatch(MemberCollections::complete));
      default -> true;
    };
  }
}
