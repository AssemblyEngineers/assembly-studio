package org.assemblyengine.studio.serve;

import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// A box by its two corners, each inclusive, as a `BOX` value and a scene region give it.
public record Span(Point min, Point max) {
  static Span of(Object json) {
    var box = Json.object(json);
    return new Span(Point.of(box.get("min")), Point.of(box.get("max")));
  }

  /// The JSON object the protocol sends.
  public Map<String, Object> toJson() {
    var json = new LinkedHashMap<String, Object>();
    json.put("min", min.toJson());
    json.put("max", max.toJson());
    return json;
  }
}
