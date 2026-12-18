package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An undo over later typing checks the disk on the file worker before it asks. The answer can
/// arrive after the editor closed.
class HistoryConfirmationsTest {
  private static final Path FILE = Path.of("first.ae");

  @TempDir Path root;

  @Test
  void aDiskCheckFinishingAfterCloseCancelsTheUndoAndShowsNoSheet() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(root.resolve(FILE), "# before\n");
    var operations = new SessionOperations();
    var sheets = new ArrayList<DialogScaffold>();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor =
              new EditorPanel(
                  DemoSite.openLocal(root),
                  ignored -> {},
                  ignored -> null,
                  operations,
                  new UnavailableLanguageServer());
          editor.onHistoryConfirmation(sheets::add);
          return editor;
        });
    var checking = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      var opened = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(() -> panel.openForDrawing(FILE, () -> opened.complete(null)));
      opened.get(5, TimeUnit.SECONDS);
      var result =
          edt(() -> {
            panel.rememberHistory(
                "Shared step",
                List.of(FILE),
                (redo, discard, done) -> done.accept(null),
                () -> {},
                discard -> {
                  checking.countDown();
                  try {
                    release.await(5, TimeUnit.SECONDS);
                  } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                  }
                });
            panel.selectedEditor().area().append("# later typing\n");
            return panel.replayDesign(false);
          });
      assertTrue(checking.await(5, TimeUnit.SECONDS), "the disk check runs on the worker");
      SwingUtilities.invokeAndWait(panel::dispose);
      release.countDown();
      assertEquals(Optional.of(EditorPanel.UNDO_CANCELED), result.get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(List.of(), sheets);
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
