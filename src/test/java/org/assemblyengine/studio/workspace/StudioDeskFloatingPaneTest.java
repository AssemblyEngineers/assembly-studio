package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.InputVerifier;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
class StudioDeskFloatingPaneTest {
  private WorkspaceView view;
  private StudioDesk desk;
  private JFrame frame;

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (view != null) view.dispose();
      if (frame != null) frame.dispose();
    });
  }

  @ParameterizedTest
  @EnumSource(FindingAction.class)
  void aFloatingFindingOpensItsClosedSourceAndRequestsEditorFocus(FindingAction action)
      throws Exception {
    openWorkspace();
    var replies = new LinkedBlockingQueue<Runnable>();
    var requested = new AtomicReference<JComponent>();
    SwingUtilities.invokeAndWait(() -> {
      openFindingsInCompactPreview();
      var list = findingsList();
      list.setSelectedIndex(0);
      var dialog = floatPane("findings");
      assertPaneShownIn(list, dialog);
      assertEquals(0, list.getSelectedIndex());
      assertEquals("findings", desk.paneContaining(list));
      observeWorkspaceFocus(requested);
      view.editorPanel().diagnosticDeliveryForTest(replies::add);
      activateFinding(action, list, dialog);
    });
    var reply = replies.poll(5, TimeUnit.SECONDS);
    assertNotNull(reply, "Opening the closed design file must read it");
    SwingUtilities.invokeAndWait(() -> {
      reply.run();
      assertEquals("plots/east.ae:7", view.caretPlace());
      assertEquals(6, view.editorPanel().caretColumn());
      assertTrue(desk.isOpen("editor"));
      assertTrue(desk.isFloating("findings"));
      var target = assertInstanceOf(action.focusTarget, requested.get());
      assertPaneShownIn(target, frame);
      assertEquals("editor", desk.paneContaining(target));
    });
  }

  private enum FindingAction {
    OPEN_FINDING(FindingCard.class),
    GO_TO_SOURCE(JTextComponent.class);

    private final Class<? extends JComponent> focusTarget;

    FindingAction(Class<? extends JComponent> focusTarget) {
      this.focusTarget = focusTarget;
    }
  }

  private void activateFinding(FindingAction action, JList<?> list, JDialog dialog) {
    switch (action) {
      case OPEN_FINDING ->
          list.getActionMap()
              .get("open-finding")
              .actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, "open-finding"));
      case GO_TO_SOURCE -> {
        var source = button(dialog, "designMessageAction");
        assertEquals("Go to source", source.getText());
        assertPaneShownIn(source, dialog);
        source.doClick(0);
      }
    }
  }

  @Test
  void floatingDrawerCardsKeepTheirContentAndTheDockButtonAddressesItsOwnPane() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      openFindingsInCompactPreview();
      var findings = findingsList();
      findings.setSelectedIndex(0);
      view.run("view.runs");
      frame.validate();
      assertFalse(findings.isShowing());
      var run = StudioDeskTest.find(view, JList.class, "runList");
      assertPaneShownIn(run, frame);

      var findingsWindow = floatPane("findings");
      assertPaneShownIn(findings, findingsWindow);
      assertEquals(0, findings.getSelectedIndex());
      assertEquals("run", desk.selectedDrawerPane());
      assertNull(StudioDeskTest.find(findingsWindow, AbstractButton.class, "studio.expand-drawer"));
      assertNull(StudioDeskTest.find(findingsWindow, AbstractButton.class, "studio.close-drawer"));
      var dockFindings = button(findingsWindow, DockActions.DOCK);
      assertEquals("findings", desk.paneContaining(dockFindings));

      var runWindow = floatPane("run");
      assertPaneShownIn(run, runWindow);
      assertNull(StudioDeskTest.find(runWindow, AbstractButton.class, "studio.close-drawer"));
      assertPaneShownIn(button(runWindow, "runClear"), runWindow);
      assertNull(desk.selectedDrawerPane());
      dockFindings.doClick(0);
      frame.validate();
      assertFalse(findingsWindow.isDisplayable());
      assertPaneShownIn(findings, frame);
      assertEquals("findings", desk.selectedDrawerPane());
      assertPaneShownIn(run, runWindow);
      assertPaneShownIn(button(frame, "studio.expand-drawer"), frame);

      var nextFindingsWindow = floatPane("findings");
      dockFindings.doClick(0);
      assertPaneShownIn(findings, nextFindingsWindow);
      assertPaneShownIn(run, runWindow);
    });
  }

  @Test
  void taskPanesCanRedockFromTheWindowOrCloseAndReopenInTheDesk() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      view.run("view.inspector");
      frame.validate();
      var inspector = view.elementInspector();
      assertPaneShownIn(inspector, frame);
      var inspectorWindow = floatPane("inspector");
      assertPaneShownIn(inspector, inspectorWindow);
      assertNull(StudioDeskTest.find(inspectorWindow, AbstractButton.class, "view.pin-inspector"));
      view.run("view.annotations");
      frame.validate();
      var notes = view.extensionPanes().find("annotations").component();
      assertPaneShownIn(notes, frame);
      assertEquals("annotations", desk.selectedTaskPane());

      inspectorWindow.dispatchEvent(new WindowEvent(inspectorWindow, WindowEvent.WINDOW_CLOSING));
      frame.validate();
      assertFalse(inspectorWindow.isDisplayable());
      assertPaneShownIn(inspector, frame);
      assertPaneShownIn(button(frame, "view.pin-inspector"), frame);
      assertFalse(notes.isShowing());

      var notesWindow = floatPane("annotations");
      assertPaneShownIn(notes, notesWindow);
      desk.closePane("annotations");
      assertFalse(notesWindow.isDisplayable());
      assertFalse(notes.isShowing());
      assertSame(frame, SwingUtilities.getWindowAncestor(notes));
      assertEquals("inspector", desk.selectedTaskPane());
      view.run("view.annotations");
      frame.validate();
      assertPaneShownIn(notes, frame);
      assertEquals("annotations", desk.selectedTaskPane());
    });
  }

  private void openWorkspace() throws Exception {
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var previousHost = WorkspaceView.hostFactory;
      StudioDesk.install();
      try {
        view =
            new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()));
      } finally {
        WorkspaceView.hostFactory = previousHost;
      }
      desk = (StudioDesk) view.dockHost();
      view.onStateChanged(() -> {
        if (!view.loading()) loaded.countDown();
      });
      if (!view.loading()) loaded.countDown();
      frame = new JFrame("Floating pane test");
      frame.setAutoRequestFocus(false);
      frame.setContentPane(view);
      frame.setSize(960, 640);
      frame.setVisible(true);
    });
    assertTrue(loaded.await(10, TimeUnit.SECONDS), "The demo site did not open");
  }

  private void openFindingsInCompactPreview() {
    assertTrue(view.editorPanel().selectPath(Path.of("plots/east.ae")));
    view.run("file.close-tab");
    view.run("view.inspector");
    desk.focusPane("view3d");
    view.run("view.findings");
    frame.validate();
    assertEquals("inspector", desk.selectedTaskPane());
    assertTrue(desk.isOpen("view3d"));
    assertFalse(desk.isOpen("editor"));
    assertPaneShownIn(findingsList(), frame);
  }

  private JList<?> findingsList() {
    return StudioDeskTest.find(view.allFindings().surface(), JList.class, null);
  }

  private static AbstractButton button(Container root, String action) {
    var button = StudioDeskTest.find(root, AbstractButton.class, action);
    assertNotNull(button, action);
    return button;
  }

  private JDialog floatPane(String id) {
    var pane = view.extensionPanes().find(id).component();
    // Set this before Studio shows the real dialog, so the desktop keeps its current focus.
    HierarchyListener avoidActivation =
        event -> {
          if (SwingUtilities.getWindowAncestor(pane) instanceof JDialog dialog)
            dialog.setAutoRequestFocus(false);
        };
    pane.addHierarchyListener(avoidActivation);
    try {
      desk.floatPane(id);
    } finally {
      pane.removeHierarchyListener(avoidActivation);
    }
    var dialog = assertInstanceOf(JDialog.class, SwingUtilities.getWindowAncestor(pane));
    assertSame(frame, dialog.getOwner());
    assertFalse(dialog.isAutoRequestFocus());
    assertFalse(dialog.isModal());
    assertTrue(dialog.isShowing());
    return dialog;
  }

  private void observeWorkspaceFocus(AtomicReference<JComponent> requested) {
    // Swing checks the intended target before requesting native focus. Record and veto at that
    // point so the workspace can exercise the cross-window handoff without activating the frame.
    var prior = frame.getRootPane();
    prior.setFocusable(true);
    prior.requestFocusInWindow();
    assertSame(prior, frame.getMostRecentFocusOwner());
    prior.setInputVerifier(
        new InputVerifier() {
          @Override
          public boolean verify(JComponent input) {
            return false;
          }

          @Override
          public boolean shouldYieldFocus(JComponent source, JComponent target) {
            requested.set(target);
            return verify(source);
          }
        });
  }

  private static void assertPaneShownIn(Component control, Window window) {
    assertNotNull(control);
    assertTrue(control.isShowing(), () -> control.getClass().getName() + " is hidden");
    assertTrue(control.getWidth() > 0 && control.getHeight() > 0);
    assertSame(window, SwingUtilities.getWindowAncestor(control));
  }
}
