package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What undo and redo of a workspace edit do to the tab of a file the edit made.
class WorkspaceEditReplayTest {
  private static final Path OPEN = Path.of("other.ae");
  private static final Path NOTES = Path.of("notes.ae");
  private static final String MADE = "# made\n";

  @TempDir Path temporary;

  private Path root;
  private final SessionOperations operations = new SessionOperations();
  private StandaloneEditorFixture editor;

  @BeforeEach
  void site() throws Exception {
    root = temporary.toRealPath();
    Files.writeString(root.resolve(OPEN), "# other\n");
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    editor = StandaloneEditorFixture.open(root, OPEN, operations, new UnavailableLanguageServer());
  }

  @AfterEach
  void close() throws Exception {
    editor.close();
  }

  @Test
  void undoParksTheTypingOfADeletedFilesTabAndClosesItAndRedoReopensIt() throws Exception {
    apply(
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.LocalFile(
                    root.resolve(NOTES).toUri().toString(), null, null, null, MADE))));
    var panel = editor.panel();
    SwingUtilities.invokeAndWait(() -> panel.open(NOTES));
    DesignEditUndoTest.awaitIdle(operations);
    var notes = onEdt(panel::selectedEditor);
    assertEquals(NOTES, notes.file());
    // Typing undone after the edit leaves a redo that shared history must keep with the tab.
    SwingUtilities.invokeAndWait(() -> {
      notes.area().append("typed\n");
      notes.area().undoLastAction();
      assertEquals("Redo Typing", panel.historyName(true, false));
    });

    assertEquals(Optional.empty(), replay(false));
    assertFalse(Files.exists(root.resolve(NOTES)));
    assertFalse(onEdt(() -> panel.hasTab(NOTES)), "the deleted file's tab closed");
    assertEquals(Optional.empty(), onEdt(() -> panel.openDesignText(NOTES)));
    // Shared history holds the parked editor: its next redo is the edit, not the typing.
    assertEquals("Edit design", onEdt(() -> notes.historyName(true)));

    assertEquals(Optional.empty(), replay(true));
    assertEquals(MADE, Files.readString(root.resolve(NOTES)));
    assertTrue(onEdt(() -> panel.hasTab(NOTES)), "redo reopened the parked tab");
    SwingUtilities.invokeAndWait(() -> {
      panel.selectPath(NOTES);
      assertSame(notes, panel.selectedEditor(), "the parked editor came back, not a new one");
      assertEquals(MADE, notes.area().getText());
      assertTrue(notes.area().isEditable());
      assertEquals("Redo Typing", panel.historyName(true, false), "the typing redo came back");
      assertEquals(List.of(), panel.dirtyFiles());
    });
  }

  private void apply(WorkspaceEdit edit) throws Exception {
    var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    SwingUtilities.invokeAndWait(() -> editor.panel().applyWorkspaceEdit(edit, done::complete));
    assertInstanceOf(WorkspaceEditApplier.Applied.class, done.get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
  }

  private Optional<String> replay(boolean redo) throws Exception {
    var replayed = onEdt(() -> editor.panel().replayDesign(redo)).get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return replayed;
  }
}
