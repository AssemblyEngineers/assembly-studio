package org.assemblyengine.studio.workspace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;

/// A complete recorded site, or an explicit refusal before partial data reaches the view.
record SchematicSnapshot(Status status, List<Element> elements, Map<String, List<Run>> cells) {
  enum Status {
    COMPLETE,
    LIMIT_EXCEEDED
  }

  static final int ELEMENT_LIMIT = 2048;
  static final int RUN_LIMIT = 4096;

  static SchematicSnapshot collect(LanguageServer lsp, List<Element> elements) {
    return collect(lsp, elements, ELEMENT_LIMIT, RUN_LIMIT);
  }

  static SchematicSnapshot collect(
      LanguageServer lsp, List<Element> elements, int elementLimit, int runLimit) {
    if (elements.size() > elementLimit) return limited();
    var copy = List.copyOf(elements);
    var cells = new LinkedHashMap<String, List<Run>>();
    long count = 0;
    for (var element : copy) {
      var recorded = lsp.elementCells(element.name());
      if (recorded.isPresent()) {
        var runs = recorded.orElseThrow().runs();
        count += runs.size();
        if (count > runLimit) return limited();
        cells.put(element.name(), List.copyOf(runs));
      }
    }
    return new SchematicSnapshot(Status.COMPLETE, copy, Collections.unmodifiableMap(cells));
  }

  private static SchematicSnapshot limited() {
    return new SchematicSnapshot(Status.LIMIT_EXCEEDED, List.of(), Map.of());
  }
}
