package org.assemblyengine.studio.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

final class LocalCopyRepairTest {
  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void convertedCopyOffersBothReviews(@TempDir Path temporary) throws Exception {
    var source = Path.of("demo/sites/neotrains-east");
    var site = temporary.resolve("build/tmp/neotrains-east");
    Files.createDirectories(site.getParent());
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (!relative.startsWith(".ae/jobs")) Files.copy(file, site.resolve(relative));
      }
    }
    var executable = Path.of(System.getenv("AE_TEST_RUNTIME"), "ae").toAbsolutePath();
    var converted = LocalCopyRepair.convert(executable, site);
    var root = site.toRealPath();
    var config = WorldCommandWalk.serversFile(temporary.toRealPath(), root);
    var choices =
        CommandTestHooks.loadDefaults(
            new SiteScope(root, converted.world()),
            null,
            null,
            null,
            Set.of(CommandForm.APPLY, CommandForm.ROLLBACK));
    assertEquals(converted.plan(), choices.plans().ids().getFirst());
    assertEquals(LocalCopyRepair.RECEIPT, choices.receipts().forRollback("").ids().getFirst());
    var inspected = PlanInspection.inspect(converted.world().format(), converted.plan());
    assertEquals(PlanInspection.Status.UNVERIFIED, inspected.status(), inspected.reason());
    var engine = Engine.of(executable);
    var apply =
        MutationReview.captureWorld(
            MutationReview.Mode.APPLY,
            engine,
            converted.world(),
            config,
            "sandbox-1",
            converted.plan());
    var plan = apply.planMetadata().orElseThrow();
    assertFalse(plan.blocking());
    assertEquals(1, plan.writes());
    var rollback =
        MutationReview.captureWorld(
            MutationReview.Mode.ROLLBACK,
            engine,
            converted.world(),
            config,
            "sandbox-1",
            LocalCopyRepair.RECEIPT);
    assertEquals(4, rollback.receiptMetadata().orElseThrow().cells().orElseThrow());
  }
}
