package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.ProcessAssertions.assertCompletedLifecycle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplyDryRunScopeTest {
  private static final String PLAN = "p-fe382d16b3d2088e";
  private static final String PREFIX = "p-fe382";
  private static final String EVENTS =
      """
      {"event":"started","command":"apply","server":"sandbox","plan_id":"%s"}
      {"event":"finished","plan_id":"%s","cells":3}
      """
          .formatted(PREFIX, PLAN);

  @Test
  void identifiesAStageOnlyIfTheSavedScopeSurvivesTheCommand(@TempDir Path directory)
      throws Exception {
    var site = directory.toRealPath();
    var plan =
        Path.of(
                "src/test/resources/mutation-evidence/plan-directory/staged-door-and-floor/.ae/plans")
            .resolve(PLAN);
    try (var files = Files.walk(plan)) {
      for (var file : files.toList()) {
        var target = site.resolve(".ae/plans").resolve(PLAN).resolve(plan.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var executable = site.resolve("ae");
    writeCommand(executable, "");
    var command =
        ApplyDryRun.invocation(executable, site, site.resolve("servers.json"), "sandbox", PREFIX);
    var stable = new ApplyDryRun().run(command);
    assertEquals(DryRunScope.passed(3, new DryRunScope.Staged(0, 2)), stable.headline());

    writeCommand(executable, "mv '.ae/plans/" + PLAN + "/stages.json' stages-before-run.json\n");
    var changed = new ApplyDryRun().run(command);
    assertTrue(Files.isRegularFile(site.resolve("stages-before-run.json")));
    assertEquals(DryRunScope.passed(3, new DryRunScope.Unknown()), changed.headline());
    assertEquals(new CommandReport.DryRun(3), changed.observation());
    assertEquals(EVENTS, changed.stdout());
    // The mv child in the second launch can exit between samples.
    assertCompletedLifecycle(stable.lifecycle());
    assertCompletedLifecycle(changed.lifecycle());
  }

  private static void writeCommand(Path executable, String change) throws Exception {
    Files.writeString(
        executable, "#!/bin/sh\nset -eu\n" + change + "printf '%s' '" + EVENTS + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
  }
}
