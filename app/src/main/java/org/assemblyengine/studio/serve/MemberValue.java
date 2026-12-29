package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A member's value as encoded for its declared type.
///
/// A `NUMBER` is a [NumberValue] holding the engine's spelling, such as `1/6` or `0.50`, and is
/// never converted to a double: the spelling is what a form shows and what a print request sends
/// back. Studio does not canonicalize it, so it is exactly what the engine said.
public sealed interface MemberValue {
  /// The JSON the protocol carries for this value.
  @Nullable Object toJson();

  /// An `INTEGER`.
  record IntegerValue(long value) implements MemberValue {
    @Override
    public Object toJson() {
      return value;
    }
  }

  /// A `NUMBER`, in the spelling the design wrote: an integer, a decimal or a fraction.
  ///
  /// @param spelling the token to read or print, without converting or canonicalizing it
  record NumberValue(String spelling) implements MemberValue {
    public NumberValue {
      ExactNumber.parse(spelling);
    }

    @Override
    public Object toJson() {
      return spelling;
    }
  }

  /// The characters of a `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `CHOICE` or `SLOT`.
  record TextValue(String text) implements MemberValue {
    @Override
    public Object toJson() {
      return text;
    }
  }

  /// Geometry as written in the design, with exact cell coordinates.
  sealed interface Geometry extends MemberValue permits BoxValue, PositionsValue {}

  /// A `BOX`.
  record BoxValue(Span span) implements Geometry {
    @Override
    public Object toJson() {
      return span.toJson();
    }
  }

  /// `POSITIONS`.
  record PositionsValue(List<Point> points) implements Geometry {
    public PositionsValue {
      points = List.copyOf(points);
    }

    @Override
    public Object toJson() {
      return points.stream().map(Point::toJson).toList();
    }
  }

  /// `INTEGERS`, in the order the design writes them and with any repetition.
  record IntegersValue(List<Long> values) implements MemberValue {
    public IntegersValue {
      values = List.copyOf(values);
    }

    @Override
    public Object toJson() {
      return values;
    }
  }

  /// `PROPERTIES`: block state property names and their values, such as `facing` and `north`.
  ///
  /// The engine writes a value bare, so each one is a word or a whole number, and it reads the
  /// names in sorted order. An entry keeps its order here so a print request sends what the user
  /// typed.
  record PropertiesValue(Map<String, String> entries) implements MemberValue {
    public PropertiesValue {
      entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    @Override
    public Object toJson() {
      return new LinkedHashMap<>(entries);
    }

    /// The entries as a form shows and reads them, such as `facing=north, half=top`.
    public String text() {
      var parts = new ArrayList<String>();
      entries.forEach((name, value) -> parts.add(name + "=" + value));
      return String.join(", ", parts);
    }
  }

  /// The value of an [MemberType#UNSUPPORTED] member, kept as the engine sent it.
  record UnsupportedValue(@Nullable Object json) implements MemberValue {
    @Override
    public @Nullable Object toJson() {
      return json;
    }
  }

  /// `ELEMENTS`, the names of elements.
  record ElementsValue(List<String> names) implements MemberValue {
    public ElementsValue {
      names = List.copyOf(names);
    }

    @Override
    public Object toJson() {
      return names;
    }
  }

  /// `RECORDS`: one row for each record, holding only present fields in declaration order.
  record RecordsValue(List<Map<String, MemberValue>> rows) implements MemberValue {
    public RecordsValue {
      rows =
          rows.stream()
              .<Map<String, MemberValue>>map(
                  row -> Collections.unmodifiableMap(new LinkedHashMap<>(row)))
              .toList();
    }

    @Override
    public Object toJson() {
      var json = new ArrayList<Object>();
      for (var row : rows) {
        var object = new LinkedHashMap<String, Object>();
        row.forEach((field, value) -> object.put(field, value.toJson()));
        json.add(object);
      }
      return json;
    }
  }

  /// Reads the JSON of a value as the member's type gives it.
  ///
  /// @param fields the declared fields, which a `RECORDS` value needs to type its entries
  /// @throws IllegalArgumentException if the JSON is not the form the type gives, such as a JSON
  ///   number for a `NUMBER`
  static MemberValue of(MemberType type, List<Member.Field> fields, @Nullable Object json) {
    return switch (type) {
      case INTEGER -> new IntegerValue(integer(json));
      case NUMBER -> new NumberValue(string(json, type));
      case RESOURCE_ID, ELEMENT, DATA_FILE, CHOICE, SLOT -> new TextValue(string(json, type));
      case BOX -> new BoxValue(Span.of(Objects.requireNonNull(json)));
      case POSITIONS ->
          new PositionsValue(
              items(json).stream().map(item -> Point.of(Objects.requireNonNull(item))).toList());
      case ELEMENTS ->
          new ElementsValue(
              items(json).stream().map(item -> string(item, MemberType.ELEMENT)).toList());
      case RECORDS -> records(fields, json);
      case INTEGERS -> new IntegersValue(items(json).stream().map(MemberValue::integer).toList());
      case PROPERTIES -> properties(json);
      case UNSUPPORTED -> new UnsupportedValue(json);
    };
  }

  private static MemberValue properties(@Nullable Object json) {
    if (!(json instanceof Map<?, ?>))
      throw new IllegalArgumentException("A PROPERTIES is a JSON object of strings");
    var entries = new LinkedHashMap<String, String>();
    Json.object(json)
        .forEach((name, value) -> entries.put(name, string(value, MemberType.PROPERTIES)));
    return new PropertiesValue(entries);
  }

  private static MemberValue records(List<Member.Field> fields, @Nullable Object json) {
    var rows = new ArrayList<Map<String, MemberValue>>();
    for (Object item : items(json)) {
      var object = Json.object(Objects.requireNonNull(item));
      var row = new LinkedHashMap<String, MemberValue>();
      for (var field : fields) {
        if (!object.containsKey(field.name())) {
          if (field.required())
            throw new IllegalArgumentException("A record lacks its field " + field.name());
          continue;
        }
        row.put(field.name(), of(field.type(), List.of(), object.get(field.name())));
      }
      if (object.size() != row.size())
        throw new IllegalArgumentException("A record has a field the member does not declare");
      rows.add(row);
    }
    return new RecordsValue(rows);
  }

  private static List<@Nullable Object> items(@Nullable Object json) {
    return Json.array(Objects.requireNonNull(json));
  }

  private static long integer(@Nullable Object json) {
    if (json instanceof Long n) return n;
    throw new IllegalArgumentException("An INTEGER is a JSON integer");
  }

  private static String string(@Nullable Object json, MemberType type) {
    if (json instanceof String s) return s;
    throw new IllegalArgumentException(
        "A "
            + type
            + " is a string, not "
            + (json == null ? "null" : json.getClass().getSimpleName()));
  }
}
