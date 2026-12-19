package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A command run from an editor's context menu acts on the editor that was clicked, not on the
/// focused or selected one, and only while the menu dispatches it.
class SourceMenuTest {
  @TempDir Path root;

  private EditorPanel panel;

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void aClipboardActionFromTheMenuTargetsTheClickedEditor() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    Files.writeString(root.resolve("other.ae"), "other\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel = new EditorPanel(DemoSite.openLocal(root), ignored -> {}, ignored -> null);
    });
    open(Path.of("site.ae"));
    var clicked = new AeEditor[1];
    SwingUtilities.invokeAndWait(() -> clicked[0] = panel.selectedEditor());
    open(Path.of("other.ae"));
    SwingUtilities.invokeAndWait(() -> {
      panel.bindActions(
          new ActionContext() {
            @Override
            public void run(String id) {
              panel.textCommands().clipboardAction(id);
            }

            @Override
            public String unavailableReason(String id) {
              return null;
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}
          });
      var selected = panel.selectedEditor().area();
      assertEquals("other\n", selected.getText());
      var menu = (ActionContext) panel.contextMenuAt(clicked[0], 1, new Point());

      menu.run("edit.select-all");

      assertEquals("site\n", clicked[0].area().getSelectedText());
      assertNull(selected.getSelectedText(), "the selected editor is not the menu's target");
      assertEquals(
          "The editor has changed. Open the menu again.",
          menu.unavailableReason("edit.copy"),
          "the menu's file is no longer the selected one");

      panel.textCommands().clipboardAction("edit.select-all");
      assertEquals("other\n", selected.getSelectedText(), "outside the menu, the selection rules");
    });
  }

  private void open(Path file) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (file.equals(panel.currentFile())) opened.countDown();
      });
      panel.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS), "editor did not open " + file);
  }
}
