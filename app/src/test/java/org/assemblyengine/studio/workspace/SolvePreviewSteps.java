package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

/// Reads the solve preview and answers it as the builder's keys would, through the bindings of the
/// card itself. A test has no focused window, so the keys are not typed.
public final class SolvePreviewSteps {
  private SolvePreviewSteps() {}

  /// The preview on show under `root`. Call on the event thread.
  static Optional<JComponent> showing(Component root) {
    if (!root.isVisible()) return Optional.empty();
    if ("solvePreview".equals(root.getName())) return Optional.of((JComponent) root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = showing(child);
        if (found.isPresent()) return found;
      }
    return Optional.empty();
  }

  /// Runs what the card binds to `key` for the control that has the keyboard.
  static void press(JComponent card, int key) {
    var name =
        card.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
            .get(KeyStroke.getKeyStroke(key, 0));
    assertNotNull(name, KeyEvent.getKeyText(key));
    card.getActionMap()
        .get(name)
        .actionPerformed(new ActionEvent(card, ActionEvent.ACTION_PERFORMED, null));
  }

  /// Sends one key event to `target` through the focus manager, as a press or release of the
  /// builder's reaches it. Call on the event thread.
  static void send(Component target, int id, int key) {
    char value = key == KeyEvent.VK_ENTER ? '\n' : KeyEvent.CHAR_UNDEFINED;
    target.dispatchEvent(new KeyEvent(target, id, System.currentTimeMillis(), 0, key, value));
  }

  /// Waits for the preview and presses Enter on it, as a test that starts a solve does next. Enter
  /// starts nothing while the design is being checked or when the card has just changed, so this
  /// presses again until the card is gone.
  public static void start(Component view) throws Exception {
    answer(view, KeyEvent.VK_ENTER);
  }

  /// Waits for the preview and presses Esc on it.
  public static void close(Component view) throws Exception {
    answer(view, KeyEvent.VK_ESCAPE);
  }

  /// Every visible word, since a solve that ends early gives its reason in a notice.
  private static List<String> shown(Component view) throws Exception {
    var words = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> collect(view, words));
    return words;
  }

  private static void collect(Component at, List<String> words) {
    if (!at.isVisible()) return;
    if (at instanceof JLabel label && label.getText() != null && !label.getText().isBlank())
      words.add(label.getText());
    if (at instanceof JTextComponent text && !text.getText().isBlank()) words.add(text.getText());
    if (at instanceof Container container)
      for (var child : container.getComponents()) collect(child, words);
  }

  private static void answer(Component view, int key) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    var answered = new boolean[1];
    while (!answered[0]) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "No solve preview appeared, or it did not take the key. On screen: " + shown(view));
      SwingUtilities.invokeAndWait(() ->
          showing(view)
              .ifPresent(card -> {
                press(card, key);
                answered[0] = !card.isVisible();
              }));
      if (!answered[0]) Thread.sleep(10);
    }
  }

  /// The texts of the labels named `name` under `root`, or of every label when `name` is null, in
  /// order. Call on the event thread.
  static List<String> labels(Component root, String name) {
    var found = new ArrayList<String>();
    collect(root, name, found);
    return found;
  }

  /// The exact command the preview shows. Call on the event thread.
  static String command(Component root) {
    var area = find(root, "solveCommandPreview");
    return area instanceof JTextArea text ? text.getText() : "";
  }

  static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void collect(Component root, String name, List<String> found) {
    if ((name == null || name.equals(root.getName())) && root instanceof JLabel label)
      found.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, name, found);
  }
}
