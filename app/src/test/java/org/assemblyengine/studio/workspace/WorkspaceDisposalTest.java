package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.WorkspaceDisposalSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

class WorkspaceDisposalTest {
  @Test
  void repeatedWorkspaceCyclesReleaseServerAndThemeListenersAndIgnoreLateRefreshes()
      throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));

    for (int cycle = 0; cycle < 3; cycle++) {
      var service = WorkspaceDisposalSite.open(root.resolve("demo/sites/neotrains-east"));
      var view =
          onEdt(() -> {
            StudioTheme.install(Theme.DARK);
            return new WorkspaceView(service.site());
          });
      try {
        var editor = onEdt(() -> find(view, EditorPanel.class));
        assertTrue(
            WorkspaceStateTestSupport.await(
                view,
                Duration.ofSeconds(5),
                () -> onEdt(() -> !editor.isBusy() && editor.currentFile() != null)),
            "Initial design file should load in cycle " + cycle);
        int subscriptions = service.subscriptions();
        assertTrue(subscriptions > 0, "The workspace must observe language service changes");
        assertEquals(subscriptions, service.activeListeners());

        assertThemesUpdateTheOpenEditor(view, editor);
        var lateListeners = service.registeredListeners();
        assertFalse(lateListeners.isEmpty());
        var readsAtClose = disposeBeforeCallbacksRun(view, service, lateListeners, subscriptions);
        onEdt(() -> readsAtClose.assertUnchanged(service, "Queued server callbacks"));
        onEdt(() -> StudioTheme.switchTo(Theme.LIGHT));
        onEdt(() -> readsAtClose.assertUnchanged(service, "Theme changes after disposal"));
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static void assertThemesUpdateTheOpenEditor(WorkspaceView view, EditorPanel editor)
      throws Exception {
    onEdt(() -> {
      var area = currentArea(editor);
      var initialColor = area.getBackground();
      view.run("view.theme-light");
      assertEquals(Theme.LIGHT, StudioTheme.current());
      assertNotEquals(initialColor, area.getBackground());
      view.run("view.theme-hc");
      assertEquals(Theme.HIGH_CONTRAST, StudioTheme.current());
      view.run("view.theme-dark");
      assertEquals(Theme.DARK, StudioTheme.current());
    });
  }

  private static ServerReads disposeBeforeCallbacksRun(
      WorkspaceView view,
      WorkspaceDisposalSite service,
      List<Runnable> listeners,
      int subscriptions)
      throws Exception {
    return onEdt(() -> {
      // The initial artifact refresh may read diagnostics until this EDT turn starts.
      int diagnosticReads = service.diagnosticReads();
      assertTrue(diagnosticReads > 0, "The workspace should have read diagnostics");
      // A reader thread may enqueue each observer but must return without waiting for the EDT.
      CompletableFuture.runAsync(() -> listeners.forEach(Runnable::run)).get(5, TimeUnit.SECONDS);
      view.dispose();
      view.dispose();
      assertEquals(0, service.activeListeners());
      assertEquals(subscriptions, service.unsubscriptions());
      return new ServerReads(diagnosticReads, service.serverReads());
    });
  }

  private record ServerReads(int diagnostics, int total) {
    private void assertUnchanged(WorkspaceDisposalSite service, String source) {
      assertEquals(
          diagnostics, service.diagnosticReads(), source + " must not refresh diagnostics");
      assertEquals(total, service.serverReads(), source + " must not read the disposed server");
    }
  }

  private static RSyntaxTextArea currentArea(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    return find(tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T> T onEdt(java.util.concurrent.Callable<T> action) throws Exception {
    var result = new AtomicReference<T>();
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(action.call());
      } catch (Throwable throwable) {
        failure.set(throwable);
      }
    });
    if (failure.get() != null) throw new AssertionError(failure.get());
    return result.get();
  }

  private static void onEdt(ThrowingRunnable action) throws Exception {
    onEdt(() -> {
      action.run();
      return null;
    });
  }

  @FunctionalInterface
  private interface ThrowingRunnable {
    void run() throws Exception;
  }
}
