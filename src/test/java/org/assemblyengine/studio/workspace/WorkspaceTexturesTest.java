package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Decision;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Eligibility;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Surface;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.preview.SceneAssets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceTexturesTest {
  @TempDir Path temp;

  private Path archive(String name, String game) throws Exception {
    var file = temp.resolve(name);
    try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
      zip.putNextEntry(new ZipEntry(game == null ? "pack.mcmeta" : "assembly-assets.json"));
      var json = game == null ? "{\"pack\":{}}" : "{\"game\":\"" + game + "\"}";
      zip.write(json.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return file;
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theHostSharesMatchingArchivesAndKeepsUntaggedArchivesLocalToRender(boolean world)
      throws Exception {
    var right = archive("matching.zip", "1.20.1");
    var wrong = archive("wrong version.zip", "1.21.1");
    var untagged = archive("render pack.zip", null);
    var invalid = Files.writeString(temp.resolve("invalid.zip"), "not a zip");
    var scope = PreviewTestHooks.textureScope(temp.resolve("site"), world);
    var registry = Files.createDirectories(scope.registryDirectory());
    var file =
        Files.writeString(registry.resolve("a".repeat(64) + ".json"), "{\"game\":\"1.20.1\"}");
    var target = WorkspaceTextures.Target.of(scope, file);
    var store = new AssetArchiveStore(temp.resolve("settings/site.txt"));
    var assets = SceneAssets.standaloneRender(target.site(), store);
    try {
      SwingUtilities.invokeAndWait(() ->
          PreviewTestHooks.checkGameWith(
              assets,
              () ->
                  new SceneAssets.GameCheck(() -> WorkspaceTextures.readGame(target), () -> true)));
      var missing = choose(assets, untagged, Surface.PREVIEW);
      assertEquals(Eligibility.REFUSED, missing.eligibility());
      assertTrue(missing.message().contains("game version"));
      assertFalse(Files.exists(store.file()));

      assertEquals(Eligibility.SHARED, choose(assets, right, Surface.RENDER).eligibility());
      assertEquals(Optional.of(right), store.read());
      var mismatch = choose(assets, wrong, Surface.RENDER);
      assertEquals(Eligibility.REFUSED, mismatch.eligibility());
      assertTrue(mismatch.message().contains("1.21.1"));
      assertEquals(Eligibility.REFUSED, choose(assets, wrong, Surface.PREVIEW).eligibility());
      assertEquals(Eligibility.REFUSED, choose(assets, invalid, Surface.RENDER).eligibility());
      assertEquals(Eligibility.RENDER_ONLY, choose(assets, untagged, Surface.RENDER).eligibility());
      SwingUtilities.invokeAndWait(
          () -> assertEquals(Optional.of(right), PreviewTestHooks.selected(assets)));
      assertEquals(Optional.of(right), store.read());
    } finally {
      SwingUtilities.invokeAndWait(assets::close);
    }
  }

  private static Decision choose(SceneAssets assets, Path path, Surface surface) throws Exception {
    var approved = new CompletableFuture<Decision>();
    SwingUtilities.invokeAndWait(() -> assets.pick(path, surface, null, approved::complete));
    return approved.get(5, TimeUnit.SECONDS);
  }

  @Test
  void requiresAReadableArchiveForTheBlockListGame() throws Exception {
    var right = archive("right.zip", "1.20.1");
    var wrong = archive("wrong.zip", "1.19");
    var broken = Files.writeString(temp.resolve("broken.zip"), "not a zip");
    assertNull(WorkspaceTextures.archiveProblem(right, "1.20.1"));
    assertTrue(WorkspaceTextures.archiveProblem(wrong, "1.20.1").contains("1.19"));
    assertNotNull(WorkspaceTextures.archiveProblem(broken, "1.20.1"));
    assertNotNull(WorkspaceTextures.archiveProblem(right, null));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void targetRequiresTheSelectedStoredBlockListAndReadsItsGame(boolean world) throws Exception {
    var scope = PreviewTestHooks.textureScope(temp, world);
    var registry = Files.createDirectories(scope.registryDirectory());
    var file = registry.resolve("a".repeat(64) + ".json");
    Files.writeString(file, "{\"game\":\"1.20.1\"}");
    var target = WorkspaceTextures.Target.of(scope, file);
    assertNotNull(target);
    assertEquals(temp.toRealPath(), target.site());
    var other = scope.root().resolve(world ? ".ae/registry" : ".ae-world/registry");
    Files.createDirectories(other);
    var stale = Files.writeString(other.resolve(file.getFileName()), "{\"game\":\"1.19\"}");
    assertNull(WorkspaceTextures.Target.of(scope, stale));
    assertEquals(Optional.of("1.20.1"), target.game());
    var original = WorkspaceTextures.registry(target);
    assertNotNull(original);
    Files.writeString(file, "{\"game\":\"1.20.1\",\"extra\":true}");
    assertNotEquals(original, WorkspaceTextures.registry(target));
    Files.writeString(file, "not json");
    assertTrue(target.game().isEmpty());
    assertNull(WorkspaceTextures.Target.of(scope, temp.resolve("somewhere/" + file.getFileName())));
    assertNull(WorkspaceTextures.Target.of(scope, registry.resolve("short.json")));
    assertNull(WorkspaceTextures.Target.of(scope, null));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void commandKeepsPathsAsArgumentsAndRequiresAbsoluteInputs(boolean world) throws Exception {
    var scope = PreviewTestHooks.textureScope(temp, world);
    var engine = new Engine(temp.resolve("ae"));
    var client = temp.resolve("game client.jar");
    var mods = temp.resolve("server mods");
    var output = temp.resolve("new/assets.zip");
    var invocation =
        WorkspaceTextures.invocation(
            engine, scope, "1.20.1", client.toString(), mods.toString(), output);
    assertNotNull(invocation);
    assertEquals(scope.inspection(), invocation.world());
    assertEquals(scope.root(), invocation.directory());
    assertEquals(
        java.util.List.of(
            "--json",
            "assets",
            "build",
            "--game",
            "1.20.1",
            "--client",
            client.toString(),
            "--mods",
            mods.toString(),
            "--out",
            output.toString()),
        invocation.arguments());
    assertNull(WorkspaceTextures.invocation(engine, scope, "1.20.1", "relative.jar", "", output));
    assertNull(WorkspaceTextures.invocation(engine, scope, "1.20.1", client.toString(), "", null));
  }
}
