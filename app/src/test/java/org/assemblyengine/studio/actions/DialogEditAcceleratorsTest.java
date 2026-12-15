package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

class DialogEditAcceleratorsTest {
  private static final List<String> COMMANDS =
      List.of("edit.select-all", "edit.copy", "edit.cut", "edit.paste", "edit.undo", "edit.redo");

  @Test
  void nativeMenuKeysReachTheTextFieldInAModalDialog() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    assumeTrue(StudioAction.MAC);
    String property = "apple.laf.useScreenMenuBar";
    var previous = System.getProperty(property);
    System.setProperty(property, "true");
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var fixture = new Fixture();
    var focused = new CompletableFuture<Void>();
    PropertyChangeListener focus =
        event -> {
          if (event.getNewValue() == fixture.field) focused.complete(null);
        };
    var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
    var savedClipboard = clipboard.getContents(null);
    try {
      SwingUtilities.invokeAndWait(() -> {
        keyboard.addPropertyChangeListener("focusOwner", focus);
        fixture.show();
      });
      focused.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(fixture.frame.getMenuBar(), "Aqua must attach the screen menu bar");
        assertEquals(fixture.dialog, keyboard.getFocusedWindow());
        assertEquals(fixture.field, keyboard.getFocusOwner());
        for (var id : COMMANDS) {
          assertNull(menuItem(fixture.frame.getJMenuBar(), id).getAccelerator(), id);
          // Exercise Studio's accelerator path, not FlatLaf's stock shortcuts in the field.
          fixture
              .field
              .getInputMap(JComponent.WHEN_FOCUSED)
              .put(Actions.get(id).keyStroke(), "none");
        }
        fixture.field.setCaretPosition(fixture.field.getText().length());
        fixture.design.setCaretPosition(fixture.design.getText().length());
      });

      press(fixture, "edit.select-all");
      SwingUtilities.invokeAndWait(() -> assertEquals("grade", fixture.field.getSelectedText()));
      press(fixture, "edit.copy");
      assertEquals("grade", clipboard.getData(DataFlavor.stringFlavor));
      clipboard.setContents(new StringSelection("different"), null);
      press(fixture, "edit.cut");
      assertEquals("grade", clipboard.getData(DataFlavor.stringFlavor));
      SwingUtilities.invokeAndWait(() -> assertEquals("", fixture.field.getText()));
      press(fixture, "edit.paste");
      SwingUtilities.invokeAndWait(() -> assertEquals("grade", fixture.field.getText()));
      press(fixture, "edit.undo");
      SwingUtilities.invokeAndWait(() -> assertEquals("", fixture.field.getText()));
      press(fixture, "edit.redo");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("grade", fixture.field.getText());
        assertEquals("design text", fixture.design.getText());
        assertNull(fixture.design.getSelectedText());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        keyboard.removePropertyChangeListener("focusOwner", focus);
        fixture.close();
      });
      if (savedClipboard != null) clipboard.setContents(savedClipboard, null);
      if (previous == null) System.clearProperty(property);
      else System.setProperty(property, previous);
    }
  }

  @Test
  void aServerSheetIgnoresReturnAndEscapeCancelsWithoutApplying() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var calls = new AtomicInteger();
    var cancelled = new AtomicInteger();
    var focused = new CompletableFuture<Void>();
    var owner = new JFrame[1];
    var content = new DialogScaffold[1];
    var input = new JTextField[1];
    PropertyChangeListener watch =
        event -> {
          if (event.getNewValue() == input[0]) focused.complete(null);
        };
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var field = input[0] = new JTextField("sandbox", 18);
        var frame = owner[0] = new JFrame("Design");
        frame.add(new JTextField("Saved design", 24));
        frame.pack();
        frame.setVisible(true);
        keyboard.addPropertyChangeListener("focusOwner", watch);
        var scaffold =
            new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.WORLD_OR_SERVER)
                .heading("Apply the selected plan to sandbox.")
                .body(field)
                .closeLabel("Cancel")
                .initialFocus(field)
                .onDismiss(cancelled::incrementAndGet);
        var action = scaffold.primary("Apply plan");
        action.addActionListener(event -> calls.incrementAndGet());
        field.addActionListener(event -> action.doClick(0));
        content[0] = scaffold;
        scaffold.show(frame, "Apply plan");
      });
      focused.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        var scaffold = content[0];
        var sheet = scaffold.dialog();
        assertEquals(owner[0], sheet.getOwner());
        assertEquals(Dialog.ModalityType.DOCUMENT_MODAL, sheet.getModalityType());
        assertEquals("Apply plan", sheet.getTitle());
        assertEquals("Apply the selected plan to sandbox.", scaffold.headingText());
        assertNull(sheet.getRootPane().getDefaultButton());
        press(sheet, KeyEvent.VK_ENTER);
        assertEquals(0, calls.get());
        assertEquals(0, cancelled.get());
        assertTrue(sheet.isShowing());
        press(sheet, KeyEvent.VK_ESCAPE);
        assertEquals(0, calls.get());
        assertEquals(1, cancelled.get());
        assertFalse(sheet.isShowing());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        keyboard.removePropertyChangeListener("focusOwner", watch);
        if (owner[0] != null) owner[0].dispose();
      });
    }
  }

  private static void press(JDialog dialog, int key) {
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    long time = System.currentTimeMillis();
    keyboard.dispatchEvent(
        new KeyEvent(dialog, KeyEvent.KEY_PRESSED, time, 0, key, KeyEvent.CHAR_UNDEFINED));
    keyboard.dispatchEvent(
        new KeyEvent(dialog, KeyEvent.KEY_RELEASED, time, 0, key, KeyEvent.CHAR_UNDEFINED));
  }

  private static JMenuItem menuItem(JMenuBar bar, String id) {
    var menu = bar.getMenu(1);
    for (int i = 0; i < menu.getItemCount(); i++) {
      var item = menu.getItem(i);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    throw new AssertionError("Missing Edit menu item: " + id);
  }

  private static void press(Fixture fixture, String id) throws Exception {
    var key = Actions.get(id).keyStroke();
    SwingUtilities.invokeAndWait(() -> {
      // AWTView forwards a macOS key equivalent to the normal Java focus manager. Enter at
      // that boundary because the Gradle process has no permission to post desktop input.
      var event =
          new KeyEvent(
              fixture.dialog,
              KeyEvent.KEY_PRESSED,
              System.currentTimeMillis(),
              key.getModifiers(),
              key.getKeyCode(),
              KeyEvent.CHAR_UNDEFINED);
      KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(event);
    });
  }

  private static final class Fixture {
    JFrame frame;
    JDialog dialog;
    JTextField field;
    JTextField design;

    void show() {
      StudioTheme.install(Theme.DARK);
      MenuBars.installNativeAppMenu();
      frame = new JFrame("Design");
      frame.setJMenuBar(
          MenuBars.build(
              new ActionContext() {
                public void run(String id) {
                  throw new AssertionError("The dialog's key reached the frame: " + id);
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}
              }));
      design = new JTextField("design text", 24);
      frame.add(design);
      frame.pack();
      frame.setVisible(true);
      field = new JTextField("grade", 18);
      dialog =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .heading("Enter a new name for grade.")
              .body(field)
              .initialFocus(field)
              .show(frame, "Rename element");
    }

    void close() {
      if (dialog != null) dialog.dispose();
      if (frame != null) frame.dispose();
    }
  }
}
