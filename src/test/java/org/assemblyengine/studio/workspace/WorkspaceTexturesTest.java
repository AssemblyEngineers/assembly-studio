package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.studio.cli.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceTexturesTest {
  @TempDir Path temp;

  private Path archive(String name, String game) throws Exception {
    var file = temp.resolve(name);
    try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
      zip.putNextEntry(new ZipEntry("assembly-assets.json"));
      zip.write(("{\"game\":\"" + game + "\"}").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return file;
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

  @Test
  void targetRequiresTheSelectedStoredBlockListAndReadsItsGame() throws Exception {
    var registry = Files.createDirectories(temp.resolve(".ae/registry"));
    var file = registry.resolve("a".repeat(64) + ".json");
    Files.writeString(file, "{\"game\":\"1.20.1\"}");
    var target = WorkspaceTextures.Target.of(file);
    assertNotNull(target);
    assertEquals(temp, target.site());
    assertEquals(Optional.of("1.20.1"), target.game());
    var original = WorkspaceTextures.registry(target);
    assertNotNull(original);
    Files.writeString(file, "{\"game\":\"1.20.1\",\"extra\":true}");
    assertNotEquals(original, WorkspaceTextures.registry(target));
    Files.writeString(file, "not json");
    assertTrue(target.game().isEmpty());
    assertNull(WorkspaceTextures.Target.of(temp.resolve("somewhere/" + file.getFileName())));
    assertNull(WorkspaceTextures.Target.of(registry.resolve("short.json")));
    assertNull(WorkspaceTextures.Target.of(null));
  }

  @Test
  void commandKeepsPathsAsArgumentsAndRequiresAbsoluteInputs() {
    var engine = new Engine(temp.resolve("ae"));
    var client = temp.resolve("game client.jar");
    var mods = temp.resolve("server mods");
    var output = temp.resolve("new/assets.zip");
    var invocation =
        WorkspaceTextures.invocation(
            engine, temp, "1.20.1", client.toString(), mods.toString(), output);
    assertNotNull(invocation);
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
    assertNull(WorkspaceTextures.invocation(engine, temp, "1.20.1", "relative.jar", "", output));
    assertNull(WorkspaceTextures.invocation(engine, temp, "1.20.1", client.toString(), "", null));
  }
}
