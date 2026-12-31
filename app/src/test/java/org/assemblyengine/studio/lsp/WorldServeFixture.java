package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// Live tests own their disposable copies. The Engine converts each original site once.
public final class WorldServeFixture {
  private WorldServeFixture() {}

  public static Path convert(Path executable, Path site) throws IOException, InterruptedException {
    return convert(executable, site, "bay");
  }

  public static Path convert(Path executable, Path site, String assembly)
      throws IOException, InterruptedException {
    var root = site.toRealPath();
    var log = Files.createTempFile("world-conversion", ".log");
    try {
      var process =
          new ProcessBuilder(
                  executable.toString(), "world", "convert", "--assembly", assembly, "--json")
              .directory(root.toFile())
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      try {
        assertTrue(process.waitFor(120, TimeUnit.SECONDS), "World conversion timed out");
        assertEquals(0, process.exitValue(), Files.readString(log));
      } finally {
        process.destroyForcibly();
      }
    } finally {
      Files.deleteIfExists(log);
    }
    return root;
  }

  public static SiteScope scope(Path executable, Path selected) throws IOException {
    var world =
        assertInstanceOf(
            WorldInspection.World.class,
            new WorldInspect().read(Engine.of(executable), selected.toRealPath()));
    return new SiteScope(world.format().root(), world);
  }

  public static LanguageServerSession connect(Path executable, Path selected) throws IOException {
    var session = new LanguageServerSession();
    scope(executable, selected).connect(session, Engine.of(executable));
    return session;
  }
}
