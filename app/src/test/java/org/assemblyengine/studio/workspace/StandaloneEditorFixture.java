package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

/// An editor with a real file worker and a caller-controlled language service.
public record StandaloneEditorFixture(EditorPanel panel, RSyntaxTextArea source) {
  public static StandaloneEditorFixture open(
      Path root, Path file, SessionOperations operations, LanguageServer server) throws Exception {
    return open(DemoSite.openLocal(root), file, operations, server);
  }

  public static StandaloneEditorFixture open(
      DemoSite site, Path file, SessionOperations operations, LanguageServer server)
      throws Exception {
    var opened = new CountDownLatch(1);
    var panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor = new EditorPanel(site, ignored -> {}, ignored -> null, operations, server);
          editor.onStateChanged(() -> {
            if (file.equals(editor.currentFile()) && !editor.isBusy()) opened.countDown();
          });
          editor.open(file);
          return editor;
        });
    try {
      assertTrue(opened.await(5, TimeUnit.SECONDS), () -> "Editor did not open " + file);
      return onEdt(() -> {
        var editor = panel.selectedEditor();
        assertNotNull(editor, () -> "No editor for " + file);
        return new StandaloneEditorFixture(panel, editor.area());
      });
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(panel::dispose);
      throw failure;
    }
  }

  public void close() throws Exception {
    SwingUtilities.invokeAndWait(panel::dispose);
  }
}
