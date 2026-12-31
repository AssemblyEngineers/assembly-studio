package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
  void retryFetchesOnlyTheBlockListAndKeepsThePublishedWorld() throws Exception {
    assertFalse(harness.enabled("startBack"));
    assertOnlyBlockListShown();
    completeFetch();
    assertEquals(List.of(snapshotArguments(OVERWORLD, 0)), snapshotCalls());
    assertEquals(
        1, harness.ae.worldCalls().stream().filter(call -> call.contains("world create")).count());
  }

  @Test
  void reopeningTheWizardResumesTheExactWorldWithoutRecreatingIt() throws Exception {
    var file = harness.site().resolve("main/assembly.ae");
    var original = Files.readString(file);
    harness.close();
    harness = new StartHarness(temp, true, true);
    harness.goTo(3);
    harness.set("startRegionCountX", "1");
    harness.set("startRegionCountZ", "1");
    harness.goTo(5);
    assertFalse(harness.text("startFetchPreview").contains("world create"));
    completeFetch();
    assertEquals(original, Files.readString(file));
    assertFalse(harness.journey.trustMadeSite());
    assertEquals(
        1, harness.ae.worldCalls().stream().filter(call -> call.contains("world create")).count());
  }

  @Test
  void reopeningWithDifferentBoundsRefusesBeforeFetching() throws Exception {
    var file = harness.site().resolve("main/assembly.ae");
    var original = Files.readString(file);
    harness.close();
    harness = new StartHarness(temp, true, true);
    harness.goTo(3);
    harness.set("startRegionX", "2");
    harness.set("startRegionCountX", "1");
    harness.set("startRegionCountZ", "1");
    harness.goTo(5);
    harness.click("startNext");
    harness.await("the rejected region", () -> !harness.journey.running());
    assertTrue(harness.text("startFetchProblem").contains("differs from the reviewed region"));
    assertEquals(original, Files.readString(file));
    assertEquals(List.of(snapshotArguments(OVERWORLD, 0)), snapshotCalls());
  }

  private void assertOnlyBlockListShown() throws Exception {
    var preview = harness.text("startFetchPreview");
    assertFalse(preview.contains("fetch snapshot "), preview);
    assertTrue(preview.contains("fetch registry "), preview);
  }

  private void completeFetch() throws Exception {
    harness.click("startNext");
    harness.await(
        "the completed fetch",
        () -> harness.journey.registry != null && !harness.journey.running());
    assertEquals("Open the world", harness.wizardNextLabel());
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
}
