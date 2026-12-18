package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CheckpointEvidenceTest {
  private static final String BEFORE = "# Design before the edit\n";
  private static final String AFTER = "# Design after the edit\n";
  private static final String SAVED_CELLS = "design-cells.json";
  private static final String LIVE_BEFORE = ".ae/scene/cells/" + "a".repeat(64) + ".json";
  private static final String LIVE_AFTER = ".ae/scene/cells/" + "b".repeat(64) + ".json";

  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unreadableCurrentCellsDoNotPreventSavingOrComparingFiles(boolean malformed)
      throws Exception {
    var root = site();
    if (malformed) Files.writeString(root.resolve(LIVE_BEFORE), "{}");
    var site = DemoSite.openLocal(root);
    try (var engine = site.lsp()) {
      var checkpoints = reader(site, engine);
      var proposal = checkpoints.open(temporary.resolve("checkpoints")).proposal();
      checkpoints.sourceForTest(() -> LIVE_BEFORE);
      long saved = checkpoints.save(proposal);

      Files.writeString(root.resolve("floor.ae"), AFTER);
      proposal.compareCheckpoint();
      var review = checkpoints.read(proposal).review();
      assertEquals(saved, review.checkpoint());
      assertFileChange(review);
      assertTrue(review.before().isEmpty());
      assertTrue(review.after().isEmpty());
      assertFalse(proposal.checkpoint().orElseThrow().hasDesignCells());
      String problem =
          malformed ? "couldn’t read the engine’s cells file" : "missing or unreadable";
      assertTrue(review.designNote().contains(problem), review::designNote);
      assertTrue(review.beforeUnread().orElseThrow().reason().contains(problem));
      assertFalse(review.afterUnread().orElseThrow().detail().isBlank());
    }
  }

  @Test
  void anInFlightCheckLeavesTheFileComparisonAvailable() throws Exception {
    var root = site();
    var site = DemoSite.openLocal(root);
    try (var engine = site.lsp()) {
      var checking =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> LanguageServer.State.READY;
                        case "checkingDesign" -> true;
                        case "context" -> engine.context();
                        default -> throw new AssertionError("Unexpected " + method.getName());
                      });
      var checkpoints = reader(site, checking);
      var proposal = checkpoints.open(temporary.resolve("checkpoints")).proposal();
      checkpoints.save(proposal);
      Files.writeString(root.resolve("floor.ae"), AFTER);
      proposal.compareCheckpoint();

      var review = checkpoints.read(proposal).review();
      assertFileChange(review);
      assertEquals("The engine is still checking the design.", review.designNote());
      assertTrue(review.afterUnread().isEmpty(), "the engine did not fail a read");
    }
  }

  @ParameterizedTest
  @CsvSource({"false, false", "false, true", "true, false", "true, true"})
  void aHeldComparisonUsesItsOwnCopiesEvenIfOneBecomesUnreadable(
      boolean beforeMissing, boolean malformed) throws Exception {
    var site = DemoSite.openLocal(site());
    try (var engine = site.lsp()) {
      var checkpoints = reader(site, engine);
      var store = temporary.resolve("checkpoints");
      var proposal = checkpoints.open(store).proposal();
      var accepted = accept(checkpoints, proposal, site.root());
      proposal.replayAcceptance(accepted, false);
      checkpoints.sourceForTest(() -> {
        throw new AssertionError("A held comparison must not read today's check");
      });
      var reopened = checkpoints.open(store).proposal();
      var held = checkpoints.read(reopened);
      assertFileChange(held.review());
      assertEquals(accepted.files().before().id(), held.review().checkpoint());
      assertEquals(accepted.files().before().designCells(), held.review().before());
      assertEquals(accepted.files().after().designCells(), held.review().after());
      assertTrue(held.compile().isEmpty());

      var copy = beforeMissing ? accepted.files().before() : accepted.files().after();
      var cells = copy.directory().resolve(SAVED_CELLS);
      if (malformed) Files.writeString(cells, "{}");
      else Files.delete(cells);
      var incomplete = checkpoints.read(reopened).review();
      assertEquals(held.review().compared(), incomplete.compared());
      if (beforeMissing) {
        assertTrue(incomplete.before().isEmpty());
        assertEquals(held.review().after(), incomplete.after());
        assertEquals(
            DesignChanges.Outcome.NO_CHECKPOINT_CELLS, incomplete.design().orElseThrow().outcome());
      } else {
        assertTrue(incomplete.after().isEmpty());
        assertEquals(held.review().before(), incomplete.before());
        assertTrue(incomplete.design().isEmpty());
      }
      var unread =
          (beforeMissing ? incomplete.beforeUnread() : incomplete.afterUnread()).orElseThrow();
      assertTrue(
          unread
              .reason()
              .contains(malformed ? "isn’t in a form Studio can read" : "missing or unreadable"));
      assertEquals(unread.reason(), incomplete.designNote());
      assertFalse(engine.designCurrent(), "the restored design has no live check yet");
      assertSame(incomplete, ReviewSolveStanding.project(incomplete, true, null, engine));
      assertEquals(BEFORE, Files.readString(site.root().resolve("floor.ae")));
    }
  }

  private static Proposal.Acceptance accept(
      CheckpointReview checkpoints, Proposal proposal, Path root)
      throws IOException, InterruptedException {
    var source = TestEngine.projectRoot().resolve("demo/changes/neotrains-east");
    Files.copy(source.resolve("before.json"), root.resolve(LIVE_BEFORE));
    Files.copy(source.resolve("after.json"), root.resolve(LIVE_AFTER));
    checkpoints.sourceForTest(() -> LIVE_BEFORE);
    checkpoints.save(proposal);
    Files.writeString(root.resolve("floor.ae"), AFTER);
    proposal.compareCheckpoint();
    checkpoints.sourceForTest(() -> LIVE_AFTER);
    return checkpoints.accept(proposal, checkpoints.read(proposal).review());
  }

  private Path site() throws IOException {
    var root = Files.createDirectory(temporary.resolve("site"));
    Files.createDirectories(root.resolve(".ae/scene/cells"));
    Files.writeString(root.resolve("site.ae"), "site hall { language = 1 }\n");
    Files.writeString(root.resolve("floor.ae"), BEFORE);
    return root;
  }

  private static CheckpointReview reader(DemoSite site, LanguageServer engine) {
    return new CheckpointReview(
        site,
        engine,
        inputs -> {
          throw new AssertionError("This comparison must not start a second engine");
        },
        () -> {});
  }

  private static void assertFileChange(Review review) {
    var file = review.files().getFirst();
    assertEquals("floor.ae", file.path());
    assertEquals(BEFORE, file.before());
    assertEquals(AFTER, file.after());
  }
}
