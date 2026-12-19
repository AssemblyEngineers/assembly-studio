package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.PaletteSelection;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingDestinationDeskTest {
  private static final String SOURCE = "finding.go-to-source";
  private static final Path BANK = Path.of("bank.ae");
  private static final String REVISED_BANK = "// Bank\n// Changed line\n";
  private final DeskFocus focus = new DeskFocus();
  private KeyboardFocusManager previousFocus;
  private WorkspaceView view;

  private void openDemo() throws Exception {
    openDemo(StudioDesk::new);
  }

  private void openDemo(BiFunction<PaneRegistry, WorkspaceView, DockHost> hostFactory)
      throws Exception {
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var previousHost = WorkspaceView.hostFactory;
      WorkspaceView.hostFactory = hostFactory;
      try {
        view =
            new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()));
      } finally {
        WorkspaceView.hostFactory = previousHost;
      }
      view.onStateChanged(() -> {
        if (!view.loading()) loaded.countDown();
      });
      if (!view.loading()) loaded.countDown();
      previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    });
    assertTrue(loaded.await(10, TimeUnit.SECONDS), "The demo site did not open");
  }

  @AfterEach
  void closeDemo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // WorkspaceView removes its focus listener from the current manager during disposal.
      if (previousFocus != null) {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previousFocus);
        previousFocus = null;
      }
      var closing = view;
      view = null;
      if (closing == null) return;
      var window = SwingUtilities.getWindowAncestor(closing);
      try {
        closing.onStateChanged(() -> {});
        closing.dispose();
      } finally {
        if (window != null) window.dispose();
      }
    });
  }

  @Test
  void closingTheDeskReleasesItsFocusListeners() throws Exception {
    var keyboard = onEdt(KeyboardFocusManager::getCurrentKeyboardFocusManager);
    var before = onEdt(() -> keyboard.getPropertyChangeListeners("permanentFocusOwner"));
    openDemo();
    closeDemo();
    assertArrayEquals(
        before, onEdt(() -> keyboard.getPropertyChangeListeners("permanentFocusOwner")));
    assertSame(keyboard, onEdt(KeyboardFocusManager::getCurrentKeyboardFocusManager));
  }

  @Test
  void compactSourceLinksPreserveTheBufferAndSplits() throws Exception {
    openDemo();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(Path.of("plots/approach.ae")));
      var area = sourceArea();
      prepareCompactProfile();
      var dock = view.dockHost();
      var sizes = new PaneLayout.Sizes(dock.sizes().left(), dock.sizes().right(), .51, .3);
      dock.sizes(sizes);
      area.setCaretPosition(area.getDocument().getLength());
      area.replaceSelection("\n// Unsaved work\n");
      var workingText = area.getText();
      click(view, "view.findings");
      var drawer = FindingsTestHooks.surface(view.allFindings());
      find(drawer, JList.class, list -> true).setSelectedIndex(0);
      assertTrue(dock.isOpen("view3d"));
      assertEquals(sizes, dock.sizes());
      activateSourceLink(drawer);
      assertSourceVisible();

      click(view, DockActions.focusId("view3d"));
      assertFalse(dock.isOpen("editor"));
      activateSourceLink(view.elementInspector());
      assertSourceVisible();

      click(view, DockActions.focusId("view3d"));
      activateSourceLink(view.view3dPane());
      assertSourceVisible();

      var finding = view.allFindings().selectedFinding();
      assertTrue(PreviewData.isConflict(finding.diagnostic()));
      assertFalse(view.view3dPane().isDisplayable(), "No render surface has been attached");
      view.run("scene.show-finding");
      view.run("scene.mode-profile");
      assertNull(view.unavailableReason("scene.finding-source"));
      var palette = PaletteSelection.forAction(view, "scene.finding-source", focus.getFocusOwner());
      focus.grant(palette.search());
      pressKey(palette.search(), KeyStroke.getKeyStroke("ENTER"));
      layout(view);
      assertSourceVisible();
      assertEquals(finding, view.allFindings().selectedFinding());
      assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
      assertNotNull(view.unavailableReason("scene.finding-source"));
      assertEquals("inspector", dock.selectedTaskPane());
      assertEquals("findings", dock.selectedDrawerPane());
      assertEquals(sizes, dock.sizes());
      assertEquals(workingText, editor.currentText());
      assertTrue(editor.selectedEditor().unsaved());
      assertSame(area, sourceArea());
    });
  }

  @Test
  void switchingTabsAndCompactSurfacesKeepsTheWorkingTextAndCaretSelection() throws Exception {
    openDemo();
    SwingUtilities.invokeAndWait(() -> {
      prepareCompactProfile();
      click(view, "view.editor");
      var editor = view.editorPanel();
      assertTrue(editor.selectPath(Path.of("plots/approach.ae")));
      var area = sourceArea();
      area.setCaretPosition(area.getDocument().getLength());
      area.replaceSelection("\n// Keep these edits\n");
      var text = area.getText();
      int dot = text.indexOf("east_approach");
      int mark = dot + "east_approach".length();
      area.setCaretPosition(mark);
      area.moveCaretPosition(dot);
      var key = Actions.get("file.next-tab").keyStroke();
      int tabCount = editor.openTabs().size();
      assertTrue(tabCount > 1);
      pressKey(area, key);
      assertNull(sourceArea(), "The shortcut selected a different tab");

      click(view, DockActions.focusId("view3d"));
      assertFalse(view.dockHost().isOpen("editor"));
      click(view, "view.editor");
      assertNull(sourceArea(), "Revealing the editor kept the selected tab");
      for (int i = 1; i < tabCount; i++) view.run("file.next-tab");

      assertSame(area, sourceArea());
      assertTrue(editor.selectedEditor().unsaved());
      assertEquals(text, area.getText());
      assertEquals(mark, area.getCaret().getMark());
      assertEquals(dot, area.getCaret().getDot());
      assertEquals("east_approach", view.selectedElementForTest());
    });
  }

  @Test
  void sourceInAMaximizedPreviewRestoresTheSideBySideWorkArea() throws Exception {
    openDemo();
    SwingUtilities.invokeAndWait(() -> {
      resize(1440, 900);
      selectPlatformDeck();
      click(view, "view.inspector");
      var dock = view.dockHost();
      var sizes = new PaneLayout.Sizes(dock.sizes().left(), dock.sizes().right(), .44, .27);
      dock.sizes(sizes);
      view.goTo(location("plots/approach.ae", 2, 6));
      dock.maximizePane("view3d");
      layout(view);
      assertEquals("view3d", dock.maximizedPane());
      click(view.view3dPane(), SOURCE);

      assertNull(dock.maximizedPane());
      assertTrue(dock.isOpen("view3d"));
      assertTrue(dock.isOpen("editor"));
      assertEquals("inspector", dock.selectedTaskPane());
      assertEquals(sizes, dock.sizes());
      assertEquals("plots/approach.ae:2", view.caretPlace());
      assertSame(sourceArea(), focus.getFocusOwner());

      dock.maximizePane("editor");
      view.goTo(location("plots/approach.ae", 2, 6));
      assertEquals("editor", dock.maximizedPane());
    });
  }

  @Test
  void findingsLeaveRoomForInlineSourceEvenWhenTheDrawerNeedsTheWholeWindow() throws Exception {
    openDemo();
    SwingUtilities.invokeAndWait(() -> {
      prepareCompactProfile();
      click(view, "view.findings");
      var dock = view.dockHost();
      var sizes = dock.sizes();
      resize(960, 400);
      assertTrue(dock.bottomExpanded());
      var list = find(FindingsTestHooks.surface(view.allFindings()), JList.class, item -> true);
      assertNotNull(list);
      list.setSelectedIndex(0);
      focus.grant(list);
      list.getActionMap()
          .get("open-finding")
          .actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, "open-finding"));
      layout(view);

      assertTrue(dock.isOpen("editor"));
      assertFalse(dock.bottomExpanded());
      assertNull(dock.selectedDrawerPane());
      assertEquals("plots/approach.ae:2", view.caretPlace());
      assertEquals(6, view.editorPanel().caretColumn());
      var card = assertInstanceOf(FindingsTestHooks.CARD, focus.getFocusOwner());
      assertTrue(SwingUtilities.isDescendingFrom(card, sourceArea()));
      assertEquals(sizes, dock.sizes());
    });
  }

  @Test
  void delayedSourceLinkLeavesPreviewAloneAfterTheFindingSelectionChanges() throws Exception {
    openDemo();
    var replies = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      closeYard();
      prepareCompactProfile();
      click(view, "view.findings");
      selectYardFinding();
      assertFalse(yardIsOpen());
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      click(FindingsTestHooks.surface(view.allFindings()), SOURCE);
    });
    var oldReply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> {
      var list = find(FindingsTestHooks.surface(view.allFindings()), JList.class, item -> true);
      assertNotNull(list);
      list.setSelectedIndex(0);
      focus.grant(list);
      var caret = view.caretPlace();
      oldReply.run();
      assertEquals(caret, view.caretPlace());
      assertFalse(yardIsOpen());
      assertTrue(view.dockHost().isOpen("view3d"));
      assertSame(list, focus.getFocusOwner());

      click(FindingsTestHooks.surface(view.allFindings()), SOURCE);
      assertSourceVisible();
    });
  }

  @Test
  void aNewerLocationInTheSameFileWinsEvenIfTheOlderReadFinishesLast() throws Exception {
    openDemo();
    var replies = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      closeYard();
      prepareCompactProfile();
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      view.goTo(location("plots/yard.ae", 1, 1));
    });
    var oldReply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> view.goTo(location("plots/yard.ae", 7, 6)));
    var newReply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> {
      newReply.run();
      oldReply.run();
      layout(view);
      assertEquals("plots/yard.ae:7", view.caretPlace());
      assertEquals(6, view.editorPanel().caretColumn());
      assertTrue(view.dockHost().isOpen("editor"));
      assertFalse(view.dockHost().isOpen("view3d"));
      assertSame(
          find(
              view.editorPanel(),
              JTextComponent.class,
              item -> item.getText().equals(view.editorPanel().currentText())),
          focus.getFocusOwner());
      assertFalse(view.editorPanel().opening());
    });
  }

  private boolean yardIsOpen() {
    return view.editorPanel().openTabs().stream()
        .anyMatch(tab -> tab.editor.file().equals(Path.of("plots/yard.ae")));
  }

  private void closeYard() {
    assertTrue(view.editorPanel().selectPath(Path.of("plots/yard.ae")));
    view.run("file.close-tab");
    assertFalse(yardIsOpen());
  }

  @Test
  void missingSourceKeepsTheCurrentLocationAndFocus() throws Exception {
    openDemo();
    var replies = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      prepareCompactProfile();
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      view.goTo(location("plots/missing.ae", 1, 1));
    });
    var reply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> {
      var caret = view.caretPlace();
      var owner = focus.getFocusOwner();
      var sizes = view.dockHost().sizes();
      reply.run();
      assertEquals(caret, view.caretPlace());
      assertEquals("platform_deck", view.selectedElementForTest());
      assertTrue(view.dockHost().isOpen("view3d"));
      assertFalse(view.dockHost().isOpen("editor"));
      assertSame(owner, focus.getFocusOwner());
      assertEquals(sizes, view.dockHost().sizes());
      assertTrue(
          view.statusBar().message().contains("design file is unavailable"),
          () -> "Status after the failed read: " + view.statusBar().message());
    });
  }

  @Test
  void findActionUsesThePausedCheckpointCaptionsFromFindings(@TempDir Path temporary)
      throws Exception {
    var site = openBankSource(temporary);
    openCheckpointComparison(site);

    openComparisonSource(BANK);
    SwingUtilities.invokeAndWait(() -> {
      actionButton(view, "resumeComparison").doClick(0);
      assertBankComparison();
    });
    openComparisonSource(BANK);

    SwingUtilities.invokeAndWait(() -> {
      reviewSource(REVISED_BANK).replaceSelection("\n// Unsaved note\n");
      var picker = openFindActionOverAgentAndFindings();
      assertNotNull(view.unavailableReason("proposal.accept"));
      assertReviewMatch(
          picker, "proposal.accept", "Keep changes", "Accept changes", "Keep changes");
      assertNotNull(view.unavailableReason("proposal.undo-accept"));
      assertReviewMatch(
          picker, "proposal.undo-accept", "Undo last accepted edit", "Undo last accepted edit");
      assertReviewMatch(
          picker, "proposal.reject", "Restore checkpoint…", "Reject changes", "Restore checkpoint");
      chooseResumeComparison(picker);
    });
  }

  @Test
  void findActionResumesTheHiddenAgentComparisonAndDropsItsCaptionWhenFinished(
      @TempDir Path temporary) throws Exception {
    var site = openBankSource(temporary);
    var controller = proposals(view.proposals());
    awaitReviewState(
        "the agent checkpoint controls", () -> controller.agentTurnUnavailableReason() == null);
    var turn = onEdt(controller::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    Files.writeString(site.resolve(BANK), REVISED_BANK);
    onEdt(() -> controller.finishAgentTurn(turn)).get(10, TimeUnit.SECONDS);
    runReviewCommand("proposal.review-files");
    awaitReviewState(
        "the agent comparison",
        () -> controller.pane().showingAgent() && view.editorPanel().comparing());

    openComparisonSource(BANK);
    SwingUtilities.invokeAndWait(
        () -> chooseResumeComparison(openFindActionOverAgentAndFindings()));

    openComparisonSource(BANK);
    var pausedPicker = onEdt(this::openFindActionOverAgentAndFindings);
    runReviewCommand("proposal.accept");
    awaitReviewState(
        "the finished agent review", () -> !controller.isOpen() && controller.review() == null);
    SwingUtilities.invokeAndWait(() -> assertDefaultReviewFilesCaption(pausedPicker));
  }

  private Path openBankSource(Path temporary) throws Exception {
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site bank {\n  language = 1\n}\n");
    Files.writeString(site.resolve(BANK), "// Bank\n// Original line\n");
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> openReviewWorkspace(site, preferences));
    var editor = view.editorPanel();
    afterReviewState(
        "the initial source",
        () -> editor.currentFile() != null && !editor.isBusy(),
        () -> editor.open(BANK));
    awaitReviewState(
        "the original source", () -> BANK.equals(editor.currentFile()) && !editor.isBusy());
    return site;
  }

  private void openCheckpointComparison(Path site) throws Exception {
    var editor = view.editorPanel();
    runReviewCommand("checkpoint.save");
    awaitReviewState(
        "the saved checkpoint",
        () -> view.unavailableReason("proposal.review") == null && !editor.writes().pending());

    // Save through the editor so Review sees the same revision as the source and the watcher.
    SwingUtilities.invokeAndWait(() -> reviewSource(editor.currentText()).setText(REVISED_BANK));
    runReviewCommand("file.save");
    awaitReviewState(
        "the saved source",
        () -> !editor.currentDirty() && !editor.isBusy() && !editor.writes().pending());
    assertEquals(REVISED_BANK, Files.readString(site.resolve(BANK)));

    runReviewCommand("proposal.review");
    awaitReviewState(
        "the reviewed revision",
        () -> {
          var review = proposals(view.proposals()).review();
          return review != null
              && review.files().stream()
                  .anyMatch(change ->
                      change.path().equals(BANK.toString()) && REVISED_BANK.equals(change.after()));
        });
    runReviewCommand("proposal.review-files");
    awaitReviewState("the checkpoint comparison", editor::comparing);
  }

  private void openReviewWorkspace(Path site, StudioPreferences preferences) {
    StudioTheme.install(Theme.DARK);
    var previousHost = WorkspaceView.hostFactory;
    WorkspaceView.hostFactory = StudioDesk::new;
    try {
      view =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(theme -> {})
              .preferences(preferences)
              .build();
    } finally {
      WorkspaceView.hostFactory = previousHost;
    }
    if (GraphicsEnvironment.isHeadless()) return;

    // Desktop Review mounts the comparison when its pane is showing in an attached workspace.
    var frame = new JFrame("Checkpoint review");
    frame.setAutoRequestFocus(false);
    frame.setFocusableWindowState(false);
    frame.setContentPane(view);
    frame.setSize(1440, 900);
    frame.setVisible(true);
  }

  private void openComparisonSource(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> actionButton(view, "openComparisonSource").doClick(0));
    awaitReviewState(
        "the working source",
        () ->
            file.equals(view.editorPanel().currentFile())
                && !view.editorPanel().isBusy()
                && !view.editorPanel().comparing());
  }

  private JTextComponent reviewSource(String text) {
    var source =
        find(
            view.editorPanel(),
            JTextComponent.class,
            field -> field.isEditable() && text.equals(field.getText()));
    assertNotNull(source, "The working source is editable.");
    return source;
  }

  private void runReviewCommand(String id) throws Exception {
    afterReviewState(id, () -> view.unavailableReason(id) == null, () -> view.run(id));
  }

  private void awaitReviewState(String description, BooleanSupplier ready) throws Exception {
    afterReviewState(description, ready, () -> {});
  }

  private void afterReviewState(String description, BooleanSupplier ready, Runnable act)
      throws Exception {
    var reached = new CompletableFuture<Void>();
    // Let the publisher finish before rechecking readiness and acting in the same EDT turn.
    Runnable changed =
        () ->
            SwingUtilities.invokeLater(() -> {
              if (reached.isDone()) return;
              try {
                if (!ready.getAsBoolean()) return;
                act.run();
                reached.complete(null);
              } catch (RuntimeException | AssertionError failure) {
                reached.completeExceptionally(failure);
              }
            });
    var unsubscribe =
        onEdt(() -> {
          var remove = view.onAvailabilityChanged(changed);
          changed.run();
          return remove;
        });
    try {
      reached.get(10, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      reached.cancel(false);
      var status = onEdt(() -> view.statusBar().message());
      throw new AssertionError(
          "Timed out waiting for " + description + ". Status: " + status, timeout);
    } finally {
      reached.cancel(false);
      SwingUtilities.invokeAndWait(unsubscribe);
    }
  }

  private QuickPicker<StudioAction> openFindActionOverAgentAndFindings() {
    view.run("view.agent");
    view.run("view.findings");
    assertEquals("agent", view.dockHost().selectedTaskPane());
    assertFalse(view.dockHost().isOpen("review"));
    assertFalse(proposals(view.proposals()).pane().component().isShowing());
    assertEquals("findings", view.dockHost().selectedDrawerPane());
    assertTrue(FindingsTestHooks.surface(view.allFindings()).isVisible());
    assertFalse(view.editorPanel().comparing());
    return PaletteSelection.open(view, FindingsTestHooks.surface(view.allFindings()));
  }

  private void chooseResumeComparison(QuickPicker<StudioAction> picker) {
    assertReviewMatch(
        picker,
        "proposal.review-files",
        "Resume comparison",
        "Review changed files",
        "Resume",
        "Resume comparison");
    pressKey(picker.search(), KeyStroke.getKeyStroke("ENTER"));
    assertBankComparison();
    assertDefaultReviewFilesCaption(picker);
  }

  private void assertBankComparison() {
    assertTrue(view.editorPanel().comparing());
    assertEquals(2, view.editorPanel().comparisonAfterLine(BANK.toString()).orElseThrow());
  }

  private void assertDefaultReviewFilesCaption(QuickPicker<StudioAction> picker) {
    picker.search().setText("Resume comparison");
    picker.refresh();
    assertTrue(picker.rows().isEmpty());
    assertReviewMatch(
        picker, "proposal.review-files", "Review changed files", "Review changed files");
  }

  private void assertReviewMatch(
      QuickPicker<StudioAction> picker, String id, String caption, String... queries) {
    var action = Actions.get(id);
    assertEquals(action.name(), view.actionName(action));
    var key = action.keyText();
    var reason = view.unavailableReason(id);
    var name = caption + (key.isEmpty() ? "" : ", " + key) + (reason == null ? "" : ", " + reason);
    for (var query : queries) {
      picker.search().setText(query);
      assertEquals(List.of(action), picker.rows(), query);
      var results = picker.results();
      var row =
          results.getCellRenderer().getListCellRendererComponent(results, action, 0, true, false);
      assertEquals(name, row.getAccessibleContext().getAccessibleName(), query);
    }
  }

  @Test
  void closingThePaletteRestoresItsOriginWhileTheFindingReadContinues() throws Exception {
    openDemo(DockArea::new);
    var replies = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      resize(1440, 900);
      assertTrue(view.editorPanel().selectPath(Path.of("plots/approach.ae")));
      view.run("file.close-tab");
      view.run("view.findings");
      layout(view);
      var list = find(FindingsTestHooks.surface(view.allFindings()), JList.class, item -> true);
      assertNotNull(list);
      list.setSelectedIndex(0);
      focus.grant(list);
      var dock = view.dockHost();
      var origin = dock.sourceJumpState();
      assertEquals(new DockHost.SourceJumpState.PaneFocus("findings", false), origin.focus());
      var palette = PaletteSelection.forAction(view, "go.next-finding", list);
      focus.grant(palette.search());
      assertEquals(origin, dock.sourceJumpState(), "The picker represents the pane it covered");
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      palette.chooseSelected();
      assertTrue(view.editorPanel().opening());
      // The real picker closes after dispatch, and its window gives focus back to the list.
      focus.grant(list);
      assertEquals(origin, dock.sourceJumpState());
    });
    var reply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> {
      reply.run();
      layout(view);
      assertEquals("plots/approach.ae:2", view.caretPlace());
      assertEquals(6, view.editorPanel().caretColumn());
      assertInstanceOf(FindingsTestHooks.CARD, focus.getFocusOwner());
      assertEquals("findings", view.dockHost().selectedDrawerPane());
      assertFalse(view.editorPanel().opening());
    });
  }

  @Test
  void focusingAnAlreadyOpenPaneSupersedesTheFindingRead() throws Exception {
    openDemo();
    var replies = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      closeYard();
      resize(1440, 900);
      selectPlatformDeck();
      click(view, "view.inspector");
      click(view, "view.findings");
      selectYardFinding();
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      click(FindingsTestHooks.surface(view.allFindings()), SOURCE);
    });
    var reply = nextReply(replies);
    SwingUtilities.invokeAndWait(() -> {
      var dock = view.dockHost();
      var before = dock.sourceJumpState();
      var caret = view.caretPlace();
      view.run(DockActions.focusId("inspector"));
      var inspectorControl =
          find(view.elementInspector(), AbstractButton.class, AbstractButton::isFocusable);
      assertNotNull(inspectorControl);
      focus.grant(inspectorControl);
      assertEquals("inspector", dock.focusedPane());
      assertEquals(before.workArea(), dock.sourceJumpState().workArea());
      reply.run();
      assertEquals(caret, view.caretPlace());
      assertFalse(yardIsOpen());
      assertSame(inspectorControl, focus.getFocusOwner());
    });
  }

  private void selectYardFinding() {
    var yard =
        FindingsTestHooks.live(view.allFindings()).stream()
            .filter(finding -> finding.diagnostic().file().equals("plots/yard.ae"))
            .findFirst()
            .orElseThrow();
    assertTrue(view.allFindings().select(yard));
  }

  private static Runnable nextReply(LinkedBlockingQueue<Runnable> replies)
      throws InterruptedException {
    var reply = replies.poll(5, TimeUnit.SECONDS);
    assertNotNull(reply, "The read did not deliver its result");
    return reply;
  }

  private static Diagnostic location(String file, int line, int column) {
    return new Diagnostic(file, line - 1, column - 1, column - 1, 1, "AE1000", "", "", "");
  }

  private void prepareCompactProfile() {
    resize(1440, 900);
    selectPlatformDeck();
    click(view, "view.inspector");
    view.run("scene.mode-profile");
    assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
    resize(960, 640);
    click(view, DockActions.focusId("view3d"));
    assertFalse(view.dockHost().isOpen("editor"));
  }

  private void selectPlatformDeck() {
    var tree = find(view, JTree.class, item -> true);
    var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var nodes = root.breadthFirstEnumeration();
    while (nodes.hasMoreElements()) {
      var row = (DefaultMutableTreeNode) nodes.nextElement();
      if (!"platform_deck".equals(row.toString())) continue;
      var path = new TreePath(row.getPath());
      tree.expandPath(path.getParentPath());
      tree.setSelectionPath(path);
      break;
    }
    assertEquals("platform_deck", view.selectedElementForTest());
  }

  private void assertSourceVisible() {
    var editor = view.editorPanel();
    assertEquals("plots/approach.ae:2", view.caretPlace());
    assertEquals(6, editor.caretColumn());
    assertEquals("east_approach", view.selectedElementForTest());
    assertTrue(view.dockHost().isOpen("editor"));
    assertFalse(view.dockHost().isOpen("view3d"));
    assertSame(sourceArea(), focus.getFocusOwner());
  }

  private JTextComponent sourceArea() {
    return find(
        view.editorPanel(),
        JTextComponent.class,
        item -> item.getText().contains("road east_approach"));
  }

  private void click(Container surface, String action) {
    var button = actionButton(surface, action);
    focus.grant(button);
    button.doClick(0);
    layout(view);
  }

  private void activateSourceLink(Container surface) {
    var button = actionButton(surface, SOURCE);
    assertTrue(button.isFocusable());
    focus.grant(button);
    pressKey(button, KeyStroke.getKeyStroke("SPACE"));
    pressKey(button, KeyStroke.getKeyStroke("released SPACE"));
    layout(view);
  }

  private static void pressKey(JComponent control, KeyStroke key) {
    var event =
        new KeyEvent(
            control,
            key.getKeyEventType(),
            0,
            key.getModifiers(),
            key.getKeyCode(),
            key.getKeyChar());
    var binding = control.getInputMap(JComponent.WHEN_FOCUSED).get(key);
    assertNotNull(binding, key.toString());
    assertTrue(
        SwingUtilities.notifyAction(control.getActionMap().get(binding), key, event, control, 0));
  }

  private static AbstractButton actionButton(Container surface, String action) {
    var button =
        find(
            surface,
            AbstractButton.class,
            item -> action.equals(item.getName()) || action.equals(item.getActionCommand()));
    assertNotNull(button, action);
    return button;
  }

  private void resize(int width, int height) {
    view.setSize(width, height);
    layout(view);
  }

  private static void layout(Container surface) {
    surface.doLayout();
    for (var child : surface.getComponents())
      if (child.isVisible() && child instanceof Container nested) layout(nested);
  }

  private static <T extends Component> T find(
      Component surface, Class<T> type, Predicate<T> matches) {
    if (surface.isVisible() && type.isInstance(surface) && matches.test(type.cast(surface)))
      return type.cast(surface);
    if (surface.isVisible() && surface instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type, matches);
        if (found != null) return found;
      }
    return null;
  }

  /// The desk runs without a window. Like a real focus manager, accept only a visible target.
  private static final class DeskFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    @Override
    public void grant(Component next) {
      for (var ancestor = next; ancestor != null; ancestor = ancestor.getParent())
        if (!ancestor.isVisible()) return;
      owner = next;
    }
  }
}
