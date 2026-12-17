package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.shell.WelcomeClose;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Welcome is open beside a site with unsaved edits, and the person cancels the quit.
///
/// This is the highest level that runs without a display: the real workspace and the real quit
/// coordinator, with Welcome taking part as it does in the application. Opening a site from Welcome
/// never closes another site's window, so quit is the only way Welcome and unsaved work meet. No
/// window is built, so nothing here needs a display.
class WelcomeWithDirtySiteTest {
  @TempDir Path directory;
  private final StandIns standIns = new StandIns();

  @Test
  void cancelingQuitKeepsTheTextTheDirtyStateTheUndoHistoryAndWelcomeOpen() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original");
    var site = DemoSite.openLocal(directory);
    var view = new AtomicReference<WorkspaceView>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      var workspace =
          new WorkspaceView(
              site,
              path -> {},
              StudioTheme::switchTo,
              null,
              null,
              mutations,
              new LocalCommandRuns(mutations.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              null,
              standIns.prompts(),
              standIns.deliveries());
      view.set(workspace);
      var editor = find(workspace, EditorPanel.class);
      workspace.onStateChanged(() -> {
        if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
      });
      if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var workspace = view.get();
        var editor = find(workspace, EditorPanel.class);
        var area = area(editor);
        area.append(" typed");
        area.setCaretPosition(3);
        assertTrue(editor.dirty());
        // The prompt answers Cancel.
        standIns.closeSite.set(() -> 2);

        var welcomeOpen = new AtomicBoolean(true);
        var committed = new AtomicBoolean();
        var cancelled = new AtomicBoolean();
        var coordinator = new QuitCoordinator();
        coordinator.register(done -> workspace.prepareQuit(done, () -> committed.set(true)));
        coordinator.register(
            WelcomeClose.participant(welcomeOpen::get, () -> welcomeOpen.set(false)));
        coordinator.requestQuit(() -> fail("quit completed"), () -> cancelled.set(true));

        assertTrue(cancelled.get());
        assertFalse(committed.get());
        assertTrue(welcomeOpen.get(), "Welcome stays open when quit is canceled");
        assertEquals("original typed", area.getText());
        assertEquals(3, area.getCaretPosition());
        assertTrue(editor.dirty());
        assertTrue(area.canUndo());
        area.undoLastAction();
        assertEquals("original", area.getText(), "the edit is still one undo step");
      });
    } finally {
      SwingUtilities.invokeAndWait(view.get()::dispose);
    }
  }

  private static RSyntaxTextArea area(EditorPanel panel) {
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
}
