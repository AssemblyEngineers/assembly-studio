package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckpointReplayIoTest {
  private static final Path FIRST = Path.of("gate.ae");
  private static final Path SECOND = Path.of("shed.ae");
  private static final String FIRST_BEFORE = "block gate {\n  box = [1, 2, 3]\n}\n";
  private static final String SECOND_BEFORE = "block shed {\n  box = [2, 3, 4]\n}\n";
  private static final String FIRST_KEPT = FIRST_BEFORE + "# Accepted gate\n";
  private static final String SECOND_KEPT = SECOND_BEFORE + "# Accepted shed\n";
  private static final String FIRST_DRAFT = FIRST_KEPT + "# Draft café\n";
  private static final String SECOND_DRAFT = SECOND_KEPT + "# Draft shed  \n";
  private static final String FAILURE = "Could not move the staged file.";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private CheckpointStore store;

  @BeforeEach
  void undoKeepWithTwoDrafts() throws Exception {
    site = Files.createDirectory(temp.resolve("station")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    Files.writeString(site.resolve(FIRST), FIRST_BEFORE);
    Files.writeString(site.resolve(SECOND), SECOND_BEFORE);
    preferences = new StudioPreferences(temp.resolve("settings/preferences.properties"));
    preferences.setSiteTrust(site, false);
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(
              DemoSite.openLocal(site), path -> {}, theme -> {}, null, preferences);
        });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    var review = view.proposals();
    awaitState(() -> review.agentTurnUnavailableReason() == null, "agent checkpoint controls");
    var turn = onEdt(review::prepareAgentTurn).get(5, TimeUnit.SECONDS);
    Files.writeString(site.resolve(FIRST), FIRST_KEPT);
    Files.writeString(site.resolve(SECOND), SECOND_KEPT);
    onEdt(() -> review.finishAgentTurn(turn)).get(5, TimeUnit.SECONDS);
    awaitState(() -> view.unavailableReason("proposal.accept") == null, "Keep changes");
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    awaitState(() -> !review.isOpen() && !review.busy(), "the kept proposal");

    appendDraft(FIRST, FIRST_KEPT, FIRST_DRAFT);
    appendDraft(SECOND, SECOND_KEPT, SECOND_DRAFT);
    var sheet = new CompletableFuture<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().onHistoryConfirmation(sheet::complete));
    var undo = onEdt(view::undoDesignEdit);
    var button = sheet.get(5, TimeUnit.SECONDS).primaryButton();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Undo both", button.getText());
      button.doClick(0);
    });
    assertEquals(Optional.empty(), undo.get(5, TimeUnit.SECONDS));
    awaitState(
        () -> view.unavailableReason("edit.redo-workspace-edit") == null, "Redo Keep changes");
    assertTab(FIRST, FIRST_BEFORE, FIRST_BEFORE);
    assertTab(SECOND, SECOND_BEFORE, SECOND_BEFORE);
    var storeField = Proposal.class.getDeclaredField("store");
    storeField.setAccessible(true);
    store = (CheckpointStore) storeField.get(onEdt(review::proposal));
  }

  @AfterEach
  void close() throws Exception {
    if (view == null) return;
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      view.editorPanel().writes().whenIdle(() -> idle.complete(null));
    });
    idle.get(5, TimeUnit.SECONDS);
    WorkspaceFrame.closeWrites(preferences.flushWrites()).completion().get(5, TimeUnit.SECONDS);
  }

  @Test
  void redoInterruptedOnTheSecondWritePublishesBothDraftsOnTheirOwnBaselines() throws Exception {
    failOneCheckedPut(SECOND);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(problem, onEdt(() -> view.statusBar().message()));
    assertEquals(FAILURE, problem);
    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_BEFORE, SECOND_DRAFT);
    assertEquals(problem, onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));
    assertPendingJournal();
  }

  @Test
  void redoInterruptedBeforeWritingCanRetryWithBothDrafts() throws Exception {
    failOneCheckedPut(FIRST);

    var problem = onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS).orElseThrow();

    assertEquals(problem, onEdt(() -> view.statusBar().message()));
    assertEquals(FAILURE, problem);
    assertEquals(FIRST_BEFORE, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_BEFORE, FIRST_BEFORE);
    assertTab(SECOND, SECOND_BEFORE, SECOND_BEFORE);
    assertPendingJournal();
    assertNull(onEdt(() -> view.unavailableReason("edit.redo-workspace-edit")));

    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(5, TimeUnit.SECONDS));

    assertEquals(FIRST_KEPT, Files.readString(site.resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(site.resolve(SECOND)));
    assertTab(FIRST, FIRST_KEPT, FIRST_DRAFT);
    assertTab(SECOND, SECOND_KEPT, SECOND_DRAFT);
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  private void appendDraft(Path file, String saved, String draft) throws Exception {
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    awaitState(() -> !editor.isBusy() && editor.selectPath(file), "the editor for " + file);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(saved, editor.currentText());
      editor.selectedEditor().area().append(draft.substring(saved.length()));
    });
    assertTab(file, saved, draft);
  }

  private void assertTab(Path file, String saved, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(file));
      assertEquals(saved, editor.current().buffer.savedText(), "saved text in " + file);
      assertEquals(text, editor.currentText(), "draft in " + file);
      assertEquals(!text.equals(saved), editor.currentDirty(), "dirty state in " + file);
    });
  }

  private void assertPendingJournal() {
    assertTrue(Files.isRegularFile(store.directory().resolve("restore.json")));
    assertTrue(store.interruptedRestore().isEmpty());
  }

  private void failOneCheckedPut(Path file) throws Exception {
    var targetToFail = site.resolve(file);
    var armed = new AtomicBoolean(true);
    var writes = CheckpointStore.class.getDeclaredField("writes");
    writes.setAccessible(true);
    writes.set(
        store,
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target, MutationCheck check)
              throws IOException {
            FileWrites.ATOMIC.put(
                source,
                target,
                () -> {
                  check.verify();
                  // Fail after staging and validation, before the move can affect the target.
                  if (target.equals(targetToFail) && armed.getAndSet(false))
                    throw new IOException(FAILURE);
                });
          }

          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            FileWrites.ATOMIC.put(source, target);
          }

          @Override
          public void delete(Path target) throws IOException {
            FileWrites.ATOMIC.delete(target);
          }
        });
  }
}
