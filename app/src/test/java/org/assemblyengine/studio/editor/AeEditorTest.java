package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class AeEditorTest {
  @Test
  void initialTextIsNotUndoableButUserEditsAre() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var root = Path.of(System.getProperty("studio.root"));
      var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
      var editor = new AeEditor(Path.of("site.ae"), "original", site.lsp());
      try {
        assertFalse(editor.area().canUndo());
        editor.area().append(" edited");
        assertTrue(editor.area().canUndo());
        editor.area().undoLastAction();
        assertEquals("original", editor.area().getText());
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void completionCacheIsInvalidatedByEditsAndCaretMovement() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = new AeEditor(Path.of("site.ae"), "", new UnavailableLanguageServer());
      try {
        var provider = editor.completionProviderForTest();
        var offered =
            new LanguageServer.Completions(
                List.of(new LanguageServer.Completion("example", "", "", "")), null);
        provider.supplied(offered);
        assertEquals("example", provider.getCompletions(editor.area()).get(0).getReplacementText());
        editor.area().setText("x");
        assertTrue(
            provider.getCompletions(editor.area()).stream()
                .noneMatch(item -> item.getReplacementText().equals("example")));
        editor.area().setText("");
        provider.supplied(offered);
        editor.area().setText(" ");
        editor.area().setCaretPosition(1);
        provider.supplied(offered);
        editor.area().setCaretPosition(0);
        assertTrue(
            provider.getCompletions(editor.area()).stream()
                .noneMatch(item -> item.getReplacementText().equals("example")));
      } finally {
        editor.dispose();
      }
    });
  }

  @Test
  void refreshAndThemeSwitchPreserveEditedText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var root = Path.of(System.getProperty("studio.root"));
      var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
      var editor = new AeEditor(Path.of("site.ae"), "original", site.lsp());
      editor.area().setText("my unsaved edit");
      editor.refresh();
      StudioTheme.switchTo(Theme.LIGHT);
      assertEquals("my unsaved edit", editor.area().getText());
      editor.dispose();
    });
  }

  /// Enter indents the new line like the one before. Indentation typed on top of it, as a builder
  /// who types a block the way it is written does, replaces it, where before the two were added.
  @Test
  void indentationTypedAfterEnterReplacesTheIndentationEnterAdded() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = new AeEditor(Path.of("a.ae"), "", new UnavailableLanguageServer());
      try {
        var area = editor.area();
        type(area, "cells p {\n  box = 1\n  block = 2\n}");
        assertEquals("cells p {\n  box = 1\n  block = 2\n}", area.getText());

        // Without typed indentation, Enter's stays: a level more after a {, and a } typed on a
        // line of its own goes back to the level of the line that opened the block.
        area.setText("");
        type(area, "cells p {\nbox = 1\nblock = 2\n}");
        assertEquals("cells p {\n  box = 1\n  block = 2\n}", area.getText());

        // A comment after the { still opens the block.
        area.setText("");
        type(area, "cells p { # the deck\nbox = 1\n}");
        assertEquals("cells p { # the deck\n  box = 1\n}", area.getText());

        // Once the caret has moved, a space is only a space.
        area.setText("");
        type(area, "  a\n");
        area.setCaretPosition(0);
        area.setCaretPosition(area.getDocument().getLength());
        type(area, " b");
        assertEquals("  a\n   b", area.getText());
      } finally {
        editor.dispose();
      }
    });
  }

  /// Journey run 6: after typing a block with a line wider than the editor, every line had lost its
  /// first character off the left edge. The caret going back to the start of a line scrolled only
  /// as far as the caret, a column short of the line's start.
  @Test
  void aCaretBackNearTheStartOfALineShowsTheStartOfTheLine() throws Exception {
    var editor = new java.util.concurrent.atomic.AtomicReference<AeEditor>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened =
          new AeEditor(
              Path.of("site.ae"),
              "site site6 {\n  language = 1\n}\n\n",
              new UnavailableLanguageServer());
      opened.component().setSize(260, 240);
      opened.component().doLayout();
      opened.component().getViewport().doLayout();
      opened.area().setCaretPosition(opened.area().getDocument().getLength());
      editor.set(opened);
    });
    try {
      String block =
          "cells platform {\n  box = { min = [14, 70, 99] max = [22, 70, 107] }\n"
              + "  block = \"minecraft:stone\"\n}";
      var viewport = editor.get().component().getViewport();
      var wentRight = new java.util.concurrent.atomic.AtomicBoolean();
      // One key at a time, with the event thread free between keys, as a builder types: the caret
      // scrolls the view after each.
      for (char c : block.toCharArray()) {
        SwingUtilities.invokeAndWait(() -> type(editor.get().area(), String.valueOf(c)));
        SwingUtilities.invokeAndWait(() -> {
          if (viewport.getViewPosition().x > 0) wentRight.set(true);
        });
      }
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(wentRight.get(), "the long line scrolled the view right");
        assertTrue(editor.get().area().getText().endsWith("\n}"));
        assertEquals(0, viewport.getViewPosition().x, "the start of each line shows");
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> editor.get().dispose());
    }
  }

  /// Types as Swing delivers a key: to the key listeners first, then, unless one consumed it, to
  /// the action the key is bound to, or the action that inserts a typed character.
  private static void type(javax.swing.text.JTextComponent area, String text) {
    for (char c : text.toCharArray()) {
      if (c == '\n') {
        area.getActionMap()
            .get(javax.swing.text.DefaultEditorKit.insertBreakAction)
            .actionPerformed(new java.awt.event.ActionEvent(area, 0, "\n"));
        continue;
      }
      var key =
          new java.awt.event.KeyEvent(
              area,
              java.awt.event.KeyEvent.KEY_TYPED,
              System.currentTimeMillis(),
              0,
              java.awt.event.KeyEvent.VK_UNDEFINED,
              c);
      for (var listener : area.getKeyListeners()) listener.keyTyped(key);
      if (key.isConsumed()) continue;
      var bound = area.getInputMap().get(javax.swing.KeyStroke.getKeyStrokeForEvent(key));
      var action = bound == null ? null : area.getActionMap().get(bound);
      if (action == null) action = area.getKeymap().getDefaultAction();
      action.actionPerformed(
          new java.awt.event.ActionEvent(
              area, java.awt.event.ActionEvent.ACTION_PERFORMED, String.valueOf(c)));
    }
  }
}
