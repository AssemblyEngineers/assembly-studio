package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.TestEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Even an installed Engine with the notice enabled must stay silent when Studio runs it.
class RealUpdateNoticeTest {
  @TempDir Path home;

  @Test
  void neitherAPlainVersionProbeNorAJsonCommandStartsTheDailyCheck() throws IOException {
    var engine = installedEngine();
    var probe = new Invocation(engine.executable(), home, List.of("--version"), engine);
    var version = output(runner().run(probe));
    assertTrue(version.strip().matches("ae \\S+"), version);
    var empty = Files.createDirectory(home.resolve("empty"));
    var inspection =
        output(runner().inspect(engine.executable(), empty, engine.environment(), true));
    assertTrue(inspection.strip().startsWith("{") && inspection.strip().endsWith("}"), inspection);

    // The Engine records the day before asking for releases, even if the request fails.
    try (var files = Files.walk(home)) {
      assertFalse(
          files.anyMatch(path -> path.endsWith("update-check.json")),
          "Studio started the daily update check.");
    }
  }

  private ProcessRunner runner() {
    var java = TestEngine.runtime().resolve("jdk/bin/java");
    return new ProcessRunner(
        64 * 1024,
        builder -> {
          builder.environment().put("HOME", home.toString());
          builder.environment().put("TEST_JAVA", java.toString());
          return builder.start();
        },
        TimeUnit.SECONDS.toNanos(3));
  }

  private static String output(ProcessRunner.Result result) {
    var completed = assertInstanceOf(ProcessRunner.Completed.class, result);
    assertEquals("", completed.stderr());
    return completed.stdout();
  }

  /// Use the actual launcher and libraries. A package under Cellar qualifies for the notice. Give
  /// the JVM a private home and the stderr flag a terminal launcher sets. Only Studio's pipes keep
  /// the plain command from qualifying. A local address keeps a regression offline.
  private Engine installedEngine() throws IOException {
    var runtime = TestEngine.runtime();
    var folder = Files.createDirectories(home.resolve("Cellar/ae"));
    Files.copy(runtime.resolve("ae"), folder.resolve("ae"));
    Files.createSymbolicLink(folder.resolve("lib"), runtime.resolve("lib"));
    var jdk = Files.createDirectory(folder.resolve("jdk"));
    for (var name : List.of("lib", "conf"))
      Files.createSymbolicLink(jdk.resolve(name), runtime.resolve("jdk").resolve(name));
    var java = Files.createDirectory(jdk.resolve("bin")).resolve("java");
    Files.writeString(
        java,
        """
        #!/bin/sh
        unset CI
        export AE_LOG=off AE_RELEASES=http://127.0.0.1:1/releases.json
        exec "$TEST_JAVA" -Duser.home="$HOME" -Djava.home="$HOME/Cellar/ae/jdk" \\
          -Dae.stderr.terminal=true "$@"
        """);
    assertTrue(java.toFile().setExecutable(true));
    return Engine.of(folder);
  }
}
