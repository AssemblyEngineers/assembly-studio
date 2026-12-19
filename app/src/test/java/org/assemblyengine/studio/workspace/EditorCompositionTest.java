package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorSearch;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EditorCompositionTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void replaceAndReplaceAllUndoARemovalStartingInsideComposedText(boolean all) throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      String original = "site earthworks_gate {\n  bounds = {}\n}\n";
      var editor = AeEditor.plainText(Path.of("notes"), original);
      try {
        var area = editor.area();
        int from = original.indexOf("bounds");
        composeAt(editor, from);
        area.discardAllEdits();
        var search = new EditorSearch(() -> area, () -> {});
        search.setQuery("bounds");
        search.setReplacement("@");
        if (all) assertEquals(1, search.replaceAll());
        else {
          area.select(from, from + "bounds".length());
          assertTrue(search.replaceCurrent());
        }
        assertEquals(original.replace("bounds", "@"), area.getText());
        area.setCaretPosition(from);
        area.undoLastAction();
        assertEquals(original, area.getText());
        assertFalse(area.canUndo());
        area.redoLastAction();
        assertEquals(original.replace("bounds", "@"), area.getText());
      } finally {
        editor.dispose();
      }
      return null;
    });
  }

  @Test
  void plainDeletionStartingInsideComposedTextKeepsTheRemovalInHistory() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var editor = AeEditor.plainText(Path.of("notes"), "notes\n");
      try {
        composeAt(editor, 0);
        var area = editor.area();
        area.discardAllEdits();
        area.getDocument().remove(0, area.getDocument().getLength());
        assertTrue(area.canUndo());
        area.undoLastAction();
        assertEquals("notes\n", area.getText());
        assertFalse(area.canUndo());
      } finally {
        editor.dispose();
      }
      return null;
    });
  }

  @Test
  void reloadAndUndoRestoreExactTextWhenChangeStartsInsideComposedText() throws Exception {
    var relative = Path.of("site.ae");
    var file = root.resolve(relative);
    String original = "site earthworks_gate {\n  bounds = {}\n}\n";
    String updated = original.replace("bounds", "area");
    Files.writeString(file, original);
    var site = DemoSite.openLocal(root);
    var opened = new CompletableFuture<Void>();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.HIGH_CONTRAST);
          var editor = new EditorPanel(site, ignored -> {}, ignored -> null);
          editor.onStateChanged(() -> {
            if (relative.equals(editor.currentFile())) opened.complete(null);
          });
          editor.open(relative);
          return editor;
        });
    try {
      opened.get(5, TimeUnit.SECONDS);
      edt(() -> {
        var editor = panel.selectedEditor();
        composeAt(editor, original.indexOf("bounds"));
        editor.area().discardAllEdits();
        assertFalse(panel.currentDirty());
        return null;
      });
      Files.writeString(file, updated);
      var done = new CompletableFuture<EditorPanel.SaveOutcome>();
      edt(() -> {
        panel.reloadCurrent(done::complete);
        return null;
      });
      assertEquals(StudioDocument.SaveResult.SAVED, done.get(5, TimeUnit.SECONDS).result());
      edt(() -> {
        assertEquals(updated, panel.currentText());
        assertTrue(panel.textCommands().undo());
        assertEquals(original, panel.currentText());
        assertTrue(panel.currentDirty());
        assertFalse(panel.textCommands().canUndo());
        assertTrue(panel.textCommands().redo());
        assertEquals(updated, panel.currentText());
        assertFalse(panel.currentDirty());
        return null;
      });
      assertEquals(updated, Files.readString(file));
    } finally {
      edt(() -> {
        panel.dispose();
        return null;
      });
      site.lsp().close();
    }
  }

  static void composeAt(AeEditor editor, int offset) {
    editor.withoutHistory(() -> {
      RSyntaxTextArea area = editor.area();
      var document = area.getDocument();
      try {
        String character = document.getText(offset, 1);
        document.remove(offset, 1);
        var attributes = new SimpleAttributeSet();
        attributes.addAttribute(
            StyleConstants.ComposedTextAttribute, new AttributedString(character));
        document.insertString(offset, character, attributes);
      } catch (BadLocationException impossible) {
        throw new AssertionError(impossible);
      }
    });
  }
}
