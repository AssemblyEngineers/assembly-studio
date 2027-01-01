package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.junit.jupiter.api.Test;

/// Without a block list the comparison says why it has no cells, and catches up.
class RealAddedCellsWithoutBlockListTest extends RealAddedCellsReviewSupport {
  @Test
  void withNoBlockListBothViewsSayWhyAndCatchUpOnceOneIsChosen() throws Exception {
    try (var review = open(false)) {
      var pane = review.pane();
      await(
          () -> edt(() -> pane.reviewSaysForTest(false)).endsWith(NO_BLOCK_LIST),
          () -> "After never said why: " + review.state());
      // Each side is read on its own, so Before can still be checking when After has its answer.
      await(
          () ->
              ("Studio couldn’t read the cells when this checkpoint was saved. " + NO_BLOCK_LIST)
                  .equals(edt(() -> pane.reviewSaysForTest(true))),
          () -> "Before never said why: " + review.state());
      for (boolean was : List.of(true, false)) {
        // The reason shows before its details do, and the details are empty again for a moment when
        // the view asks once more. So this judges the text that ended the wait.
        var shown = new AtomicReference<String>();
        await(
            () -> {
              shown.set(edt(() -> pane.reviewDetailsForTest(was)));
              return !shown.get().isEmpty();
            },
            () -> "The refusal never showed its details: " + review.state());
        var details = shown.get();
        assertTrue(
            details.startsWith("ae/scene/designCells: Invalid params (code -32602)")
                && details.contains("\"cause\":\"no_design\"")
                && details.contains("\"code\":\"AE7006\""),
            "the engine's refusal is under Details: " + details);
      }
      // Retry is gone for that moment too.
      await(
          () -> edt(() -> named(pane, "reviewCellsRetry").isVisible()),
          () -> "Retry never stayed: " + review.state());
      String unchecked =
          "No findings in the changed files, but their cells were not checked: no block list is"
              + " chosen.";
      await(
          () -> unchecked.equals(edt(review::check)),
          () -> "The check never reported the missing block list: " + review.state());

      // The builder chooses the block list with the review still open.
      var registry = review.site().resolve(".ae-world/registry");
      try (var files = Files.list(review.terrain().resolve("registry"))) {
        for (var file : files.toList()) Files.copy(file, registry.resolve(file.getFileName()));
      }
      review
          .engine()
          .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select(REGISTRY))
          .get(60, TimeUnit.SECONDS);
      review.platformIsDrawnAndFramed();
      assertEquals(
          "Read from the checkpoint’s files with the world snapshot and block list chosen now.",
          edt(() -> pane.reviewSaysForTest(true)));
      assertEquals("", edt(() -> pane.reviewDetailsForTest(true)));
      assertEquals("", edt(() -> pane.reviewDetailsForTest(false)));
      assertTrue(!edt(() -> named(pane, "reviewCellsRetry").isVisible()));
    }
    noEngineLeftRunning();
  }
}
