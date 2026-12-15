package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FocusReturn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingFixPresenterTest {
  private static final Path FIRST = Path.of("repairs/first.ae");
  private static final Path SECOND = Path.of("repairs/second.ae");
  private static final Path EXCLUDED = Path.of("repairs/third.ae");
  private static final Path OTHER = Path.of("spare.ae");
  private static final Path SITE_FILE = Path.of("site.ae");
  private static final Dimension COMPACT = new Dimension(960, 640);

  @TempDir Path temporary;
  private EarthworksWorkspaceFixture fixture;
  private WorkspaceView view;
  private DelayedFocus focus;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (view != null) view.dispose();
      if (focus != null) focus.close();
    });
  }

  @Test
  void filteredFindingsReviewOneFixInAnotherFileAndKeepItUndoable() throws Exception {
    open();
    var review = onEdt(() -> reviewButton(FindingFixPresenter.REVIEW));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(review.isEnabled());
      query().setText("repairs/");
      sources().setSelectedItem("Saved");
      assertFalse(review.isEnabled());
      sources().setSelectedItem("Live and saved");
      assertTrue(review.isEnabled());
      review.doClick();
    });
    awaitOffer();
    SwingUtilities.invokeAndWait(this::inspectFilteredRows);
    ReviewScreenshotTest.shootEveryTheme("fix-review-960x640", view, new Dimension(960, 640));
    ReviewScreenshotTest.shootEveryTheme("fix-review-1440x900", view, new Dimension(1440, 900));
    openExcludedSourceAndReturnToReview();
    applyAndUndo();
  }

  private void inspectFilteredRows() {
    assertFixPath(FIRST);
    assertNull(view.editorPanel().openDesignText(SECOND).orElse(null));
    press("go.next-finding");
    assertFixPath(SECOND);
    press("go.next-finding");
    assertFixPath(EXCLUDED);
    assertFalse(reviewButton(FindingFixPresenter.APPLY).isEnabled());
    assertTrue(reviewButton(FindingFixPresenter.SOURCE).isEnabled());
    assertTrue(textVisible(comparison(), "The engine offers no automatic fix for this finding."));
    press("go.next-finding");
    assertFixPath(FIRST);
    press("go.prev-finding");
    assertFixPath(EXCLUDED);
    press("go.prev-finding");
    assertFixPath(SECOND);
    assertTrue(textVisible(comparison(), "\"minecraft:stnoe\""));
    assertTrue(textVisible(comparison(), "\"minecraft:stone\""));
    assertEquals(SITE_FILE, view.editorPanel().currentFile());
    assertEquals("repairs/", query().getText());
  }

  private void openExcludedSourceAndReturnToReview() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      press("go.next-finding");
      assertFixPath(EXCLUDED);
    });
    ReviewScreenshotTest.shoot(
        "fix-review-excluded-960x640", Theme.DARK, view, new Dimension(960, 640));
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.SOURCE));
    SwingUtilities.invokeAndWait(() -> finishHandoff(SITE_FILE));
    awaitState(
        () -> EXCLUDED.equals(view.editorPanel().currentFile()), "the excluded finding source");
    awaitState(
        () -> view.unavailableReason(FindingFixPresenter.REVIEW) == null, "the source check");
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(view.editorPanel().comparing());
      assertEquals("repairs/", query().getText());
      press(FindingFixPresenter.REVIEW);
      press("go.prev-finding");
    });
    awaitOffer();
    SwingUtilities.invokeAndWait(() -> assertFixPath(SECOND));
  }

  private void applyAndUndo() throws Exception {
    var saved = Files.readString(fixture.site().resolve(SECOND));
    var delivery = new LinkedBlockingQueue<Runnable>();
    var filterBounds =
        onEdt(() -> {
          view.editorPanel().diagnosticDeliveryForTest(delivery::add);
          return compactFindings();
        });
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    SwingUtilities.invokeAndWait(() -> finishHandoff(EXCLUDED));
    var mount = delivery.poll(10, TimeUnit.SECONDS);
    assertNotNull(mount, "The selected fix opens its target file");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(filterBounds, compactFindings());
      assertTrue(reviewButton(FindingFixPresenter.CLOSE).isEnabled());
      assertTrue(view.statusBar().message().contains("Rechecking"));
    });
    ReviewScreenshotTest.shoot("fix-review-applying-960x640", Theme.DARK, view, COMPACT);
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().diagnosticDeliveryForTest(SwingUtilities::invokeLater);
      mount.run();
    });
    awaitState(
        () ->
            view.editorPanel().openDesignText(SECOND).filter(s -> s.contains("stone")).isPresent(),
        "the reviewed edit in the target working file",
        15);
    assertEquals(saved, Files.readString(fixture.site().resolve(SECOND)));
    checkAppliedLayout(filterBounds);
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(view.editorPanel().comparing());
      assertEquals(SECOND, view.editorPanel().currentFile());
      assertTrue(view.editorPanel().dirtyFiles().contains(SECOND));
      assertTrue(view.editorPanel().openDesignText(FIRST).isEmpty());
      view.run("edit.undo-workspace-edit");
    });
    awaitState(
        () -> view.editorPanel().openDesignText(SECOND).filter(saved::equals).isPresent(),
        "the original working text after Undo");
    assertEquals(saved, Files.readString(fixture.site().resolve(SECOND)));
    assertTrue(Files.readString(fixture.site().resolve(FIRST)).contains("stnoe"));
    assertTrue(Files.readString(fixture.site().resolve(OTHER)).contains("stnoe"));
  }

  private void checkAppliedLayout(Rectangle filterBounds) throws Exception {
    awaitState(
        () ->
            view.allFindings().navigable().stream()
                .noneMatch(finding ->
                    SECOND.toString().equals(finding.diagnostic().file())
                        && finding.message().contains("stnoe")),
        "the fixed spelling finding leaves the drawer");
    awaitState(() -> view.statusBar().message().contains("Fix applied"), "the one fix result");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(filterBounds, compactFindings());
      assertFalse(textVisible(view.allFindings().surface(), "Fix applied"));
    });
    ReviewScreenshotTest.shoot("fix-review-applied-960x640", Theme.DARK, view, COMPACT);
  }

  @Test
  void aFloatingFindingsDrawerCanOwnTheSourceHandoff() throws Exception {
    var host = WorkspaceView.hostFactory;
    try {
      SwingUtilities.invokeAndWait(
          () -> WorkspaceView.hostFactory = FindingFixPresenterTest::floatingDrawer);
      open();
    } finally {
      SwingUtilities.invokeAndWait(() -> WorkspaceView.hostFactory = host);
    }
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.dockHost().selectedDrawerPane());
      assertTrue(view.dockHost().isFloating("findings"));
      press("go.prev-finding");
      assertFixPath(EXCLUDED);
      beginHandoff(FindingFixPresenter.SOURCE);
    });
    SwingUtilities.invokeAndWait(() -> finishHandoff(SITE_FILE));
    awaitState(
        () -> EXCLUDED.equals(view.editorPanel().currentFile()), "source from floating Findings");
  }

  private static DockHost floatingDrawer(PaneRegistry panes, WorkspaceView view) {
    // A headless host can exercise floating-pane ownership without creating a native window.
    var dock = new DockArea(panes, view);
    return (DockHost)
        Proxy.newProxyInstance(
            DockHost.class.getClassLoader(),
            new Class<?>[] {DockHost.class},
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "selectedDrawerPane":
                  return null;
                case "isFloating":
                  return "findings".equals(args[0]);
                case "sourceJumpState":
                  return InvocationHandler.invokeDefault(proxy, method, args);
                default:
                  try {
                    return method.invoke(dock, args);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
              }
            });
  }

  private Rectangle compactFindings() {
    ReviewScreenshotTest.capture(view, COMPACT, () -> {});
    var pane = view.allFindings().surface();
    var list = WorkspaceTestSupport.component(pane, JList.class);
    var viewport = (JViewport) list.getParent();
    assertTrue(
        viewport.getExtentSize().height >= list.getCellBounds(0, 1).height,
        "At least two full finding rows remain visible");
    var query = query();
    return SwingUtilities.convertRectangle(query.getParent(), query.getBounds(), pane);
  }

  @Test
  void anExpiredOrSupersededFocusRequestCannotApplyWhenFocusEventuallyArrives() throws Exception {
    open();
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    awaitState(
        () -> view.statusBar().message().contains("couldn’t focus Findings"),
        "the focus request expires");
    SwingUtilities.invokeAndWait(focus::deliver);
    SwingUtilities.invokeAndWait(this::assertFirstFixStillPending);

    SwingUtilities.invokeAndWait(() -> {
      beginHandoff(FindingFixPresenter.APPLY);
      view.run("view.theme-dark");
      focus.deliver();
    });
    SwingUtilities.invokeAndWait(this::assertFirstFixStillPending);
  }

  private void assertFirstFixStillPending() {
    assertTrue(view.editorPanel().comparing());
    assertTrue(view.editorPanel().openDesignText(FIRST).isEmpty());
    assertEquals(SITE_FILE, view.editorPanel().currentFile());
  }

  @Test
  void aDelayedFocusGrantCannotResumeAnAbandonedDecision() throws Exception {
    open();
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          view.editorPanel().comparing(), "Keep the focused card until Findings gains focus");
      focus.move(previewControl());
      assertFalse(view.editorPanel().comparing());
      focus.deliver();
    });
    assertNull(onEdt(() -> view.editorPanel().openDesignText(FIRST).orElse(null)));

    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.editorPanel().comparing());
      view.dispose();
      focus.deliver();
    });
    assertNull(onEdt(() -> view.editorPanel().currentFile()));
    assertTrue(Files.readString(fixture.site().resolve(FIRST)).contains("stnoe"));
  }

  private void showFirstOffer() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (query().getText().isEmpty()) query().setText("repairs/");
      view.run(FindingFixPresenter.REVIEW);
    });
    awaitOffer();
  }

  private void beginHandoff(String action) {
    var button = reviewButton(action);
    var card = comparison();
    var fallback = previewControl();
    focus.move(button);
    focus.hold();
    // An AWT card removal can queue a traversal to Preview ahead of the requested list focus.
    card.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0
          && card.getParent() == null
          && SwingUtilities.isDescendingFrom(focus.getFocusOwner(), card))
        SwingUtilities.invokeLater(() -> focus.move(fallback));
    });
    button.doClick();
  }

  private void finishHandoff(Path source) {
    assertTrue(view.editorPanel().comparing(), "Keep the focused card until Findings gains focus");
    assertEquals(source, view.editorPanel().currentFile());
    focus.deliver();
  }

  private Component previewControl() {
    var control = WorkspaceTestSupport.component(view.view3dPane(), JButton.class);
    assertEquals("view3d", view.dockHost().paneContaining(control));
    return control;
  }

  @Test
  void anExpiredOfferAndAnotherComparisonCannotApplyOrReplaceEachOther() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> query().setText("repairs/"));
    checkComparisonOwnership();
    SwingUtilities.invokeAndWait(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("\n// Unsaved note\n"));
    awaitState(() -> !reviewButton(FindingFixPresenter.APPLY).isEnabled(), "the expired offer");
    SwingUtilities.invokeAndWait(() -> {
      view.run(FindingFixPresenter.APPLY);
      assertFalse(view.editorPanel().dirtyFiles().contains(FIRST));
      view.run(FindingFixPresenter.CLOSE);
      assertFalse(view.editorPanel().comparing());
      assertEquals(SITE_FILE, view.editorPanel().currentFile());
      assertEquals("repairs/", query().getText());
    });
  }

  private void checkComparisonOwnership() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      var other = new DiffView("other.ae", "before", "after");
      editor.reviewDiff(other);
      assertEquals(
          "Pause the open comparison to review fixes.",
          view.unavailableReason(FindingFixPresenter.REVIEW));
      view.run(FindingFixPresenter.REVIEW);
      assertEquals(1, other.changeCount());
      assertTrue(SwingUtilities.isDescendingFrom(other, editor));
      editor.reviewDiff(null);
      view.run(FindingFixPresenter.REVIEW);
      assertTrue(editor.comparing());
      editor.reviewDiff(null);
      assertTrue(editor.comparing());
      editor.reviewDiff(other);
      assertTrue(SwingUtilities.isDescendingFrom(other, editor));
      assertNotNull(view.unavailableReason(FindingFixPresenter.APPLY));
      assertNotNull(view.unavailableReason(FindingFixPresenter.CLOSE));
      editor.reviewDiff(null);
    });
    assertTrue(onEdt(() -> view.editorPanel().openDesignText(FIRST).isEmpty()));
  }

  private void open() throws Exception {
    fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.createDirectories(fixture.site().resolve(FIRST).getParent());
    design(FIRST, "east_edge", 2, "minecraft:stnoe");
    design(SECOND, "west_edge", 3, "minecraft:stnoe");
    design(EXCLUDED, "north_edge", 4, "missing_namespace:unknown_material");
    design(OTHER, "south_edge", 5, "minecraft:stnoe");
    focus = onEdt(DelayedFocus::new);
    var model = DemoSite.openLocal(fixture.site());
    view = fixture.open(Theme.DARK, model);
    WorkspaceTestSupport.awaitLoaded(view);
    fixture.selectStoredInputs((LanguageServerSession) model.lsp());
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, new Dimension(960, 640), () -> {});
      view.run("view.findings");
    });
    awaitState(
        () ->
            view.allFindings().live().stream()
                .anyMatch(f ->
                    f.diagnostic().file().equals(SECOND.toString())
                        && !f.diagnostic().fixTitle().isBlank()),
        "a live block spelling fix",
        20);
    awaitState(
        () -> !view.editorPanel().isBusy() && view.editorPanel().currentFile() != null,
        "the initial site tab");
  }

  private void design(Path file, String name, int x, String block) throws Exception {
    Files.writeString(
        fixture.site().resolve(file),
        """
        cells %s {
          box = { min = [%d, 0, 1] max = [%d, 0, 1] }
          block = "%s"
        }
        """
            .formatted(name, x, x, block));
  }

  private void awaitOffer() throws Exception {
    awaitState(
        () -> {
          var apply = findButton(view, FindingFixPresenter.APPLY);
          return apply != null && apply.isEnabled();
        },
        "the proposed edit",
        20);
  }

  private JTextField query() {
    return WorkspaceTestSupport.component(view.allFindings().surface(), JTextField.class);
  }

  private JComboBox<?> sources() {
    return WorkspaceTestSupport.component(view.allFindings().surface(), JComboBox.class);
  }

  private void assertFixPath(Path path) {
    assertTrue(textVisible(comparison(), path.toString()), () -> "Missing comparison for " + path);
  }

  private FindingFixComparison comparison() {
    return WorkspaceTestSupport.component(view.editorPanel(), FindingFixComparison.class);
  }

  private void press(String id) {
    var key = Actions.get(id).keyStroke();
    assertNotNull(key);
    var binding = view.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    assertEquals(id, binding);
    view.getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, id));
  }

  private JButton reviewButton(String id) {
    var button = findButton(view, id);
    assertNotNull(button, id);
    return button;
  }

  private static JButton findButton(Component root, String id) {
    if (!root.isVisible()) return null;
    if (root instanceof JButton button && id.equals(button.getActionCommand())) return button;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = findButton(child, id);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean textVisible(Component root, String text) {
    if (!root.isVisible()) return false;
    if (root instanceof JTextComponent field && field.getText().contains(text)) return true;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) if (textVisible(child, text)) return true;
    return false;
  }

  private static final class DelayedFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private boolean held;
    private Component pending;

    DelayedFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    void move(Component target) {
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
    }

    void hold() {
      held = true;
    }

    void deliver() {
      var target = pending;
      pending = null;
      held = false;
      if (target != null) move(target);
    }

    @Override
    public void grant(Component target) {
      if (held) pending = target;
      else move(target);
    }

    @Override
    public void close() {
      move(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
