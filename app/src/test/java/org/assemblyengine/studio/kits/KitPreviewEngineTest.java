package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The preview's note over the pinned engine, with a block list made before a block the kit sets.
class KitPreviewEngineTest {
  private static final String KIT =
      """
      kit k {
        version = 1
        roles = {
          deck = "minecraft:stone"
          parapet = "minecraft:stone_brick_wall"
        }
        legend = { d = deck p = parapet }
      }

      section s {
        bay = 1
        at = [0, 0]
        rows = [
          "p.p",
          "ddd"
        ]
      }
      """;
  private static final String LINE =
      "The block list doesn’t have stone_brick_wall, so it shows its paint color.";

  @TempDir Path temporary;

  @Test
  void theNoteNamesABlockTheChosenBlockListLacks() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = site();
    var list = root.resolve(".ae/registry/" + LinkSite.REGISTRY + ".json");
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root)) {
      EngineWaits.awaitReady(server);
      server
          .setContext(
              LanguageContext.Change.select(LinkSite.SNAPSHOT),
              LanguageContext.Change.select(LinkSite.REGISTRY))
          .get(30, TimeUnit.SECONDS);
      EngineWaits.await(server, server::designCurrent, "the design to bind");
      var kits = new EngineKits(server);

      // The engine connects nothing for the wall it doesn't know, and says nothing of it.
      var shown = onEdt(() -> kits.section(KIT, "s")).get(30, TimeUnit.SECONDS);
      assertNotNull(shown.snapshot());
      assertEquals(
          new EngineKits.Block("minecraft:stone_brick_wall", Map.of()), shown.blocks().getFirst());

      var document = StudioDocument.openInSite(root, Path.of("data/kits/wall.aekit"));
      var grids =
          (EngineKits.Grids) onEdt(() -> kits.read(document.text())).get(30, TimeUnit.SECONDS);
      var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
      var editor =
          onEdt(() -> {
            StudioTheme.install(Theme.DARK);
            var opened = new KitEditor(document, "wall.aekit", grids, kits);
            opened.previewWith(scene, () -> list, server, Runnable::run);
            return opened;
          });
      var note = (Prose) Objects.requireNonNull(named(editor, "kitPreviewNote"));
      awaitState(() -> note.getText().contains(LINE), "the note to name the wall");
      assertEquals(
          "Studio has no model for stone, so it shows its paint color.\n" + LINE,
          onEdt(note::getText));
    }
  }

  /// A site with a floor to compile, and the stored world snapshot and block list of the
  /// stale-chain fixture, whose list has stone, dirt and air only.
  private Path site() throws Exception {
    var root = temporary.resolve("site").toAbsolutePath();
    Files.createDirectories(root);
    FakeKitEngine.writeSite(root, KIT);
    Files.writeString(
        root.resolve("floor.ae"),
        """
        cells floor {
          box = { min = [0, 0, 0] max = [15, 0, 15] }
          block = "minecraft:stone"
        }
        """);
    copy(".ae/snapshots", LinkSite.SNAPSHOT + ".json", root);
    copy(".ae/registry", LinkSite.REGISTRY + ".json", root);
    return root.toRealPath();
  }

  private static void copy(String folder, String name, Path root) throws Exception {
    var directory = Files.createDirectories(root.resolve(folder));
    try (var in = LinkSite.class.getResourceAsStream("/stale-chain/" + name)) {
      Files.copy(Objects.requireNonNull(in), directory.resolve(name));
    }
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }
}
