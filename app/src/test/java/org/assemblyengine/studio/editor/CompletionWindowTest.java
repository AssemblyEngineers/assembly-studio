package org.assemblyengine.studio.editor;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.autocomplete.Completion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Exercise the library's actual popup, including its sorting and keyboard bindings.
@Timeout(60)
class CompletionWindowTest {
  @Test
  void enterAfterACompleteWordClosesTheListAndStartsANewLine() throws Exception {
    var frame =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new JFrame("Completion");
        });
    var editor =
        onEdt(() -> new AeEditor(Path.of("notes.ae"), "", new UnavailableLanguageServer()));
    var choice = new LanguageServer.Completion("true", "boolean", "", "");
    try {
      SwingUtilities.invokeAndWait(() -> {
        editor.useLiveCompletion(
            () -> {
              if (editor.area().getText().equals("true")) editor.showCompletions(choices(choice));
            },
            () -> {});
        frame.add(editor.component());
        frame.setSize(820, 540);
        frame.setVisible(true);
        editor.area().requestFocusInWindow();
      });
      awaitState(editor.area()::isFocusOwner, "editor focus");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        for (char letter : "true".toCharArray()) {
          var key = new KeyEvent(area, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, letter);
          KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
        }
      });
      awaitState(() -> popup() != null, "the complete word in the list");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        var key = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
      });
      awaitState(() -> popup() == null, "the list closing");
      assertEquals("true\n", onEdt(editor.area()::getText));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        editor.dispose();
        frame.dispose();
      });
    }
  }

  @Test
  void typingPastAVisibleListKeepsTheNextRequestAndLockingClosesTheList() throws Exception {
    var frame =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new JFrame("Completion");
        });
    var editor =
        onEdt(() -> new AeEditor(Path.of("notes.ae"), "p", new UnavailableLanguageServer()));
    var pending = new AtomicBoolean();
    var choice = new LanguageServer.Completion("pitch", "integer", "", "");
    try {
      SwingUtilities.invokeAndWait(() -> {
        editor.useLiveCompletion(
            () -> {
              editor.dismissCompletions();
              pending.set(true);
            },
            () -> pending.set(false));
        frame.add(editor.component());
        frame.setSize(820, 540);
        frame.setVisible(true);
        editor.area().setCaretPosition(1);
        editor.area().requestFocusInWindow();
      });
      awaitState(editor.area()::isFocusOwner, "editor focus");
      SwingUtilities.invokeAndWait(() -> editor.showCompletions(choices(choice)));
      awaitState(() -> popup() != null, "the completion list");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        var key = new KeyEvent(area, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, 'i');
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
      });
      awaitState(() -> popup() == null, "the previous list to close");
      assertEquals("pi", onEdt(editor.area()::getText));
      assertTrue(onEdt(pending::get));
      SwingUtilities.invokeAndWait(() -> editor.showCompletions(choices(choice)));
      awaitState(() -> popup() != null, "the new list");
      SwingUtilities.invokeAndWait(() -> editor.area().setEditable(false));
      awaitState(() -> popup() == null, "the locked editor to close the list");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        var key = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
      });
      assertEquals("pi", onEdt(editor.area()::getText));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        editor.dispose();
        frame.dispose();
      });
    }
  }

  @Test
  void aSingleChoiceWaitsForEnterAndTheListKeepsServerOrder() throws Exception {
    var frame =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new JFrame("Completion");
        });
    var editor =
        onEdt(() -> new AeEditor(Path.of("notes.ae"), "p", new UnavailableLanguageServer()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        editor.useLiveCompletion(() -> {}, () -> {});
        frame.add(editor.component());
        frame.setSize(820, 540);
        frame.setVisible(true);
        editor.area().setCaretPosition(1);
        editor.area().requestFocusInWindow();
      });
      awaitState(editor.area()::isFocusOwner, "editor focus");
      var first = new LanguageServer.Completion("pitch", "integer", "A number", "", "Pitch", true);
      var second = new LanguageServer.Completion("pace", "integer", "", "");
      SwingUtilities.invokeAndWait(() -> editor.showCompletions(choices(first, second)));
      awaitState(() -> popup() != null, "the completion list");
      assertEquals(
          List.of("pitch", "pace"),
          onEdt(() -> {
            var model = popup().getModel();
            return List.of(
                ((Completion) model.getElementAt(0)).getReplacementText(),
                ((Completion) model.getElementAt(1)).getReplacementText());
          }));
      SwingUtilities.invokeAndWait(editor::dismissCompletions);
      SwingUtilities.invokeAndWait(() -> editor.showCompletions(choices(first)));
      awaitState(() -> popup() != null, "a single completion");
      assertEquals("p", onEdt(editor.area()::getText));
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        var key = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
        assertTrue(key.isConsumed());
      });
      assertEquals("pitch", onEdt(editor.area()::getText));
      SwingUtilities.invokeAndWait(
          () -> editor.showCompletions(new LanguageServer.Completions(List.of(), "Loading")));
      awaitState(() -> popup() != null, "an informational note");
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.area();
        var key = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(area, key);
      });
      assertEquals("pitch", onEdt(editor.area()::getText));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        editor.dispose();
        frame.dispose();
      });
    }
  }

  private static LanguageServer.Completions choices(LanguageServer.Completion... entries) {
    return new LanguageServer.Completions(List.of(entries), null);
  }

  private static JList<?> popup() {
    for (var window : Window.getWindows()) {
      if (window.isShowing() && list(window) instanceof JList<?> items) return items;
    }
    return null;
  }

  private static Component list(Container parent) {
    for (var child : parent.getComponents()) {
      if (child instanceof JList<?> items
          && items.isShowing()
          && items.getSelectedValue() instanceof Completion) return items;
      if (child instanceof Container nested && list(nested) instanceof JList<?> items) return items;
    }
    return null;
  }
}
