package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextAreaBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The workspace binds its shortcuts on the focused editor. Keys that move the caret, type and
/// close the inline finding must still reach the editor itself, with or without a finding card in
/// the text and with or without an extension's Studio module loaded.
@Timeout(60)
class EditorCaretKeysTest {
  @TempDir Path temporary;

  @Test
  void caretKeysMoveBesideTheInlineFindingAndAfterEscapeClosesIt() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(site);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(() -> {
        view.setSize(1440, 900);
        layout(view);
        view.run("go.next-finding");
        layout(view);
        var card = find(view, FindingsTestHooks.CARD);
        assertNotNull(card, "Next finding opens the demo site's first finding");
        var area = (RSyntaxTextArea) card.getParent();

        assertCaretKeysMove(area);

        press(area, KeyEvent.VK_ESCAPE, 0);
        assertNull(find(view, FindingsTestHooks.CARD), "Escape in the editor closes the finding");
        assertCaretKeysMove(area);
        assertTextKeysType(area);

        press(area, KeyEvent.VK_F8, 0);
        var next = find(view, FindingsTestHooks.CARD);
        assertNotNull(next, "Next finding still runs from the editor");
        assertNotSame(card, next);
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void caretKeysMoveWithAnExtensionModuleLoaded() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = open.view();
    var demo =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      assertFalse(edt(() -> view.extensionSession().loadedModules().isEmpty()));
      edt(() -> {
        view.editorPanel().open(Path.of("piece.ae"));
        return null;
      });
      var deadline = System.nanoTime() + 10_000_000_000L;
      while (!edt(() -> isOpen(view, "piece.ae"))) {
        assertTrue(System.nanoTime() < deadline, "piece.ae did not open");
        Thread.sleep(20);
      }
      edt(() -> {
        view.setSize(1440, 900);
        layout(view);
        var editor = view.editorPanel().selectedEditor();
        var area = editor.area();

        assertCaretKeysMove(area);
        assertTextKeysType(area);

        var finding = Findings.of(demo, Findings.Source.LIVE).getFirst();
        var card =
            FindingsTestHooks.card(
                new DesignMessage(
                    DesignMessage.Kind.FINDING,
                    FindingCopy.title(finding),
                    FindingCopy.details(finding),
                    null),
                () -> view.run("finding.close"),
                view::run);
        editor.showCard(2, card, false);
        layout(view);
        assertTrue(editor.cardOpen());
        assertCaretKeysMove(area);
        press(area, KeyEvent.VK_ESCAPE, 0);
        assertFalse(editor.cardOpen(), "Escape in the editor closes the finding");
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static boolean isOpen(WorkspaceView view, String file) {
    var editor = view.editorPanel().selectedEditor();
    return editor != null && editor.file().endsWith(file);
  }

  /// Starts where the reported caret was, at the end of the file, and walks the caret keys.
  private static void assertCaretKeysMove(RSyntaxTextArea area) throws BadLocationException {
    int length = area.getDocument().getLength();
    int lines = area.getLineCount();
    assertTrue(lines >= 3, "the file needs lines to move between");

    // Swing's text UI answers up and down only after it has painted once, as it has on screen.
    var visible = area.getVisibleRect();
    var image = new BufferedImage(visible.width, visible.height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    graphics.translate(-visible.x, -visible.y);
    graphics.setClip(visible);
    area.paint(graphics);
    graphics.dispose();

    area.setCaretPosition(length);
    press(area, KeyEvent.VK_UP, 0);
    assertEquals(lines - 2, area.getCaretLineNumber(), "Up moves to the line above");
    press(area, KeyEvent.VK_DOWN, 0);
    assertEquals(lines - 1, area.getCaretLineNumber(), "Down moves to the line below");

    int middle = area.getLineStartOffset(1);
    area.setCaretPosition(middle);
    press(area, KeyEvent.VK_RIGHT, 0);
    assertEquals(middle + 1, area.getCaretPosition(), "Right moves one character");
    press(area, KeyEvent.VK_LEFT, 0);
    assertEquals(middle, area.getCaretPosition(), "Left moves one character back");

    area.setCaretPosition(length);
    boolean mac = RTextAreaBase.isOSX();
    press(
        area,
        mac ? KeyEvent.VK_UP : KeyEvent.VK_HOME,
        mac ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK);
    assertEquals(0, area.getCaretPosition(), "the document start key moves to the start");
    // End goes to the end of the line on macOS too, where the library sent it to the end of the
    // document.
    press(area, KeyEvent.VK_END, 0);
    assertEquals(area.getLineEndOffset(0) - 1, area.getCaretPosition(), "End moves to the end");
  }

  /// Enter and Tab type into the buffer rather than running the 3D view's handle commands.
  private static void assertTextKeysType(RSyntaxTextArea area) {
    int length = area.getDocument().getLength();
    area.setCaretPosition(0);
    press(area, KeyEvent.VK_ENTER, 0);
    assertEquals(length + 1, area.getDocument().getLength(), "Enter inserts a line break");
    press(area, KeyEvent.VK_TAB, 0);
    assertTrue(area.getDocument().getLength() > length + 1, "Tab inserts indentation");
    area.undoLastAction();
    area.undoLastAction();
    assertEquals(length, area.getDocument().getLength());
  }

  /// Delivers a key as the focus manager does once it has chosen the focus owner: through the event
  /// listeners, key listeners and every key binding from the editor up to its window. A headless
  /// test has no focus owner, so a plainly dispatched key event would be dropped.
  private static void press(Component target, int keyCode, int modifiers) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    long when = System.currentTimeMillis();
    focus.redispatchEvent(
        target,
        new KeyEvent(
            target, KeyEvent.KEY_PRESSED, when, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED));
    focus.redispatchEvent(
        target,
        new KeyEvent(
            target, KeyEvent.KEY_RELEASED, when, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED));
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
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

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
