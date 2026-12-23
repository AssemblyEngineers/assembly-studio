package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.JComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The letters the pinned engine gives, as the editor shows them before a save and as the save
/// writes them.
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
  void aSaveThatTakesTheLastLetterWhileOtherPaintGoesInLeavesAKitThatCanStillBeSaved()
      throws Exception {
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
      onEdt(() -> {
        paint(editor, "lamp", 0, 0);
        return null;
      });
      awaitRow(editor, 25, "lamp, role, new letter z on save");
      // In one turn of the event thread, so the save cannot have ended.
      var saving =
          onEdt(() -> {
            var save = editor.save();
            paint(editor, "post", 0, 0);
            paint(editor, "post", 1, 0);
            return save;
          });
      assertEquals(Optional.empty(), saving.get(30, TimeUnit.SECONDS));
      awaitRow(editor, 26, "post, role, no letter left");
      onEdt(() -> {
        paint(editor, "r0", 2, 0);
        assertEquals("r0", editor.kit().sections().getFirst().cell(2, 0), "r0 has a letter");
        return null;
      });
      assertEquals(
          Optional.of(
              "The legend already uses all 26 letters, so post can’t have one. Paint over or empty"
                  + " the cells of post, then save. Nothing saved."),
          onEdt(editor::save).get(30, TimeUnit.SECONDS));
      onEdt(() -> {
        paint(editor, "r0", 0, 0);
        paint(editor, "", 1, 0);
        return null;
      });
      save(editor);
      assertEquals(
          text.replace("y = r24 }", "y = r24 z = lamp }").replace("\".....\"", "\"a.a..\""),
          Files.readString(temporary.resolve("data/kits/wall.aekit")));
    }
  }

  @Test
  void theSampleKitSavesLampPostWithALegendEntryAndNoOtherChangeOutsideTheGrid() throws Exception {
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
      awaitRow(editor, 2, "lamp_post, role, new letter l on save, key 3");
      // The lamp post takes l, so the light would be left its next letter.
      awaitRow(editor, 3, "lamp_light, role, new letter a if painted, key 4");
      save(editor);
      var expected =
          sample
              .replace(
                  "legend = { p = parapet d = deck }",
                  "legend = { p = parapet d = deck l = lamp_post }")
              .replace("\"p...p\"", "\"p.l.p\"");
      assertArrayEquals(
          expected.getBytes(StandardCharsets.UTF_8),
          Files.readAllBytes(temporary.resolve("data/kits/wall.aekit")));
      awaitRow(editor, 2, "lamp_post, role, letter l, key 3");
      awaitRow(editor, 3, "lamp_light, role, new letter a if painted, key 4");
      // The saved text is what the next save is painted over.
      onEdt(() -> {
        paint(editor, "web", 1, 0);
        return null;
      });
      awaitRow(editor, 4, "web, brace, new letter w on save, key 5");
      save(editor);
      assertEquals(
          expected
              .replace("l = lamp_post }", "l = lamp_post w = web }")
              .replace("\"p.l.p\"", "\"pwl.p\""),
          Files.readString(temporary.resolve("data/kits/wall.aekit")));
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
      awaitRow(editor, 7, "lamp_post, role, new letter b on save, key 8");
      awaitRow(editor, 8, "last, role, new letter c on save, key 9");
      save(editor);
      assertEquals(
          TAKEN
              .replace("t = tile }", "t = tile b = lamp_post c = last }")
              .replace("\"...\"", "\"bc.\""),
          Files.readString(temporary.resolve("data/kits/wall.aekit")));
    }
  }

  @Test
  void severalNewPaintsAreShownTheLettersTheOrderOfTheirCellsGivesThem() throws Exception {
    try (var kit = open(THREE_WANT_R)) {
      var editor = kit.editor();
      onEdt(() -> {
        paint(editor, "rail", 1, 0);
        return null;
      });
      awaitRow(editor, 0, "rail, role, new letter r on save, key 1");
      onEdt(() -> {
        paint(editor, "rope", 2, 0);
        return null;
      });
      awaitRow(editor, 1, "rope, role, new letter o on save, key 2");
      // The same two paints are in use, but rope is now met first, so it takes the letter rail had.
      onEdt(() -> {
        paint(editor, "rope", 0, 0);
        return null;
      });
      awaitRow(editor, 1, "rope, role, new letter r on save, key 2");
      awaitRow(editor, 0, "rail, role, new letter a on save, key 1");
      awaitRow(editor, 2, "rush, role, new letter u if painted, key 3");
      save(editor);
      assertEquals(
          THREE_WANT_R
              .replace("legend = {}", "legend = { r = rope a = rail }")
              .replace("\"...\"", "\"rar\""),
          Files.readString(temporary.resolve("data/kits/wall.aekit")));
    }
  }

  private record Open(KitEditor editor, LiveLanguageServer server) implements AutoCloseable {
    @Override
    public void close() {
      server.close();
    }
  }

  private Open open(String text) throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = temporary.toRealPath();
    FakeKitEngine.writeSite(root, text);
    var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root);
    try {
      EngineWaits.awaitReady(server);
      var document = StudioDocument.openInSite(root, Path.of("data/kits/wall.aekit"));
      var kits = new EngineKits(server);
      var grids =
          (EngineKits.Grids) onEdt(() -> kits.read(document.text())).get(30, TimeUnit.SECONDS);
      var editor =
          onEdt(() -> {
            StudioTheme.install(Theme.DARK);
            return new KitEditor(document, "wall.aekit", grids, kits);
          });
      return new Open(editor, server);
    } catch (Exception | Error failure) {
      server.close();
      throw failure;
    }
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

  private static void save(KitEditor editor) throws Exception {
    assertEquals(Optional.empty(), onEdt(editor::save).get(30, TimeUnit.SECONDS));
  }

  private static void awaitRow(KitEditor editor, int row, String name) throws Exception {
    awaitState(() -> spoken(editor, row).equals(name), "row " + row + " to say " + name);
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
