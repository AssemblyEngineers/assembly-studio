package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorProposalAdoptionTest {
  private static final Path FILE = Path.of("fence.ae");
  private static final String ORIGINAL = "# Fence design\n";
  private static final String UNSAVED = "# Local edit\n";
  private static final Review.FileDiff DELETION =
      new Review.FileDiff(FILE.toString(), FileChange.Kind.DELETED, false, true, ORIGINAL, null);

  @TempDir Path root;
  private DemoSite site;
  private EditorPanel editor;
  private EditorPanel.Tab original;

  @BeforeEach
  void openEditor() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site gate {\n  language = 1\n}\n");
    Files.writeString(root.resolve(FILE), ORIGINAL);
    site = DemoSite.openLocal(root);
    editor =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(site, ignored -> {}, ignored -> null);
        });
    original = openFile();
  }

  @AfterEach
  void closeEditor() throws Exception {
    edt(() -> {
      editor.dispose();
      return null;
    });
    site.lsp().close();
  }

  @Test
  void aCleanTabClosesWhenItsFileIsAbsent() throws Exception {
    Files.delete(root.resolve(FILE));
    var adoption = stageDeletion();
    try {
      assertTrue(edt(() -> editor.hasOpenTab(original)));
    } finally {
      adoption.publish();
    }
    assertFalse(edt(() -> editor.hasOpenTab(original)));
  }

  @Test
  void anAlreadyDirtyTabKeepsItsUnsavedText() throws Exception {
    appendLocalEdit();
    Files.delete(root.resolve(FILE));
    adoptDeletion().get(5, TimeUnit.SECONDS);
    assertUnsavedEditSurvives();
  }

  @Test
  void typingAfterTheWorkerConfirmsAbsenceKeepsTheTabAndItsUnsavedText() throws Exception {
    Files.delete(root.resolve(FILE));
    var adoption = stageDeletion();
    try {
      appendLocalEdit();
    } finally {
      adoption.publish();
    }
    assertUnsavedEditSurvives();
    // The tab now stands for a deleted file, so undoing the typing still leaves it to save.
    assertTrue(edt(editor.textCommands()::undo));
    assertEquals(ORIGINAL, edt(editor::currentText));
    assertTrue(edt(editor::currentDirty));
    assertTrue(edt(editor.textCommands()::redo));
    assertEquals(ORIGINAL + UNSAVED, edt(editor::currentText));
  }

  @Test
  void editingAndUndoingDuringAdoptionKeepsTheNewerCleanRevision() throws Exception {
    Files.delete(root.resolve(FILE));
    var adoption = stageDeletion();
    try {
      appendLocalEdit();
      assertTrue(edt(editor.textCommands()::undo));
      assertFalse(edt(editor::currentDirty));
    } finally {
      adoption.publish();
    }
    assertSame(original, edt(editor::current));
    assertEquals(ORIGINAL, edt(editor::currentText));
    assertTrue(edt(editor::currentDirty), "the deleted file can be saved back from its tab");
  }

  @Test
  void aFileRecreatedBeforeAdoptionKeepsItsTab() throws Exception {
    var replacement = "# Recreated locally\n";
    Files.delete(root.resolve(FILE));
    Files.writeString(root.resolve(FILE), replacement);
    adoptDeletion().get(5, TimeUnit.SECONDS);
    assertSame(original, edt(editor::current));
    assertEquals(ORIGINAL, edt(editor::currentText));
    assertEquals(replacement, Files.readString(root.resolve(FILE)));
  }

  @Test
  void reopeningThePathWhileAdoptionWaitsKeepsTheReplacementTab() throws Exception {
    Files.delete(root.resolve(FILE));
    var adoption = stageDeletion();
    EditorPanel.Tab reopened;
    try {
      assertTrue(edt(editor::closeCurrent));
      Files.writeString(root.resolve(FILE), ORIGINAL);
      reopened = openFile();
      assertNotSame(original, reopened);
    } finally {
      adoption.publish();
    }
    assertSame(reopened, edt(editor::current));
    assertEquals(ORIGINAL, edt(editor::currentText));
  }

  @Test
  void replacingTheDocumentWhileAdoptionWaitsKeepsTheSameTab() throws Exception {
    Files.delete(root.resolve(FILE));
    var adoption = stageDeletion();
    try {
      Files.writeString(root.resolve(FILE), ORIGINAL);
      var replacement = StudioDocument.openInSite(root, FILE);
      Files.delete(root.resolve(FILE));
      edt(() -> {
        original.buffer.replaceDocument(replacement);
        return null;
      });
    } finally {
      adoption.publish();
    }
    assertSame(original, edt(editor::current));
    assertEquals(ORIGINAL, edt(editor::currentText));
  }

  private void appendLocalEdit() throws Exception {
    edt(() -> {
      original.editor.area().append(UNSAVED);
      return null;
    });
  }

  private void assertUnsavedEditSurvives() throws Exception {
    assertSame(original, edt(editor::current));
    assertTrue(edt(editor::currentDirty));
    assertEquals(ORIGINAL + UNSAVED, edt(editor::currentText));
    assertTrue(Files.notExists(root.resolve(FILE)));
  }

  private StagedAdoption stageDeletion() throws Exception {
    var publication = new CompletableFuture<Runnable>();
    edt(() -> {
      EditorTestHooks.reloadDelivery(editor, publication::complete);
      return null;
    });
    var done = adoptDeletion();
    return new StagedAdoption(publication.get(5, TimeUnit.SECONDS), done);
  }

  private record StagedAdoption(Runnable publication, CompletableFuture<Void> done) {
    void publish() throws Exception {
      SwingUtilities.invokeAndWait(publication);
      done.get(5, TimeUnit.SECONDS);
    }
  }

  private EditorPanel.Tab openFile() throws Exception {
    var opened = new CompletableFuture<EditorPanel.Tab>();
    edt(() -> {
      editor.openForDrawing(FILE, () -> opened.complete(editor.current()));
      return null;
    });
    return opened.get(5, TimeUnit.SECONDS);
  }

  private CompletableFuture<Void> adoptDeletion() throws Exception {
    var done = new CompletableFuture<Void>();
    edt(() -> {
      editor.adoptProposed(List.of(DELETION), () -> done.complete(null));
      return null;
    });
    return done;
  }
}
