package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.ActiveEvent;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentReviewMenuTest {
  private static final String PLATFORM = "platform.ae";
  private static final String APPROACH = "approach.ae";
  private static final String MARKER = "marker.ae";
  private static final String BEFORE = "# Before the agent’s change\n";
  private static final String AFTER = "# After the agent’s change\n";
  private static final String UNDO_KEEP = "review.undo-keep";

  @TempDir Path temporary;
  private Path site;
  private WorkspaceView view;
  private ReviewTestHooks.Proposals review;
  private JMenuBar bar;

  @Test
  void unchangedAgentMenuKeepsEveryItemWithoutAnOpenReview() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      bar = MenuBars.build(view);
      bar.addNotify();
      var agent = selectAgentMenu();
      var replaced = new ArrayList<Long>();
      for (int opening = 0; opening < 3; opening++) {
        var previous = List.of(agent.getMenuComponents());
        MenuSelectionManager.defaultManager().clearSelectedPath();
        selectAgentMenu();
        replaced.add(
            Arrays.stream(agent.getMenuComponents())
                .filter(item -> !previous.contains(item))
                .count());
      }
      assertEquals(List.of(0L, 0L, 0L), replaced);
    });
  }

  @Test
  void wholeReviewChoicesKeepTheirCaptionsAndDoNotCrossAnAbsentTarget() throws Exception {
    openWorkspace();
    var absent =
        onEdt(() -> {
          bar = MenuBars.build(view);
          bar.addNotify();
          var item = menuItem(selectAgentMenu(), ProposalController.ACCEPT);
          assertTitle(item, "Accept changes");
          assertFalse(item.isEnabled());
          assertEquals(ReviewTestHooks.NO_PROPOSAL, item.getToolTipText());
          deliverQueuedChoice(item);
          assertEquals(ReviewTestHooks.NO_PROPOSAL, statusText());
          return item;
        });

    publishAgentReview();
    var present =
        onEdt(() -> {
          assertTitle(absent, "Accept changes");
          var agent = reopenAgentMenu();
          var accept = menuItem(agent, ProposalController.ACCEPT);
          assertNotSame(absent, accept);
          assertTitle(accept, "Keep changes");
          assertTitle(menuItem(agent, ReviewTestHooks.REJECT), "Undo changes…");
          // A change is undone through the same "Undo changes" dialog, so it says Undo too.
          assertTitle(menuItem(agent, "review.reject-change"), "Undo change…");
          assertEquals("Undo selected file…", Actions.get("proposal.reject-file").name());
          // The keep commands run only in this review, so they say Keep as its buttons do.
          assertTitle(menuItem(agent, "review.accept-change"), "Keep change");
          assertEquals("Keep selected file", Actions.get("proposal.accept-file").name());
          assertEquals(Actions.get(ProposalController.ACCEPT).keyStroke(), accept.getAccelerator());
          deliverQueuedChoice(absent);
          assertStaleReviewChoice();
          assertFalse(review.busy());
          assertSame(accept, menuItem(reopenAgentMenu(), ProposalController.ACCEPT));
          clickMenuItem(accept);
          return accept;
        });
    awaitState(() -> !review.isOpen() && !review.busy(), "the agent review to close");

    SwingUtilities.invokeAndWait(() -> {
      var accept = menuItem(reopenAgentMenu(), ProposalController.ACCEPT);
      assertNotSame(present, accept);
      assertTitle(accept, "Accept changes");
      assertTitle(present, "Keep changes");
      deliverQueuedChoice(present);
      assertStaleReviewChoice();
    });
  }

  @Test
  void checkpointDecisionUsesTheVisibleRestoreCaption() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> view.run("checkpoint.save"));
    awaitState(
        () -> review.proposal().manualCheckpoint() && !review.busy(), "the checkpoint to save");
    Files.writeString(site.resolve(PLATFORM), AFTER);
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REVIEW));
    awaitState(() -> review.pane().showingCheckpoint() && !review.busy(), "the checkpoint review");
    SwingUtilities.invokeAndWait(() -> {
      bar = MenuBars.build(view);
      var agent = selectAgentMenu();
      assertTitle(menuItem(agent, ProposalController.ACCEPT), "Keep changes");
      assertTitle(menuItem(agent, ReviewTestHooks.REJECT), "Restore checkpoint…");
    });
  }

  @Test
  void agentFinishKeepsTheCaptionForItsVisibleDecision() throws Exception {
    openReview();
    keepFile(PLATFORM);
    keepFile(APPROACH);
    Files.delete(site.resolve(MARKER));
    SwingUtilities.invokeAndWait(() -> view.run(ReviewTestHooks.REFRESH));
    awaitState(
        () -> review.isOpen() && !review.busy() && pendingPaths().isEmpty(),
        "the agent review to show its finish decision");
    SwingUtilities.invokeAndWait(() -> {
      bar = MenuBars.build(view);
      var agent = selectAgentMenu();
      var keep = menuItem(agent, ProposalController.ACCEPT);
      var reject = menuItem(agent, ReviewTestHooks.REJECT);
      assertTrue(keep.isEnabled());
      assertTitle(keep, "Keep changes");
      assertFalse(reject.isEnabled());
      assertTitle(reject, "Reject changes…");
      assertSame(keep, menuItem(reopenAgentMenu(), ProposalController.ACCEPT));
    });
  }

  @Test
  void aChangedComparisonReplacesTheWholeReviewChoice() throws Exception {
    openReview();
    var accept =
        onEdt(() -> {
          bar = MenuBars.build(view);
          bar.addNotify();
          return menuItem(selectAgentMenu(), ProposalController.ACCEPT);
        });
    var publication = onEdt(() -> review.proposal().view());
    refreshMarker("# New contents\n");
    SwingUtilities.invokeAndWait(() -> {
      assertSame(publication, review.proposal().view());
      var current = menuItem(reopenAgentMenu(), ProposalController.ACCEPT);
      assertNotSame(accept, current);
      assertTrue(current.isEnabled());
      deliverQueuedChoice(accept);
      assertStaleReviewChoice();
      assertFalse(review.busy());
    });
  }

  @Test
  void undoKeepFromAnOpenMenuCannotMoveToTheFallbackRow() throws Exception {
    var undo = openMenuBeforePlatformLeavesReview();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(undo.isEnabled(), "Undo keep is still available on the approach");
      clickMenuItem(undo);
    });
    awaitState(() -> !review.busy(), "Review to settle after selecting Undo keep");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Map.of(APPROACH, FileDecision.KEPT), review.proposal().decidedFiles());
      assertEquals(List.of(MARKER), pendingPaths());
      clickMenuItem(openAgentMenu());
    });
    awaitApproachPending();
  }

  @Test
  void reopeningAgentCannotRetargetAQueuedUndoKeep() throws Exception {
    openReview();
    keepFile(PLATFORM);
    keepFile(APPROACH);
    var earlier =
        onEdt(() -> {
          selectFile(PLATFORM);
          bar = MenuBars.build(view);
          bar.addNotify();
          var undo = openAgentMenu();
          selectFile(APPROACH);
          MenuSelectionManager.defaultManager().clearSelectedPath();
          SwingUtilities.invokeLater(this::selectAgentMenu);
          return undo;
        });
    SwingUtilities.invokeAndWait(() -> earlier.doClick(0));
    awaitState(() -> !review.busy(), "Review to settle after the queued Undo keep");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          Map.of(PLATFORM, FileDecision.KEPT, APPROACH, FileDecision.KEPT),
          review.proposal().decidedFiles());
      assertEquals(List.of(MARKER), pendingPaths());
      var reopened = openAgentMenu();
      assertNotSame(earlier, reopened);
      clickMenuItem(reopened);
    });
    awaitApproachPending();
  }

  @Test
  void undoKeepSurvivesAnEqualReplacementOfTheSelectedFile() throws Exception {
    openReview();
    keepFile(APPROACH);
    refreshMarker("# First revision\n");
    var before =
        onEdt(() -> {
          selectFile(APPROACH);
          bar = MenuBars.build(view);
          bar.addNotify();
          return review.pane().files().selectedRow();
        });
    var undo = onEdt(this::openAgentMenu);
    refreshMarker("# Second revision\n");
    SwingUtilities.invokeAndWait(() -> {
      var after = review.pane().files().selectedRow();
      assertNotSame(before, after);
      assertEquals(before, after);
      clickMenuItem(undo);
    });
    awaitState(
        () -> !review.busy() && pendingPaths().contains(APPROACH),
        "the approach to need review again");
  }

  @Test
  void aFileChoiceRetiredByAnAbsentOpeningCannotActWhenTheFileReturns() throws Exception {
    openReview();
    SwingUtilities.invokeAndWait(() -> {
      selectFile(PLATFORM);
      bar = MenuBars.build(view);
      var id = ReviewTestHooks.ACCEPT_CHANGE;
      var original = menuItem(selectAgentMenu(), id);
      assertTrue(original.isEnabled());

      reviewFileList().clearSelection();
      var absent = menuItem(reopenAgentMenu(), id);
      assertNotSame(original, absent);
      assertFalse(absent.isEnabled());
      assertSame(absent, menuItem(reopenAgentMenu(), id));

      selectFile(PLATFORM);
      var current = menuItem(reopenAgentMenu(), id);
      assertNotSame(absent, current);
      assertTrue(current.isEnabled());
      for (var retired : List.of(original, absent)) {
        deliverQueuedChoice(retired);
        assertEquals("The selected review changed. Reopen the Agent menu.", statusText());
        assertFalse(review.busy());
      }
      clickMenuItem(current);
    });
    awaitState(
        () -> !review.busy() && review.proposal().decidedFiles().get(PLATFORM) == FileDecision.KEPT,
        "the newly presented choice to keep the platform");
  }

  @Test
  void theSamePendingFileWithADifferentDigestInvalidatesTheChoice() throws Exception {
    openReview();
    var before =
        onEdt(() -> {
          selectFile(MARKER);
          return review.pane().files().selectedRow();
        });
    var target = onEdt(review::captureReviewFileTarget);
    var publication = onEdt(() -> review.proposal().view());
    refreshMarker("# New contents\n");
    SwingUtilities.invokeAndWait(() -> {
      assertSame(publication, review.proposal().view());
      var after = review.pane().files().selectedRow();
      assertEquals(MARKER, after.path());
      assertNotEquals(before.digest(), after.digest());
      assertEquals(
          "The selected review changed.", target.unavailableReason("review.accept-change"));
    });
  }

  @Test
  void menuAcceleratorUsesTheCurrentRowWhileTheMenuShowsAnOlderChoice() throws Exception {
    var undo = openMenuBeforePlatformLeavesReview();
    var press =
        onEdt(() -> {
          var shortcut = undo.getAccelerator();
          assertNotNull(shortcut);
          return new AcceleratorPress(undo, shortcut);
        });
    Toolkit.getDefaultToolkit().getSystemEventQueue().postEvent(press);
    assertTrue(press.handled.get(5, TimeUnit.SECONDS), "Swing has an Undo keep accelerator");
    awaitApproachPending();
  }

  private JMenuItem openMenuBeforePlatformLeavesReview() throws Exception {
    openReview();
    keepFile(PLATFORM);
    keepFile(APPROACH);
    SwingUtilities.invokeAndWait(() -> selectFile(PLATFORM));

    var undo = openMenuDuringRefresh();
    awaitState(
        () -> APPROACH.equals(review.pane().files().selectedPath()),
        "the approach to be selected after the platform leaves Review");
    return undo;
  }

  private void awaitApproachPending() throws Exception {
    awaitState(
        () -> !review.busy() && pendingPaths().equals(List.of(APPROACH, MARKER)),
        "the approach to need review again");
  }

  private void openReview() throws Exception {
    openWorkspace();
    publishAgentReview();
  }

  private void openWorkspace() throws Exception {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    for (var path : List.of(PLATFORM, APPROACH)) Files.writeString(site.resolve(path), BEFORE);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, false);
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var runs = new MutationRuns();
          var workspace =
              WorkspaceView.of(DemoSite.openLocal(site))
                  .preferences(preferences)
                  .mutationRuns(runs)
                  .engine(WorkspaceEngine.none())
                  .build();
          workspace.stopWatchingSiteForTest();
          return workspace;
        });
    review = proposals(view.proposals());
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(() -> review.agentTurnUnavailableReason() == null, "the agent checkpoint controls");
  }

  private void publishAgentReview() throws Exception {
    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    for (var path : List.of(PLATFORM, APPROACH, MARKER))
      Files.writeString(site.resolve(path), AFTER);
    onEdt(() -> review.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    awaitState(
        () -> review.pane().showingAgent() && !review.agentOwnsDisk() && !review.busy(),
        "the agent’s three changed files in Review");
  }

  /// Keep is pressed once Review shows the comparison it last published. A decision ends its work
  /// before the window displays the publication that follows it, and until then Keep is blocked.
  private void keepFile(String path) throws Exception {
    awaitState(
        () -> {
          selectFile(path);
          if (view.unavailableReason("review.accept-change") != null) return false;
          view.run("review.accept-change");
          return true;
        },
        "Keep to be available for " + path);
    awaitState(
        () ->
            !review.busy()
                && review.proposal().decidedFiles().get(path) == FileDecision.KEPT
                && showingLatestComparison(),
        path + " to be kept and shown");
  }

  /// Review blocks every decision with this reason until it displays its latest publication.
  private boolean showingLatestComparison() {
    return !"Wait for Review to finish refreshing the comparison."
        .equals(view.unavailableReason("review.accept-change"));
  }

  private JMenuItem openMenuDuringRefresh() throws Exception {
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
      Files.writeString(site.resolve(PLATFORM), BEFORE);
      return onEdt(() -> {
        view.run("proposal.refresh");
        assertEquals(PLATFORM, review.pane().files().selectedPath());
        assertEquals(
            Map.of(PLATFORM, FileDecision.KEPT, APPROACH, FileDecision.KEPT),
            review.proposal().decidedFiles());
        assertEquals(List.of(MARKER), pendingPaths());
        bar = MenuBars.build(view);
        bar.addNotify();
        return openAgentMenu();
      });
    } finally {
      release.complete(null);
    }
  }

  private JMenuItem openAgentMenu() {
    var undo = menuItem(selectAgentMenu(), UNDO_KEEP);
    assertTrue(undo.isEnabled());
    return undo;
  }

  private static JMenuItem menuItem(JMenu menu, String id) {
    return Arrays.stream(menu.getMenuComponents())
        .filter(JMenuItem.class::isInstance)
        .map(JMenuItem.class::cast)
        .filter(item -> id.equals(item.getClientProperty("studio.actionId")))
        .findFirst()
        .orElseThrow();
  }

  private JMenu reopenAgentMenu() {
    MenuSelectionManager.defaultManager().clearSelectedPath();
    return selectAgentMenu();
  }

  private JMenu selectAgentMenu() {
    var agent =
        Arrays.stream(bar.getSubElements())
            .map(JMenu.class::cast)
            .filter(menu -> menu.getText().equals("Agent"))
            .findFirst()
            .orElseThrow();
    // Select the menu without showing a native popup in the headless workspace.
    MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {bar, agent});
    return agent;
  }

  private void refreshMarker(String contents) throws Exception {
    Files.writeString(site.resolve(MARKER), contents);
    SwingUtilities.invokeAndWait(() -> view.run("proposal.refresh"));
    awaitState(
        () ->
            !review.busy()
                && review.pane().files().pending().stream()
                    .anyMatch(file -> file.path().equals(MARKER) && contents.equals(file.after())),
        "the marker changes to be refreshed");
  }

  private static void clickMenuItem(JMenuItem item) {
    item.setSize(item.getPreferredSize());
    item.dispatchEvent(
        new MouseEvent(
            item,
            MouseEvent.MOUSE_RELEASED,
            System.currentTimeMillis(),
            0,
            1,
            1,
            1,
            1,
            1,
            false,
            MouseEvent.BUTTON1));
    assertEquals(0, MenuSelectionManager.defaultManager().getSelectedPath().length);
  }

  private static void assertTitle(JMenuItem item, String expected) {
    assertEquals(expected, item.getText());
    assertEquals(expected, item.getAccessibleContext().getAccessibleName());
  }

  private static void deliverQueuedChoice(JMenuItem item) {
    var event = new ActionEvent(item, ActionEvent.ACTION_PERFORMED, item.getActionCommand());
    for (var listener : item.getActionListeners()) listener.actionPerformed(event);
  }

  private void assertStaleReviewChoice() {
    assertEquals("The review changed. Reopen the Agent menu.", statusText());
  }

  private String statusText() {
    return assertInstanceOf(JLabel.class, named(view, "statusMessage")).getText();
  }

  /// Enters the Swing accelerator binding with a real current key event and no focused window.
  private static final class AcceleratorPress extends KeyEvent implements ActiveEvent {
    private final FutureTask<Boolean> handled;

    private AcceleratorPress(JMenuItem item, KeyStroke shortcut) {
      super(
          item,
          KeyEvent.KEY_PRESSED,
          System.currentTimeMillis(),
          shortcut.getModifiers(),
          shortcut.getKeyCode(),
          KeyEvent.CHAR_UNDEFINED);
      handled =
          new FutureTask<>(() -> {
            var binding = item.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(shortcut);
            var action = item.getActionMap().get(binding);
            return SwingUtilities.notifyAction(action, shortcut, this, item, getModifiersEx());
          });
    }

    @Override
    public void dispatch() {
      handled.run();
    }
  }

  private void selectFile(String path) {
    var rows = reviewFileList();
    for (int i = 0; i < rows.getModel().getSize(); i++) {
      if (rows.getModel().getElementAt(i) instanceof FileDiff row && row.path().equals(path)) {
        rows.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("Missing review file " + path);
  }

  private JList<?> reviewFileList() {
    return assertInstanceOf(JList.class, named(review.pane().component(), "proposalFiles"));
  }

  private List<String> pendingPaths() {
    return review.pane().files().pending().stream().map(FileDiff::path).toList();
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      MenuSelectionManager.defaultManager().clearSelectedPath();
      if (bar != null) bar.removeNotify();
      if (view != null) view.dispose();
    });
  }
}
