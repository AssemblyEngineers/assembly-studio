package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.ActiveEvent;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentReviewMenuTest {
  private static final String PLATFORM = "platform.ae";
  private static final String APPROACH = "approach.ae";
  private static final String MARKER = "marker.ae";
  private static final String BEFORE = "# Before the agent's change\n";
  private static final String AFTER = "# After the agent's change\n";
  private static final String UNDO_KEEP = "review.undo-keep";

  @TempDir Path temporary;
  private Path site;
  private WorkspaceView view;
  private ProposalController review;
  private JMenuBar bar;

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
        () -> APPROACH.equals(review.pane().proposalFiles.selectedPath()),
        "the approach to be selected after the platform leaves Review");
    return undo;
  }

  private void awaitApproachPending() throws Exception {
    awaitState(
        () -> !review.busy() && pendingPaths().equals(List.of(APPROACH, MARKER)),
        "the approach to need review again");
  }

  private void openReview() throws Exception {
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
              new WorkspaceView(
                  DemoSite.openLocal(site),
                  path -> {},
                  StudioTheme::switchTo,
                  null,
                  preferences,
                  runs,
                  new LocalCommandRuns(runs.ownership()),
                  new SessionOperations(),
                  LanguageStartup::forWorkspace,
                  WorkspaceEngine.none());
          workspace.stopWatchingSiteForTest();
          return workspace;
        });
    review = view.proposals();
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(() -> review.agentTurnUnavailableReason() == null, "the agent checkpoint controls");

    var turn = onEdt(review::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    for (var path : List.of(PLATFORM, APPROACH, MARKER))
      Files.writeString(site.resolve(path), AFTER);
    onEdt(() -> review.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    awaitState(
        () -> review.pane().showingAgent() && !review.agentOwnsDisk() && !review.busy(),
        "the agent's three changed files in Review");
  }

  private void keepFile(String path) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      selectFile(path);
      assertNull(view.unavailableReason("review.accept-change"));
      view.run("review.accept-change");
    });
    awaitState(
        () -> !review.busy() && review.proposal().decidedFiles().get(path) == FileDecision.KEPT,
        path + " to be kept");
  }

  private JMenuItem openMenuDuringRefresh() throws Exception {
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> review.holdWorkerForTest(release));
      Files.writeString(site.resolve(PLATFORM), BEFORE);
      return onEdt(() -> {
        view.run("proposal.refresh");
        assertEquals(PLATFORM, review.pane().proposalFiles.selectedPath());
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
    var agent =
        Arrays.stream(bar.getSubElements())
            .map(JMenu.class::cast)
            .filter(menu -> menu.getText().equals("Agent"))
            .findFirst()
            .orElseThrow();
    var undo =
        Arrays.stream(agent.getMenuComponents())
            .filter(JMenuItem.class::isInstance)
            .map(JMenuItem.class::cast)
            .filter(item -> UNDO_KEEP.equals(item.getClientProperty("studio.actionId")))
            .findFirst()
            .orElseThrow();
    // Select the menu without showing a native popup in the headless workspace.
    MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {bar, agent});
    assertTrue(undo.isEnabled());
    return undo;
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
    var rows = assertInstanceOf(JList.class, named(review.pane(), "proposalFiles"));
    for (int i = 0; i < rows.getModel().getSize(); i++) {
      if (rows.getModel().getElementAt(i) instanceof FileDiff row && row.path().equals(path)) {
        rows.setSelectedIndex(i);
        return;
      }
    }
    throw new AssertionError("Missing review file " + path);
  }

  private List<String> pendingPaths() {
    return review.pane().proposalFiles.pending().stream().map(FileDiff::path).toList();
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
