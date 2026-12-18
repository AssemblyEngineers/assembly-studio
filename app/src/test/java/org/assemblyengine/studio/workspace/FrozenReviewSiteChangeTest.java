package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.RecordingLocalSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Applied;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Outcome;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.editor.RestoredFiles;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A frozen Apply review shows the site's files as they were. A change to them ends it when it
/// happens, and not when Apply is pressed on a review that could only be refused.
class FrozenReviewSiteChangeTest {
  private static final String CHANGED =
      "A file in this site changed after the review. Review the command again.";
  private static final String PLAN = "p-49bcd844612d72ac";

  @TempDir Path temporary;
  private Path temp;
  private Path site;
  private StudioPreferences preferences;
  private MutationRuns runs;
  private final StandIns standIns = new StandIns();

  @BeforeEach
  void aPlannedSite() throws Exception {
    temp = temporary.toRealPath();
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    site = Files.createDirectories(temp.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site s {}\n");
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    var config = Files.createDirectories(temp.resolve("config"));
    preferences = new StudioPreferences(config.resolve("preferences.properties"));
    runs = new MutationRuns();
    Files.writeString(
        config.resolve("servers.json"),
        "{\"main\":{\"key\":\"ZnJvemVu\",\"port\":25575,\"sandbox\":true,\"sites\":[\""
            + site
            + "\"]}}\n");
  }

  /// An Apply form for the site, open on its review.
  private MutationPanel reviewed() throws Exception {
    return reviewed(null);
  }

  private MutationPanel reviewed(WorkspaceView view) throws Exception {
    var panel = form(MutationReview::capture, view);
    await("the review", () -> reviewing(panel));
    return panel;
  }

  /// An Apply form for the site that has been asked for its review.
  private MutationPanel form(MutationPanel.Capture capture) throws Exception {
    return form(capture, null);
  }

  private MutationPanel form(MutationPanel.Capture capture, WorkspaceView view) throws Exception {
    var exe = Files.writeString(temp.resolve("exe"), "#!/bin/sh\nexit 1\n");
    assertTrue(exe.toFile().setExecutable(true));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, SiteState.empty());
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              capture));
      if (view != null) view.mutationFormForTest(panel.get());
      WorldChangeTestHooks.open(panel.get(), defaults);
    });
    return panel.get();
  }

  private static boolean reviewing(MutationPanel panel) {
    return shown(panel, "mutationSubmit") && find(panel, "mutationEdit").isEnabled();
  }

  /// Whether the review was ended with the words every changed input gets, back on its inputs.
  private static boolean ended(MutationPanel panel) {
    return CHANGED.equals(((JTextComponent) find(panel, "mutationSummary")).getText())
        && shown(panel, "mutationSummary")
        && shown(panel, "mutationReview")
        && find(panel, "mutationReview").isEnabled()
        && !shown(panel, "mutationSubmit");
  }

  /// Whether the component is in the form and visible: the buttons a form does not offer are left
  /// out of it.
  private static boolean shown(MutationPanel panel, String name) {
    var found = find(panel, name);
    return found != null && found.isVisible();
  }

  private static void reviewAgain(MutationPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(() -> ((JButton) find(panel, "mutationReview")).doClick());
    await("the next review", () -> reviewing(panel));
  }

  @Test
  void aKnownChangeEndsTheReviewAtOnceAndAPossibleOneOnlyWhenAFileDiffers() throws Exception {
    var panel = reviewed();
    try {
      // Announced with nothing changed, as a finished command is: the review stands.
      SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(null));
      Thread.sleep(300);
      SwingUtilities.invokeAndWait(() -> assertTrue(reviewing(panel)));

      Files.writeString(site.resolve("site.ae"), "site s {\n}\n");
      SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(null));
      await("the review to end", () -> ended(panel));

      reviewAgain(panel);
      SwingUtilities.invokeAndWait(() -> {
        panel.siteFilesWritten(List.of(site.resolve("site.ae")));
        assertTrue(ended(panel), "a known change does not wait for a check");
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void aBurstOfAnnouncementsCostsOneCheckAndOneMoreAfterIt() throws Exception {
    var panel = reviewed();
    var checks = new java.util.concurrent.atomic.AtomicInteger();
    var together = new java.util.concurrent.atomic.AtomicInteger();
    var most = new java.util.concurrent.atomic.AtomicInteger();
    var gate = new java.util.concurrent.Semaphore(0);
    try {
      SwingUtilities.invokeAndWait(() -> {
        ((JCheckBox) find(panel, "mutationAcknowledgement")).doClick();
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checks.incrementAndGet();
              most.accumulateAndGet(together.incrementAndGet(), Math::max);
              try {
                gate.acquireUninterruptibly();
                return frozen.changed();
              } finally {
                together.decrementAndGet();
              }
            });
        for (int i = 0; i < 25; i++) panel.siteFilesMayHaveChanged(null);
      });
      await("the first check to start", () -> checks.get() == 1);
      // More arrive while it reads. However many, they are answered by one check after it.
      SwingUtilities.invokeAndWait(() -> {
        assertActionsBlocked(panel);
        for (int i = 0; i < 25; i++) panel.siteFilesMayHaveChanged(null);
      });
      gate.release();
      await("the check after it", () -> checks.get() == 2);
      SwingUtilities.invokeAndWait(() -> assertActionsBlocked(panel));
      gate.release();
      await("the review actions to be ready", () -> find(panel, "mutationSubmit").isEnabled());
      assertEquals(2, checks.get(), "fifty announcements, two checks");
      assertEquals(1, most.get(), "and never two at once");
      SwingUtilities.invokeAndWait(() -> assertTrue(reviewing(panel)));

      // Once it is quiet, the next announcement is checked again, and a real change ends it.
      Files.writeString(site.resolve("site.ae"), "site s {\n}\n");
      gate.release(10);
      SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(null));
      await("the review to end", () -> ended(panel));
      assertEquals(3, checks.get());
    } finally {
      gate.release(100);
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void aBatchOfPathsTheReviewLeavesOutIsNotCheckedAndAnyOtherIs() throws Exception {
    var review = new AtomicReference<MutationReview>();
    var panel =
        form((mode, engine, folder, config, name, id) -> {
          review.set(MutationReview.capture(mode, engine, folder, config, name, id));
          return review.get();
        });
    await("the review", () -> reviewing(panel));
    var checks = new java.util.concurrent.atomic.AtomicInteger();
    var finished = new java.util.concurrent.atomic.AtomicInteger();
    var leftOut =
        java.util.List.of(
            site.resolve(".git/HEAD"),
            site.resolve(".ae/snapshots/abc/region.bin"),
            site.resolve(".ae/fetches/journal.json"),
            site.resolve(".ae/plans/p-0000000000000000/manifest.json"),
            site.resolve(".ae/plans/" + PLAN + "/renders/top.png"));
    var read =
        java.util.List.of(
            site.resolve("site.ae"),
            site.resolve("new.ae"),
            site.resolve(".ae/plans/" + PLAN + "/manifest.json"),
            site.resolve("receipts/r-000000000001/receipt.json"),
            // The servers file and anything else outside the site is never taken as left out.
            temp.resolve("config/servers.json"),
            site);
    for (var path : leftOut) assertTrue(review.get().leavesOut(path), path.toString());
    for (var path : read) assertFalse(review.get().leavesOut(path), path.toString());
    try {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checks.incrementAndGet();
              try {
                return frozen.changed();
              } finally {
                finished.incrementAndGet();
              }
            });
        // A render, a fetch and a commit, as they arrive from the watcher.
        panel.siteFilesMayHaveChanged(leftOut);
      });
      Thread.sleep(300);
      assertEquals(0, checks.get(), "nothing the review read was named");
      SwingUtilities.invokeAndWait(() -> assertTrue(reviewing(panel)));

      // No path at all is what the watcher sends when folders changed and it cannot say which
      // files did. That is not knowing, so the review is checked whole.
      SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(java.util.List.of()));
      await("the check of an unknown change", () -> finished.get() == 1);
      assertEquals(1, checks.get());
      SwingUtilities.invokeAndWait(() -> assertTrue(reviewing(panel)));

      // One path it did read among them is enough, and a real change there ends the review.
      Files.writeString(site.resolve("site.ae"), "site s {\n}\n");
      var mixed = new ArrayList<Path>(leftOut);
      mixed.add(site.resolve("site.ae"));
      SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(mixed));
      await("the review to end", () -> ended(panel));
      assertEquals(2, checks.get());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  /// A check that cannot read what the review read knows of no change, so it does not claim one. It
  /// names what is gone.
  @Test
  void aReviewWhoseServersFileOrEngineIsGoneSaysThatAndNotThatASiteFileChanged() throws Exception {
    for (var gone : java.util.List.of("config/servers.json", "exe")) {
      // Each round starts from a servers file and an engine that are there.
      Files.writeString(
          temp.resolve("config/servers.json"),
          "{\"main\":{\"key\":\"ZnJvemVu\",\"port\":25575,\"sandbox\":true,\"sites\":[\""
              + site
              + "\"]}}\n");
      var panel = reviewed();
      try {
        Files.delete(temp.resolve(gone));
        SwingUtilities.invokeAndWait(() -> panel.siteFilesMayHaveChanged(null));
        String expected =
            gone.equals("exe")
                ? "Studio can no longer read the engine this review used. Review the command again."
                : "Studio can no longer read the servers file this review used. Review the command"
                    + " again.";
        await(
            "the review to end over " + gone,
            () ->
                expected.equals(((JTextComponent) find(panel, "mutationSummary")).getText())
                    && shown(panel, "mutationReview")
                    && !shown(panel, "mutationSubmit"));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }
  }

  @Test
  void aChangeAnnouncedWhileTheReviewIsPreparedIsCheckedOnceItIs() throws Exception {
    var captured = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var checking = new CountDownLatch(1);
    var finishCheck = new CountDownLatch(1);
    var panel =
        form((mode, engine, folder, config, name, id) -> {
          var frozen = MutationReview.capture(mode, engine, folder, config, name, id);
          // The file changes after the review has read it and before it is shown.
          try {
            Files.writeString(site.resolve("site.ae"), "site s {\n}\n");
            captured.countDown();
            release.await();
          } catch (Exception failure) {
            throw new AssertionError(failure);
          }
          return frozen;
        });
    try {
      assertTrue(captured.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checking.countDown();
              waitFor(finishCheck);
              return frozen.changed();
            });
        panel.siteFilesMayHaveChanged(null);
      });
      release.countDown();
      assertTrue(checking.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(reviewing(panel));
        assertActionsBlocked(panel);
        // Exercise the handlers even if an action event was already queued.
        ((JCheckBox) find(panel, "mutationAcknowledgement")).setSelected(true);
        dispatch((JButton) find(panel, "mutationSubmit"));
        dispatch((JButton) find(panel, "mutationDryRun"));
        assertTrue(runs.history(site).isEmpty());
        assertFalse(shown(panel, "mutationDryResult"));
      });
      finishCheck.countDown();
      await("the review to be shown and then ended", () -> ended(panel));
    } finally {
      release.countDown();
      finishCheck.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void pathsTheReviewLeavesOutDoNotRequireACheckAfterPreparation() throws Exception {
    var captured = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var checks = new AtomicInteger();
    var panel =
        form((mode, engine, folder, config, name, id) -> {
          var frozen = MutationReview.capture(mode, engine, folder, config, name, id);
          captured.countDown();
          waitFor(release);
          return frozen;
        });
    try {
      assertTrue(captured.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checks.incrementAndGet();
              return MutationReview.Part.SITE;
            });
        panel.siteFilesMayHaveChanged(List.of(site.resolve(".git/HEAD")));
        panel.siteFilesWritten(List.of(site.resolve(".ae/plans/" + PLAN + "/renders/top.png")));
      });
      release.countDown();
      await("the review to be ready", () -> find(panel, "mutationDryRun").isEnabled());
      assertEquals(0, checks.get());
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSupersededCheckCannotEndOrReleaseTheNewReview(boolean oldFoundChange) throws Exception {
    var panel = reviewed();
    var oldCheck = new AtomicReference<Thread>();
    var oldStarted = new CountDownLatch(1);
    var newStarted = new CountDownLatch(1);
    var finishOld = new CountDownLatch(1);
    var finishNew = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              oldCheck.set(Thread.currentThread());
              oldStarted.countDown();
              waitFor(finishOld);
              return oldFoundChange ? MutationReview.Part.SITE : null;
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(oldStarted.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> ((JButton) find(panel, "mutationEdit")).doClick());
      reviewAgain(panel);
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              newStarted.countDown();
              waitFor(finishNew);
              return frozen.changed();
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(newStarted.await(10, TimeUnit.SECONDS));
      finishOld.countDown();
      oldCheck.get().join(TimeUnit.SECONDS.toMillis(10));
      assertFalse(oldCheck.get().isAlive());
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(reviewing(panel));
        assertActionsBlocked(panel);
      });
      finishNew.countDown();
      await("the new review to be ready", () -> find(panel, "mutationDryRun").isEnabled());
    } finally {
      finishOld.countDown();
      finishNew.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void aCheckThatAnswersAfterTheFormClosedChangesNothingItShows() throws Exception {
    var panel = reviewed();
    var check = new AtomicReference<Thread>();
    var started = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var before = new AtomicReference<String>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              check.set(Thread.currentThread());
              started.countDown();
              waitFor(finish);
              return MutationReview.Part.SITE;
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(started.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        before.set(((JTextComponent) find(panel, "mutationSummary")).getText());
      });
      finish.countDown();
      check.get().join(TimeUnit.SECONDS.toMillis(10));
      assertFalse(check.get().isAlive());
      // The answer is queued on the event thread after the check returns; let it run.
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(before.get(), ((JTextComponent) find(panel, "mutationSummary")).getText());
        assertFalse(ended(panel), "a closed form is not sent back to its inputs");
      });
    } finally {
      finish.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void assertActionsBlocked(MutationPanel panel) {
    assertFalse(find(panel, "mutationAcknowledgement").isEnabled());
    assertFalse(find(panel, "mutationSubmit").isEnabled());
    assertFalse(find(panel, "mutationDryRun").isEnabled());
  }

  private static void dispatch(JButton button) {
    var action = new ActionEvent(button, ActionEvent.ACTION_PERFORMED, button.getActionCommand());
    for (var listener : button.getActionListeners()) listener.actionPerformed(action);
  }

  private static void waitFor(CountDownLatch latch) {
    try {
      assertTrue(latch.await(10, TimeUnit.SECONDS), "timed out waiting to finish the check");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  @Test
  void aNewDesignFileAndASaveEachEndAnOpenReviewInTheWorkspace() throws Exception {
    var view = unwatchedWorkspace();
    var panel = reviewed(view);
    try {
      SwingUtilities.invokeAndWait(() -> {
        standIns.newDesignFile.set((suggested, blocked, io, created) -> {
          var asked =
              NewDesignFileDialog.createScaffold(
                  site, suggested, blocked, NewDesignFileDialogTest.INLINE, created, file -> {});
          ((javax.swing.JTextField) find(asked, NewDesignFileDialog.FIELD)).setText("platform");
          asked.primaryButton().doClick();
        });
        view.run("file.new-design");
        assertTrue(Files.isRegularFile(site.resolve("platform.ae")));
        assertTrue(ended(panel), "the review ends as the file is made");
      });
      WorkspaceTestSupport.awaitLoaded(view);
      await("the new file's tab", () -> "platform.ae:1".equals(view.caretPlace()));

      reviewAgain(panel);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().selectedEditor().area().setText("// a platform\n");
        view.run("file.save");
      });
      await("the save to end the review", () -> ended(panel));
      assertEquals("// a platform\n", Files.readString(site.resolve("platform.ae")));
      SwingUtilities.invokeAndWait(() -> assertFalse(reviewing(panel)));
    } finally {
      closeWorkspace(view, panel);
    }
  }

  @Test
  void whatTheEditorWritesForARestoreOrAnAcceptedEditEndsAnOpenReviewAtOnce() throws Exception {
    var closed = Path.of("yard.ae");
    Files.writeString(site.resolve(closed), "");
    var view = unwatchedWorkspace();
    var panel = reviewed(view);
    try {
      SwingUtilities.invokeAndWait(() -> {
        // A restore that wrote nothing has nothing to say.
        view.editorPanel().syncAfterStartup(new RestoredFiles(Map.of(), Set.of()), failures -> {});
        assertTrue(reviewing(panel));
      });
      var restored = "site restored {}\n";
      Files.writeString(site.resolve("site.ae"), restored);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel()
            .syncAfterStartup(
                new RestoredFiles(Map.of(Path.of("site.ae"), () -> restored), Set.of()),
                failures -> {});
        assertTrue(ended(panel), "a restore ends the review as it is synced");
      });
      WorkspaceTestSupport.awaitLoaded(view);

      reviewAgain(panel);
      printAtStart(view, closed, "// accepted\n");
      assertEquals("// accepted\n", Files.readString(site.resolve(closed)));
      SwingUtilities.invokeAndWait(
          () -> assertTrue(ended(panel), "an accepted edit ends the review as it is written"));
    } finally {
      closeWorkspace(view, panel);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void anInspectorPrintKeepsTheReviewUntilTheBufferIsSaved(int language) throws Exception {
    var file = Path.of("site.ae");
    var original = "site s { language = 1 }\n";
    Files.writeString(site.resolve(file), original);
    var view = unwatchedWorkspace();
    var panel = reviewed(view);
    try {
      var replacement = "site s { language = " + language + " }\n";
      var block =
          new WorkspaceEdit.Range(
              new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(1, 0));
      print(view, file, block, replacement);
      assertEquals(original, Files.readString(site.resolve(file)));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(replacement, view.editorPanel().currentText());
        assertTrue(reviewing(panel), "the print did not change the reviewed files on disk");
        assertTrue(find(panel, "mutationDryRun").isEnabled(), "the review is still ready");
      });
      if (!replacement.equals(original)) {
        SwingUtilities.invokeAndWait(() -> view.run("file.save"));
        await("the save to end the review", () -> ended(panel));
        assertEquals(replacement, Files.readString(site.resolve(file)));
      }
    } finally {
      closeWorkspace(view, panel);
    }
  }

  @Test
  void aNewUnrelatedFileKeepsTheReviewAndANewDesignFileEndsIt() throws Exception {
    var view = unwatchedWorkspace();
    var panel = reviewed(view);
    try {
      createWithEdit(view, Path.of(".claude/session.txt"));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(reviewing(panel), "the review leaves out the new file");
        assertTrue(find(panel, "mutationDryRun").isEnabled(), "the review is still ready");
      });

      createWithEdit(view, Path.of("new.ae"));
      SwingUtilities.invokeAndWait(() -> assertTrue(ended(panel), "the review includes new files"));
    } finally {
      closeWorkspace(view, panel);
    }
  }

  private WorkspaceView unwatchedWorkspace() throws Exception {
    var recording = RecordingLocalSite.open(site);
    var result = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      var mutations = new MutationRuns();
      var view =
          WorkspaceView.of(recording.site())
              .mutationRuns(mutations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      // These cases check the writer's publication without eventual help from the watcher.
      view.stopWatchingSiteForTest();
      result.set(view);
    });
    WorkspaceTestSupport.awaitLoaded(result.get());
    await("the site file's tab", () -> "site.ae:1".equals(result.get().caretPlace()));
    return result.get();
  }

  private void printAtStart(WorkspaceView view, Path file, String insertion) throws Exception {
    var start = new WorkspaceEdit.Position(0, 0);
    print(view, file, new WorkspaceEdit.Range(start, start), insertion);
  }

  private void print(WorkspaceView view, Path file, WorkspaceEdit.Range range, String text)
      throws Exception {
    var printed = new CompletableFuture<Outcome>();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      var edit =
          new WorkspaceEdit.FileEdit(
              site.resolve(file).toUri().toString(),
              editor.openVersion(file),
              List.of(new WorkspaceEdit.TextEdit(range, text)));
      editor.applyPrintedEdit(new WorkspaceEdit(List.of(edit)), "Edit site", printed::complete);
    });
    assertInstanceOf(Applied.class, printed.get(10, TimeUnit.SECONDS));
  }

  private void createWithEdit(WorkspaceView view, Path file) throws Exception {
    var edit =
        new WorkspaceEdit.LocalFile(
            site.resolve(file).toUri().toString(), null, null, null, "// new file\n");
    var applied = new CompletableFuture<Outcome>();
    SwingUtilities.invokeAndWait(() ->
        view.editorPanel().applyWorkspaceEdit(new WorkspaceEdit(List.of(edit)), applied::complete));
    assertInstanceOf(Applied.class, applied.get(10, TimeUnit.SECONDS));
    assertEquals("// new file\n", Files.readString(site.resolve(file)));
  }

  private static void closeWorkspace(WorkspaceView view, MutationPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      panel.close();
      view.dispose();
    });
  }

  private static Component find(Container root, String name) {
    var pending = new ArrayList<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeLast();
      if (name.equals(next.getName())) return next;
      if (next instanceof Container nested)
        pending.addAll(java.util.List.of(nested.getComponents()));
    }
    return null;
  }

  private static void await(String what, BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < end) {
      var met = new AtomicReference<>(false);
      SwingUtilities.invokeAndWait(() -> met.set(condition.getAsBoolean()));
      if (met.get()) return;
      Thread.sleep(10);
    }
    throw new AssertionError("timed out waiting for " + what);
  }
}
