package org.assemblyengine.studio.workspace.findings;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.workspace.StandaloneEditorFixture;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealFindingFixReviewTest {
  private static final Path SITE = Path.of("bay/assembly.ae");
  private static final Path FLOOR = Path.of("bay/floor.ae");
  private static final Path WALL = Path.of("bay/wall.ae");
  private static final String STONE = "minecraft:stone";
  private static final String TYPO = "minecraft:stnoe";
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final Path FIXTURE =
      TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");

  @Test
  void previewsTheFilteredEngineFixForAnUnseenFileAndUndoesOneBufferChange(@TempDir Path directory)
      throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "The pinned Engine runtime is required");
    var root = directory.toRealPath();
    String original = writeSite(root);
    try (var engine = WorldServeFixture.connect(ae, WorldServeFixture.convert(ae, root))) {
      var operations = new SessionOperations();
      var site = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
      var fixture = StandaloneEditorFixture.open(site, SITE, operations, engine);
      try {
        awaitFixes(engine);
        reviewAndApply(root, original, fixture.panel(), engine);
      } finally {
        fixture.close();
      }
    }
  }

  private static String writeSite(Path root) throws Exception {
    Files.copy(FIXTURE.resolve("site.ae"), root.resolve("site.ae"));
    for (var input :
        List.of(
            Path.of(".ae", "registry", REGISTRY + ".json"),
            Path.of(".ae", "snapshots", SNAPSHOT + ".json"))) {
      Files.createDirectories(root.resolve(input).getParent());
      Files.copy(FIXTURE.resolve(input), root.resolve(input));
    }
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    var original = Files.readString(FIXTURE.resolve(FLOOR.getFileName())).replace(STONE, TYPO);
    Files.writeString(root.resolve(FLOOR.getFileName()), original);
    Files.writeString(root.resolve(WALL.getFileName()), original.replace("floor", "wall"));
    return original;
  }

  private static void awaitFixes(LanguageServer engine) throws Exception {
    EngineWaits.awaitResponsive(engine, 20);
    engine
        .setContext(
            LanguageContext.Change.select(SNAPSHOT), LanguageContext.Change.select(REGISTRY))
        .get(20, TimeUnit.SECONDS);
    EngineWaits.await(
        engine,
        () ->
            !engine.checkingDesign()
                && engine.checkedWithChosenInputs()
                && engine.diagnostics().stream()
                        .filter(finding -> !finding.fixTitle().isBlank())
                        .count()
                    == 2,
        Duration.ofSeconds(20),
        () -> "The engine did not offer both block fixes");
  }

  private static void reviewAndApply(
      Path root, String original, EditorPanel editor, LanguageServer engine) throws Exception {
    var updates = new LinkedBlockingQueue<FindingFixReview.Update>();
    var review =
        onEdt(() ->
            new FindingFixReview(
                engine,
                editor,
                root,
                () ->
                    engine.diagnostics().stream()
                        .filter(d -> d.file().equals(FLOOR.toString()))
                        .toList(),
                updates::add));
    try {
      var preview = preview(review, updates);
      assertEquals(FLOOR.toString(), preview.diagnostic().file());
      assertEquals(preview.diagnostic().fixTitle(), preview.title());
      var snippet = preview.snippets().getFirst();
      assertEquals(0, preview.diagnostic().line());
      assertEquals(2, snippet.range().start().line());
      assertEquals("\"" + TYPO + "\"", snippet.before());
      assertEquals("\"" + STONE + "\"", snippet.after());
      assertFalse(engine.fileVersions().containsKey(FLOOR.toString()));
      assertEquals(SITE, onEdt(editor::currentFile));

      var changed = original.replace("[15, 0, 15]", "[14, 0, 15]");
      Files.writeString(root.resolve(FLOOR), changed);
      SwingUtilities.invokeAndWait(() -> review.accept(preview));
      assertTrue(settled(updates).message().contains("changed"));
      assertEquals(changed, Files.readString(root.resolve(FLOOR)));
      assertEquals(SITE, onEdt(editor::currentFile));
      Files.writeString(root.resolve(FLOOR), original);

      // The watcher can announce the restored file while the fresh decision is opening it.
      // Report the write through Studio and wait for the new check before previewing again.
      long previous = engine.completedDesignCheck().orElseThrow().compile();
      engine.filesWritten(List.of(FLOOR));
      EngineWaits.await(
          engine,
          () ->
              !engine.checkingDesign()
                  && engine
                      .completedDesignCheck()
                      .filter(check -> check.compile() > previous)
                      .isPresent()
                  && engine.checkedWithChosenInputs()
                  && engine.diagnostics().stream()
                      .anyMatch(d -> d.file().equals(FLOOR.toString()) && !d.fixTitle().isBlank()),
          "a fresh check for the restored floor");

      var fresh = preview(review, updates);
      SwingUtilities.invokeAndWait(() -> review.accept(fresh));
      assertEquals("Fix applied to the open design file.", settled(updates).message());
      assertEquals(FLOOR, onEdt(editor::currentFile));
      assertEquals(
          original.replace(TYPO, STONE), onEdt(() -> editor.openDesignText(FLOOR).orElseThrow()));
      assertEquals(original, Files.readString(root.resolve(FLOOR)));
      assertEquals(original.replace("floor", "wall"), Files.readString(root.resolve(WALL)));

      assertEquals("Undo " + fresh.title(), onEdt(() -> editor.historyName(false, true)));
      assertTrue(onEdt(() -> editor.replayDesign(false)).get(5, TimeUnit.SECONDS).isEmpty());
      assertEquals(original, onEdt(() -> editor.openDesignText(FLOOR).orElseThrow()));
      assertEquals("Undo", onEdt(() -> editor.historyName(false, true)));
      assertEquals(original, Files.readString(root.resolve(FLOOR)));
    } finally {
      SwingUtilities.invokeAndWait(review::close);
    }
  }

  private static FindingFixReview.Row preview(
      FindingFixReview review, LinkedBlockingQueue<FindingFixReview.Update> updates)
      throws Exception {
    SwingUtilities.invokeAndWait(review::refresh);
    var settled = settled(updates);
    assertEquals(2, settled.rows().size(), settled::toString);
    var row =
        settled.rows().stream().filter(FindingFixReview.Row::applicable).findFirst().orElseThrow();
    var manual = settled.rows().stream().filter(r -> !r.applicable()).findFirst().orElseThrow();
    assertEquals(FindingFix.range(row.diagnostic()), FindingFix.range(manual.diagnostic()));
    assertTrue(row.conflicts().isEmpty());
    assertTrue(manual.reason().contains("no automatic fix"));
    return row;
  }

  private static FindingFixReview.Update settled(
      LinkedBlockingQueue<FindingFixReview.Update> updates) throws InterruptedException {
    while (true) {
      var update = updates.poll(20, TimeUnit.SECONDS);
      if (update == null) throw new AssertionError("The fix review did not finish.");
      if (!update.busy()) return update;
    }
  }
}
