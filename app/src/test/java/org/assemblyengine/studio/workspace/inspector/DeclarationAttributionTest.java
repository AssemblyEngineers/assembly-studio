package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.AbstractList;
import java.util.List;
import java.util.stream.IntStream;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.junit.jupiter.api.Test;

class DeclarationAttributionTest {
  private static final String FILE = "edges.ae";
  private static final Element EAST = declaration("east", FILE, 2, 4, 30);
  private static final Element WEST = declaration("west", FILE, 2, 31, 56);
  private static final int FILE_COUNT = 128;
  private static final int DECLARATIONS_PER_FILE = 8;

  @Test
  void exactRangeOutranksTheNameAndSharedDeclarationLine() {
    var elements = List.of(EAST, WEST);
    var diagnostic = finding(2, 31, 56, "east", true);
    var attribution = new DeclarationAttribution(elements);
    assertEquals(WEST, DeclarationAttribution.declarationFor(elements, diagnostic));
    assertTrue(attribution.attributesTo(WEST, diagnostic));
    assertFalse(attribution.attributesTo(EAST, diagnostic));
    assertNull(attribution.declarationFor(finding(2, 29, 32, null, true)));
  }

  @Test
  void anAmbiguousRangeDoesNotFallBackToAUniqueAnchor() {
    var overlap = declaration("north", FILE, 2, 6, 30);
    var attribution = new DeclarationAttribution(List.of(EAST, overlap));
    var diagnostic = finding(2, 7, 12, "east", true);
    assertNull(attribution.declarationFor(diagnostic));
    assertFalse(attribution.attributesTo(EAST, diagnostic));
  }

  @Test
  void positionedAnchorNeedsANameMatchOrAnUnambiguousDeclarationLine() {
    var north = declaration("north", FILE, 3, 4, 30);
    var attribution = new DeclarationAttribution(List.of(EAST, WEST, north));
    assertEquals(WEST, attribution.declarationFor(finding(2, 0, 0, "west", true)));
    assertNull(attribution.declarationFor(finding(2, 0, 0, null, true)));
    assertEquals(north, attribution.declarationFor(finding(3, 0, 0, null, true)));
    assertNull(attribution.declarationFor(finding(2, 0, 0, "north", true)));
    assertNull(attribution.declarationFor(finding(4, 0, 0, "north", true)));
  }

  @Test
  void positionlessFindingUsesAUniqueNameInItsFile() {
    var other = declaration("east", "other.ae", 2, 4, 30);
    var repeated = declaration("east", FILE, 4, 4, 30);
    var nameOnly = finding(0, 0, 0, "east", false);
    assertEquals(EAST, DeclarationAttribution.declarationFor(List.of(other, EAST, WEST), nameOnly));
    assertNull(DeclarationAttribution.declarationFor(List.of(other, WEST), nameOnly));
    assertNull(DeclarationAttribution.declarationFor(List.of(EAST, repeated), nameOnly));
    assertNull(DeclarationAttribution.declarationFor(List.of(EAST), finding(0, 0, 0, null, false)));
    assertNull(
        DeclarationAttribution.declarationFor(List.of(other), finding(2, 7, 12, "east", true)));
  }

  @Test
  void repeatedNamesOnOneLineRequireAnExactRange() {
    var repeated = declaration("east", FILE, 2, 31, 56);
    var attribution = new DeclarationAttribution(List.of(EAST, repeated));
    assertEquals(repeated, attribution.declarationFor(finding(2, 35, 39, "east", true)));
    assertNull(attribution.declarationFor(finding(2, 0, 0, "east", true)));
  }

  @Test
  void multilineEditsCanEndAtTheDeclarationBoundaryButCannotStartThere() {
    var element = new Element("east", "cells", "kernel", FILE, 2, 4, null, 4, 10);
    var start = new Position(2, 4);
    var end = new Position(4, 10);
    assertTrue(DeclarationAttribution.containsRange(element, new Range(start, end)));
    assertFalse(DeclarationAttribution.containsRange(element, new Range(end, end)));
    assertFalse(
        DeclarationAttribution.containsRange(element, new Range(start, new Position(4, 11))));
    assertFalse(DeclarationAttribution.containsRange(element, new Range(new Position(2, 3), end)));
  }

  @Test
  void selectedDeclarationRequiresAUniqueNameInTheGivenScope() {
    var other = declaration("east", "nested/other.ae", 2, 4, 30);
    var attribution = new DeclarationAttribution(List.of(EAST, WEST, other));
    assertEquals(WEST, attribution.selectedDeclaration("west", null));
    assertNull(attribution.selectedDeclaration("east", null));
    assertNull(attribution.selectedDeclaration("west", Path.of("nested", "other.ae")));
    assertEquals(other, attribution.selectedDeclaration("east", Path.of("nested", "other.ae")));
    var repeated = declaration("east", FILE, 4, 4, 30);
    assertNull(
        DeclarationAttribution.selectedDeclaration(List.of(EAST, repeated), "east", Path.of(FILE)));
  }

  @Test
  void aBatchOf1024OutcomesReadsTheSiteDeclarationsOnce() {
    var declarations = siteDeclarations();
    var site = new CountedDeclarations(declarations);
    var attribution = new DeclarationAttribution(site);
    for (var declaration : declarations)
      assertEquals(declaration, attribution.declarationFor(outcome(declaration)));
    assertEquals(1024, site.reads);
  }

  @Test
  void unrelatedOutcomesDoNotNeedTheFileLookup() {
    var declarations = siteDeclarations();
    var site = new CountedDeclarations(declarations);
    var attribution = new DeclarationAttribution(site);
    var selected = declarations.getLast();
    for (var declaration : declarations.subList(0, declarations.size() - 1))
      assertFalse(attribution.attributesTo(selected, outcome(declaration)));
    assertEquals(0, site.reads);
    assertTrue(attribution.attributesTo(selected, outcome(selected)));
    assertEquals(1024, site.reads);
  }

  private static List<Element> siteDeclarations() {
    return IntStream.range(0, FILE_COUNT * DECLARATIONS_PER_FILE)
        .mapToObj(i ->
            declaration(
                "element_" + i,
                "file_" + i / DECLARATIONS_PER_FILE + ".ae",
                i % DECLARATIONS_PER_FILE,
                4,
                30))
        .toList();
  }

  private static Diagnostic outcome(Element declaration) {
    return new Diagnostic(
        declaration.path(),
        declaration.first(),
        declaration.firstCharacter(),
        declaration.endCharacter(),
        2,
        "AE5007",
        null,
        "nothing_written",
        "The cells are already in place.");
  }

  private static final class CountedDeclarations extends AbstractList<Element> {
    private final List<Element> declarations;
    private int reads;

    CountedDeclarations(List<Element> declarations) {
      this.declarations = declarations;
    }

    @Override
    public Element get(int index) {
      reads++;
      return declarations.get(index);
    }

    @Override
    public int size() {
      return declarations.size();
    }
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
