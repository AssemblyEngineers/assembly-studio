package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.junit.jupiter.api.Test;

class DesignMessagesTest {
  private static final String FILE = "edges.ae";
  private static final Element EAST = declaration("east", FILE, 2, 4, 30);
  private static final Element WEST = declaration("west", FILE, 2, 31, 56);

  @Test
  void exactRangeOutranksTheNameAndSharedDeclarationLine() {
    var elements = List.of(EAST, WEST);
    assertEquals(WEST, DesignMessages.declarationFor(elements, finding(2, 31, 56, "east", true)));
    assertNull(DesignMessages.declarationFor(elements, finding(2, 29, 32, null, true)));
  }

  @Test
  void positionedAnchorNeedsANameMatchOrAnUnambiguousDeclarationLine() {
    var elements = List.of(EAST, WEST, declaration("north", FILE, 3, 4, 30));
    assertEquals(WEST, DesignMessages.declarationFor(elements, finding(2, 0, 0, "west", true)));
    assertNull(DesignMessages.declarationFor(elements, finding(2, 0, 0, null, true)));
    assertEquals(EAST, DesignMessages.declarationFor(List.of(EAST), finding(2, 0, 0, null, true)));
    assertNull(DesignMessages.declarationFor(elements, finding(2, 0, 0, "north", true)));
    assertNull(DesignMessages.declarationFor(elements, finding(4, 0, 0, "north", true)));
  }

  @Test
  void positionlessFindingUsesAUniqueNameInItsFile() {
    var other = declaration("east", "other.ae", 2, 4, 30);
    var repeated = declaration("east", FILE, 4, 4, 30);
    var nameOnly = finding(0, 0, 0, "east", false);
    assertEquals(EAST, DesignMessages.declarationFor(List.of(other, EAST, WEST), nameOnly));
    assertNull(DesignMessages.declarationFor(List.of(other, WEST), nameOnly));
    assertNull(DesignMessages.declarationFor(List.of(EAST, repeated), nameOnly));
    assertNull(DesignMessages.declarationFor(List.of(EAST), finding(0, 0, 0, null, false)));
  }

  @Test
  void repeatedNamesOnOneLineRequireAnExactRange() {
    var repeated = declaration("east", FILE, 2, 31, 56);
    var elements = List.of(EAST, repeated);
    assertEquals(
        repeated, DesignMessages.declarationFor(elements, finding(2, 35, 39, "east", true)));
    assertNull(DesignMessages.declarationFor(elements, finding(2, 0, 0, "east", true)));
  }

  private static Element declaration(String name, String file, int line, int start, int end) {
    return new Element(name, "cells", "kernel", file, line, line, null, start, end);
  }

  private static Diagnostic finding(int line, int start, int end, String name, boolean positioned) {
    return new Diagnostic(
        FILE,
        line,
        start,
        end,
        1,
        "AE5001",
        null,
        "unlisted_block",
        "Unlisted block",
        null,
        "",
        "",
        name,
        positioned);
  }
}
