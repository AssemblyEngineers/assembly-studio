package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A window that was open while its folder was converted into a world.
class NewerWorldWorkspaceTest {
  @TempDir Path directory;

  @Test
  void aSaveWritesNothingTheTextStaysAndTheWindowStillCloses() throws Exception {
    var folder = Files.createDirectories(directory.resolve("hall-site"));
    Files.writeString(folder.resolve("site.ae"), "original");
    var standIns = new StandIns();
    var failures = new CopyOnWriteArrayList<EditorPanel.SaveOutcome>();
    standIns.saveFailure.set(failures::add);
    standIns.saveConflict.set(path -> StandIns.OVERWRITE);
    standIns.reloadUnsaved.set(path -> 1);
    var view = open(folder, standIns);
    try {
      SwingUtilities.invokeAndWait(() -> area(view).setText("unsaved edits"));
      ConvertedWorld.convert(folder);
      var converted = TreeSnapshot.of(folder);

      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      SwingTestSignals.awaitState(() -> !failures.isEmpty(), "the save to be refused", 10);
      assertEquals(converted, TreeSnapshot.of(folder));
      assertTrue(failures.getFirst().error().getMessage().contains(NewerWorld.SENTENCE));

      var closed = new AtomicBoolean();
      var cancelled = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("unsaved edits", area(view).getText());
        assertTrue(view.editorPanel().dirty());
        // Saving on the way out is refused too, and the window stays with the text.
        standIns.closeSite.set(() -> 0);
        view.requestClose(() -> closed.set(true), () -> cancelled.set(true));
      });
      SwingTestSignals.awaitState(cancelled::get, "the save on closing to be refused", 10);
      assertEquals(converted, TreeSnapshot.of(folder));

      SwingUtilities.invokeAndWait(() -> {
        standIns.closeSite.set(() -> 1);
        view.requestClose(() -> closed.set(true), () -> {});
      });
      SwingTestSignals.awaitState(closed::get, "discarding to close the window", 10);
      assertEquals(converted, TreeSnapshot.of(folder));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static WorkspaceView open(Path folder, StandIns standIns) throws Exception {
    var site = DemoSite.openLocal(folder);
    var ref = new AtomicReference<WorkspaceView>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view =
          WorkspaceView.of(site)
              .mutationRuns(new MutationRuns())
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      ref.set(view);
      var editor = find(view, EditorPanel.class);
      view.onStateChanged(() -> {
        if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
      });
      if (!editor.isBusy() && editor.currentFile() != null) opened.countDown();
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    return ref.get();
  }

  private static RSyntaxTextArea area(WorkspaceView view) {
    var tabs = find(view.editorPanel(), JTabbedPane.class);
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
