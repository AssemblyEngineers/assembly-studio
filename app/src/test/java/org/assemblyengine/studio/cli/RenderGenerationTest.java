package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderGenerationTest {
  @TempDir Path temp;
  private static final String PLAN = "p-5160af9d302b9546";

  @Test
  void fixesArgumentsAndRejectsInvalidInputs() {
    var invocation =
        RenderGeneration.invocation(
            Path.of("/ae"), temp, PLAN, "assets/client.jar", "iso", "change");
    assertEquals(
        List.of(
            "--json",
            "render",
            PLAN,
            "--assets",
            "assets/client.jar",
            "--view",
            "iso",
            "--image",
            "change"),
        invocation.arguments());
    assertEquals(
        "/abs/assets.zip",
        RenderGeneration.invocation(Path.of("/ae"), temp, PLAN, "/abs/assets.zip", "iso", "change")
            .arguments()
            .get(4));
    for (String assets :
        List.of("", "/", "//x", "/x/../y", "../x", "x/../y", "x//y", "C:/x", "x\\y"))
      assertThrows(
          IllegalArgumentException.class,
          () -> RenderGeneration.invocation(Path.of("/ae"), temp, PLAN, assets, "iso", "change"));
    assertThrows(
        IllegalArgumentException.class,
        () -> RenderGeneration.invocation(Path.of("/ae"), temp, "p-bad", "x", "iso", "change"));
    assertThrows(
        IllegalArgumentException.class,
        () -> RenderGeneration.invocation(Path.of("/ae"), temp, PLAN, "x", "../iso", "change"));
    assertThrows(
        IllegalArgumentException.class,
        () -> RenderGeneration.invocation(Path.of("/ae"), temp, PLAN, "x", "iso", "other"));
    assertTrue(
        new RenderGeneration()
            .run(
                new Invocation(
                    Path.of("/ae"),
                    temp,
                    List.of(
                        "--json",
                        "render",
                        PLAN,
                        "--assets",
                        "x",
                        "--view",
                        "iso",
                        "--image",
                        "change",
                        "extra")))
            .summary()
            .contains("Invalid"));
  }

  @Test
  void retainsFailureEvidence() {
    var evidence =
        new ProcessRunner.Evidence(OptionalInt.of(3), new byte[] {'o'}, new byte[] {'e'});
    var report =
        RenderGeneration.report(
            new ProcessRunner.Cancelled(evidence, ProcessLifecycleFixtures.exited()),
            PLAN,
            "iso",
            "change");
    assertTrue(report.summary().contains("exit 3"));
    assertTrue(report.summary().contains("render files may have been partially changed"));
    assertEquals("o", report.stdout());
    assertEquals("e", report.stderr());
    var bad =
        RenderGeneration.report(
            new ProcessRunner.Nonzero(2, "bad", "diagnostic", ProcessLifecycleFixtures.exited()),
            PLAN,
            "iso",
            "change");
    assertTrue(bad.summary().contains("The engine returned an unreadable result"));
    assertTrue(bad.summary().contains("Inspect them before retrying"));
    assertEquals("bad", bad.stdout());
    assertEquals("diagnostic", bad.stderr());
  }

  @Test
  void reportsEachEngineOutcomeAndPreservesEvidence() {
    String start =
        "{\"event\":\"started\",\"command\":\"render\",\"plan_id\":\""
            + PLAN
            + "\",\"view\":\"iso\",\"image\":\"change\"}\n";
    String finding = "{\"code\":\"AE7001\",\"cause\":\"no_cells\",\"message\":\"No cells\"}";
    String[] terminal = {
      "{\"event\":\"finished\",\"findings\":[],\"path\":\".ae/plans/"
          + PLAN
          + "/renders/iso.change.png\"}\n",
      "{\"event\":\"finished\",\"findings\":[" + finding + "]}\n",
      "{\"event\":\"refused\",\"findings\":[" + finding + "]}\n",
      "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"invariant\":\"broken\",\"message\":\"error\"}}\n",
      "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"x\",\"message\":\"error\"}}\n"
    };
    String[] expected = {
      "saved plan, not the world now",
      "Render unavailable",
      "Render refused",
      "Engine error",
      "File error"
    };
    int[] exits = {0, 0, 1, 3, 4};
    for (int i = 0; i < terminal.length; i++) {
      String stdout = start + terminal[i];
      ProcessRunner.Result result =
          exits[i] == 0
              ? new ProcessRunner.Completed(stdout, "diagnostic", ProcessLifecycleFixtures.exited())
              : new ProcessRunner.Nonzero(
                  exits[i], stdout, "diagnostic", ProcessLifecycleFixtures.exited());
      var report = RenderGeneration.report(result, PLAN, "iso", "change");
      assertTrue(report.summary().contains(expected[i]), report.summary());
      assertEquals(i != 0, report.summary().contains("partially changed"));
      assertTrue(report.summary().contains("exit " + exits[i]));
      assertEquals(stdout, report.stdout());
      assertEquals("diagnostic", report.stderr());
      if (i == 1 || i == 2) assertTrue(report.summary().contains("AE7001"));
    }
  }

  @Test
  void rejectsForgedCommandsInvalidPathsAndEdt() throws Exception {
    Path executable = temp.resolve("ae");
    Files.writeString(executable, "not executable code");
    assertTrue(executable.toFile().setExecutable(true));
    var generation = new RenderGeneration();
    var invocation =
        RenderGeneration.invocation(executable, temp, PLAN, "assets.zip", "iso", "change");
    SwingUtilities.invokeAndWait(
        () -> assertTrue(generation.run(invocation).summary().contains("event dispatch thread")));
    assertTrue(generation.run(null).summary().contains("Choose a command before running"));
    assertFalse(generation.run(null).summary().contains("partially changed"));
    assertTrue(
        generation
            .run(
                RenderGeneration.invocation(
                    temp.resolve("missing"), temp, PLAN, "x", "iso", "change"))
            .summary()
            .contains("executable"));
    assertTrue(
        generation
            .run(
                RenderGeneration.invocation(
                    executable, temp.resolve("missing"), PLAN, "x", "iso", "change"))
            .summary()
            .contains("working directory"));
    for (List<String> args :
        List.of(
            List.of(
                "--json", "render", PLAN, "--assets", "../x", "--view", "iso", "--image", "change"),
            List.of("--json", "render", PLAN, "--assets", "x", "--view", "iso", "--image", "wrong"),
            List.of(
                "--json", "render", PLAN, "--asset", "x", "--view", "iso", "--image", "change"))) {
      assertTrue(
          generation.run(new Invocation(executable, temp, args)).summary().contains("Invalid"));
    }
  }
}
