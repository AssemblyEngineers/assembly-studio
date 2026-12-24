package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class TokenLintTest {
  private static List<String> inspect(String... lines) throws IOException {
    return TokenLint.inspect("Marks.java", String.join("\n", lines));
  }

  @Test
  void checksTheTokensOfLabelsOutlinesAndStyledLines() throws Exception {
    assertEquals(
        List.of(
            "Marks.java:4: unknown color token: ink",
            "Marks.java:4: unknown type token: ui-huge",
            "Marks.java:5: unknown color token: edge",
            "Marks.java:5: unknown pixel token: stroke-huge",
            "Marks.java:6: unknown color token: dash",
            "Marks.java:6: unknown pixel token: stroke-thin"),
        inspect(
            "import org.assemblyengine.studio.api.Viewport;",
            "class Marks {",
            "  void draw() {",
            "    new Viewport.Label(at, \"Clear\", \"ink\", \"ui-huge\");",
            "    new Viewport.Outline(low, high, \"edge\", \"stroke-huge\", style);",
            "    new Viewport.Line(from, to, \"dash\", \"stroke-thin\", style);",
            "    new Viewport.Label(at, \"Clear\", \"cad-dimension\", \"ui-caption\");",
            "    new Viewport.Outline(low, high, \"cad-protection\", \"stroke-selection\", style);",
            "  }",
            "}"));
  }

  @Test
  void findsTheRecordsHoweverTheyAreImported() throws Exception {
    var problem = List.of("Marks.java:2: unknown color token: ink");
    var call = "class Marks { Object mark = new %s(at, \"A\", \"ink\", \"ui-caption\"); }";
    var api = "org.assemblyengine.studio.api.";
    assertEquals(problem, inspect("", call.formatted(api + "Viewport.Label")));
    assertEquals(problem, inspect("import " + api + "*;", call.formatted("Viewport.Label")));
    assertEquals(problem, inspect("import " + api + "Viewport.Label;", call.formatted("Label")));
    assertEquals(problem, inspect("import " + api + "Viewport.*;", call.formatted("Label")));
    // Another library's record of the same name is not Studio's.
    assertEquals(List.of(), inspect("import java.awt.*;", call.formatted("Label")));
    assertEquals(List.of(), inspect("import other.Viewport;", call.formatted("Viewport.Label")));
  }

  @Test
  void checksBandColorsAndLeavesThePaletteAlone() throws Exception {
    var band = "  Object %s = new Band(\"Ground\", upper, lower, \"%s\");";
    var head =
        List.of(
            "import org.assemblyengine.studio.api.ProfileSource;",
            "class Marks implements ProfileSource {",
            band.formatted("wrong", "soil"),
            band.formatted("palette", ""),
            band.formatted("right", "cad-plan-adopt"),
            "}");
    assertEquals(
        List.of("Marks.java:3: unknown color token: soil"),
        TokenLint.inspect("Marks.java", String.join("\n", head)));
    var qualified =
        "class Marks { Object band = new ProfileSource.Band(\"G\", up, low, \"soil\"); }";
    assertEquals(
        List.of("Marks.java:2: unknown color token: soil"),
        inspect("import org.assemblyengine.studio.api.ProfileSource;", qualified));
    // A module's own type of that name hides the inherited one.
    assertEquals(
        List.of(),
        inspect(
            "import org.assemblyengine.studio.api.ProfileSource;",
            "class Marks implements ProfileSource {",
            "  record Band(String name, Object a, Object b, String owner) {}",
            "  Object band = new Band(\"Ground\", null, null, \"soil\");",
            "}"));
    assertEquals(
        List.of(), inspect("class Marks { Object band = new Band(\"G\", a, b, \"soil\"); }"));
  }

  @Test
  void leavesTheEarlierRecordsAndComputedTokensAlone() throws Exception {
    assertEquals(
        List.of(),
        inspect(
            "import org.assemblyengine.studio.api.Viewport;",
            "class Marks {",
            "  void draw(String token) {",
            "    new Viewport.Line(from, to, \"ink\", \"stroke-huge\");",
            "    new Viewport.Shape(vertices, \"ink\");",
            "    new Viewport.LegendEntry(\"Ink\", \"ink\");",
            "    new Viewport.Label(at, \"A\", token, \"ui-\" + token);",
            "  }",
            "}"));
  }

  @Test
  void whatAUnitDeclaresOrImportsByNameComesBeforeAWildcard() throws Exception {
    var api = "import org.assemblyengine.studio.api.";
    var label = "Object label = new Label(at, \"A\", \"ink\", \"ui-caption\");";
    var own = "record Label(Object a, String b, String c, String d) {}";
    assertEquals(List.of(), inspect(api + "Viewport.*;", "class Marks {", own, label, "}"));
    assertEquals(
        List.of(),
        inspect(api + "Viewport.*;", "import other.Label;", "class Marks {", label, "}"));
    assertEquals(
        List.of(),
        inspect(
            api + "Viewport.*;",
            "class Marks {",
            "  record Line(Object a, Object b, String c, String d, Object e) {}",
            "  Object line = new Line(from, to, \"ink\", \"stroke-huge\", style);",
            "}"));
    var band = "Object band = new Band(\"G\", up, low, \"soil\");";
    var ownBand = "record Band(String a, Object b, Object c, String d) {}";
    assertEquals(List.of(), inspect(api + "ProfileSource.*;", "class Marks {", ownBand, band, "}"));
    assertEquals(
        List.of(),
        inspect(
            api + "*;",
            "class Marks {",
            "  static class Viewport {",
            "    record Label(Object a, String b, String c, String d) {}",
            "  }",
            "  Object label = new Viewport.Label(at, \"A\", \"ink\", \"ui-caption\");",
            "}"));
    assertEquals(
        List.of(),
        inspect(
            api + "ProfileSource;",
            "import other.Band;",
            "class Source implements ProfileSource {}",
            "class Marks {",
            band,
            "}"));
  }

  @Test
  void readsTheBandsOfAnAnonymousSource() throws Exception {
    assertEquals(
        List.of("Marks.java:4: unknown color token: soil"),
        inspect(
            "import org.assemblyengine.studio.api.ProfileSource;",
            "class Marks {",
            "  Object source = new ProfileSource() {",
            "    Object band = new Band(\"Ground\", upper, lower, \"soil\");",
            "  };",
            "  Object outside = new Band(\"Ground\", upper, lower, \"sand\");",
            "}"));
  }
}
