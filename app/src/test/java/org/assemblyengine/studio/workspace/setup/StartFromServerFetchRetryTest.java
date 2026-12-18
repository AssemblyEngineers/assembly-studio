package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartFromServerFetchRetryTest {
  private static final String NEW_MANIFEST = "e".repeat(64);
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String NETHER = "minecraft:the_nether";

  @TempDir Path temp;
  private StartHarness harness;

  @BeforeEach
  void failTheFirstBlockListFetch() throws Exception {
    harness = new StartHarness(temp, true);
    harness.goTo(3);
    harness.set("startRegionCountX", "1");
    harness.set("startRegionCountZ", "1");
    harness.goTo(5);
    assertTrue(harness.text("startFetchPreview").contains(snapshotArguments(OVERWORLD, 0)));
    harness.ae.refuse(
        "registry", "fetch registry", "AE6017", "unfinished", "The stream did not finish.");
    harness.click("startNext");
    harness.await(
        "the refusal",
        () -> !harness.shown("startFetchProblem").isEmpty() && !harness.journey.running());
    assertEquals("Retry fetch", harness.wizardNextLabel());
    assertOnlyBlockListShown();
    harness.ae.registry();
  }

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @Test
  void returningWithTheSameRegionRunsOnlyTheReviewedBlockListCommand() throws Exception {
    backToRegion();
    returnToFetch();
    assertOnlyBlockListShown();
    completeFetch();
    assertEquals(List.of(snapshotArguments(OVERWORLD, 0)), snapshotCalls());
  }

  @Test
  void changingTheRegionReviewsAndRunsANewSnapshotForTheSiteAndProbe() throws Exception {
    var oldManifest = artifact(".ae/manifests/" + FakeAe.MANIFEST + ".json");
    var oldTile = artifact(".ae/snapshots/" + "c".repeat(64) + ".json");
    backToRegion();
    harness.set("startRegionX", "2");
    returnToFetch();
    retryAndCheck(OVERWORLD, 2, -64, 384);
    assertEquals("{}", Files.readString(oldManifest));
    assertEquals("{}", Files.readString(oldTile));
  }

  @Test
  void changingOnlyTheDimensionReviewsAndRunsANewSnapshotForTheSiteAndProbe() throws Exception {
    backToRegion();
    harness.click("startBack");
    StartHarness.onEdt(() -> harness.list("startDimensions").setSelectedIndex(1));
    harness.click("startNext");
    returnToFetch();
    retryAndCheck(NETHER, 0, 0, 256);
  }

  private void backToRegion() throws Exception {
    harness.click("startBack");
    harness.click("startBack");
    assertEquals(3, harness.step());
  }

  private void returnToFetch() throws Exception {
    harness.click("startNext");
    harness.click("startNext");
    assertEquals(5, harness.step());
  }

  private void assertOnlyBlockListShown() throws Exception {
    var preview = harness.text("startFetchPreview");
    assertFalse(preview.contains("fetch snapshot "), preview);
    assertTrue(preview.contains("fetch registry "), preview);
  }

  private void retryAndCheck(String dimension, int chunkX, int minY, int height) throws Exception {
    var expected = snapshotArguments(dimension, chunkX);
    var preview = harness.text("startFetchPreview");
    assertTrue(preview.contains(expected), preview);
    assertTrue(preview.contains("fetch registry "), preview);
    harness.ae.snapshot(1, NEW_MANIFEST);
    var queried = new AtomicReference<Query>();
    StartHarness.onEdt(() ->
        harness.journey.starterProbe =
            (engine, site, query) -> {
              queried.set(query);
              return StarterExampleTest.flatGround(query, 63, dimension);
            });

    completeFetch();
    assertEquals(List.of(snapshotArguments(OVERWORLD, 0), expected), snapshotCalls());
    assertEquals(
        SiteFile.forRegion("harbor", dimension, minY, height, chunkX, 0, 1, 1),
        Files.readString(harness.site().resolve(SiteFile.NAME)));
    harness.click("startAddExample");
    harness.await("the fitted example", () -> harness.shown("startExampleNote").contains("Added"));
    var query = queried.get();
    assertEquals("sha256:" + NEW_MANIFEST, query.snapshot());
    assertEquals("sha256:" + FakeAe.REGISTRY, query.registry());
    assertEquals(chunkX == 0 ? 13 : 32, query.columns().getFirst().x());
  }

  private void completeFetch() throws Exception {
    harness.click("startNext");
    harness.await(
        "the completed fetch",
        () -> harness.journey.registry != null && !harness.journey.running());
    assertEquals("Open the site", harness.wizardNextLabel());
  }

  private static String snapshotArguments(String dimension, int chunkX) {
    return "--dimension " + dimension + " --region " + chunkX + ",0,1,1";
  }

  private List<String> snapshotCalls() throws Exception {
    return harness.calls().stream()
        .filter(call -> call.contains(" fetch snapshot "))
        .map(call -> call.substring(call.indexOf("--dimension ")))
        .toList();
  }

  private Path artifact(String relative) throws Exception {
    var file = harness.site().resolve(relative);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, "{}");
  }
}
