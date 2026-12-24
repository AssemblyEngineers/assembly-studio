package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineCheckTest {
  @TempDir Path directory;

  /// An `ae` that is a shell script, so the check runs a real process.
  private Engine engine(Path folder, String body) throws IOException {
    Files.createDirectories(folder);
    var program = folder.resolve("ae");
    Files.writeString(program, "#!/bin/sh\n" + body + "\n");
    program.toFile().setExecutable(true);
    return Engine.of(program);
  }

  @Test
  void anEngineThatDescribesItselfIsReadyAndNamesItsBuild() throws Exception {
    var engine = engine(directory.resolve("runtime"), "echo 'Usage: ae [--json] COMMAND'");
    Files.writeString(
        directory.resolve("runtime/candidate.json"),
        """
        {"source_revision": "49eb097c0eece552552257e7b883bb5b04785b5f",
         "status": "local integration build, not a supported runtime"}
        """);

    var result = EngineCheck.run(engine);

    assertTrue(result.ready(), String.valueOf(result));
    assertEquals("Build 49eb097c0, local integration build", result.version());
    assertNull(result.problem());
    assertNull(result.fix());
  }

  @Test
  void aVersionFileInTheInstallFolderAboveBinIsTheVersion() throws Exception {
    var engine = engine(directory.resolve("install/bin"), "echo 'Usage: ae COMMAND'");
    Files.writeString(directory.resolve("install/VERSION"), "1.4.2\nignored\n");

    var result = EngineCheck.run(engine);

    assertTrue(result.ready());
    assertEquals("1.4.2", result.version());
  }

  @Test
  void aReleasedEngineIsAskedForItsVersion() throws Exception {
    var body = "if [ \"$1\" = --version ]; then echo 'ae 0.5.0'; else echo 'Usage: ae COMMAND'; fi";

    var result = EngineCheck.run(engine(directory.resolve("released"), body));

    assertTrue(result.ready());
    assertEquals("0.5.0", result.version());
  }

  @Test
  void anEngineThatSaysNothingOfItsVersionIsStillReady() throws Exception {
    var result = EngineCheck.run(engine(directory.resolve("plain"), "echo 'Usage: ae COMMAND'"));

    assertTrue(result.ready());
    assertNull(result.version());
  }

  @Test
  void anEngineThatStopsWithAnErrorSaysSoAndKeepsTheExactOutput() throws Exception {
    var result =
        EngineCheck.run(engine(directory.resolve("broken"), "echo 'no runtime' >&2\nexit 3"));

    assertFalse(result.ready());
    assertEquals(
        "The program stopped with an error when Studio asked it for help.", result.problem());
    assertEquals("Choose the ae program of an installed engine.", result.fix());
    assertTrue(result.details().contains("Exit code 3"));
    assertTrue(result.details().contains("no runtime"));
  }

  @Test
  void aProgramThatIsNotTheEngineIsRefusedEvenWhenItRuns() throws Exception {
    var result = EngineCheck.run(engine(directory.resolve("other"), "echo 'hello'"));

    assertFalse(result.ready());
    assertEquals(
        "This program is not the Assembly engine. It did not describe itself as ae.",
        result.problem());
    assertNotNull(result.fix());
  }

  @Test
  void aProgramThatDoesNotAnswerInTimeIsStopped() throws Exception {
    var engine = engine(directory.resolve("slow"), "sleep 30");
    long start = System.nanoTime();

    var result = EngineCheck.run(engine, Duration.ofMillis(400));

    assertFalse(result.ready());
    assertTrue(result.problem().startsWith("The program did not answer within"), result.problem());
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 15, "stopped promptly");
  }
}
