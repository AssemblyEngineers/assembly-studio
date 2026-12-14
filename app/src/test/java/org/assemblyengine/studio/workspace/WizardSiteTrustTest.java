package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WizardSiteTrustTest {
  @ParameterizedTest
  @ValueSource(strings = {".ae", ".ae/registry"})
  void aLinkedFetchDirectoryCannotGrantTrust(String store, @TempDir Path temp) throws Exception {
    var harness = new StartHarness(temp, true);
    harness.goTo(5);
    try {
      var external = Files.createDirectory(temp.resolve("outside"));
      var link = harness.site().resolve(store);
      Files.createDirectories(link.getParent());
      Files.createSymbolicLink(link, external);

      assertFalse(StartHarness.onEdt(harness.journey::trustMadeSite));
      assertEquals(SiteTrust.UNASKED, harness.preferences.siteTrust(harness.site()));

      Files.delete(link);
      Files.createDirectory(link);
      assertTrue(StartHarness.onEdt(harness.journey::trustMadeSite));
      harness.preferences.flushWrites().get(5, TimeUnit.SECONDS);
      assertEquals(SiteTrust.TRUSTED, harness.preferences.siteTrust(harness.site()));
    } finally {
      StartHarness.onEdt(harness.wizard::close);
    }
  }
}
