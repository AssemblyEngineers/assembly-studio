package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.MAC)
class LauncherLogsTest {
  @TempDir Path temporary;

  private Path logs;
  private Path latest;
  private Path executable;

  @BeforeEach
  void compileLauncher() throws Exception {
    var root = temporary.resolve("fixture checkout");
    var script = root.resolve("build/install/assembly-studio/bin/assembly-studio");
    Files.createDirectories(script.getParent());
    Files.writeString(
        script,
        "#!/bin/sh\nprintf 'stdout:%s\\n' \"$RUN_ID\"\nprintf 'stderr:%s\\n' \"$RUN_ID\" >&2\n"
            + "test \"$STUDIO_LAUNCH_LOG_PID\" = $$ && echo 'told Studio'\n");
    assertTrue(script.toFile().setExecutable(true));
    logs = Files.createDirectory(root.resolve("Studio logs"));
    latest = logs.resolve("runtime.log");
    executable = root.resolve("launch");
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
  }

  @Test
  void secondLaunchPreservesFirstLogAndRotationKeepsTheLatestLink() throws Exception {
    var first = launch(1);
    var second = launch(2);
    assertNotEquals(first, second);
    assertTrue(Files.readString(first).contains("stdout:1\n"));
    for (int run = 3; run <= 13; run++) launch(run);
    try (var entries = Files.list(logs)) {
      assertEquals(
          11,
          entries.filter(entry -> entry.getFileName().toString().startsWith("runtime-")).count());
    }
    assertTrue(Files.readString(latest).contains("stdout:13\n"));
  }

  @Test
  void logsThatAreTooOldOrTooLargeAreDeleted() throws Exception {
    var large = finished("20260101T000000.000000001Z");
    try (var file = new RandomAccessFile(large.toFile(), "rw")) {
      file.setLength(50_000_001);
    }
    var old = finished("20260101T000000.000000002Z");
    assertTrue(old.toFile().setLastModified(System.currentTimeMillis() - 15L * 24 * 3_600_000));
    var recent = finished("20260101T000000.000000003Z");

    launch(1);

    assertTrue(Files.exists(recent));
    assertFalse(Files.exists(old));
    assertFalse(Files.exists(large));
  }

  @Test
  void theLogFromBeforeEachLaunchHadItsOwnIsTheFirstToGo() throws Exception {
    try (var file = new RandomAccessFile(logs.resolve("runtime-legacy.log").toFile(), "rw")) {
      file.setLength(50_000_001);
    }
    var recent = finished("20260101T000000.000000001Z");

    launch(1);

    assertTrue(Files.exists(recent));
    assertFalse(Files.exists(logs.resolve("runtime-legacy.log")));
  }

  /// The log of a launch whose process no longer runs: no process has this id.
  private Path finished(String time) throws Exception {
    return Files.createFile(logs.resolve("runtime-" + time + "-999999999.log"));
  }

  private Path launch(int id) throws Exception {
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
    assertTrue(recorded.contains("told Studio"));
    assertTrue(recorded.contains("stdout:" + id + "\n"));
    assertTrue(recorded.contains("stderr:" + id + "\n"));
    return log;
  }
}
