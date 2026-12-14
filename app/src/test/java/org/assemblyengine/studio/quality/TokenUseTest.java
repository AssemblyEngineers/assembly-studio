package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.testkit.TokenLint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TokenUseTest {
  @Test
  void productionUsesValidTokenNamesAndNoLiteralColorsOrFontSizes() throws Exception {
    // Studio's own sources. The copied docking library class beside them keeps the library's code.
    var violations = new ArrayList<String>();
    for (var root : StudioSources.roots()) {
      for (var file : sources(root.resolve("org/assemblyengine"))) {
        violations.addAll(inspect(file.toString(), Files.readString(file)));
      }
    }
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }

  @Test
  void rejectsMissingAndEmptySourceRoots(@TempDir Path dir) throws Exception {
    assertThrows(AssertionError.class, () -> sources(dir.resolve("missing")));
    assertThrows(AssertionError.class, () -> sources(dir));
    Path nested = Files.createDirectories(dir.resolve("new/package"));
    Path source = Files.writeString(nested.resolve("Example.java"), "class Example {}");
    assertEquals(List.of(source), sources(dir));
  }

  private static List<Path> sources(Path root) throws Exception {
    return TokenLint.sources(root);
  }

  @Test
  void detectsViolationsAndAcceptsTokenAndComputedColors() throws Exception {
    var invalid =
        """
        import java.awt.Color;
        class Example {
          Object a = new Color(0xffaabb);
          Object b = StudioTheme.ui(0, 12f);
          Object c = StudioTheme.px("missing");
        }
        """;
    var violations = inspect("Example.java", invalid);
    assertEquals(3, violations.size(), violations.toString());
    assertTrue(violations.get(0).contains("literal color"));
    assertTrue(violations.get(1).contains("literal font size"));
    assertTrue(violations.get(2).contains("unknown pixel token"));
    assertTrue(
        inspect(
                "Valid.java",
                """
                import java.awt.Color;
                class Valid {
                  Object a = new Color(red, green, blue, alpha);
                  Object b = StudioTheme.font("ui-body");
                  Object c = StudioTheme.px("space-4");
                }
                """)
            .isEmpty());
    assertEquals(
        3,
        inspect(
                "Qualified.java",
                """
                import java.awt.*;
                import static org.assemblyengine.studio.theme.StudioTheme.*;
                class Qualified {
                  Object a = Color.decode("#ffffff");
                  Object b = java.awt.Color.decode("#000000");
                  Object c = ui(0, 12f);
                }
                """)
            .size());
  }

  private static List<String> inspect(String name, String source) throws Exception {
    return TokenLint.inspect(name, source);
  }
}
