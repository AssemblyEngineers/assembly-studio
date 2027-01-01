package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Runs programs of their own, because a process starts its log only once.
class StudioLogTest {
  private record Ended(int exit, String output, String errors) {}

  @TempDir Path home;

  @ParameterizedTest
  @ValueSource(strings = {"main", "events"})
  void anUncaughtExceptionDuringStartIsInTheLogAndStillPrinted(String thread) throws Exception {
    var ended = run(StudioLogProgram.class.getName(), thread);

    var failure = "java.lang.IllegalStateException: no first window";
    assertEquals(thread.equals("main") ? 1 : 0, ended.exit());
    assertEquals("", ended.output());
    assertTrue(ended.errors().startsWith("Exception in thread \""), ended.errors());
    assertTrue(ended.errors().lines().findFirst().orElseThrow().endsWith("\" " + failure));
    var log = log();
    assertTrue(log.contains("Studio started with Java"), log);
    assertTrue(log.contains(failure), log);
    assertTrue(log.contains("at " + StudioLogProgram.class.getName()), log);
  }

  @Test
  void aFolderThatCannotBeMadeChangesNothing() throws Exception {
    // A file stands where every system's log folder would go.
    for (var name : List.of("Library", ".local", "AppData")) Files.createFile(home.resolve(name));

    var ended = run(StudioLogProgram.class.getName(), "main");

    assertEquals(1, ended.exit());
    assertEquals("", ended.output());
    assertTrue(ended.errors().startsWith("Exception in thread \"main\" "), ended.errors());
    assertEquals(1, ended.errors().lines().filter(line -> !line.startsWith("\tat ")).count());
  }

  private Ended run(String... program) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true",
                "-Duser.home=" + home,
                "-cp",
                System.getProperty("java.class.path")));
    command.addAll(List.of(program));
    var output = Files.createTempFile(home, "output", ".txt");
    var errors = Files.createTempFile(home, "errors", ".txt");
    var builder =
        new ProcessBuilder(command).redirectOutput(output.toFile()).redirectError(errors.toFile());
    // Each of these would lead the log out of the test's home folder.
    builder.environment().keySet().removeAll(List.of("XDG_STATE_HOME", "LOCALAPPDATA"));
    var process = builder.start();
    try {
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the program did not end");
    } finally {
      process.destroyForcibly();
    }
    return new Ended(process.exitValue(), Files.readString(output), Files.readString(errors));
  }

  private String log() throws IOException {
    try (var files = Files.walk(home)) {
      var logs = files.filter(path -> path.toString().endsWith(".log")).toList();
      assertEquals(1, logs.size(), logs.toString());
      assertTrue(logs.getFirst().getFileName().toString().startsWith("studio-"));
      return Files.readString(logs.getFirst());
    }
  }
}
