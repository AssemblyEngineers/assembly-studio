package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanInputScopeTest {
  private static final String FIRST = "p-0000000000000001";
  private static final String SECOND = "p-0000000000000002";
  private static final String SOLVED = "data/solved/grade.solved";
  private static final String LIBRARY = ".ae/libraries/" + "a".repeat(64);

  @TempDir Path site;

  private final PlanInputScope scope =
      new PlanInputScope(
          List.of(Path.of("site.ae"), Path.of("plots/guide.ae")),
          List.of(plan(FIRST, SOLVED), plan(SECOND, LIBRARY + "/data/guides.csv")));

  @Test
  void aSharedSourceChangeCanAffectEveryPlan() {
    assertEquals(Set.of(FIRST, SECOND), scope.affected(site, null));
    for (var name : List.of("ae.lock", "plots", "plots/new.ae"))
      assertEquals(Set.of(FIRST, SECOND), scope.affected(site, List.of(site.resolve(name))), name);
  }

  @Test
  void onlyThePlansThatNameChangedDataNeedRechecking() {
    assertEquals(Set.of(FIRST), scope.affected(site, List.of(Path.of(SOLVED))));
    assertEquals(Set.of(SECOND), scope.affected(site, List.of(Path.of(LIBRARY))));
    assertEquals(
        Set.of(FIRST, SECOND), scope.affected(site, List.of(Path.of("data"), Path.of(LIBRARY))));
    assertEquals(
        Set.of(),
        scope.affected(
            site,
            List.of(
                Path.of("data/other.ae"),
                Path.of("data/solved/grade.solved.extra"),
                Path.of("data/stores/terrain/ground.aeground"),
                Path.of(".tool/scratch.ae"),
                Path.of(".ae/plans", FIRST, "renders", "iso.change.png"),
                site.resolve("../other.ae"))));
  }

  private static SiteArtifacts.Plan plan(String id, String data) {
    return new SiteArtifacts.Plan(
        id,
        Instant.EPOCH,
        false,
        true,
        null,
        null,
        null,
        null,
        null,
        new PlanDesignInputs("sha256:" + "a".repeat(64), List.of(data)));
  }
}
