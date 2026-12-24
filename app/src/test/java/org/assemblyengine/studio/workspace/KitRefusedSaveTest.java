package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Whatever waited for a painted cell that the engine then refuses hears that it was refused, and
/// why, and nothing is written in its name.
class KitRefusedSaveTest {
  private static final String PATH = KitSite.KIT.toString();

  @TempDir Path temporary;

  @Test
  void aSaveFromTheGridSaysWhy() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = holdAStroke(site);
      var saved = edt(() -> site.view.kitPanes().save(editor));
      refuse(site);

      assertEquals(Optional.of("Studio didn’t save " + PATH + "."), answer(saved));
      var status = site.status();
      assertTrue(status.startsWith("Studio didn’t save " + PATH + ". ") && refusal(status), status);
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void anAgentsTurnSaysWhyItDidNotStart() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      holdAStroke(site);
      var turn = new CompletableFuture<String>();
      edt(() -> {
        site.view.documentsForTest().saveForAgent(() -> turn.complete("started"), turn::complete);
        return null;
      });
      refuse(site);

      var why = answer(turn);
      assertTrue(refusal(why) && !why.contains("null"), why);
    }
  }

  @Test
  void aSaveOfTheDesignFilesAnswersWithTheReasonAndNoFile() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      holdAStroke(site);
      var done = new CompletableFuture<EditorPanel.SaveOutcome>();
      edt(() -> {
        site.view.editorPanel().saveDesignFiles(done::complete);
        return null;
      });
      refuse(site);

      var outcome = answer(done);
      assertEquals(EditorPanel.SaveCompletion.NOT_PAINTED, outcome.completion());
      assertTrue(refusal(outcome.error().getMessage()), outcome.error().getMessage());
    }
  }

  @Test
  void saveAllIsToldToGoNoFurther() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      holdAStroke(site);
      var saved = new AtomicInteger();
      var stopped = new CompletableFuture<Boolean>();
      edt(() -> {
        site.view.documentsForTest().saveAll(saved::incrementAndGet, () -> stopped.complete(true));
        return null;
      });
      refuse(site);

      assertTrue(answer(stopped));
      assertEquals(0, saved.get());
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void closingTheWindowIsCalledOffWithoutAsking() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      holdAStroke(site);
      var closed = new CompletableFuture<Boolean>();
      edt(() -> {
        // Asking would fail the test, since nothing answers.
        site.view.requestClose(() -> closed.complete(true), () -> closed.complete(false));
        return null;
      });
      refuse(site);

      assertEquals(false, answer(closed));
      assertTrue(refusal(site.status()), site.status());
    }
  }

  /// A kit can be too large for the request that paints it, which is made as the stroke's turn
  /// comes, with the save already waiting.
  @Test
  void aSaveBehindAPaintRequestThatCannotBeMadeSaysWhyAndNothingIsSaved() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.hold();
      KitSite.paint(editor);
      edt(() -> {
        editor.moveTo(0, 0);
        editor.paintCell();
        return null;
      });
      site.engine.cannotAsk("ae/workspace/paint", new OutOfMemoryError("Java heap space"));

      var saved = edt(() -> site.view.kitPanes().save(editor));
      refuse(site);

      assertEquals(Optional.of("Studio didn’t save " + PATH + "."), answer(saved));
      assertEquals(
          "Studio didn’t save "
              + PATH
              + ". Studio ran out of memory asking the engine to paint. Nothing was painted.",
          site.status());
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  @Test
  void aSaveBehindAPaintReplyStudioCannotReadSaysItWasStudio() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var editor = site.openGrid();
      site.engine.unreadable("ae/workspace/paint", new OutOfMemoryError("Java heap space"));
      site.engine.hold();
      KitSite.paint(editor);

      var saved = edt(() -> site.view.kitPanes().save(editor));
      refuse(site);

      assertEquals(Optional.of("Studio didn’t save " + PATH + "."), answer(saved));
      assertEquals(
          "Studio didn’t save "
              + PATH
              + ". Studio ran out of memory reading the engine’s reply. Nothing was painted.",
          site.status());
      assertEquals(KitSite.TEXT, site.text());
    }
  }

  /// Paints a cell from the grid and leaves the engine to answer it.
  private static KitEditor holdAStroke(KitSite site) throws Exception {
    var editor = site.openGrid();
    site.engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    site.engine.hold();
    KitSite.paint(editor);
    return editor;
  }

  private static void refuse(KitSite site) throws Exception {
    edt(() -> {
      site.engine.release();
      return null;
    });
    awaitState(
        () -> !site.view.editorPanel().kitDocument(site.tab()).pending(), "the refused stroke");
  }

  private static boolean refusal(String text) {
    return text.endsWith("The engine couldn’t finish this task. Nothing was painted.");
  }

  private static <T> T answer(CompletableFuture<T> answer) throws Exception {
    return answer.get(10, TimeUnit.SECONDS);
  }
}
