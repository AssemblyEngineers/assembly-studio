package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.TextField;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// In a real window, a module's question takes focus to its first field, Enter and Escape answer it
/// from a field, and focus returns to the control that had it.
class ModuleQuestionWindowTest {
  @TempDir Path root;

  private final TestModuleServices services = new TestModuleServices();
  private final List<String> heard = new ArrayList<>();
  private JFrame frame;
  private JButton opener;
  private ModuleContext context;
  private Controls.TextField name;
  private Controls.NumberField height;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (context != null) context.close();
      if (frame != null) frame.dispose();
    });
  }

  @Test
  void enterConfirmsAndEscapeCancelsFromAFieldAndFocusReturns() throws Exception {
    openWindow();

    var dialog = ask();
    await(() -> focusOwner() == input(), "focus to reach the first field");
    SwingUtilities.invokeAndWait(() -> {
      input().setText("house");
      press(KeyEvent.VK_ENTER, '\n');
    });
    await(() -> heard.contains("confirmed"), "Enter to confirm");
    await(() -> focusOwner() == opener, "focus to return");
    assertEquals(List.of("committed house", "confirmed"), heard);
    await(() -> !dialog.dialog().isShowing(), "the dialog to close");

    heard.clear();
    var again = ask();
    await(() -> focusOwner() == input(), "focus to reach the first field again");
    SwingUtilities.invokeAndWait(
        () -> ((NumberField) height.component()).input().requestFocusInWindow());
    await(
        () -> focusOwner() == ((NumberField) height.component()).input(),
        "the number field to take focus");
    // A number field keeps Escape for itself anywhere else.
    SwingUtilities.invokeAndWait(() -> press(KeyEvent.VK_ESCAPE, (char) KeyEvent.VK_ESCAPE));
    await(() -> again.dismissed() && !again.dialog().isShowing(), "Escape to cancel");
    await(() -> focusOwner() == opener, "focus to return after Escape");
    assertEquals(List.of(), heard);
  }

  // A click moves focus off the field first, which is when the field reads and refuses its number.
  @Test
  void aClickOnTheButtonDoesNotConfirmANumberTheFieldRefuses() throws Exception {
    openWindow();
    var dialog = ask();
    await(() -> focusOwner() == input(), "focus to reach the first field");
    SwingUtilities.invokeAndWait(() -> {
      input().setText("house");
      height.setRange(1, 10);
      ((NumberField) height.component()).input().requestFocusInWindow();
    });
    await(
        () -> focusOwner() == ((NumberField) height.component()).input(),
        "the number field to take focus");
    SwingUtilities.invokeAndWait(() -> {
      ((NumberField) height.component()).input().setText("50");
      click(dialog.primaryButton(), MouseEvent.MOUSE_PRESSED);
    });
    await(() -> height.invalidMessage() != null, "the field to refuse its number");
    SwingUtilities.invokeAndWait(() -> click(dialog.primaryButton(), MouseEvent.MOUSE_RELEASED));
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(dialog.dismissed());
      assertTrue(Buttons.isBlocked(dialog.primaryButton()));
      assertEquals(List.of("committed house"), heard);
    });
  }

  private static void click(JButton button, int event) {
    button.dispatchEvent(
        new MouseEvent(
            button,
            event,
            System.currentTimeMillis(),
            InputEvent.BUTTON1_DOWN_MASK,
            button.getWidth() / 2,
            button.getHeight() / 2,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  private void openWindow() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      frame = new JFrame("Module question");
      opener = Buttons.secondary("Opener");
      var content = new JPanel();
      content.add(opener);
      frame.setContentPane(content);
      frame.setSize(800, 600);
      frame.setLocationRelativeTo(null);
      frame.setVisible(true);
      frame.toFront();
      context =
          new ModuleContext(
              root,
              new TestSelection(),
              unused(Workspace.Camera.class),
              services.bindings(),
              ignored -> {});
    });
    await(() -> frame.isFocused(), "the window to take focus");
    SwingUtilities.invokeAndWait(opener::requestFocusInWindow);
    await(() -> focusOwner() == opener, "the opener to take focus");
  }

  private DialogScaffold ask() throws Exception {
    var shown = new DialogScaffold[1];
    SwingUtilities.invokeAndWait(() -> {
      name = context.controls().text("Name", "");
      name.onCommit(value -> heard.add("committed " + value));
      height = context.controls().number("Height", 4, "blocks");
      var form = new JPanel();
      form.add(context.controls().row("Name", name.component()).component());
      form.add(context.controls().row("Height", height.component()).component());
      context.ask(
          new Contributions.Question(
              "Name the structure",
              form,
              "Copy style",
              () -> name.value().isBlank() ? Optional.of("Enter a name.") : Optional.empty(),
              () -> heard.add("confirmed")));
      shown[0] = services.questions.getLast();
      shown[0].showCard(frame, shown[0].headingText());
    });
    return shown[0];
  }

  private JTextField input() {
    return ((TextField) name.component()).input();
  }

  // Through the focus manager, as a key from the keyboard goes.
  private static void press(int code, char typed) {
    var target = focusOwner();
    target.dispatchEvent(
        new KeyEvent(target, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, code, typed));
  }

  private static <T> T unused(Class<T> type) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, arguments) -> {
              throw new AssertionError("A question needs no " + type.getSimpleName());
            }));
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static void await(BooleanSupplier condition, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (true) {
      var holds = new boolean[1];
      SwingUtilities.invokeAndWait(() -> holds[0] = condition.getAsBoolean());
      if (holds[0]) return;
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
      Thread.onSpinWait();
    }
  }
}
