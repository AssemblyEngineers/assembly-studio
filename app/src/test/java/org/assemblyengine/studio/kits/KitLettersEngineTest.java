package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The letters the pinned engine gives, as the editor shows them before a stroke and as the stroke
/// writes them into the text.
class KitLettersEngineTest {
  // Seven letters taken, among them every letter of two roles without one.
  private static final String TAKEN =
      """
      kit taken {
        version = 1
        roles = {
          lid = "minecraft:stone"
          ash = "minecraft:stone"
          moss = "minecraft:stone"
          plank = "minecraft:stone"
          oak = "minecraft:stone"
          stone = "minecraft:stone"
          tile = "minecraft:stone"
          lamp_post = "minecraft:lantern"
          last = "minecraft:torch"
        }
        legend = { l = lid a = ash m = moss p = plank o = oak s = stone t = tile }
      }

      section s {
        bay = 1
        at = [0, 0]
        rows = ["..."]
      }
      """;

  private static final String THREE_WANT_R =
      """
      kit k {
        version = 1
        roles = {
          rail = "minecraft:iron_bars"
          rope = "minecraft:chain"
          rush = "minecraft:sugar_cane"
        }
        legend = {}
      }

      section s {
        bay = 1
        at = [0, 0]
        rows = ["..."]
      }
      """;

  @TempDir Path temporary;

  @Test
  void aStrokeThatTakesTheLastLetterRefusesTheNextAndLeavesAKitThatPaints() throws Exception {
    // Twenty-five letters taken, and two roles without one.
    var roles =
        IntStream.range(0, 25)
            .mapToObj(i -> "    r" + i + " = \"minecraft:stone\"\n")
            .collect(Collectors.joining());
    var legend =
        IntStream.range(0, 25)
            .mapToObj(i -> " " + (char) ('a' + i) + " = r" + i)
            .collect(Collectors.joining());
    var text =
        "kit k {\n  version = 1\n  roles = {\n"
            + roles
            + "    lamp = \"minecraft:lantern\"\n    post = \"minecraft:stone\"\n  }\n  legend = {"
            + legend
            + " }\n}\n\nsection s {\n  bay = 1\n  at = [0, 0]\n  rows = [\".....\"]\n}\n";
    try (var kit = open(text)) {
      var editor = kit.editor();
      // In one turn of the event thread, so the first stroke has not landed yet.
      onEdt(() -> {
        paint(editor, "lamp", 0, 0);
        paint(editor, "post", 1, 0);
        assertEquals("", editor.kit().sections().getFirst().cell(1, 0), "nothing painted");
        assertEquals(
            "Your new paints take the last of the 26 letters, so post can’t have one.",
            ((JLabel) named(editor, "kitStatus")).getText());
        return null;
      });
      landed(kit);
      awaitRow(editor, 26, "post, role, no letter left");
      onEdt(() -> {
        assertEquals("lamp", editor.kit().sections().getFirst().cell(0, 0));
        paint(editor, "r0", 2, 0);
        paint(editor, "r0", 0, 0);
        return null;
      });
      landed(kit);
      assertEquals(
          text.replace("y = r24 }", "y = r24 z = lamp }").replace("\".....\"", "\"a.a..\""),
          kit.text());
    }
  }

  @Test
  void paintingLampPostIntoTheSampleKitAddsALegendEntryAndNoOtherChangeOutsideTheGrid()
      throws Exception {
    var sample = sample();
    try (var kit = open(sample)) {
      var editor = kit.editor();
      // Nothing is painted yet, so each paint is told what it would get on its own.
      awaitRow(editor, 2, "lamp_post, role, new letter l if painted, key 3");
      awaitRow(editor, 3, "lamp_light, role, new letter l if painted, key 4");
      awaitRow(editor, 4, "web, brace, new letter w if painted, key 5");
      onEdt(() -> {
        paint(editor, "lamp_post", 2, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 2, "lamp_post, role, letter l, key 3");
      // The lamp post takes l, so the light would be left its next letter.
      awaitRow(editor, 3, "lamp_light, role, new letter a if painted, key 4");
      var expected =
          sample
              .replace(
                  "legend = { p = parapet d = deck }",
                  "legend = { p = parapet d = deck l = lamp_post }")
              .replace("\"p...p\"", "\"p.l.p\"");
      assertArrayEquals(
          expected.getBytes(StandardCharsets.UTF_8), kit.text().getBytes(StandardCharsets.UTF_8));
      // The painted text is what the next stroke is painted on.
      onEdt(() -> {
        paint(editor, "web", 1, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 4, "web, brace, letter w, key 5");
      assertEquals(
          expected
              .replace("l = lamp_post }", "l = lamp_post w = web }")
              .replace("\"p.l.p\"", "\"pwl.p\""),
          kit.text());
    }
  }

  @Test
  void aRoleWhoseLettersAreAllTakenGetsTheFirstFreeOne() throws Exception {
    try (var kit = open(TAKEN)) {
      var editor = kit.editor();
      onEdt(() -> {
        paint(editor, "lamp_post", 0, 0);
        paint(editor, "last", 1, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 7, "lamp_post, role, letter b, key 8");
      awaitRow(editor, 8, "last, role, letter c, key 9");
      assertEquals(
          TAKEN
              .replace("t = tile }", "t = tile b = lamp_post c = last }")
              .replace("\"...\"", "\"bc.\""),
          kit.text());
    }
  }

  @Test
  void eachStrokeGivesItsNewPaintTheLetterItWasShownAndKeepsIt() throws Exception {
    try (var kit = open(THREE_WANT_R)) {
      var editor = kit.editor();
      awaitRow(editor, 0, "rail, role, new letter r if painted, key 1");
      onEdt(() -> {
        paint(editor, "rail", 1, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 0, "rail, role, letter r, key 1");
      awaitRow(editor, 1, "rope, role, new letter o if painted, key 2");
      onEdt(() -> {
        paint(editor, "rope", 2, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 1, "rope, role, letter o, key 2");
      // Rope is now met first, and rail keeps the letter its stroke wrote.
      onEdt(() -> {
        paint(editor, "rope", 0, 0);
        return null;
      });
      landed(kit);
      awaitRow(editor, 0, "rail, role, letter r, key 1");
      awaitRow(editor, 2, "rush, role, new letter u if painted, key 3");
      assertEquals(
          THREE_WANT_R
              .replace("legend = {}", "legend = { r = rail o = rope }")
              .replace("\"...\"", "\"oro\""),
          kit.text());
    }
  }

  private record Open(TextGrid grid, LanguageServerSession server) implements AutoCloseable {
    KitEditor editor() {
      return grid.editor;
    }

    String text() throws Exception {
      return onEdt(grid::text);
    }

    @Override
    public void close() {
      try {
        onEdt(() -> {
          grid.kit.close();
          return null;
        });
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      } finally {
        server.close();
      }
    }
  }

  private Open open(String text) throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = temporary.toRealPath();
    FakeKitEngine.writeSite(root, text);
    var server = WorldServeFixture.connect(ae, WorldServeFixture.convert(ae, root));
    try {
      EngineWaits.awaitReady(server);
      var file = root.resolve("bay/data/kits/wall.aekit");
      return new Open(TextGrid.open(server, file, text, null), server);
    } catch (Exception | Error failure) {
      server.close();
      throw failure;
    }
  }

  private static void landed(Open kit) throws Exception {
    awaitState(
        () -> !kit.grid().kit.pending() && kit.grid().kit.current(),
        "the strokes to reach the text");
  }

  private static String sample() throws IOException {
    try (var in = KitLettersEngineTest.class.getResourceAsStream("plateau_stone.aekit")) {
      return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void paint(KitEditor editor, String fill, int column, int row) {
    editor.chooseFill(fill);
    editor.moveTo(column, row);
    editor.paintCell();
  }

  private static void awaitRow(KitEditor editor, int row, String name) throws Exception {
    awaitState(() -> spoken(editor, row).equals(name), "row " + row + " to say " + name);
  }

  private static Component named(Container container, String name) {
    for (var child : container.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container inner) {
        var found = named(inner, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static String spoken(KitEditor editor, int row) {
    var list = editor.palette();
    var cell =
        (JComponent)
            list.getCellRenderer()
                .getListCellRendererComponent(
                    list, list.getModel().getElementAt(row), row, false, false);
    return cell.getAccessibleContext().getAccessibleName();
  }
}
