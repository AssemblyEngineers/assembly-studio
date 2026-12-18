package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.StartupFocusBridge;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// In a real window, keyboard focus stays somewhere the builder can use after a change replaces the
/// control that held it or a form closes. When the focused control is removed or hidden, the window
/// moves focus on to its first control, the toolbar's site button, which a test without a window
/// does not do.
class FocusAfterChangeWindowTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SITE_BUTTON = "workspaceSite";
  @TempDir Path temporary;

  /// Return applies the edit and leaves focus in the rebuilt field for the same setting, so the
  /// next key keeps adjusting it. The pad level is written; the cut slope starts inherited.
  @ParameterizedTest
  @CsvSource({
    "field-pads-0-level, -61, level = -61",
    "field-cut_slope, 1/3, cut_slope = 1/3",
  })
  void returnInAnInspectorFieldKeepsFocusInThatSetting(String name, String typed, String written)
      throws Exception {
    var view = open(restoredPreferences());
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().open(Path.of("grade.ae"), 1, 1);
      view.dockHost().showPane("inspector");
    });
    await(
        () -> {
          view.reveal("grade");
          return named(view.elementInspector(), name) instanceof JTextField field
              && field.isEnabled()
              && field.isEditable();
        },
        "editable " + name);
    SwingUtilities.invokeAndWait(() -> named(view.elementInspector(), name).requestFocusInWindow());
    await(() -> name.equals(focusName()), name + " focus");
    SwingUtilities.invokeAndWait(
        () -> ((JTextField) named(view.elementInspector(), name)).selectAll());
    type(typed);
    key(KeyEvent.VK_ENTER, '\n');
    await(() -> view.editorPanel().currentText().contains(written), written + " in the source");
    assertFocusHolds(
        owner ->
            name.equals(owner.getName())
                && SwingUtilities.isDescendingFrom(owner, view.elementInspector()),
        name);
  }

  /// The toolbar's Create plan step, which opened the form, hides once the plan exists. The plan
  /// that opened takes focus in its place.
  @Test
  void finishingCreatePlanFromTheToolbarFocusesThePlan() throws Exception {
    var view = open(restoredPreferences());
    var frame = onEdt(FocusAfterChangeWindowTest::frame);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
    await(() -> view.unavailableReason("plan.again") == null, "Create plan available");
    String step = "workspacePlanAgain";
    await(
        () ->
            named(frame, step) instanceof AbstractButton button
                && button.isShowing()
                && button.isEnabled(),
        "toolbar Create plan");
    SwingUtilities.invokeAndWait(() -> named(frame, step).requestFocusInWindow());
    await(() -> step.equals(focusName()), "toolbar Create plan focus");
    SwingUtilities.invokeAndWait(() -> ((AbstractButton) named(frame, step)).doClick(0));
    await(
        () ->
            named(focusedWindow(), "planGenerationRun") instanceof AbstractButton run
                && run.isEnabled(),
        "Create plan form");
    SwingUtilities.invokeAndWait(
        () -> ((AbstractButton) named(focusedWindow(), "planGenerationRun")).doClick(0));
    await(() -> focusedWindow() == frame, "form closed");
    assertFocusHolds(
        owner -> "plan".equals(view.dockHost().paneContaining(owner)), "the Plan pane");
  }

  /// Answering the module's consent at startup gives focus back to the editor, where the window put
  /// it when it opened.
  @Test
  void answeringExtensionConsentReturnsFocusToTheEditor() throws Exception {
    var restored = restoredPreferences();
    try (var decisions = Files.list(temporary.resolve("state/extension-consent"))) {
      for (var decision : decisions.toList()) Files.delete(decision);
    }
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      StartupFocusBridge.open(ROOT, restored);
    });
    await(
        () ->
            focusedWindow() instanceof JDialog dialog
                && dialog.getContentPane() instanceof DialogScaffold
                && "Load extension".equals(dialog.getTitle()),
        "consent");
    // The consent is modal, so the answer is queued rather than waited for.
    SwingUtilities.invokeLater(
        () -> DialogScaffold.contentOf((JDialog) focusedWindow()).primaryButton().doClick(0));
    await(() -> frame() != null && focusedWindow() == frame(), "workspace activation");
    var view = onEdt(() -> (WorkspaceView) frame().getContentPane());
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    assertFocusHolds(owner -> "editor".equals(view.dockHost().paneContaining(owner)), "the editor");
  }

  private WorkspaceView open(StudioPreferences restored) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      StartupFocusBridge.open(ROOT, restored);
    });
    await(() -> frame() != null, "workspace frame");
    var frame = onEdt(FocusAfterChangeWindowTest::frame);
    await(() -> focusedWindow() == frame, "workspace activation");
    var view = onEdt(() -> (WorkspaceView) frame.getContentPane());
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    return view;
  }

  @AfterEach
  void closeWindows() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        Arrays.stream(Window.getWindows()).filter(Window::isDisplayable).forEach(Window::dispose));
  }

  /// Later replies can rebuild what holds focus again, so focus must stay, not only arrive.
  private static void assertFocusHolds(Predicate<Component> expected, String where)
      throws Exception {
    var seen = new ArrayList<String>();
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (System.nanoTime() < until) {
      var now = onEdt(FocusAfterChangeWindowTest::focusName);
      if (seen.isEmpty() || !seen.getLast().equals(now)) seen.add(now);
      Thread.sleep(20);
    }
    SwingUtilities.invokeAndWait(() -> {
      var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
      if (owner == null || SITE_BUTTON.equals(owner.getName()) || !expected.test(owner))
        throw new AssertionError("Focus is not in " + where + ". It went " + seen);
    });
  }

  private StudioPreferences restoredPreferences() throws Exception {
    var fixture = EarthworksSite.copyRequiredTo(temporary.resolve("site"));
    var site = fixture.site();
    var state = temporary.resolve("state");
    var preferences = fixture.preferences(state);
    preferences.rememberOpenSites(List.of(new StudioPreferences.RecentSite(site, null, false)));
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    return StudioPreferences.deferred(state.resolve("preferences.properties"));
  }

  private static String focusName() {
    Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner == null) return "none";
    return owner.getName() == null ? owner.getClass().getSimpleName() : owner.getName();
  }

  private static Window focusedWindow() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
  }

  private static WorkspaceFrame frame() {
    return Arrays.stream(Window.getWindows())
        .filter(WorkspaceFrame.class::isInstance)
        .filter(Window::isShowing)
        .map(WorkspaceFrame.class::cast)
        .findFirst()
        .orElse(null);
  }

  private static void type(String text) throws Exception {
    for (char c : text.toCharArray()) {
      SwingUtilities.invokeAndWait(() -> {
        var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        var owner = manager.getFocusOwner();
        assertNotNull(owner);
        manager.dispatchEvent(
            new KeyEvent(
                owner,
                KeyEvent.KEY_TYPED,
                System.currentTimeMillis(),
                0,
                KeyEvent.VK_UNDEFINED,
                c));
      });
    }
  }

  private static void key(int code, char character) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var owner = manager.getFocusOwner();
      assertNotNull(owner);
      for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
        manager.dispatchEvent(
            new KeyEvent(owner, id, System.currentTimeMillis(), 0, code, character));
    });
  }

  private static void await(BooleanSupplier condition, String description) throws Exception {
    awaitState(condition, description, 60);
  }
}
