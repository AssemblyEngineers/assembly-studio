package org.assemblyengine.studio.capture;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// One person's walk through the running workspace: input as a person gives it, and a numbered
/// screenshot after every step.
///
/// Every step goes through the paths a person uses. Commands run by their action id through the
/// window's registry or by their shortcut, and clicks, hovers and keys are events dispatched to the
/// component under the point. A step that fails is written down with its reason and the window is
/// still captured, because what a person sees after a failure is part of the review.
final class Walk {
  // Long enough for the slowest transition (motion-standard) to finish before a screenshot.
  private static final long SETTLE_MILLIS = 260;

  private final Path folder;
  private final WalkFocus focus;
  private CaptureStage stage;
  private int step;
  // The component the last hover entered, which a later leave() exits. Read on the EDT.
  private Component hovered;

  Walk(Path folder, WalkFocus focus, CaptureStage stage) throws IOException {
    this.folder = Files.createDirectories(folder);
    this.focus = focus;
    this.stage = stage;
    Files.writeString(folder.resolve("steps.txt"), "");
  }

  CaptureStage stage() {
    return stage;
  }

  JFrame frame() {
    return stage.frame();
  }

  WorkspaceView workspace() {
    return stage.workspace();
  }

  /// Moves the walk to another window, such as the workspace Welcome opened.
  void follow(CaptureStage next) {
    stage = next;
  }

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  /// Runs one step and captures the window after it, whether or not the step worked.
  void step(String name, Body body) {
    String outcome = "ok";
    try {
      body.run();
    } catch (Exception | AssertionError failure) {
      outcome = "FAILED " + reason(failure);
    }
    shot(name, outcome);
  }

  private void shot(String name, String outcome) {
    var file = folder.resolve(String.format(Locale.ROOT, "%02d-%s.png", ++step, name));
    try {
      Thread.sleep(SETTLE_MILLIS);
      var image = stage.paintNow();
      Files.deleteIfExists(file);
      ImageIO.write(image, "png", file.toFile());
    } catch (Exception failure) {
      outcome += "; capture failed: " + reason(failure);
    }
    note(file.getFileName() + ": " + outcome);
  }

  /// Writes a line to the walk's log, beside the images.
  void note(String line) {
    try {
      Files.writeString(folder.resolve("steps.txt"), line + "\n", StandardOpenOption.APPEND);
    } catch (IOException failure) {
      throw new IllegalStateException(failure);
    }
    System.out.println(folder.getFileName() + " " + line);
  }

  private static String reason(Throwable failure) {
    var cause = failure;
    while (cause.getCause() != null) cause = cause.getCause();
    return cause.getMessage() == null ? cause.toString() : cause.getMessage();
  }

  /// Runs a command through the window's registry, as its menu item does. A command the registry
  /// refuses is noted with its reason rather than forced.
  void action(String id) throws Exception {
    var refusal = CaptureStage.ask(() -> workspace().unavailableReason(id));
    if (refusal != null) {
      note("  " + id + " unavailable: " + refusal);
      return;
    }
    // Later, so a command that opens a modal dialog does not hold the walk.
    EventQueue.invokeLater(() -> workspace().run(id));
    CaptureStage.settle();
  }

  /// The reason a command is unavailable, or null.
  String refusal(String id) throws Exception {
    return CaptureStage.ask(() -> workspace().unavailableReason(id));
  }

  /// Presses a key, written as [KeyStroke#getKeyStroke(String)] reads it.
  void key(String stroke) throws Exception {
    var key = KeyStroke.getKeyStroke(stroke);
    if (key == null) throw new IllegalArgumentException("No key " + stroke);
    keepFocus();
    if (key.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE)
      note(
          "  escape to "
              + CaptureStage.ask(() -> String.valueOf(focus.getFocusOwner()).replaceAll(",.*", ""))
              + " with dispatchers "
              + CaptureStage.ask(focus::dispatchers));
    EventQueue.invokeLater(() -> focus.press(key));
    CaptureStage.settle();
  }

  /// Presses the shortcut the registry gives a built-in command on this platform.
  void shortcut(String id) throws Exception {
    var key = Actions.get(id).keyStroke();
    if (key == null) throw new IllegalStateException(id + " has no shortcut.");
    note("  " + id + " by " + Actions.get(id).keyText());
    keepFocus();
    EventQueue.invokeLater(() -> focus.press(key));
    CaptureStage.settle();
  }

  /// Presses a command's shortcut and returns at once, so a caller can watch what follows.
  void press(String id) throws Exception {
    var key = Actions.get(id).keyStroke();
    if (key == null) throw new IllegalStateException(id + " has no shortcut.");
    keepFocus();
    EventQueue.invokeLater(() -> focus.press(key));
  }

  /// The platform shortcut of a command, or "none".
  String keyText(String id) {
    var action = Actions.get(id);
    return action == null || action.keyStroke() == null ? "none" : action.keyText();
  }

  /// Uses a command's shortcut when it has one, and its registry entry otherwise, noting which.
  void shortcutOrAction(String id) throws Exception {
    var action = Actions.get(id);
    if (action != null && action.keyStroke() != null) shortcut(id);
    else {
      note("  " + id + " has no shortcut; run from the registry");
      action(id);
    }
  }

  void type(String text) throws Exception {
    keepFocus();
    EventQueue.invokeLater(() -> focus.type(text));
    CaptureStage.settle();
  }

  /// Moves focus back into the walk's windows when the component that held it has left the screen,
  /// as the window's own focus traversal would. The new owner is the first focusable component of
  /// the newest window, which is where Swing puts focus when a window opens.
  private void keepFocus() throws Exception {
    CaptureStage.ask(() -> {
      var owner = focus.getFocusOwner();
      if (owner != null && owner.isShowing()) return null;
      for (var root : roots()) {
        var target =
            search(
                root,
                Component.class,
                c ->
                    c.isFocusable()
                        && c.isEnabled()
                        && c instanceof javax.swing.JComponent
                        && !(c instanceof javax.swing.JScrollBar));
        if (target != null) {
          focus.moveTo(target);
          note("  focus moved to " + target.getClass().getSimpleName());
          return null;
        }
      }
      return null;
    });
  }

  /// Closes any open popup menu, as a click elsewhere would.
  void closeMenus() throws Exception {
    CaptureStage.ask(() -> {
      javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath();
      return null;
    });
  }

  void focusOn(Component target) throws Exception {
    CaptureStage.ask(() -> {
      focus.moveTo(target);
      return null;
    });
  }

  void click(Component target, Point at) throws Exception {
    mouse(target, at, MouseEvent.BUTTON1, 1);
  }

  void doubleClick(Component target, Point at) throws Exception {
    mouse(target, at, MouseEvent.BUTTON1, 2);
  }

  void secondaryClick(Component target, Point at) throws Exception {
    mouse(target, at, MouseEvent.BUTTON3, 1);
  }

  /// Clicks the middle of a component.
  void click(Component target) throws Exception {
    click(target, centre(target));
  }

  static Point centre(Component target) throws Exception {
    return CaptureStage.ask(() -> new Point(target.getWidth() / 2, target.getHeight() / 2));
  }

  void hover(Component target, Point at) throws Exception {
    CaptureStage.ask(() -> {
      var deepest = deepest(target, at);
      var local = SwingUtilities.convertPoint(target, at, deepest);
      send(deepest, MouseEvent.MOUSE_ENTERED, local, 0, MouseEvent.NOBUTTON, 0);
      send(deepest, MouseEvent.MOUSE_MOVED, local, 0, MouseEvent.NOBUTTON, 0);
      hovered = deepest;
      return null;
    });
    CaptureStage.settle();
  }

  /// Moves the pointer off the component the last hover entered, as a real pointer leaving it
  /// would. The exit goes to that component, because its tooltip listens there: an exit sent to an
  /// ancestor leaves the tooltip up, and Swing's tooltip key listener then spends the next Escape
  /// on hiding it.
  void leave() throws Exception {
    CaptureStage.ask(() -> {
      if (hovered != null)
        send(hovered, MouseEvent.MOUSE_EXITED, new Point(-1, -1), 0, MouseEvent.NOBUTTON, 0);
      hovered = null;
      return null;
    });
    CaptureStage.settle();
  }

  private void mouse(Component target, Point at, int button, int clicks) throws Exception {
    EventQueue.invokeLater(() -> {
      var deepest = deepest(target, at);
      var local = SwingUtilities.convertPoint(target, at, deepest);
      int mask =
          button == MouseEvent.BUTTON3
              ? InputEvent.BUTTON3_DOWN_MASK
              : InputEvent.BUTTON1_DOWN_MASK;
      send(deepest, MouseEvent.MOUSE_ENTERED, local, 0, MouseEvent.NOBUTTON, 0);
      send(deepest, MouseEvent.MOUSE_MOVED, local, 0, MouseEvent.NOBUTTON, 0);
      if (deepest.isFocusable() && button == MouseEvent.BUTTON1) focus.moveTo(deepest);
      for (int count = 1; count <= clicks; count++) {
        send(deepest, MouseEvent.MOUSE_PRESSED, local, mask, button, count);
        send(deepest, MouseEvent.MOUSE_RELEASED, local, mask, button, count);
        send(deepest, MouseEvent.MOUSE_CLICKED, local, mask, button, count);
      }
    });
    CaptureStage.settle();
  }

  /// The component a real pointer event at `at` would reach. Swing delivers a mouse event to the
  /// deepest component that listens for mouse events, so a tab's title label passes a click on to
  /// its tab strip.
  private static Component deepest(Component target, Point at) {
    if (!(target instanceof Container container)) return target;
    var found = SwingUtilities.getDeepestComponentAt(container, at.x, at.y);
    for (var c = found; c != null; c = c.getParent()) {
      if (c.getMouseListeners().length > 0 || c.getMouseMotionListeners().length > 0) return c;
      if (c == target) break;
    }
    return found == null ? target : found;
  }

  private static void send(Component to, int id, Point at, int modifiers, int button, int count) {
    boolean popup = button == MouseEvent.BUTTON3 && id == MouseEvent.MOUSE_PRESSED;
    to.dispatchEvent(
        new MouseEvent(
            to, id, System.currentTimeMillis(), modifiers, at.x, at.y, count, popup, button));
  }

  /// Clicks the first showing button whose text or tooltip matches, in the window or one it owns.
  AbstractButton button(String text) throws Exception {
    var found =
        first(
            AbstractButton.class,
            button ->
                text.equals(button.getText())
                    || text.equals(button.getToolTipText())
                    || text.equals(button.getName()));
    if (found == null) throw new IllegalStateException("No button says " + text + ".");
    return found;
  }

  /// The first showing component of a type that passes `test`, in the window and the windows it
  /// owns, newest window first.
  <T extends Component> T first(Class<T> type, Predicate<T> test) throws Exception {
    return CaptureStage.ask(() -> {
      for (var root : roots()) {
        var match = search(root, type, test);
        if (match != null) return match;
      }
      return null;
    });
  }

  /// Every showing component of a type that passes `test`.
  <T extends Component> List<T> all(Class<T> type, Predicate<T> test) throws Exception {
    return CaptureStage.ask(() -> {
      var found = new ArrayList<T>();
      for (var root : roots()) collect(root, type, test, found);
      return found;
    });
  }

  private List<Window> roots() {
    var windows = new ArrayList<Window>();
    owned(frame(), windows);
    windows.addFirst(frame());
    return windows.reversed();
  }

  private static void owned(Window owner, List<Window> into) {
    for (var window : owner.getOwnedWindows()) {
      if (window.isShowing()) into.add(window);
      owned(window, into);
    }
  }

  private static <T extends Component> T search(Component root, Class<T> type, Predicate<T> test) {
    if (!root.isShowing()) return null;
    if (type.isInstance(root) && test.test(type.cast(root))) return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var match = search(child, type, test);
        if (match != null) return match;
      }
    return null;
  }

  private static <T extends Component> void collect(
      Component root, Class<T> type, Predicate<T> test, List<T> into) {
    if (!root.isShowing()) return;
    if (type.isInstance(root) && test.test(type.cast(root))) into.add(type.cast(root));
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, type, test, into);
  }

  /// The newest showing window the frame owns, or null.
  Window newestWindow() throws Exception {
    return CaptureStage.ask(() -> {
      var windows = new ArrayList<Window>();
      owned(frame(), windows);
      return windows.isEmpty() ? null : windows.getLast();
    });
  }

  /// Waits for a window the frame owns to appear, such as a dialog a command opened.
  Window awaitWindow(String what) throws Exception {
    stage.await(what, () -> newestWindow() != null);
    CaptureStage.settle();
    return newestWindow();
  }

  /// Closes every window the frame owns as their close buttons would, which cancels a dialog.
  void closeWindows() throws Exception {
    CaptureStage.ask(() -> {
      var windows = new ArrayList<Window>();
      owned(frame(), windows);
      for (var window : windows.reversed())
        window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
      return null;
    });
    CaptureStage.settle();
  }

  /// The visible text of labels and text components in a window, for the log.
  String text(Window window) throws Exception {
    var lines = new ArrayList<String>();
    for (var label : all(JLabel.class, label -> SwingUtilities.getWindowAncestor(label) == window))
      if (label.getText() != null && !label.getText().isBlank()) lines.add(label.getText());
    for (var text :
        all(JTextComponent.class, text -> SwingUtilities.getWindowAncestor(text) == window))
      if (!text.getText().isBlank()) lines.add(text.getText().strip());
    return String.join(" | ", lines).replace('\n', ' ');
  }

  static Dimension size(CaptureStage stage) {
    return stage.frame().getRootPane().getSize();
  }
}
