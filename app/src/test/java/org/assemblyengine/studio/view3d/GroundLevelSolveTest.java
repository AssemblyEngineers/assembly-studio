package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The ground a pad is offered is the level the solver calls untouched ground. The engine reads a
/// pad level as the Y of the top solid cell; a terrain face lies on the plane above that cell.
class GroundLevelSolveTest {
  private static final Path RUNTIME = TestEngine.runtime();
  private static final Path FIXTURE =
      Path.of(
          System.getenv()
              .getOrDefault(
                  "AE_TEST_EARTHWORKS_FIXTURE",
                  System.getenv()
                      .getOrDefault(
                          "AE_EARTHWORKS_FIXTURE",
                          TestEngine.projectRoot()
                              .resolve("../assembly-earthworks/build/fixture")
                              .toString())));
  private static final Pattern SUMMARY = Pattern.compile("cut (\\d+), fill (\\d+)");

  @TempDir Path temporary;

  /// A ground whose top solid cell is Y -61, so its face is the plane Y -60, as the fixture's dirt
  /// column is (`ae query` reads dirt at -61 and air at -60).
  private static TileMesh groundFace() {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{0, 0}, {0, 16}, {16, 16}, {16, 0}};
    for (var corner : corners) {
      vertices.putShort((short) (corner[0] * 64)).putShort((short) (-60 * 64));
      vertices.putShort((short) (corner[1] * 64));
      vertices.putInt(0).putShort((short) TileMesh.UNTEXTURED);
      vertices.put((byte) 0x88).put((byte) 0x66).put((byte) 0x44).put((byte) 255);
    }
    vertices.flip();
    return new TileMesh("ground", 0, vertices, 1, new Bounds(0, 0, -64, -60));
  }

  private static ServeChannel noWorker() {
    return new ServeChannel() {
      @Override
      public java.util.concurrent.CompletableFuture<Object> request(
          String method, java.util.Map<String, Object> params) {
        throw new AssertionError(method);
      }

      @Override
      public boolean notify(String method, java.util.Map<String, Object> params, Object key) {
        throw new AssertionError(method);
      }

      @Override
      public Runnable subscribe(String method, Consumer<java.util.Map<String, Object>> listener) {
        return () -> {};
      }
    };
  }

  /// What Studio offers as the pad's level on this ground, as the finish button would say it.
  private static String groundDefault() throws Exception {
    var level = new String[1];
    var label = new String[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), ignored -> {});
      var session =
          new ToolSession(
              noWorker(),
              new ToolSession.Host() {
                public String text(String path) {
                  return "";
                }

                public void apply(WorkspaceEdit edit, Consumer<String> done) {
                  done.accept(null);
                }
              });
      try {
        var layer = new ToolLayer(pane, session);
        layer.terrain(() -> List.of(groundFace()));
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Add pad",
                "",
                false,
                new org.assemblyengine.studio.serve.ToolClient.Box(),
                List.of(),
                (points, value, done) -> done.accept(null),
                null,
                "Add pad",
                new ToolSession.Footprint(
                    new ToolSession.FootprintLevel("Pad level", MemberType.INTEGER, null), null)));
        // The pad of the journey: one cell wide on the edge of the area.
        session.addCell(new Point(4, 0, 6));
        session.oppositeCorner(new Point(5, 0, 7));
        level[0] = session.footprintLevelText();
        label[0] = String.valueOf(session.footprintY());
      } finally {
        session.close();
        pane.close();
      }
    });
    assertEquals(level[0], label[0]);
    return level[0];
  }

  @Test
  void theGroundDefaultOfAPadIsTheTopSolidCellNotTheAirAboveIt() throws Exception {
    assertEquals("-61", groundDefault());
  }

  @Test
  void aPadAtTheGroundDefaultSolvesWithNoCutAndNoFill() throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "integration runtime absent at " + ae);
    assumeTrue(Files.isDirectory(FIXTURE), "earthworks fixture absent at " + FIXTURE);
    var site = temporary.resolve("site");
    copy(FIXTURE, site);
    String ground = groundDefault();
    var done = solve(ae, site, ground);
    assertEquals("done", done.outcome(), done.output());
    assertEquals("0", done.cut(), done.output());
    assertEquals("0", done.fill(), done.output());
    // The plane above it is air: the same pad there fills ground that was already right.
    var air = solve(ae, site, "-60");
    assertFalse("0".equals(air.fill()) && "done".equals(air.outcome()), air.output());
  }

  private record Solved(String outcome, String cut, String fill, String output) {}

  private Solved solve(Path ae, Path site, String level) throws Exception {
    var design = site.resolve("grade.ae");
    var text =
        Files.readString(design)
            .replaceAll(
                "pads = \\[\\s*\\{ box = \\{ min = \\[\\d+, -64, 6\\] max = \\[\\d+, -56, 7\\] \\} level = -?\\d+ \\}\\s*\\]",
                "pads = [{ box = { min = [4, -64, 6] max = [5, -56, 7] } level = " + level + " }]");
    assertTrue(text.contains("level = " + level + " }]"), "the fixture's pad line moved");
    Files.writeString(design, text);
    var process =
        new ProcessBuilder(
                ae.toString(),
                "solve",
                "grade",
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                "--snapshot",
                prefix(site.resolve(".ae/snapshots")),
                "--registry",
                prefix(site.resolve(".ae/registry")))
            .directory(site.toFile())
            .redirectErrorStream(true)
            .start();
    var output = new String(process.getInputStream().readAllBytes());
    assertTrue(process.waitFor(120, TimeUnit.SECONDS));
    var outcome = Pattern.compile("\"outcome\":\"(\\w+)\"").matcher(output);
    assertTrue(outcome.find(), output);
    var counts = SUMMARY.matcher(output);
    return new Solved(
        outcome.group(1),
        counts.find() ? counts.group(1) : "?",
        counts.reset().find() ? counts.group(2) : "?",
        output);
  }

  private static String prefix(Path directory) throws IOException {
    try (Stream<Path> files = Files.list(directory)) {
      var name =
          files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json")).findFirst();
      return name.orElseThrow().substring(0, 8);
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (var source : (Iterable<Path>) walk::iterator) {
        var target = to.resolve(from.relativize(source).toString());
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target);
      }
    }
  }
}
