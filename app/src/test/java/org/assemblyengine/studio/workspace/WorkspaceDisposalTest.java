package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.WorkspaceDisposalSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

class WorkspaceDisposalTest {
  @Test
  void repeatedWorkspaceCyclesReleaseServerAndThemeListenersAndIgnoreLateRefreshes()
      throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));

    for (int cycle = 0; cycle < 3; cycle++) {
      var service = WorkspaceDisposalSite.open(root.resolve("demo/sites/neotrains-east"));
      var opened = new CountDownLatch(1);
      var viewRef = new AtomicReference<WorkspaceView>();
      var editorRef = new AtomicReference<EditorPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var view = new WorkspaceView(service.site());
        var editor = find(view, EditorPanel.class);
        viewRef.set(view);
        editorRef.set(editor);
        view.onStateChanged(() -> {
          if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
        });
        if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
      });

      var view = viewRef.get();
      var editor = editorRef.get();
      var readsAtClose = new AtomicInteger();
      var diagnosticsBeforeClose = new AtomicInteger();
      try {
        assertTrue(opened.await(5, TimeUnit.SECONDS), "Initial design file should load");
        int subscriptions = service.subscriptions();
        assertTrue(subscriptions > 0, "The workspace must observe language service changes");
        assertEquals(subscriptions, service.activeListeners());

        var area = onEdt(() -> currentArea(editor));
        var initialColor = onEdt(area::getBackground);
        onEdt(() -> {
          view.run("view.theme-light");
          assertEquals(Theme.LIGHT, StudioTheme.current());
          assertNotEquals(initialColor, area.getBackground());
          view.run("view.theme-hc");
          assertEquals(Theme.HIGH_CONTRAST, StudioTheme.current());
          view.run("view.theme-dark");
          assertEquals(Theme.DARK, StudioTheme.current());
        });

        var lateListeners = service.registeredListeners();
        assertFalse(lateListeners.isEmpty());
        onEdt(() -> {
          // Initial artifact refresh can legitimately read diagnostics before this EDT turn.
          diagnosticsBeforeClose.set(service.diagnosticReads());
          assertTrue(
              diagnosticsBeforeClose.get() > 0, "The workspace should have read diagnostics");
          var callbackThread =
              new Thread(
                  () -> lateListeners.forEach(Runnable::run), "late-workspace-server-callback");
          callbackThread.start();
          try {
            callbackThread.join(TimeUnit.SECONDS.toMillis(5));
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
          }
          assertFalse(callbackThread.isAlive(), "Late callback should enqueue without blocking");
          view.dispose();
          view.dispose();
          assertEquals(0, service.activeListeners());
          assertEquals(subscriptions, service.unsubscriptions());
          readsAtClose.set(service.serverReads());
        });
        SwingUtilities.invokeAndWait(() -> {});
        assertEquals(
            readsAtClose.get(),
            service.serverReads(),
            "Every queued observer must ignore a disposed workspace, including tool catalog reads");
        int readsAfterDispose = service.diagnosticReads();
        assertEquals(
            diagnosticsBeforeClose.get(),
            readsAfterDispose,
            "A queued server callback must not refresh a disposed workspace");

        onEdt(() -> StudioTheme.switchTo(Theme.LIGHT));
        assertEquals(
            readsAfterDispose,
            service.diagnosticReads(),
            "A disposed editor must no longer respond to theme switches");
        assertEquals(
            readsAtClose.get(),
            service.serverReads(),
            "Theme changes must not reach any disposed workspace server observer");
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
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
