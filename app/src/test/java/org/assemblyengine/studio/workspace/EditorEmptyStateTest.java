package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorEmptyStateTest {
  @TempDir Path site;

  @Test
  void emptyEditorOpensTheFilePickerAndFitsAllThemes() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site city {}\n");
    var opened = DemoSite.openLocal(site);
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    try {
      for (var theme : Theme.values()) {
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var ran = new ArrayList<String>();
          var editor = new EditorPanel(opened, ignored -> {}, ignored -> null);
          try {
            editor.bindActions(
                new ActionContext() {
                  public void run(String id) {
                    ran.add(id);
                  }

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}
                });
            editor.setSize(640, 480);
            layout(editor);
            var button = find(editor);
            assertNotNull(button);
            assertTrue(button.isEnabled());
            assertTrue(button.getWidth() >= button.getPreferredSize().width);
            button.doClick();
            assertEquals(java.util.List.of("go.file"), ran);
            var image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_ARGB);
            var graphics = image.createGraphics();
            editor.paint(graphics);
            graphics.dispose();
            try {
              ImageIO.write(
                  image, "png", output.resolve("editor-empty-" + theme.id() + ".png").toFile());
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          } finally {
            editor.dispose();
          }
        });
      }
    } finally {
      ((org.assemblyengine.studio.lsp.LanguageServerSession) opened.lsp()).close();
    }
  }

  private static void layout(Container root) {
    root.doLayout();
    for (Component child : root.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static JButton find(Container root) {
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button && "editorOpenDesign".equals(button.getName()))
        return button;
      if (child instanceof Container nested) {
        var found = find(nested);
        if (found != null) return found;
      }
    }
    return null;
  }
}
