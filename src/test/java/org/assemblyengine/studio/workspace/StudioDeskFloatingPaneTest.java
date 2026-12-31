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
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
class StudioDeskFloatingPaneTest {
  private WorkspaceView view;
  private StudioDesk desk;
  private JFrame frame;

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioDeskTest.closeWorkspace(view, frame));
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
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), replies::add);
      activateFinding(action, list, dialog);
    });
    var reply = replies.poll(5, TimeUnit.SECONDS);
    assertNotNull(reply, "Opening the closed design file must read it");
    SwingUtilities.invokeAndWait(() -> {
      reply.run();
      assertEquals("plots/approach.ae:2", view.caretPlace());
      assertEquals(6, view.editorPanel().caretColumn());
      assertTrue(desk.isOpen("editor"));
      assertTrue(desk.isFloating("findings"));
      var target = assertInstanceOf(action.focusTarget, requested.get());
      assertPaneShownIn(target, frame);
      assertEquals("editor", desk.paneContaining(target));
    });
  }

  private enum FindingAction {
    OPEN_FINDING(FindingsTestHooks.CARD),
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
      assertNull(StudioDeskTest.find(runWindow, AbstractButton.class, "studio.expand-drawer"));
      assertNull(StudioDeskTest.find(runWindow, AbstractButton.class, "studio.close-drawer"));
      assertPaneShownIn(button(runWindow, "runClear"), runWindow);
      assertNull(desk.selectedDrawerPane());
      frame.setSize(960, 390);
      dockFindings.doClick(0);
      frame.validate();
      assertFalse(findingsWindow.isDisplayable());
      assertPaneShownIn(findings, frame);
      assertEquals("findings", desk.selectedDrawerPane());
      assertTrue(desk.bottomExpanded());
      assertNull(StudioDeskTest.find(frame, AbstractButton.class, "studio.expand-drawer"));
      assertPaneShownIn(run, runWindow);

      frame.setSize(960, 640);
      frame.validate();
      assertFalse(desk.bottomExpanded());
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

  @Test
  void closingTheWorkspaceDisposesTheBlockPickerBeforeFloatingPanes() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("platform_deck");
      desk.showPane("findings");
      desk.showPane("inspector");
    });
    String browse = "studio.choose-block";
    CellEditorWorkspaceTest.await(
        "the platform block in the Inspector",
        () ->
            "platform_deck".equals(InspectorTestHooks.shownElement(view.elementInspector()))
                && view.unavailableReason(browse) == null);
    // With Findings floated first, it starts closing before AWT can reach the Inspector's picker.
    var findings = CellEditorWorkspaceTest.onEdt(() -> floatPane("findings"));
    var inspector =
        CellEditorWorkspaceTest.onEdt(() -> {
          var window = floatPane("inspector");
          button(window, browse).doClick(0);
          return window;
        });
    CellEditorWorkspaceTest.await(
        "the floating Inspector's block picker", () -> blockPicker(inspector) != null);
    SwingUtilities.invokeAndWait(() -> verifyPickerClosesFirst(findings, inspector));
  }

  private static JDialog blockPicker(JDialog inspector) {
    for (var owned : inspector.getOwnedWindows()) {
      if (owned instanceof JDialog picker
          && picker.isShowing()
          && StudioDeskTest.find(picker, JTextField.class, "blocksSearch") != null) return picker;
    }
    return null;
  }

  private void verifyPickerClosesFirst(JDialog findings, JDialog inspector) {
    var picker = blockPicker(inspector);
    assertNotNull(picker, "The block picker must still be open when closing the workspace");
    var pickerDisplayable = new AtomicReference<Boolean>();
    findings.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.DISPLAYABILITY_CHANGED) != 0
          && !findings.isDisplayable()) pickerDisplayable.set(picker.isDisplayable());
    });
    StudioDeskTest.closeWorkspace(view, frame);
    assertEquals(Boolean.FALSE, pickerDisplayable.get(), "The picker closes before Findings");
    assertFalse(inspector.isDisplayable());
    assertFalse(frame.isDisplayable());
  }

  @Test
  void floatingBindingsFollowSiteActionsUntilRedock() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      view.run("view.findings");
      var dialog = floatPane("findings");
      var keys = dialog.getRootPane().getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      var shortcut = KeyStroke.getKeyStroke("F5");
      var action =
          SiteAction.of("fixture.inspect", "Inspect example", () -> {}).withKeys("F5", "F5");
      var actions = view.siteActions();
      actions.register(action);
      assertEquals(action.id(), keys.get(shortcut));
      assertTrue(actions.remove(action.id()));
      assertNull(keys.get(shortcut));

      button(dialog, DockActions.DOCK).doClick(0);
      actions.register(action);
      assertFalse(dialog.isDisplayable());
      assertNull(keys.get(shortcut));
      var next = floatPane("findings");
      assertEquals(
          action.id(),
          next.getRootPane()
              .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
              .get(shortcut));
    });
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void floatingFindingsReviewMovesFocusAndKeepsFindingShortcuts(@TempDir Path site)
      throws Exception {
    var model = CellEditorWorkspaceTest.world(reviewSite(site));
    openWorkspace(model);
    var engine = CellEditorWorkspaceTest.connect(model);
    var inputs = StoredInputs.list(new org.assemblyengine.studio.workspace.site.SiteScope(model));
    engine
        .setContext(
            Change.select(CommandTestHooks.newestSnapshot(inputs).orElseThrow().digest()),
            Change.select(inputs.newestRegistry().orElseThrow().digest()))
        .get(15, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      view.run("view.findings");
      findingsQuery().setText("keyboard-review.ae");
    });
    CellEditorWorkspaceTest.await(
        "three live findings ready for review",
        () ->
            FindingsTestHooks.navigable(view.allFindings()).size() == 3
                && view.unavailableReason(FindingsTestHooks.REVIEW) == null);
    SwingUtilities.invokeAndWait(this::reviewFromFloatingFindings);
  }

  private static Path reviewSite(Path site) throws IOException {
    var fixture = Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS"));
    for (var input :
        List.of("site.ae", "ae.lock", ".ae/components", ".ae/registry", ".ae/snapshots")) {
      try (var paths = Files.walk(fixture.resolve(input))) {
        for (var source : paths.toList()) {
          var target = site.resolve(fixture.relativize(source));
          if (Files.isDirectory(source)) Files.createDirectories(target);
          else Files.copy(source, target);
        }
      }
    }
    Files.writeString(
        site.resolve("keyboard-review.ae"),
        """
        cells east_pier {
          box = { min = [2, 0, 1] max = [2, 0, 1] }
          block = "minecraft:stnoe"
        }
        cells west_pier {
          box = { min = [4, 0, 1] max = [4, 0, 1] }
          block = "minecraft:stnoe"
        }
        cells north_pier {
          box = { min = [6, 0, 1] max = [6, 0, 1] }
          block = "minecraft:stnoe"
        }
        """);
    return site;
  }

  private void reviewFromFloatingFindings() {
    var dialog = floatPane("findings");
    var query = findingsQuery();
    var review =
        CellEditorWorkspaceTest.find(dialog, AbstractButton.class, FindingsTestHooks.REVIEW);
    assertPaneShownIn(query, dialog);
    assertPaneShownIn(review, dialog);
    try (var focus = new WindowKeys()) {
      frame.getRootPane().setFocusable(true);
      focus.moveTo(frame.getRootPane());
      focus.moveTo(review);
      focus.press(KeyEvent.VK_SPACE, 0, ' ');
      frame.validate();
      var comparison = StudioDeskTest.find(view, FindingsTestHooks.COMPARISON, null);
      assertPaneShownIn(comparison, frame);
      var source =
          CellEditorWorkspaceTest.find(comparison, AbstractButton.class, FindingsTestHooks.SOURCE);
      assertPaneShownIn(source, frame);
      focus.followRequest(source);
      focus.press(KeyEvent.VK_TAB, 0, '\t');
      var close =
          CellEditorWorkspaceTest.find(comparison, AbstractButton.class, FindingsTestHooks.CLOSE);
      assertPaneShownIn(close, frame);
      focus.followRequest(close);
      verifyFloatingFindingKeys(focus, query);
    }
  }

  private void verifyFloatingFindingKeys(WindowKeys focus, JTextField query) {
    var findings = view.allFindings();
    var rows = FindingsTestHooks.navigable(findings);
    assertEquals(rows.getFirst(), FindingsTestHooks.selectedLiveFinding(findings));
    focus.moveTo(query);
    focus.press(KeyEvent.VK_F8, 0, KeyEvent.CHAR_UNDEFINED);
    assertEquals(rows.get(1), FindingsTestHooks.selectedLiveFinding(findings));
    focus.press(KeyEvent.VK_F8, InputEvent.SHIFT_DOWN_MASK, KeyEvent.CHAR_UNDEFINED);
    assertEquals(rows.getFirst(), FindingsTestHooks.selectedLiveFinding(findings));
    assertSame(query, focus.getFocusOwner());
  }

  private JTextField findingsQuery() {
    return StudioDeskTest.find(
        FindingsTestHooks.surface(view.allFindings()), JTextField.class, "findingsQuery");
  }

  @Test
  void aFloatingPaneThatRenamesItselfRenamesItsWindow() throws Exception {
    openWorkspace();
    SwingUtilities.invokeAndWait(() -> {
      var window = floatPane("findings");
      var pane = view.extensionPanes().find("findings").component();

      pane.putClientProperty(PaneSpec.TITLE_PROPERTY, "Findings in the yard");
      desk.paneTitleChanged("findings");

      assertEquals("Findings in the yard", window.getTitle());
    });
  }

  private void openWorkspace() throws Exception {
    openWorkspace(DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()));
  }

  private void openWorkspace(DemoSite model) throws Exception {
    var preferences = CellEditorWorkspaceTest.preferences(model);
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var previousHost = WorkspaceView.hostFactory;
      StudioDesk.install();
      try {
        view =
            preferences == null
                ? new WorkspaceView(model)
                : WorkspaceView.of(model).preferences(preferences).build();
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
    assertTrue(view.editorPanel().selectPath(Path.of("plots/approach.ae")));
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
    return StudioDeskTest.find(FindingsTestHooks.surface(view.allFindings()), JList.class, null);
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

  /// Routes key events through AWT and Swing on mounted controls. Input verification observes focus
  /// requests before the native peer so this test can leave the desktop's focus alone.
  private static final class WindowKeys extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private JComponent requested;
    private final InputVerifier capture =
        new InputVerifier() {
          @Override
          public boolean verify(JComponent input) {
            return false;
          }

          @Override
          public boolean shouldYieldFocus(JComponent source, JComponent target) {
            requested = target;
            return verify(source);
          }
        };

    WindowKeys() {
      setCurrentKeyboardFocusManager(this);
    }

    void moveTo(JComponent target) {
      target.setInputVerifier(capture);
      setGlobalFocusedWindow(SwingUtilities.getWindowAncestor(target));
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
    }

    @Override
    public void grant(Component target) {
      if (target instanceof JComponent component
          && SwingUtilities.getWindowAncestor(component) == getFocusedWindow()) moveTo(component);
    }

    void followRequest(JComponent target) {
      assertNotNull(target);
      assertSame(target, requested, "Swing focus request");
      requested = null;
      moveTo(target);
    }

    void press(int code, int modifiers, char character) {
      for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED}) {
        var owner = getFocusOwner();
        assertNotNull(owner);
        dispatchEvent(
            new KeyEvent(owner, id, System.currentTimeMillis(), modifiers, code, character));
      }
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      setGlobalPermanentFocusOwner(null);
      setGlobalFocusedWindow(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
