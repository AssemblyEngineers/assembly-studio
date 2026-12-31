package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WizardSiteTrustTest {
  private static void publish(StartHarness harness) throws Exception {
    harness.goTo(5);
    harness.click("startNext");
    harness.await(
        "the finished fetch", () -> harness.journey.registry != null && !harness.journey.running());
    harness.preferences.forgetSiteTrust(harness.site());
  }

  @Test
  void onlyThePostProbeCheckAllowsAnEmptyOwnedLedger(@TempDir Path temp) throws Exception {
    var harness = new StartHarness(temp, true);
    try {
      publish(harness);
      var made = StartHarness.onEdt(harness.journey::madeSite);
      assertTrue(made.unchanged());
      var jobs = Files.createDirectories(harness.site().resolve(".ae-world/jobs"));
      assertFalse(StartHarness.onEdt(harness.journey::trustMadeSite));
      assertEquals(SiteTrust.UNASKED, harness.preferences.siteTrust(harness.site()));
      assertFalse(made.unchanged());
      assertTrue(made.unchangedAfterProbe());

      var ledger = Files.createFile(jobs.resolve("serve-1"));
      assertTrue(made.unchangedAfterProbe());
      var extra = Files.createFile(jobs.resolve("serve-2"));
      assertFalse(made.unchangedAfterProbe());
      Files.delete(extra);
      Files.writeString(ledger, "registered job\n");
      assertFalse(made.unchangedAfterProbe());
      Files.delete(ledger);
      Files.createDirectory(ledger);
      assertFalse(made.unchangedAfterProbe());
      Files.delete(ledger);
      Files.createSymbolicLink(ledger, Files.createFile(temp.resolve("empty")));
      assertFalse(made.unchangedAfterProbe());
      Files.delete(ledger);
      Files.delete(jobs);
      Files.createSymbolicLink(jobs, Files.createDirectory(temp.resolve("jobs")));
      assertFalse(made.unchangedAfterProbe());
    } finally {
      harness.close();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae-world", ".ae-world/registry"})
  void aLinkedFetchDirectoryCannotGrantTrust(String store, @TempDir Path temp) throws Exception {
    var harness = new StartHarness(temp, true);
    publish(harness);
    try {
      var external = Files.createDirectory(temp.resolve("outside"));
      var link = harness.site().resolve(store);
      Files.createDirectories(link.getParent());
      var original = temp.resolve("original");
      if (Files.exists(link)) Files.move(link, original);
      Files.createSymbolicLink(link, external);

      assertFalse(StartHarness.onEdt(harness.journey::trustMadeSite));
      assertEquals(SiteTrust.UNASKED, harness.preferences.siteTrust(harness.site()));

      Files.delete(link);
      if (Files.exists(original)) Files.move(original, link);
      else Files.createDirectory(link);
      assertTrue(StartHarness.onEdt(harness.journey::trustMadeSite));
      harness.preferences.flushWrites().get(5, TimeUnit.SECONDS);
      assertEquals(SiteTrust.TRUSTED, harness.preferences.siteTrust(harness.site()));
    } finally {
      StartHarness.onEdt(harness.wizard::close);
    }
  }
}
