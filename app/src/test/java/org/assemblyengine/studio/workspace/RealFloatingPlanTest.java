package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A plan that leaves blocks floating opens for review. The Engine plans a door over nothing: it
/// warns with `AE4091`, writes `floating.json` beside the plan and lets the plan through.
class RealFloatingPlanTest {
  private static final Path CASE =
      Path.of("src/test/resources/contracts/plan-directory/door-in-air");

  private static final List<FindingCells.Cell> DOOR =
      List.of(new FindingCells.Cell(5, 1, 1), new FindingCells.Cell(5, 2, 1));

  @TempDir Path temporary;

  @Test
  void aPlanWithADoorInTheAirOpensForReview() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "Use the pinned engine");
    var site = WorldServeFixture.convert(ae, copySite());
    var scope = WorldServeFixture.scope(ae, site);
    var planned = plan(ae, site);

    var reported = planned.findings().stream().filter(f -> f.code().equals("AE4091")).toList();
    assertEquals(1, reported.size(), planned.findings().toString());
    assertEquals(DOOR, reported.getFirst().cells().cells());
    assertTrue(Files.exists(site.resolve(planned.path()).resolve("floating.json")));
    var inspected = PlanInspection.inspect(scope.world(), planned.planId());
    assertEquals(PlanInspection.Status.UNVERIFIED, inspected.status(), inspected.reason());
    assertFalse(inspected.manifest().blocking());

    var model = DemoSite.openWorld(scope.inspection());
    var preferences =
        new StudioPreferences(
            Files.createDirectories(temporary.resolve("state")).resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      // The camera frames nothing until the 3D view has a size.
      edt(() -> {
        view.setSize(1200, 800);
        WorkspaceModesTest.layoutAll(view);
        return null;
      });
      var live =
          await(
              () ->
                  edt(() ->
                      Findings.of(model, Findings.Source.LIVE_AND_PLAN).stream()
                          .filter(f -> f.code().equals("AE4091"))
                          .findFirst()
                          .orElse(null)),
              "the check's AE4091");
      assertEquals("warning", live.severity());
      assertFalse(live.stopsPlan());
      assertEquals(DOOR, live.cells().cells());

      await(
          () -> edt(() -> view.unavailableReason("go.newest-plan") == null ? view : null),
          "the saved plan to be read");
      edt(() -> {
        view.selectStoredPlan(planned.planId());
        return null;
      });
      await(
          () -> edt(() -> view.previewData().isPlan(planned.planId()) ? view : null),
          "the plan's cells");
      assertTrue(shows(view, "2 added"), "the plan's counts");
      assertFalse(shows(view, PlanEvidence.FINDINGS), "a warning does not prevent Apply");

      // Selecting the finding looks at its first cell, at y 1.5. Show in view frames both cells.
      await(
          () -> edt(() -> view.allFindings().select(live) ? view : null),
          "the finding in the list");
      edt(() -> {
        view.run("scene.show-finding");
        return null;
      });
      assertEquals(2.0, edt(() -> view.view3dPane().camera().y()), 0.001);
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static boolean shows(WorkspaceView view, String text) throws Exception {
    return edt(() -> RealAddedCellsReviewSupport.text(view.planPane(), text) != null);
  }

  private interface Read<T> {
    T read() throws Exception;
  }

  private static <T> T await(Read<T> read, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    for (T value = read.read(); ; value = read.read()) {
      if (value != null) return value;
      if (System.nanoTime() >= deadline) fail("Timed out waiting for " + what);
      Thread.sleep(50);
    }
  }

  private static PlanEvents.Finished plan(Path ae, Path site) throws IOException {
    var scope = WorldServeFixture.scope(ae, site);
    var invocation =
        PlanGeneration.invocation(
            ae, site, digest(site, "snapshots"), digest(site, "registry"), "", scope.world());
    var report =
        new PlanGeneration(scope.inspection())
            .run(invocation.with(org.assemblyengine.studio.cli.Engine.of(ae)));
    if (report.observation() instanceof CommandReport.Plan(var result)
        && result instanceof PlanEvents.Finished finished) return finished;
    return fail("No plan was made: " + report);
  }

  private static String digest(Path site, String store) throws IOException {
    try (var files = Files.list(site.resolve(".ae-world").resolve(store))) {
      return files.findFirst().orElseThrow().getFileName().toString().replace(".json", "");
    }
  }

  /// The case's design and inputs, without the plan an engine once wrote for them.
  private Path copySite() throws IOException {
    var site = Files.createDirectories(temporary.resolve("site"));
    try (var paths = Files.walk(CASE)) {
      for (var path : paths.toList()) {
        var relative = CASE.relativize(path);
        if (relative.startsWith(".ae/plans") || relative.startsWith(".ae/protections.json"))
          continue;
        var target = site.resolve(relative.toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    return site.toRealPath();
  }
}
