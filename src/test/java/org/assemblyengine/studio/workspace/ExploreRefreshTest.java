package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.junit.jupiter.api.Test;

class ExploreRefreshTest {
  private static final String EXTENSION_ACTION = "extension.fixture.action.inspect";

  @Test
  void anExtensionRegistrationKeepsAnUnrelatedResultMountedAndFocused() throws Exception {
    var view = onEdt(ExploreRefreshTest::openExplore);
    var detached = new AtomicBoolean();
    var focus = onEdt(Focus::new);
    try {
      var result =
          onEdt(() -> {
            var button = find(explore(view), JButton.class, "go.element");
            assertEquals("Find an element", button.getAccessibleContext().getAccessibleName());
            button.addHierarchyListener(event -> {
              if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0) detached.set(true);
            });
            focus.grant(button);
            view.siteActions()
                .register(SiteAction.of(EXTENSION_ACTION, "Inspect terrain", () -> {}));
            return button;
          });
      SwingUtilities.invokeAndWait(() -> {
        var explore = explore(view);
        assertNotNull(find(explore, JButton.class, EXTENSION_ACTION));
        assertSame(result, find(explore, JButton.class, "go.element"));
        assertSame(result, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        assertFalse(detached.get());
      });
    } finally {
      close(view, focus);
    }
  }

  @Test
  void aReplacementUsesItsCurrentLabelAndEligibilityAndRemovalFocusesSearch() throws Exception {
    var view = onEdt(ExploreRefreshTest::openExplore);
    var oldCalls = new AtomicInteger();
    var newCalls = new AtomicInteger();
    String reason = "Choose an element first.";
    var focus = onEdt(Focus::new);
    try {
      SwingUtilities.invokeAndWait(() ->
          view.siteActions()
              .register(
                  SiteAction.of(EXTENSION_ACTION, "Inspect terrain", oldCalls::incrementAndGet)));
      var result =
          onEdt(() -> {
            var button = find(explore(view), JButton.class, EXTENSION_ACTION);
            assertTrue(Buttons.acts(button));
            view.siteActions().remove(EXTENSION_ACTION);
            view.siteActions()
                .register(
                    SiteAction.of(EXTENSION_ACTION, "Inspect layers", oldCalls::incrementAndGet)
                        .availableWhen(() -> reason));
            return button;
          });
      SwingUtilities.invokeAndWait(() -> {
        var explore = explore(view);
        ExploreGuidanceTest.showUnavailable(explore);
        assertSame(result, find(explore, JButton.class, EXTENSION_ACTION));
        assertEquals("Inspect layers", result.getAccessibleContext().getAccessibleName());
        assertFalse(Buttons.acts(result));
        assertEquals(
            reason, find(explore, JTextArea.class, EXTENSION_ACTION + ".reason").getText());
        result.doClick(0);
        assertEquals(0, oldCalls.get());
        view.siteActions().remove(EXTENSION_ACTION);
        view.siteActions()
            .register(SiteAction.of(EXTENSION_ACTION, "Inspect layers", newCalls::incrementAndGet));
      });
      SwingUtilities.invokeAndWait(() -> {
        assertSame(result, find(explore(view), JButton.class, EXTENSION_ACTION));
        assertTrue(Buttons.acts(result));
        result.doClick(0);
        assertEquals(1, newCalls.get());
        assertEquals(0, oldCalls.get());
        focus.grant(result);
        view.siteActions().remove(EXTENSION_ACTION);
      });
      SwingUtilities.invokeAndWait(() -> {
        var explore = explore(view);
        assertNull(find(explore, JButton.class, EXTENSION_ACTION));
        assertTrue(find(explore, JTextField.class, null).isFocusOwner());
        view.siteActions()
            .register(SiteAction.of(EXTENSION_ACTION, "Inspect layers", newCalls::incrementAndGet));
      });
      SwingUtilities.invokeAndWait(() -> {
        var replacement = find(explore(view), JButton.class, EXTENSION_ACTION);
        assertNotSame(result, replacement);
        result.doClick(0);
        assertEquals(1, newCalls.get());
      });
    } finally {
      close(view, focus);
    }
  }

  private static WorkspaceView openExplore() {
    StudioTheme.install(Theme.DARK);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      var view = new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east")));
      view.run("studio.explore");
      return view;
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static Explore explore(WorkspaceView view) {
    return find(view, Explore.class, null);
  }

  private static void close(WorkspaceView view, Focus focus) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      focus.restore();
      view.dispose();
    });
  }

  private static final class Focus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    Focus() {
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public void grant(Component target) {
      setGlobalFocusOwner(target);
    }

    void restore() {
      grant(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
