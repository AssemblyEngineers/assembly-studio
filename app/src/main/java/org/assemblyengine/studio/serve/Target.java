package org.assemblyengine.studio.serve;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/// The element a tool session or job works on, identified by the file and the position where its
/// block starts.
///
/// @param snapshot the retained snapshot the request is made for, or empty for whichever is
///   retained
public record Target(String path, WorkspaceEdit.Position start, Optional<String> snapshot) {
  /// An element of the retained snapshot.
  public static Target of(String path, WorkspaceEdit.Position start) {
    return new Target(path, start, Optional.empty());
  }

  /// The same element for one snapshot, so a site that changed is refused as `Content modified`.
  public Target at(String snapshot) {
    return new Target(path, start, Optional.of(snapshot));
  }

  Map<String, Object> toJson() {
    var json = new LinkedHashMap<String, Object>();
    json.put("path", path);
    var position = new LinkedHashMap<String, Object>();
    position.put("line", start.line());
    position.put("character", start.character());
    json.put("start", position);
    snapshot.ifPresent(s -> json.put("snapshot", s));
    return json;
  }
}
