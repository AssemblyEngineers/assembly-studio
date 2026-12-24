package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The preview's note over the pinned engine, with block lists made before and after a block the
/// kit sets.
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
  private static final String FULL_LIST =
      "/contracts/command-live/.ae/plans/p-1ff8f4e3e445f169/registry.json";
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

  /// A finding keeps the engine on the compile it had, so a list chosen since is not the one it
  /// connects with.
  @Test
  void aListWithTheBlockChosenAfterAFindingIsNotTheOneThatAnswered() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = site();
    var full = fullList(root);
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root)) {
      var preview = preview(server, root, LinkSite.REGISTRY);
      awaitState(() -> preview.note().getText().contains(LINE), "the old list to be what answered");

      findingThenChoose(server, root, preview, full);

      awaitState(
          () ->
              preview
                  .note()
                  .getText()
                  .contains(
                      "The site was last checked with another block list, so stone_brick_wall is"
                          + " drawn as written."),
          "the note to say which list answered");
      assertFalse(onEdt(() -> preview.note().getText()).contains("doesn’t have"));
    }
  }

  @Test
  void aListWithoutTheBlockChosenAfterAFindingDoesNotMakeItMissing() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = site();
    var old = root.resolve(".ae/registry/" + LinkSite.REGISTRY + ".json");
    var full = fullList(root);
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root)) {
      var preview = preview(server, root, full);
      awaitState(
          () -> preview.wall() != null && !preview.wall().properties().isEmpty(),
          "the engine to connect the wall");

      findingThenChoose(server, root, preview, LinkSite.REGISTRY);
      awaitState(() -> old.equals(preview.blockList()), "the preview to read the old list");
      // The build ran where it was asked for, and its note is one event behind.
      onEdt(() -> null);

      assertEquals(
          "Studio has no model for stone, so it shows its paint color.",
          onEdt(() -> preview.note().getText()));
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

  /// A kit preview over a running engine, reading the block list the test says is chosen.
  private record Preview(Prose note, KitPreviewCanvas canvas, AtomicReference<Path> chosen) {
    /// The cell of the first wall, or null before the preview has anything to draw.
    KitPreviewCanvas.Cell wall() {
      var bay = KitPreviewFixtures.bay(canvas);
      return bay == null ? null : bay.cells().getFirst();
    }

    Path blockList() {
      var bay = KitPreviewFixtures.bay(canvas);
      return bay == null ? null : bay.blockList();
    }
  }

  private Preview preview(LiveLanguageServer server, Path root, String list) throws Exception {
    EngineWaits.awaitReady(server);
    choose(server, list);
    EngineWaits.await(server, server::designCurrent, "the design to bind");
    var kits = new EngineKits(server);
    var chosen = new AtomicReference<>(root.resolve(".ae/registry/" + list + ".json"));
    var document = StudioDocument.openInSite(root, Path.of("data/kits/wall.aekit"));
    var grids =
        (EngineKits.Grids) onEdt(() -> kits.read(document.text())).get(30, TimeUnit.SECONDS);
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(temporary));
    var editor =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var opened = new KitEditor(document, "wall.aekit", grids, kits);
          opened.previewWith(scene, chosen::get, server, Runnable::run);
          return opened;
        });
    // As the workspace does on every change of the engine.
    server.onChange(() -> SwingUtilities.invokeLater(editor::engineChanged));
    return new Preview(
        (Prose) Objects.requireNonNull(named(editor, "kitPreviewNote")),
        (KitPreviewCanvas) Objects.requireNonNull(named(editor, "kitPreviewCanvas")),
        chosen);
  }

  /// Breaks a design file, so that no newer compile replaces the engine's, then chooses `list`.
  private static void findingThenChoose(
      LiveLanguageServer server, Path root, Preview preview, String list) throws Exception {
    Files.writeString(root.resolve("floor.ae"), "cells broken {", StandardOpenOption.APPEND);
    server.watchedFilesChanged();
    EngineWaits.await(server, () -> !server.diagnostics().isEmpty(), "a finding");
    preview.chosen().set(root.resolve(".ae/registry/" + list + ".json"));
    choose(server, list);
  }

  private static void choose(LiveLanguageServer server, String list) throws Exception {
    server
        .setContext(
            LanguageContext.Change.select(LinkSite.SNAPSHOT), LanguageContext.Change.select(list))
        .get(30, TimeUnit.SECONDS);
  }

  /// Stores a block list that has the wall beside the older one, and returns its name.
  private static String fullList(Path root) throws Exception {
    byte[] list;
    try (var in = LinkSite.class.getResourceAsStream(FULL_LIST)) {
      list = Objects.requireNonNull(in).readAllBytes();
    }
    var name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(list));
    Files.write(root.resolve(".ae/registry/" + name + ".json"), list);
    return name;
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
