package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckpointReviewIoTest {
  private enum FailurePoint {
    BEFORE_MOVE,
    AFTER_MOVE
  }

  private static final Path GATE = Path.of("gate.ae");
  private static final Path RAMP = Path.of("ramp.ae");
  private static final Path SHED = Path.of("shed.ae");
  private static final String GATE_BEFORE = "# Original gate\n";
  private static final String GATE_EDITED = "# Edited gate\n";
  private static final String RAMP_BEFORE = "# Original ramp\n";
  private static final String SHED_BEFORE = "# Original shed\n";
  private static final String SHED_EDITED = "# Edited shed\n";
  private static final String IO_FAILURE = "Could not move the staged file.";

  @TempDir Path temp;
  private Path root;
  private DemoSite site;
  private StudioPreferences preferences;
  private WorkspaceView view;

  @BeforeEach
  void open() throws Exception {
    root = Files.createDirectory(temp.resolve("station")).toRealPath();
    Files.writeString(root.resolve("site.ae"), "site station { language = 1 }\n");
    Files.writeString(root.resolve(GATE), GATE_BEFORE);
    Files.writeString(root.resolve(RAMP), RAMP_BEFORE);
    Files.writeString(root.resolve(SHED), SHED_BEFORE);
    preferences = new StudioPreferences(temp.resolve("settings/preferences.properties"));
    preferences.setSiteTrust(root, false);
    site = DemoSite.openLocal(root);
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var workspace =
              WorkspaceView.of(site).changeTheme(theme -> {}).preferences(preferences).build();
          proposals(workspace.proposals()).noticeForTest(text -> {});
          return workspace;
        });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
    awaitState(() -> view.unavailableReason("checkpoint.save") == null, "Save checkpoint");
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
  void checkpointUndoPublishesConfirmedWritesWhenALaterMoveFails() throws Exception {
    saveAndEdit();
    Files.delete(root.resolve(RAMP));
    var listing = site.discoverDesignFiles();
    SwingUtilities.invokeAndWait(() -> site.publishDesignFiles(listing));
    assertFalse(onEdt(() -> site.designFiles().contains(RAMP)));
    run("proposal.review");
    awaitState(() -> reviewedPaths().equals(List.of("gate.ae", "ramp.ae", "shed.ae")), "Review");
    openTab(GATE);
    openTab(SHED);
    assertTab(GATE, GATE_EDITED);
    assertTab(SHED, SHED_EDITED);
    var store = failMove(SHED, FailurePoint.BEFORE_MOVE);
    long backup = store.nextNumber();

    run("proposal.reject");

    assertEquals(GATE_BEFORE, Files.readString(root.resolve(GATE)));
    assertEquals(RAMP_BEFORE, Files.readString(root.resolve(RAMP)));
    assertEquals(SHED_EDITED, Files.readString(root.resolve(SHED)));
    assertTab(GATE, GATE_BEFORE);
    assertTab(SHED, SHED_EDITED);
    assertTrue(onEdt(() -> site.designFiles().contains(RAMP)));
    assertTrue(onEdt(view.proposals()::isOpen));
    awaitState(() -> reviewedPaths().equals(List.of("shed.ae")), "remaining change in Review");
    var journal = pendingJournal(store);
    assertStopped(2, backup);

    String recorded = Files.readString(journal);
    run("proposal.reject");
    assertEquals(recorded, Files.readString(journal));
    assertEquals(
        List.of(backup), store.savedCheckpoints().stream().map(saved -> saved.id()).toList());
    assertEquals(SHED_EDITED, Files.readString(root.resolve(SHED)));
    assertTrue(onEdt(view.proposals()::isOpen));
  }

  @Test
  void recoveryPreservesNewTypingAndLeavesTheUnconfirmedMoveForTheJournal() throws Exception {
    saveAndEdit();
    run("proposal.review");
    awaitState(() -> reviewedPaths().equals(List.of("gate.ae", "shed.ae")), "Review");
    run("proposal.reject");
    var review = proposals(view.proposals());
    assertFalse(onEdt(review::isOpen));
    openTab(GATE);
    openTab(SHED);
    assertTab(GATE, GATE_BEFORE);
    assertTab(SHED, SHED_BEFORE);
    var store = failMove(SHED, FailurePoint.AFTER_MOVE);
    long backup = store.nextNumber();
    String draft = GATE_BEFORE + "# New typing\n";

    recoverWhileTyping(store.savedCheckpoints().getFirst().id(), draft);

    assertEquals(GATE_EDITED, Files.readString(root.resolve(GATE)));
    assertEquals(SHED_EDITED, Files.readString(root.resolve(SHED)));
    assertTab(GATE, GATE_EDITED, draft);
    assertTab(SHED, SHED_BEFORE);
    assertFalse(onEdt(review::isOpen));
    pendingJournal(store);
    assertStopped(1, backup);
    assertEquals(GATE_BEFORE, Files.readString(store.savedVersions(backup).resolve(GATE)));
    assertEquals(SHED_BEFORE, Files.readString(store.savedVersions(backup).resolve(SHED)));
  }

  @Test
  void aFailureBeforeAnyConfirmedWriteKeepsTheExistingFailurePath() throws Exception {
    saveAndEdit();
    run("proposal.review");
    awaitState(() -> reviewedPaths().equals(List.of("gate.ae", "shed.ae")), "Review");
    openTab(GATE);
    var store = failMove(GATE, FailurePoint.BEFORE_MOVE);

    run("proposal.reject");

    assertTab(GATE, GATE_EDITED);
    assertEquals(GATE_EDITED, Files.readString(root.resolve(GATE)));
    assertEquals(SHED_EDITED, Files.readString(root.resolve(SHED)));
    assertTrue(onEdt(view.proposals()::isOpen));
    pendingJournal(store);
    assertEquals("Studio couldn’t restore these files. Review them again.", status());
    assertEquals("Details", onEdt(() -> view.statusBar().actionLabel("status.details")));
  }

  private void saveAndEdit() throws Exception {
    run("checkpoint.save");
    Files.writeString(root.resolve(GATE), GATE_EDITED);
    Files.writeString(root.resolve(SHED), SHED_EDITED);
    SwingUtilities.invokeAndWait(
        () -> proposals(view.proposals()).confirmationForTest((plan, dirty) -> true));
  }

  private void recoverWhileTyping(long copy, String draft) throws Exception {
    var admitted = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try {
      var review = proposals(view.proposals());
      SwingUtilities.invokeAndWait(() -> {
        review.recoveryForTest(
            saved -> Optional.of(copy),
            (recovery, backup) -> {
              review.holdWorkerForTest(release);
              admitted.complete(null);
              return true;
            });
        view.run(ReviewTestHooks.RECOVER);
      });
      admitted.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.editorPanel().selectPath(GATE));
        view.editorPanel().selectedEditor().area().append(draft.substring(GATE_BEFORE.length()));
      });
    } finally {
      release.complete(null);
    }
    awaitState(() -> !proposals(view.proposals()).busy(), "checkpoint recovery to stop");
  }

  private Path pendingJournal(CheckpointStore store) {
    var journal = store.directory().resolve("restore.json");
    assertTrue(Files.isRegularFile(journal));
    assertTrue(store.interruptedRestore().isEmpty());
    return journal;
  }

  private void assertStopped(int changed, long backup) throws Exception {
    assertEquals(
        "Restore stopped after a file error. Studio confirmed "
            + changed
            + (changed == 1 ? " file change." : " file changes.")
            + " The earlier files are saved as checkpoint "
            + backup
            + ". Reopen the site so Studio can check whether it can finish the restore.",
        status());
  }

  private String status() throws Exception {
    return onEdt(() -> view.statusBar().message());
  }

  private List<String> reviewedPaths() {
    var review = proposals(view.proposals()).review();
    return review == null ? List.of() : review.files().stream().map(file -> file.path()).toList();
  }

  private void run(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(action));
    awaitState(() -> !proposals(view.proposals()).busy(), action + " to finish");
  }

  private void openTab(Path file) throws Exception {
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    awaitState(() -> !editor.isBusy() && editor.selectPath(file), "the editor for " + file);
  }

  private void assertTab(Path file, String text) throws Exception {
    assertTab(file, text, text);
  }

  private void assertTab(Path file, String saved, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(file));
      assertEquals(saved, editor.current().buffer.savedText(), "saved text in " + file);
      assertEquals(text, editor.currentText(), "editor text in " + file);
      assertEquals(!text.equals(saved), editor.currentDirty(), "dirty state in " + file);
    });
  }

  private CheckpointStore failMove(Path file, FailurePoint point) throws Exception {
    var storeField = Proposal.class.getDeclaredField("store");
    storeField.setAccessible(true);
    var store = (CheckpointStore) storeField.get(onEdt(proposals(view.proposals())::proposal));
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
                  if (point == FailurePoint.BEFORE_MOVE && target.equals(root.resolve(file)))
                    throw new IOException(IO_FAILURE);
                });
            if (point == FailurePoint.AFTER_MOVE && target.equals(root.resolve(file)))
              throw new IOException(IO_FAILURE);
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
    return store;
  }
}
