package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.MAC)
class LauncherLogsTest {
  @TempDir Path temporary;

  @Test
  void secondLaunchPreservesFirstLogAndRotationKeepsTheLatestLink() throws Exception {
    var root = temporary.resolve("fixture checkout");
    var script = root.resolve("build/install/assembly-studio/bin/assembly-studio");
    Files.createDirectories(script.getParent());
    Files.writeString(
        script,
        "#!/bin/sh\nprintf 'stdout:%s\\n' \"$RUN_ID\"\nprintf 'stderr:%s\\n' \"$RUN_ID\" >&2\n");
    assertTrue(script.toFile().setExecutable(true));
    var logs = Files.createDirectory(root.resolve("Studio logs"));
    var latest = logs.resolve("runtime.log");
    var executable = root.resolve("launch");
    var compiler =
        new ProcessBuilder(
                "clang",
                "-O2",
                "-Wall",
                "-Werror",
                "-DSTUDIO_REPO=\"" + root + "\"",
                "-DSTUDIO_JAVA_HOME=\"" + System.getProperty("java.home") + "\"",
                "-DSTUDIO_LOG=\"" + latest + "\"",
                "-o",
                executable.toString(),
                Path.of(System.getProperty("studio.root"), "tools/macos-app/launcher.c").toString())
            .inheritIO()
            .start();
    assertTrue(compiler.waitFor(15, TimeUnit.SECONDS));
    assertEquals(0, compiler.exitValue());

    var first = launch(executable, latest, 1);
    var second = launch(executable, latest, 2);
    assertNotEquals(first, second);
    assertTrue(Files.readString(first).contains("stdout:1\n"));
    for (int run = 3; run <= 13; run++) launch(executable, latest, run);
    try (var entries = Files.list(logs)) {
      assertEquals(
          11,
          entries.filter(entry -> entry.getFileName().toString().startsWith("runtime-")).count());
    }
    assertTrue(Files.readString(latest).contains("stdout:13\n"));
  }

  private static Path launch(Path executable, Path latest, int id) throws Exception {
    var launcher = new ProcessBuilder(executable.toString());
    launcher.environment().put("RUN_ID", Integer.toString(id));
    var process = launcher.start();
    assertTrue(process.waitFor(5, TimeUnit.SECONDS));
    assertEquals(0, process.exitValue());
    assertTrue(Files.isSymbolicLink(latest));
    var log = latest.toRealPath();
    assertTrue(log.getFileName().toString().endsWith("Z-" + process.pid() + ".log"));
    var recorded = Files.readString(log);
    assertTrue(recorded.contains("stage=native-entry"));
    assertTrue(recorded.contains("stdout:" + id + "\n"));
    assertTrue(recorded.contains("stderr:" + id + "\n"));
    return log;
  }
}
