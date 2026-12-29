package org.assemblyengine.studio.serve;

import java.util.LinkedHashMap;
import java.util.Map;

/// A box by its two corners, each inclusive, as a `BOX` value and a scene region give it.
public record Span(Point min, Point max) {
  static Span of(Object json) {
    return new Span(Point.of(Wire.value(json, "min")), Point.of(Wire.value(json, "max")));
  }

  /// The JSON object the protocol sends.
  public Map<String, Object> toJson() {
    var json = new LinkedHashMap<String, Object>();
    json.put("min", min.toJson());
    json.put("max", max.toJson());
    return json;
  }
}
