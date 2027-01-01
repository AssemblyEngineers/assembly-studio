package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StreamingRunnerLogTest {
  private static final StreamingRunner.Listener LISTENER = event -> {};

  @TempDir Path temp;

  /// A command the system refuses with something other than an I/O failure is thrown to the caller.
  private static StreamingRunner refusing() {
    return new StreamingRunner(
        new ProcessRunner(
            1000,
            builder -> {
              throw new IllegalArgumentException("quoted reply");
            },
            TimeUnit.SECONDS.toNanos(1)),
        Runnable::run);
  }

  @Test
  void whatTheRunnerThrowsIsLoggedOnceWithAndWithoutAListener() throws Exception {
    var invocation = new Invocation(temp.resolve("ae"), temp, List.of("--json", "fmt", "--check"));
    for (var listener : new StreamingRunner.Listener[] {null, LISTENER}) {
      var log = new CapturedLog();

      assertThrows(IllegalArgumentException.class, () -> refusing().run(invocation, listener));

      var entry = only(log);
      assertTrue(entry.contains("ae fmt ended with StartupFailure"), entry);
      assertFalse(entry.contains("quoted reply"), entry);
    }
  }

  @Test
  void whatTheRunnerThrowsAfterTheInspectionIsLoggedOnce() throws Exception {
    var root = world();
    var engine = engine("cat inspection");
    var world =
        assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(engine, root));
    var invocation =
        FetchRegistry.invocation(engine, root, temp.resolve("servers.json"), "sandbox")
            .inWorld(world);
    var log = new CapturedLog();

    var result = refusing().fetch(invocation, LISTENER);

    assertInstanceOf(ProcessRunner.StartupFailure.class, result);
    var entry = only(log);
    assertFalse(entry.contains("world inspection"), entry);
    assertFalse(entry.contains("quoted reply"), entry);
  }

  /// A failed inspection's reason can come from the Engine's reply, so only its stage is logged.
  @Test
  void aFailedInspectionIsLoggedWithoutItsReason() throws Exception {
    var root = world();
    var good = engine("cat inspection");
    var world = assertInstanceOf(WorldInspection.World.class, new WorldInspect().read(good, root));
    var invocation =
        FetchRegistry.invocation(
                engine("echo 'quoted reply'"), root, temp.resolve("servers.json"), "sandbox")
            .inWorld(world);
    var log = new CapturedLog();

    var result = refusing().fetch(invocation, LISTENER);

    var failure = assertInstanceOf(ProcessRunner.StartupFailure.class, result);
    var entry = only(log);
    assertTrue(entry.contains(": world inspection"), entry);
    assertFalse(entry.contains(String.valueOf(failure.cause().getMessage())), entry);
  }

  private Path world() throws IOException {
    var root = Files.createDirectory(temp.toRealPath().resolve("hall"));
    Files.createFile(root.resolve("world.ae"));
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(
        root.resolve("inspection"),
        """
        {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
        """);
    return root;
  }

  private Engine engine(String script) throws IOException {
    var executable = Files.createTempFile(temp.toRealPath(), "ae", "");
    Files.writeString(executable, "#!/bin/sh\n" + script + "\n");
    assertTrue(executable.toFile().setExecutable(true));
    return Engine.of(executable);
  }

  private static String only(CapturedLog log) throws InterruptedException {
    var entries = log.from(CommandLog.class);
    assertEquals(1, entries.size(), entries::toString);
    return entries.getFirst();
  }
}
