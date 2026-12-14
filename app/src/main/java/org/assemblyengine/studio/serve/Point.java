package org.assemblyengine.studio.serve;

import java.util.List;
import org.assemblyengine.studio.json.Json;

/// Three integers: a cell of the site, or a position of a tool handle in thousandths of a block.
/// The unit belongs to the message that carries it.
public record Point(long x, long y, long z) {
  static Point of(Object json) {
    var list = Json.array(json);
    return new Point((Long) list.get(0), (Long) list.get(1), (Long) list.get(2));
  }

  /// The JSON array the protocol sends.
  public List<Object> toJson() {
    return List.of(x, y, z);
  }
}
