package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.junit.jupiter.api.Test;

class DesignNamesTest {
  @Test
  void assemblyIdsIncludeInstalledLibraryElementsRegardlessOfSourcePath() {
    var elements =
        List.of(
            element("yard.arch", "yard/parts/base.ae"),
            element("other.arch", "other/base.ae"),
            element("yard.beam", ".ae-world/libraries/digest/base.ae"),
            element("yard.catalog.arch", "yard/base.ae"),
            element("catalog.arch", ".ae-world/libraries/digest/base.ae"));
    assertEquals(
        Map.of("yard.arch", "arch", "yard.beam", "beam"), DesignNames.spellings(elements, "yard"));
    assertEquals(Map.of(), DesignNames.spellings(elements, null));
    assertEquals("yard.arch", DesignNames.references(elements).get("yard.arch").name());
  }

  private static Element element(String name, String path) {
    return new Element(name, "piece", "fixture", path, 0, 0, null);
  }
}
