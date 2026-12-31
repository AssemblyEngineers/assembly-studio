package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HeldSolverCatalogTest {
  @TempDir Path temporary;

  @Test
  void theRelayExitsWithTheEngineWhileStudioKeepsItsInputOpen() throws Exception {
    var relay = start("exit 7");
    try {
      assertTrue(relay.waitFor(5, TimeUnit.SECONDS), "The relay waited for Studio to close stdin");
      assertEquals(7, relay.exitValue());
    } finally {
      relay.destroyForcibly();
    }
  }

  @Test
  void closingStudioInputStopsTheEngineAndTheRelay() throws Exception {
    var relay = start("exec cat");
    try {
      SwingTestSignals.awaitState(
          () -> relay.children().findFirst().isPresent(), "the relay to start the Engine", 5);
      var child = relay.children().findFirst().orElseThrow();
      relay.getOutputStream().close();
      assertTrue(relay.waitFor(5, TimeUnit.SECONDS), "The relay did not stop on EOF");
      assertFalse(child.isAlive(), "The Engine outlived the relay");
    } finally {
      relay.descendants().forEach(ProcessHandle::destroyForcibly);
      relay.destroyForcibly();
    }
  }

  private Process start(String script) throws Exception {
    var engine = Files.writeString(temporary.resolve("engine"), "#!/bin/sh\n" + script + "\n");
    Files.setPosixFilePermissions(engine, PosixFilePermissions.fromString("rwx------"));
    var launcher = new HeldSolverCatalog(temporary.resolve("catalog")).launcher(engine);
    return new ProcessBuilder(launcher.toString(), "serve").start();
  }
}
