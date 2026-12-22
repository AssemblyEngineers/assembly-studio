package org.assemblyengine.studio.quality;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.LiteralTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.assemblyengine.studio.testkit.TokenLint;
import org.junit.jupiter.api.Test;

class ComponentHexLiteralTest {
  private static final Pattern COLOR_STRING =
      Pattern.compile("(?i)(?:#[0-9a-f]{3,8}\\b|0x[0-9a-f]{6,8}\\b)");

  // These are exact existing protocol, encoding and renderer statements, not package exemptions.
  // Texture pixels and demo world materials are engine data, not interface palette choices.
  private static final Map<String, Set<String>> NON_INTERFACE_STATEMENTS =
      Map.ofEntries(
          entry("artifacts/CanonicalJson.java", Set.of("if (c < 0x20) {")),
          entry(
              "artifacts/OwnershipIndexInspection.java",
              Set.of("if (b.getInt() != 0x41454f31) throw bad(\"Invalid chunk header\");")),
          entry(
              "artifacts/RenderPng.java",
              Set.of("if (data.length < 2 || (data[0] & 255) != 0x78 || (data[1] & 255) != 0xda)")),
          entry(
              "artifacts/RenderPngChunks.java",
              Set.of(
                  "private static final int IHDR = 0x49484452;",
                  "private static final int IDAT = 0x49444154;",
                  "private static final int IEND = 0x49454e44;")),
          entry(
              "checkpoint/SiteFiles.java",
              Set.of("if (c < 0x80) bytes++;", "else if (c < 0x800) bytes += 2;")),
          entry(
              "checkpoint/StoreFiles.java",
              Set.of("if (c < 0x20) out.append(String.format(\"\\\\u%04x\", (int) c));")),
          entry(
              "cli/RenderBatch.java",
              Set.of("int count = code <= 0x7f ? 1 : code <= 0x7ff ? 2 : code <= 0xffff ? 3 : 4;")),
          entry(
              "contracts/ServersFile.java",
              Set.of("if (c < 0x20) out.append(String.format(\"\\\\u%04x\", (int) c));")),
          entry("findings/Findings.java", Set.of("} else if (c < 0x20) {")),
          entry("json/Json.java", Set.of("if (c < 0x20) {")),
          entry("serve/TileReader.java", Set.of("return buffer[at] & 0xff;")),
          entry(
              "settings/SiteStateStore.java",
              Set.of(
                  "if (c < 0x20) out.append(String.format(Locale.ROOT, \"\\\\u%04x\", (int) c));")),
          entry(
              "view3d/AtlasBuilder.java",
              Set.of(
                  "private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};",
                  "fill(WHITE, 0xFFFFFFFF);",
                  "fill(MISSING, 0xFFFF00FF);",
                  "return ((png[at] & 0xffL) << 24)",
                  "| ((png[at + 1] & 0xffL) << 16)",
                  "| ((png[at + 2] & 0xffL) << 8)",
                  "| (png[at + 3] & 0xffL);")),
          entry(
              "view3d/BlockModels.java",
              Set.of(
                  "private static final int GRASS = 0x91BD59;",
                  "private static final int FOLIAGE = 0x77AB2F;",
                  "Map.entry(\"minecraft:spruce_leaves\", 0x619961),",
                  "Map.entry(\"minecraft:birch_leaves\", 0x80A755),",
                  "Map.entry(\"minecraft:lily_pad\", 0x208030),",
                  "Map.entry(\"minecraft:redstone_wire\", 0x4C0000));",
                  "static final int NO_MODEL = 0xFF00FF;")),
          entry("view3d/DesignIndex.java", Set.of("return (tx << 32) ^ (tz & 0xffffffffL);")),
          entry("view3d/DesignLayer.java", Set.of("return (tx << 32) ^ (tz & 0xffffffffL);")),
          entry(
              "view3d/GlContext.java",
              Set.of("private static final int PROFILE_GL4_CORE = 0x4100;")),
          entry(
              "view3d/GlScene.java",
              Set.of(
                  "private static final int TIME_ELAPSED = 0x88BF;",
                  "order[rank] = (int) (keys[t.count - 1 - rank] & 0xffffffffL);")),
          entry("view3d/HiddenCells.java", Set.of("mixed *= 0x2c1b3c6d;")),
          entry(
              "view3d/HighlightMesh.java",
              Set.of("return (tx << 32) ^ (tz & 0xffffffffL);", ".put((byte) 0xff);")),
          entry(
              "view3d/MarkStyle.java",
              Set.of(
                  "return TOKENS.stream().map(token -> StudioTheme.color(token).getRGB() & 0xffffff).toList();")),
          entry(
              "view3d/MeshBuilder.java",
              Set.of(
                  "out.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 0xff);")),
          entry(
              "view3d/RecordedScene.java",
              Set.of("private static final int FLAT_GRAY = 0xA8A8A8;")),
          entry(
              "view3d/RenderThread.java",
              Set.of(
                  "rgb[3 * (i + 1)] = ((color >> 16) & 0xff) / 255f;",
                  "rgb[3 * (i + 1) + 1] = ((color >> 8) & 0xff) / 255f;",
                  "rgb[3 * (i + 1) + 2] = (color & 0xff) / 255f;")),
          entry(
              "view3d/SkinArena.java",
              Set.of(
                  "^ (Math.floorDiv(bounds.oz(), TilePlan.TILE_BLOCKS * BLOCK_TILES) & 0xffffffffL);")),
          entry(
              "view3d/TestScene.java",
              Set.of(
                  "west.fill(10, 1, 1, 11, 4, 2, new Material(LEAF, TileMesh.TINTED, 0xff4fa83a));",
                  "west.fill(6, 1, 9, 7, 2, 10, new Material(0, TileMesh.UNTEXTURED, 0xffc03a3a));",
                  "{0x5c, 0x9e, 0x3f}, // grass",
                  "{0xa8, 0x4b, 0x3a}, // brick",
                  "{0x8a, 0x8d, 0x92}, // stone",
                  "{0xe6, 0xe6, 0xe6} // leaf, white so a tint colors it")),
          entry(
              "view3d/VertexLayout.java",
              Set.of(
                  "return kinds | ((mark << MARK_SHIFT) & MARK_MASK) | ((shade & 0xff) << SHADE_SHIFT);",
                  "return (flags >>> SHADE_SHIFT) & 0xff;")));

  @Test
  void componentHexLiteralsStayInTheThemeBoundary() throws Exception {
    var violations = new ArrayList<String>();
    for (var sources : StudioSources.roots()) {
      var root = sources.resolve("org/assemblyengine/studio");
      for (var file : TokenLint.sources(root)) {
        var relative = root.relativize(file).toString().replace('\\', '/');
        if (!relative.startsWith("theme/")) {
          violations.addAll(inspect(relative, Files.readString(file)));
        }
      }
    }
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }

  @Test
  void rejectsAliasedColorsStringsShortHexAndUnderscoredLiterals() throws Exception {
    assertEquals(
        5,
        inspect(
                "ui/Example.java",
                """
                class Example {
                  int color = 0xff_aabb;
                  long alpha = 0xFFAABBCCL;
                  int channel = 0xff;
                  String css = "#aabbcc";
                  String shortCss = "#abc";
                }
                """)
            .size());
  }

  @Test
  void permitsTokensDecimalDataAndCommentsButNotNewUsesOfProtocolExceptions() throws Exception {
    assertTrue(
        inspect(
                "ui/Example.java",
                """
                class Example {
                  // The command includes 0xffffff and #aabbcc, not an interface color.
                  Object color = StudioTheme.color("surface-panel");
                  int protocolByte = 255;
                }
                """)
            .isEmpty());
    assertTrue(
        inspect(
                "view3d/DesignIndex.java",
                "class Example { long key(long tx, long tz) {\n"
                    + "return (tx << 32) ^ (tz & 0xffffffffL);\n}}")
            .isEmpty());
    assertEquals(
        1,
        inspect("view3d/DesignIndex.java", "class Example { long unrelatedColor = 0xffffffffL; }")
            .size());
  }

  private static List<String> inspect(String relative, String source) throws Exception {
    var diagnostics = new DiagnosticCollector<JavaFileObject>();
    var input =
        new SimpleJavaFileObject(URI.create("string:///Source.java"), JavaFileObject.Kind.SOURCE) {
          @Override
          public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return source;
          }
        };
    var errors = new ArrayList<String>();
    try (var manager =
        ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, null, null)) {
      var task =
          (JavacTask)
              ToolProvider.getSystemJavaCompiler()
                  .getTask(null, manager, diagnostics, List.of("-proc:none"), null, List.of(input));
      var positions = Trees.instance(task).getSourcePositions();
      for (var unit : task.parse()) {
        new TreePathScanner<Void, Void>() {
          @Override
          public Void visitLiteral(LiteralTree literal, Void unused) {
            int start = Math.toIntExact(positions.getStartPosition(unit, literal));
            int end = Math.toIntExact(positions.getEndPosition(unit, literal));
            String raw = source.substring(start, end);
            boolean hex = raw.startsWith("0x") || raw.startsWith("0X");
            boolean colorString =
                literal.getValue() instanceof String value && COLOR_STRING.matcher(value).find();
            if (hex || colorString) {
              int lineStart = source.lastIndexOf('\n', start) + 1;
              int lineEnd = source.indexOf('\n', end);
              String statement =
                  source.substring(lineStart, lineEnd < 0 ? source.length() : lineEnd).strip();
              if (!NON_INTERFACE_STATEMENTS.getOrDefault(relative, Set.of()).contains(statement)) {
                errors.add(
                    relative
                        + ":"
                        + unit.getLineMap().getLineNumber(start)
                        + ": hex literal "
                        + raw);
              }
            }
            return null;
          }
        }.scan(unit, null);
      }
      assertTrue(
          diagnostics.getDiagnostics().stream()
              .noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
          () -> relative + ": " + diagnostics.getDiagnostics());
    }
    return errors;
  }
}
