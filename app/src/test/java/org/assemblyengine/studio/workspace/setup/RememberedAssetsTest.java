package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RememberedAssetsTest {
  private static final String GAME = "1.20.1";
  private static final String WITHOUT_TEXTURES = "Continue without textures";

  @TempDir Path temp;
  private StartHarness h;

  @BeforeEach
  void start() throws Exception {
    h = new StartHarness(temp, true);
  }

  @AfterEach
  void close() throws Exception {
    if (h != null) h.close();
  }

  @Test
  void aSlowRecallLeavesTheChoicesAvailableAndOffersAValidArchiveWhenItFinishes() throws Exception {
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      assertEquals(WITHOUT_TEXTURES, h.wizardNextLabel());
      assertTrue(h.enabled("startNext"));
      assertTrue(h.enabled("startAssetsChoose"));
      assertTrue(h.enabled("startAssetsBuild"));

      recall.finish();
      assertEquals("Use asset archive", h.wizardNextLabel());
      assertTrue(h.text("startAssetsStatus").contains(recall.archive.toString()));
      h.click("startNext");
      assertEquals("Fetch world", h.wizardNextLabel());
      assertEquals(1, h.calls().size(), "only the requested server info ran");
    }
  }

  @Test
  void continuingWithoutTexturesDiscardsTheRead() throws Exception {
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      h.click("startNext");
      assertEquals("Fetch world", h.wizardNextLabel());
      recall.finish();
      h.click("startBack");
      assertEquals(WITHOUT_TEXTURES, h.wizardNextLabel());
      assertEquals(1, h.calls().size(), "fetch still waits for confirmation");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void goingBackRestartsAnUndecidedRecallWhenTheTexturesCardReturns(
      boolean returnBeforeReadFinishes) throws Exception {
    var replacement = FakeAe.archive(temp.resolve("new-default.zip"), GAME);
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      h.click("startBack");
      assertEquals(3, h.step());
      h.journey.games.remember(GAME, replacement);
      if (!returnBeforeReadFinishes) recall.finish();
      h.click("startNext");
      h.await("the replacement lookup", () -> replacement.equals(h.journey.archive));
      if (returnBeforeReadFinishes) recall.finish();
      assertEquals("Use asset archive", h.wizardNextLabel());
      assertEquals(replacement, h.journey.archive);
    }
  }

  @Test
  void aManualArchiveWinsOverAnOlderRecall() throws Exception {
    var chosen = FakeAe.archive(temp.resolve("chosen.zip"), GAME);
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      h.chosenFile = chosen;
      h.click("startAssetsChoose");
      h.await("the chosen archive", () -> h.shown("startAssetsStatus").contains(chosen.toString()));
      recall.finish();
      assertTrue(h.text("startAssetsStatus").contains(chosen.toString()));
      assertEquals("Use asset archive", h.wizardNextLabel());
    }
  }

  @Test
  void openingTheBuildFormDiscardsTheReadAndKeepsTheCommandReadyForConfirmation() throws Exception {
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      h.click("startAssetsBuild");
      h.set("startAssetsClient", jar.toString());
      recall.finish();
      assertEquals(WITHOUT_TEXTURES, h.wizardNextLabel());
      assertTrue(h.enabled("startRunAssets"));
      assertTrue(h.text("startAssetsPreview").contains("assets build --game " + GAME));
      assertEquals(1, h.calls().size(), "the build still waits for confirmation");
    }
  }

  @Test
  void aDifferentGameKeepsItsOwnArchiveWhenTheOldReadFinishes() throws Exception {
    var current = FakeAe.archive(temp.resolve("current.zip"), "1.19");
    h.journey.games.remember("1.19", current);
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      h.click("startBack");
      h.click("startBack");
      h.ae.info("minecraft:overworld", "1.19");
      h.click("startRunInfo");
      h.await("the new game version", () -> h.journey.info.game().equals("1.19"));
      h.click("startNext");
      h.click("startNext");
      h.await("the new archive", () -> h.shown("startAssetsStatus").contains(current.toString()));
      recall.finish();
      assertTrue(h.text("startAssetsStatus").contains(current.toString()));
    }
  }

  @Test
  void closingTheWizardDiscardsTheRead() throws Exception {
    try (var recall = slowRecall()) {
      h.goTo(4);
      recall.awaitStart();
      var status = h.text("startAssetsStatus");
      h.click("startCancel");
      assertTrue(h.closed);
      recall.finish();
      assertEquals(status, h.text("startAssetsStatus"));
      assertEquals(1, h.calls().size(), "closing did not run a command");
    }
  }

  private SlowRecall slowRecall() throws Exception {
    var archive = FakeAe.archive(temp.resolve("remembered.zip"), GAME);
    h.journey.games.remember(GAME, archive);
    var recall = new SlowRecall(h.journey.games, archive);
    StartHarness.onEdt(
        () -> ((AssetsStep) h.wizard.step(4)).readRememberedArchiveWith(recall::read));
    return recall;
  }

  private static final class SlowRecall implements AutoCloseable {
    private final GameAssets games;
    private final Path archive;
    private final CompletableFuture<Thread> started = new CompletableFuture<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();

    SlowRecall(GameAssets games, Path archive) {
      this.games = games;
      this.archive = archive;
    }

    Optional<Path> read(String game) {
      assertFalse(SwingUtilities.isEventDispatchThread(), "archive validation runs off the EDT");
      var found = games.known(game);
      if (game.equals(GAME) && started.complete(Thread.currentThread())) {
        release.join();
      }
      return found;
    }

    void awaitStart() throws Exception {
      started.get(10, TimeUnit.SECONDS);
    }

    void finish() throws Exception {
      var worker = started.get(10, TimeUnit.SECONDS);
      release.complete(null);
      // Once the worker exits, the next EDT assertion runs after its posted result.
      assertTrue(worker.join(Duration.ofSeconds(10)), "the archive read finished");
    }

    @Override
    public void close() {
      release.complete(null);
    }
  }
}
