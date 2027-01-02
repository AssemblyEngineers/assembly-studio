package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineTest {
  @TempDir Path directory;

  @Test
  void acceptsAnExecutableOrItsFolderAndUsesItsRealPath() throws IOException {
    var folder = Files.createDirectory(directory.resolve("engine with spaces"));
    var executable = executable(folder.resolve("ae"));
    var link = Files.createSymbolicLink(directory.resolve("chosen-ae"), executable);
    var expected = executable.toRealPath();

    assertEquals(expected, Engine.of(folder).executable());
    assertEquals(expected, Engine.of(executable).executable());
    assertEquals(expected, Engine.of(link).executable());
    assertEquals("engine with spaces", Engine.of(link).name());
  }

  @Test
  void rejectsMissingNonExecutableAndNonFileChoices() throws IOException {
    var empty = Files.createDirectory(directory.resolve("empty"));
    var notExecutable = Files.writeString(directory.resolve("not-executable"), "not a program");
    assertTrue(notExecutable.toFile().setExecutable(false, false));
    var notFile = Files.createDirectory(directory.resolve("not-a-file"));
    Files.createDirectory(notFile.resolve("ae"));

    assertThrows(IllegalArgumentException.class, () -> Engine.of(null));
    assertThrows(IllegalArgumentException.class, () -> Engine.of(directory.resolve("missing")));
    assertThrows(IllegalArgumentException.class, () -> Engine.of(empty));
    assertThrows(IllegalArgumentException.class, () -> Engine.of(notExecutable));
    assertThrows(IllegalArgumentException.class, () -> Engine.of(notFile));
    assertThrows(IllegalArgumentException.class, () -> new Engine(Path.of("relative/ae")));
  }

  @Test
  void passesOnOnlyTheSettingOfTheEnginesLog() {
    var fixed = Map.of("PATH", "/usr/bin:/bin", "LANG", "C", "LC_ALL", "C", "TZ", "UTC");
    var shell =
        Map.of("PATH", "/shell", "TZ", "Asia/Tokyo", "LANG", "de_DE", "XDG_STATE_HOME", "/state");
    assertEquals(fixed, Engine.environment(shell));

    var withLog = new HashMap<>(shell);
    withLog.put("AE_LOG", "off");
    var expected = new HashMap<>(fixed);
    expected.put("AE_LOG", "off");
    assertEquals(expected, Engine.environment(withLog));
  }

  @Test
  void doesNotAllowChangesToTheEnvironment() {
    var engine = new Engine(directory.resolve("ae"));

    assertEquals(Engine.environment(System.getenv()), engine.environment());
    assertThrows(
        UnsupportedOperationException.class, () -> engine.environment().put("JAVA_HOME", "/jdk"));
  }

  @Test
  void bindsAnInvocationToTheEngineWithoutChangingDirectoryOrArguments() {
    var engine = new Engine(directory.resolve("chosen-engine").resolve("ae"));
    var site = directory.resolve("site with spaces");
    var original =
        new Invocation(directory.resolve("previous-ae"), site, List.of("--json", "fmt", "--check"));

    var bound = original.with(engine);

    assertEquals(engine.executable(), bound.executable());
    assertEquals(original.directory(), bound.directory());
    assertEquals(original.arguments(), bound.arguments());
    assertSame(engine, bound.engine());
    assertThrows(
        IllegalArgumentException.class,
        () -> new Invocation(original.executable(), site, original.arguments(), engine));
  }

  @Test
  void theProcessLauncherReceivesExactlyTheFixedEngineEnvironment() throws IOException {
    var engine = Engine.of(executable(directory.resolve("stand-in ae")));
    var invocation =
        new Invocation(engine.executable(), directory, List.of("--json", "fmt", "--check"))
            .with(engine);
    var captured = new AtomicReference<ProcessBuilder>();
    var intercepted = new IOException("Launch intercepted by the test");
    var runner =
        new ProcessRunner(
            1000,
            builder -> {
              captured.set(builder);
              throw intercepted;
            },
            TimeUnit.SECONDS.toNanos(1));

    var result = assertInstanceOf(ProcessRunner.StartupFailure.class, runner.run(invocation));

    assertSame(intercepted, result.cause());
    assertNotNull(captured.get());
    assertEquals(Engine.environment(System.getenv()), captured.get().environment());
    assertEquals(
        List.of(engine.executable().toString(), "--json", "fmt", "--check"),
        captured.get().command());
    assertEquals(directory.toFile(), captured.get().directory());
  }

  private static Path executable(Path path) throws IOException {
    Files.writeString(path, "stand-in engine, never launched\n");
    assertTrue(path.toFile().setExecutable(true));
    return path;
  }
}
