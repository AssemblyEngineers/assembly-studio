package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompactReviewWorkspaceTest {
  @TempDir Path temporary;
  private WorkspaceView view;

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void aNamedReviewAndItsSavedDecisionKeepTheEmbeddedFilesReadable() throws Exception {
    openSite();
    var size = new Dimension(960, 640);
    var root = onEdt(() -> mount(size));
    SwingUtilities.invokeAndWait(this::proposeDesignFiles);
    awaitState(() -> proposals(view.proposals()).review() != null, "the named extension review");
    openCompactFiles(root);
    SwingUtilities.invokeAndWait(() -> assertEmbeddedFiles("plot7.ae", "# A proposed plot"));

    run(ProposalController.ACCEPT);
    awaitState(() -> !view.proposals().isOpen(), "the named review to close");
    run(ReviewTestHooks.UNDO_ACCEPT);
    awaitState(() -> proposals(view.proposals()).review() != null, "the saved named review");
    openCompactFiles(root);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(proposals(view.proposals()).proposal().reopened());
      assertEmbeddedFiles("plot7.ae", "# A proposed plot");
    });
  }

  @Test
  void aReviewWithAComponentStoreKeepsItsDecisionsAndTextReachableInAShortDock() throws Exception {
    var site = openSite();
    var root = onEdt(() -> mount(new Dimension(960, 480)));
    String store = ".ae/example";
    var directory = Files.createDirectories(site.resolve(store));
    var notes = new ArrayList<Path>();
    for (int index = 0; index < 8; index++) {
      notes.add(Files.writeString(directory.resolve("part" + index + ".txt"), "Before\n"));
    }
    onEdt(() -> moduleContext().checkpointStore(store));
    var proposals = proposals(view.proposals());
    var turn = onEdt(proposals::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    for (var note : notes) Files.writeString(note, "After\n".repeat(20));
    onEdt(() -> proposals.finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    awaitState(() -> proposals.review() != null, "the agent’s component store comparison");
    openCompactFiles(root);
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(proposals.pane().showingAgent());
      assertTrue(Buttons.acts(proposals.pane().button(ReviewTestHooks.SEND_BACK)));
      assertTrue(reviewScroll().getVerticalScrollBar().isVisible());
      assertEmbeddedFiles(store + "/part7.txt", "After");
    });
  }

  private Path openSite() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = opened.view();
    awaitState(() -> proposals(view.proposals()).proposal() != null, "the site's checkpoint store");
    return opened.site().root();
  }

  private void run(String id) throws Exception {
    awaitState(() -> view.unavailableReason(id) == null, "command " + id);
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  private void openCompactFiles(JRootPane root) throws Exception {
    run("view.runs");
    run(ReviewTestHooks.REVIEW_FILES);
    SwingUtilities.invokeAndWait(() -> {
      settle(root);
      assertEquals("run", view.dockHost().selectedDrawerPane());
    });
  }

  private StudioContext moduleContext() {
    return view.extensionSession().loadedModules().getFirst().context();
  }

  private void proposeDesignFiles() {
    var files = new ArrayList<ProposedEdits.Change>();
    for (int index = 0; index < 8; index++) {
      files.add(new ProposedEdits.Create("plot" + index + ".ae", "# A proposed plot\n".repeat(20)));
    }
    moduleContext().proposedEdits().review(new ProposedEdits.Proposal("Lay out the plots", files));
  }

  private JRootPane mount(Dimension size) {
    var root = new JRootPane();
    root.setContentPane(view);
    root.setSize(size);
    settle(root);
    return root;
  }

  private static void settle(JRootPane root) {
    for (int pass = 0; pass < 6; pass++) layout(root);
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child.isVisible() && child instanceof Container nested) layout(nested);
    }
  }

  private static JScrollPane textScroll(DiffView diff) {
    for (var child : diff.getComponents()) {
      if (child instanceof JScrollPane scroll) return scroll;
    }
    throw new AssertionError("No comparison text scroll pane");
  }

  private void assertEmbeddedFiles(String path, String content) {
    var pane = proposals(view.proposals()).pane();
    assertEquals("review", view.dockHost().selectedTaskPane());
    assertFalse(view.editorPanel().comparing());
    assertEquals("Changed files", pane.fileList().getAccessibleContext().getAccessibleName());
    pane.selectFile(path);
    var list = pane.fileList();
    list.ensureIndexIsVisible(list.getSelectedIndex());
    assertEquals(path, list.getSelectedValue().path());
    var fileViewport = assertInstanceOf(JViewport.class, list.getParent());
    assertTrue(
        fileViewport
            .getViewRect()
            .contains(list.getCellBounds(list.getSelectedIndex(), list.getSelectedIndex())));

    var diff = pane.diffView();
    assertNotNull(diff);
    var text = textScroll(diff).getViewport();
    var area = assertInstanceOf(RSyntaxTextArea.class, text.getView());
    assertEquals("Changes to " + path, area.getAccessibleContext().getAccessibleName());
    assertTrue(area.getText().contains(content));
    var scroll = reviewScroll();
    layout(scroll);
    assertFocusRevealsReview(scroll, area);
  }

  private JScrollPane reviewScroll() {
    return assertInstanceOf(
        JScrollPane.class,
        ExtensionUiFixture.named(
            proposals(view.proposals()).pane().component(), "reviewPageScroll"));
  }

  private void assertFocusRevealsReview(JScrollPane scroll, RSyntaxTextArea area) {
    try (var focus = new DesignEditUndoTest.Focus()) {
      // Install the same focus listener as a displayed pane without opening a window.
      scroll.addNotify();
      try {
        scroll.getVerticalScrollBar().setValue(0);
        assertFocusableDecision(focus, ProposalController.ACCEPT);
        assertFocusableDecision(focus, ReviewTestHooks.REJECT);
        var sendBack = proposals(view.proposals()).pane().button(ReviewTestHooks.SEND_BACK);
        if (Buttons.acts(sendBack)) assertFocusableDecision(focus, ReviewTestHooks.SEND_BACK);
        assertTrue(area.isFocusable());
        focus.focus(area);
        assertTrue(
            area.getVisibleRect().height >= 4 * area.getLineHeight(),
            () -> "Visible comparison text: " + area.getVisibleRect());
      } finally {
        scroll.removeNotify();
      }
    }
  }

  private void assertFocusableDecision(DesignEditUndoTest.Focus focus, String action) {
    var decision = proposals(view.proposals()).pane().button(action);
    assertTrue(Buttons.acts(decision), action);
    assertTrue(decision.isFocusable(), action);
    focus.focus(decision);
    assertFalse(decision.getVisibleRect().isEmpty(), action);
    assertEquals(decision.getSize(), decision.getVisibleRect().getSize(), action);
  }
}
