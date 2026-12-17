package org.assemblyengine.studio.workspace.editor;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.workspace.StandaloneEditorFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EditorComparisonOwnershipTest {
  private static final Path FILE = Path.of("site.ae");

  @TempDir Path root;
  private final SessionOperations operations = new SessionOperations();
  private StandaloneEditorFixture fixture;
  private EditorPanel editor;

  @BeforeEach
  void openSource() throws Exception {
    Files.writeString(root.resolve(FILE), "original\n");
    fixture = StandaloneEditorFixture.open(root, FILE, operations, new UnavailableLanguageServer());
    editor = fixture.panel();
    SwingUtilities.invokeAndWait(() -> editor.comparisonActions(null, () -> {}, () -> {}));
  }

  @AfterEach
  void closeSource() throws Exception {
    if (fixture != null) fixture.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void newerReviewWinsWhenYieldingAFindingPublishesAnotherReview(boolean closeFirst)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var finding = new JPanel();
      var firstReview = new JPanel();
      var newerReview = new JPanel();
      assertTrue(
          editor.showFindingComparison(
              finding,
              () -> {
                if (closeFirst) editor.closeFindingComparison(finding);
                editor.reviewDiff(newerReview);
              }));

      editor.reviewDiff(firstReview);
      editor.closeFindingComparison(finding);

      assertTrue(editor.comparing());
      assertTrue(SwingUtilities.isDescendingFrom(newerReview, editor));
      assertNull(firstReview.getParent());
      assertNull(finding.getParent());
    });
  }

  @Test
  void aSaveConflictReadBelongsToTheComparisonRevisionThatStartedIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> fixture.source().setText("my draft\n"));
    Files.writeString(root.resolve(FILE), "external edit\n");
    var outcome = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> editor.saveCurrent(outcome::complete));
    var conflict = outcome.get(5, TimeUnit.SECONDS).conflict();
    assertNotNull(conflict);
    var draft = onEdt(() -> editor.current().buffer.guardReload(editor.selectionGeneration()));
    var finding = new JPanel();

    SwingUtilities.invokeAndWait(() -> {
      editor.compareSaveConflict(conflict, draft);
      assertTrue(
          editor.showFindingComparison(finding, () -> editor.closeFindingComparison(finding)));
      editor.reviewDiff(new DiffView(FILE.toString(), "before\n", "after\n"));
      assertNull(finding.getParent());
      editor.reviewDiff(null);
    });
    awaitEditorIo();
    assertFalse(onEdt(editor::comparing));

    SwingUtilities.invokeAndWait(() -> editor.compareSaveConflict(conflict, draft));
    awaitEditorIo();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.comparing());
      assertTrue(editor.comparisonAfterLine(FILE.toString()).isEmpty());
      editor.showFind();
      var search = (EditorSearch) named(editor, "comparisonSearch");
      assertNotNull(search);
      search.setQuery("my draft");
      assertTrue(search.find(true));

      editor.reviewDiff(null);
      editor.resetComparisonSearch();
      editor.closeFindingComparison(finding);

      assertTrue(editor.comparing());
      assertTrue(search.isVisible());
      assertTrue(search.find(false));
      assertEquals("my draft\n", editor.currentText());
    });
  }

  private void awaitEditorIo() throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }
}
