package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class StartFromServerDestinationTest {
  private static final String NEW_MANIFEST = "e".repeat(64);
  private static final String REPLACEMENT_KEY = "different-synthetic-key";

  @TempDir Path temp;
  private StartHarness harness;

  private enum Handoff {
    INFO_LAUNCH("Server info", RunLog.State.RUNNING, List.of()),
    INFO_RESULT("Server info", RunLog.State.FINISHED, List.of("info")),
    SNAPSHOT_LAUNCH("Fetch world snapshot", RunLog.State.RUNNING, List.of("info")),
    SNAPSHOT_RESULT(
        "Fetch world snapshot", RunLog.State.FINISHED, List.of("info", "fetch snapshot")),
    REGISTRY_LAUNCH("Fetch block list", RunLog.State.RUNNING, List.of("info", "fetch snapshot")),
    REGISTRY_RESULT(
        "Fetch block list",
        RunLog.State.FINISHED,
        List.of("info", "fetch snapshot", "fetch registry"));

    final String title;
    final RunLog.State state;
    final List<String> calls;

    Handoff(String title, RunLog.State state, List<String> calls) {
      this.title = title;
      this.state = state;
      this.calls = calls;
    }

    boolean info() {
      return title.equals("Server info");
    }
  }

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void changingTheServerDuringWorldInspectionPreventsTheNextRead(boolean resumeInfo)
      throws Exception {
    startAt(5);
    failBlockList();
    if (resumeInfo) {
      harness.close();
      harness = new StartHarness(temp, true, true);
      harness.goTo(2);
    }
    var replacement = servers(25576, true, StartHarness.KEY, false);
    var executable = harness.ae.executable();
    Files.writeString(executable.resolveSibling("replacement"), replacement);
    var script = Files.readString(executable);
    Files.writeString(
        executable,
        script.replace(
            "elif [ \"$2\" = inspect ]; then",
            "elif [ \"$2\" = inspect ]; then\n"
                + "    cp \"$dir/replacement\" \"$dir/../config/servers.json\""));
    var before = calls();
    harness.click(resumeInfo ? "startRunInfo" : "startNext");
    harness.await("the changed target to be reported", () -> !harness.journey.running());
    assertEquals(before, calls());
    assertStale(resumeInfo ? "startInfoProblem" : "startFetchProblem");
  }

  @ParameterizedTest
  @EnumSource(Handoff.class)
  void aChangeDuringLaunchOrResultDeliveryEndsTheReview(Handoff handoff) throws Exception {
    startAt(handoff.info() ? 2 : 5);
    var replacement = servers(25576, true, StartHarness.KEY, false);
    var changed = new AtomicBoolean();
    StartHarness.onEdt(() ->
        harness.journey.log.onChange(() -> {
          var run = harness.journey.log.runs().getFirst();
          if (run.title().equals(handoff.title)
              && run.state() == handoff.state
              && changed.compareAndSet(false, true)) {
            writeServers(replacement);
          }
        }));

    harness.click(handoff.info() ? "startRunInfo" : "startNext");
    harness.await("the stale server to be reported", () -> !harness.journey.running());

    assertTrue(changed.get());
    assertEquals(handoff.calls, calls());
    assertStale(handoff.info() ? "startInfoProblem" : "startFetchProblem");
    if (handoff.info()) {
      assertNull(harness.journey.info);
      assertNull(harness.journey.dimension);
      assertFalse(harness.enabled("startNext"));
    } else {
      assertEquals("Review server again", harness.wizardNextLabel());
      assertTrue(harness.enabled("startBack"));
    }
    assertFalse(Files.exists(harness.site().resolve("site.ae")));
    assertEquals(SiteTrust.UNASKED, harness.preferences.siteTrust(harness.site()));
  }

  @Test
  void theInfoConfirmationRejectsAChangedEntryBeforeQueuingACommand() throws Exception {
    startAt(2);
    writeServers(servers(25576, true, StartHarness.KEY, false));

    harness.click("startRunInfo");

    assertStale("startInfoProblem");
    assertTrue(StartHarness.onEdt(() -> harness.journey.log.runs().isEmpty()));
    assertTrue(calls().isEmpty());
  }

  @Test
  void choosingAnOldDimensionCannotAdvanceAfterTheServerChanges() throws Exception {
    startAt(2);
    harness.click("startRunInfo");
    harness.await("the dimensions", () -> harness.journey.dimension != null);
    writeServers(servers(25575, false, StartHarness.KEY, false));

    harness.click("startNext");

    assertEquals(2, harness.step());
    assertStale("startInfoProblem");
    assertFalse(harness.enabled("startNext"));
    assertEquals(List.of("info"), calls());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aStaleBlockListRetryNeedsNewInfoAndSnapshotAfterBack(boolean restoreOldEntry)
      throws Exception {
    startAt(5);
    failBlockList();
    var prior = Files.readString(harness.servers);
    writeServers(servers(25575, true, REPLACEMENT_KEY, false));

    harness.click("startNext");

    assertStale("startFetchProblem");
    assertEquals(List.of("info", "fetch snapshot", "fetch registry"), calls());
    if (restoreOldEntry) writeServers(prior);
    harness.click("startNext");
    assertEquals(2, harness.step());
    assertFalse(harness.enabled("startNext"));
    harness.click("startRunInfo");
    assertTrue(harness.text("startInfoPreview").contains("--server main"));
    assertFalse(harness.text("startInfoServer").contains(REPLACEMENT_KEY));
    assertEquals(3, calls().size(), "reviewing the entry does not run info");

    harness.click("startRunInfo");
    harness.await("new dimensions", () -> harness.journey.dimension != null);
    harness.click("startNext");
    harness.click("startNext");
    harness.click("startNext");
    assertTrue(harness.text("startFetchPreview").contains("fetch snapshot"));
    harness.ae.snapshot(1, NEW_MANIFEST);
    completeFetch();
    assertEquals(NEW_MANIFEST, harness.journey.fetchedSnapshot.digest());
    assertEquals(
        List.of(
            "info", "fetch snapshot", "fetch registry", "info", "fetch snapshot", "fetch registry"),
        calls());
  }

  @Test
  void unrelatedEntriesAndOtherSitePathsLeaveTheBlockListRetryValid() throws Exception {
    startAt(5);
    failBlockList();
    writeServers(servers(25575, true, StartHarness.KEY, true));

    completeFetch();

    assertEquals(List.of("info", "fetch snapshot", "fetch registry", "fetch registry"), calls());
    assertEquals(FakeAe.MANIFEST, harness.journey.fetchedSnapshot.digest());
  }

  @Test
  void theServerMustStillListThisSiteBeforeItsDefinitionCanBeReviewed() throws Exception {
    startAt(5);
    var before = Files.readString(harness.servers);
    writeServers(
        Json.encode(
            Map.of("main", entry(25575, true, StartHarness.KEY, List.of("/another-site")))));

    harness.click("startNext");
    assertTrue(harness.text("startFetchProblem").contains("main no longer lists this world"));
    harness.click("startNext");
    harness.click("startRunInfo");
    assertTrue(harness.text("startInfoProblem").contains("Check the servers file"));
    assertNull(harness.journey.destination);
    assertFalse(harness.enabled("startNext"));

    writeServers(before);
    harness.click("startRunInfo");
    assertTrue(harness.text("startInfoPreview").contains("--server main"));
    assertEquals(List.of("info"), calls());
  }

  @Test
  void openRechecksTheServerAndOffersAPathBackToReview() throws Exception {
    startAt(5);
    completeFetch();
    writeServers(servers(25576, true, StartHarness.KEY, false));

    harness.click("startNext");

    assertStale("startFetchProblem");
    assertTrue(harness.opened.isEmpty());
    assertFalse(harness.closed);
    assertEquals("Review server again", harness.wizardNextLabel());
    harness.click("startNext");
    assertEquals(2, harness.step());
    harness.click("startRunInfo");
    assertTrue(harness.text("startInfoServer").contains("25576"));
    assertEquals(List.of("info", "fetch snapshot", "fetch registry"), calls());
  }

  private void startAt(int step) throws Exception {
    harness = new StartHarness(temp, true);
    if (step == 2) {
      harness.goTo(2);
    } else {
      harness.goTo(4);
      harness.click("startNext");
      assertEquals(5, harness.step());
    }
  }

  private void failBlockList() throws Exception {
    harness.ae.refuse("registry", "fetch registry", "AE6017", "unfinished", "The stream stopped.");
    harness.click("startNext");
    harness.await("block list refusal", () -> !harness.journey.running());
    var preview = harness.text("startFetchPreview");
    assertTrue(preview.contains("fetch registry"), preview);
    assertFalse(preview.contains("fetch snapshot"), preview);
    harness.ae.registry();
  }

  private void completeFetch() throws Exception {
    harness.click("startNext");
    harness.await("completed fetch", () -> !harness.journey.running());
    assertEquals("Open the world", harness.wizardNextLabel());
  }

  private void assertStale(String component) throws Exception {
    var message = harness.text(component);
    assertTrue(message.contains("server main changed"), message);
    assertTrue(message.contains("Review the server again"), message);
    assertFalse(message.contains(REPLACEMENT_KEY), message);
    assertNull(harness.journey.destination);
    assertNull(harness.journey.fetchedSnapshot);
    assertNull(harness.journey.registry);
  }

  private String servers(int port, boolean sandbox, String key, boolean unrelated)
      throws Exception {
    var site = harness.site().toString();
    var main =
        entry(
            port,
            sandbox,
            key,
            unrelated
                ? List.of("/unrepresentable\u0000", site + "/.", "/other-site")
                : List.of(site));
    return Json.encode(
        unrelated
            ? Map.of(
                "main", main, "other", entry(30000, false, REPLACEMENT_KEY, List.of("/another")))
            : Map.of("main", main));
  }

  private static Map<String, Object> entry(
      int port, boolean sandbox, String key, List<String> sites) {
    return Map.of("port", port, "sandbox", sandbox, "key", key, "sites", sites);
  }

  private void writeServers(String contents) {
    try {
      Files.writeString(harness.servers, contents);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private List<String> calls() throws Exception {
    return harness.calls().stream()
        .map(call -> call.split(" --json ", 2)[1].split(" --", 2)[0])
        .toList();
  }
}
