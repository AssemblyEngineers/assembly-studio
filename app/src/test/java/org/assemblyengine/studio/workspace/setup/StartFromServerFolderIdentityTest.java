package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class StartFromServerFolderIdentityTest {
  @TempDir Path temp;
  private StartHarness harness;

  private enum Handoff {
    SNAPSHOT_LAUNCH("Fetch world snapshot", RunLog.State.RUNNING, 0),
    SNAPSHOT_RESULT("Fetch world snapshot", RunLog.State.FINISHED, 1),
    REGISTRY_LAUNCH("Fetch block list", RunLog.State.RUNNING, 1),
    REGISTRY_RESULT("Fetch block list", RunLog.State.FINISHED, 2);

    final String title;
    final RunLog.State state;
    final int fetches;

    Handoff(String title, RunLog.State state, int fetches) {
      this.title = title;
      this.state = state;
      this.fetches = fetches;
    }
  }

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aReplacementWithIdenticalSiteFileCannotReceiveTheFetch(boolean adopted) throws Exception {
    var h = atFetch(adopted);
    replace(h.site(), false);
    h.click("startNext");
    assertFetchBlocked(h, 0);
  }

  @Test
  void aReplacementDuringInspectionCannotReceiveTheNextFetch() throws Exception {
    var h = atFetch(false);
    h.ae.refuse("registry", "fetch registry", "AE6017", "unfinished", "Stopped");
    h.click("startNext");
    h.await("the failed fetch", () -> !h.journey.running());
    h.ae.registry();
    var executable = h.ae.executable();
    var script = Files.readString(executable);
    Files.writeString(
        executable,
        script.replace(
            "elif [ \"$2\" = inspect ]; then",
            "elif [ \"$2\" = inspect ]; then\n"
                + "    mv ../harbor ../harbor-original\n"
                + "    cp -R ../harbor-original ../harbor"));
    h.click("startNext");
    assertFetchBlocked(h, 2);
  }

  @Test
  void aLinkToTheOriginalFolderCannotReceiveTheFetch() throws Exception {
    var h = atFetch(false);
    replace(h.site(), true);
    h.click("startNext");
    assertFetchBlocked(h, 0);
  }

  @ParameterizedTest
  @EnumSource(Handoff.class)
  void changingTheFolderAtAHandoffPreventsFurtherWork(Handoff handoff) throws Exception {
    var h = atFetch(false);
    var site = h.site();
    var replaced = new AtomicBoolean();
    StartHarness.onEdt(() ->
        h.journey.log.onChange(() -> {
          var run = h.journey.log.runs().getFirst();
          if (run.title().equals(handoff.title)
              && run.state() == handoff.state
              && replaced.compareAndSet(false, true)) {
            replace(site, false);
          }
        }));

    h.click("startNext");
    assertFetchBlocked(h, handoff.fetches);
    assertTrue(replaced.get());
    assertTrue(Files.isRegularFile(original(site).resolve("world.ae")));
  }

  @Test
  void openingRechecksTheFolderAndCanProceedAfterTheOriginalIsRestored() throws Exception {
    var h = atFetch(false);
    h.click("startNext");
    h.await("the finished fetch", () -> h.journey.registry != null && !h.journey.running());
    assertEquals("Open the world", h.wizardNextLabel());

    var site = h.site();
    replace(site, false);
    h.click("startNext");
    assertTrue(h.opened.isEmpty());
    assertFalse(h.closed);
    assertTrue(h.text("startFetchProblem").contains("world folder changed"));

    Files.delete(site.resolve("world.ae"));
    Files.delete(site);
    Files.move(original(site), site);
    h.click("startNext");
    assertEquals(List.of(site), h.opened);
  }

  @Test
  void replacingTheSiteWhileTheWizardClosesPreventsTheOpenHandoff() throws Exception {
    var h = atFetch(false);
    h.click("startNext");
    h.await("the finished fetch", () -> h.journey.registry != null && !h.journey.running());
    var site = h.site();
    StartHarness.onEdt(() ->
        h.wizard.onClose(() -> {
          h.closed = true;
          replace(site, false);
        }));

    h.click("startNext");
    assertTrue(h.closed);
    assertTrue(h.opened.isEmpty());
  }

  @Test
  void setupKeepsTheSiteFileWhenItAlreadyDescribesTheFetchedRegion() throws Exception {
    var h = new StartHarness(temp, true);
    harness = h;
    h.goTo(5);
    h.ae.refuse("registry", "fetch registry", "AE6017", "unfinished", "Stopped");
    h.click("startNext");
    h.await("the failed fetch", () -> !h.journey.running());
    h.ae.registry();
    var file = h.site().resolve("world.ae");
    Files.setLastModifiedTime(file, FileTime.fromMillis(10_000));
    var before = Files.getLastModifiedTime(file);

    h.click("startNext");
    h.await("the finished fetch", () -> h.journey.registry != null && !h.journey.running());
    assertEquals("Open the world", h.wizardNextLabel());
    assertEquals(before, Files.getLastModifiedTime(file));
    assertEquals(SiteTrust.TRUSTED, h.preferences.siteTrust(h.site()));
  }

  @Test
  void setupLeavesALinkedSiteFileAloneEvenWhenItsBytesMatch() throws Exception {
    var h = atFetch(false);
    h.ae.refuse("registry", "fetch registry", "AE6017", "unfinished", "Stopped");
    h.click("startNext");
    h.await("the failed fetch", () -> !h.journey.running());
    h.ae.registry();
    var file = h.site().resolve("world.ae");
    var original = Files.readString(file);
    var outside = Files.move(file, temp.resolve("original.ae"));
    Files.createSymbolicLink(file, outside);

    h.click("startNext");
    h.await("the refused fetch", () -> !h.journey.running());
    assertEquals("Retry fetch", h.wizardNextLabel());
    assertNull(h.journey.registry);
    assertTrue(Files.isSymbolicLink(file));
    assertEquals(original, Files.readString(outside));
    assertEquals(SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
  }

  private StartHarness atFetch(boolean adopted) throws Exception {
    harness = new StartHarness(temp, true);
    if (adopted) Files.createDirectory(harness.site());
    harness.goTo(3);
    harness.set("startRegionCountX", "1");
    harness.set("startRegionCountZ", "1");
    harness.goTo(5);
    return harness;
  }

  private static Path original(Path site) {
    return site.resolveSibling("harbor-original");
  }

  private static void replace(Path site, boolean link) {
    try {
      var original = Files.move(site, original(site));
      if (link) {
        Files.createSymbolicLink(site, original);
      } else {
        Files.createDirectory(site);
        if (Files.exists(original.resolve("world.ae")))
          Files.copy(original.resolve("world.ae"), site.resolve("world.ae"));
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void assertFetchBlocked(StartHarness h, long fetches) throws Exception {
    h.await("the fetch to settle", () -> !h.journey.running());
    assertEquals(
        fetches, h.calls().stream().filter(call -> call.contains(" --json fetch ")).count());
    assertTrue(h.text("startFetchProblem").contains("world folder changed"));
    assertEquals("Retry fetch", h.wizardNextLabel());
    assertNull(h.journey.registry);
    assertEquals("", h.text("startFetchResult"));
    assertTrue(h.opened.isEmpty());
    assertEquals(SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
    assertFalse(Files.exists(h.site().resolve("site.ae")));
    assertFalse(Files.exists(h.site().resolve(".ae")));
  }
}
