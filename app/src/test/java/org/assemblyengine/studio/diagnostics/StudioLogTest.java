package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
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
    var ended = run(Map.of(), java(thread));

    var failure = "java.lang.IllegalStateException: no first window";
    assertEquals(thread.equals("main") ? 1 : 0, ended.exit());
    assertEquals("", ended.output());
    assertTrue(ended.errors().startsWith("Exception in thread \""), ended.errors());
    assertTrue(ended.errors().lines().findFirst().orElseThrow().endsWith("\" " + failure));
    var log = log();
    assertTrue(log.contains("Studio started with Java"), log);
    // The class and the frames say what failed. A message can quote what the log must not keep.
    assertTrue(log.contains("java.lang.IllegalStateException"), log);
    assertTrue(log.contains("at " + StudioLogProgram.class.getName()), log);
    assertFalse(log.contains("no first window"), log);
  }

  @Test
  void aSlowDispatchStaysOutOfTheLogAndAFreezeIsInIt() throws Exception {
    var ended = run(Map.of(), java("stalls"));

    assertEquals(0, ended.exit(), ended.errors());
    var log = log();
    for (var text : List.of("EDT blocked ", "EDT recovered after ")) {
      assertTrue(
          log.lines().anyMatch(line -> line.contains(" WARN ") && line.contains(text)),
          () -> text + " is missing in " + log);
    }
    assertTrue(log.contains("Studio launch pid="), log);
    assertFalse(log.contains("blocksOver16ms"), log);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void anAppInsideTheHomeFolderIsLoggedWithoutTheNameOfThatFolder() throws Exception {
    // The system reports a program's real path, and a temporary folder can be behind a link.
    home = home.toRealPath();
    var installed = Path.of(System.getProperty("java.home"));
    var app = home.resolve("Applications/Assembly Studio.app/Contents/Home");
    Files.createDirectories(app.resolve("bin"));
    for (var part : List.of("lib", "conf")) {
      Files.createSymbolicLink(app.resolve(part), installed.resolve(part));
    }
    var program = app.resolve("bin/java");
    Files.copy(installed.resolve("bin/java"), program, StandardCopyOption.COPY_ATTRIBUTES);
    var command = new ArrayList<>(java("launches"));
    command.set(0, program.toString());

    var ended = run(Map.of(), command);

    assertEquals(0, ended.exit(), ended.errors());
    var log = log();
    var shown = " java=~/Applications/Assembly Studio.app/Contents/Home/bin/java ";
    assertTrue(log.contains(shown), log);
    assertFalse(log.contains(home.toString()), log);
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void whatAStudioFromTheMacLauncherPrintsIsOnlyInTheLogAndMasked() throws Exception {
    // The launcher's own file is in it.
    Files.createDirectories(home.resolve("Library/Logs/Assembly Studio"));

    var ended = launched("prints");

    assertEquals(1, ended.exit());
    assertEquals("", ended.output());
    assertEquals(1, ended.errors().lines().count(), ended.errors());
    assertTrue(ended.errors().startsWith("The log has started."), ended.errors());
    assertFalse(ended.errors().contains(home.toString()), ended.errors());
    var log = log();
    for (var text :
        List.of(
            "out ~/",
            "err password=[removed]",
            "logger ~/",
            "in ~/",
            "trace ~/",
            "split token",
            "number 7",
            "stdout: 8")) {
      assertTrue(log.contains(text), () -> text + " is missing in " + log);
    }
    assertFalse(log.contains(home.toString()), log);
    assertFalse(log.contains("made-up-key"), log);
    // Logged once and not also printed, which would have put the message in the log.
    assertEquals(1, log.split("Nothing caught this exception", -1).length - 1, log);
    assertFalse(log.contains("no first window"), log);
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aLauncherWithoutAStudioLogKeepsTheCause() throws Exception {
    Files.createFile(home.resolve("Library"));

    var ended = launched("main");

    assertEquals(1, ended.exit());
    assertTrue(ended.errors().startsWith("Exception in thread \"main\" "), ended.errors());
  }

  @Test
  void aProgramThatInheritsTheLaunchersVariablePrintsAsUsual() throws Exception {
    var ended = run(Map.of("STUDIO_LAUNCH_LOG_PID", "1"), java("prints"));

    assertTrue(ended.output().startsWith("out "), ended.output());
    assertTrue(ended.errors().contains("Exception in thread \"main\" "), ended.errors());
  }

  @Test
  void aFolderThatCannotBeMadeChangesNothing() throws Exception {
    // A file stands where every system's log folder would go.
    for (var name : List.of("Library", ".local", "AppData")) Files.createFile(home.resolve(name));

    var ended = run(Map.of(), java("main"));

    assertEquals(1, ended.exit());
    assertEquals("", ended.output());
    assertTrue(ended.errors().startsWith("Exception in thread \"main\" "), ended.errors());
    assertEquals(1, ended.errors().lines().filter(line -> !line.startsWith("\tat ")).count());
  }

  /// Runs the program as the Mac launcher does: in the process whose id the variable holds.
  private Ended launched(String argument) throws Exception {
    var command =
        new ArrayList<>(
            List.of("/bin/sh", "-c", "STUDIO_LAUNCH_LOG_PID=$$ exec \"$@\"", "launcher"));
    command.addAll(java(argument));
    return run(Map.of(), command);
  }

  private List<String> java(String argument) {
    return List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-Djava.awt.headless=true",
        "-Duser.home=" + home,
        "-cp",
        System.getProperty("java.class.path"),
        StudioLogProgram.class.getName(),
        argument);
  }

  private Ended run(Map<String, String> variables, List<String> command) throws Exception {
    var output = Files.createTempFile(home, "output", ".txt");
    var errors = Files.createTempFile(home, "errors", ".txt");
    var builder =
        new ProcessBuilder(command).redirectOutput(output.toFile()).redirectError(errors.toFile());
    // Each of these would lead the log out of the test's home folder.
    builder
        .environment()
        .keySet()
        .removeAll(List.of("XDG_STATE_HOME", "LOCALAPPDATA", "STUDIO_LAUNCH_LOG_PID"));
    builder.environment().putAll(variables);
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
