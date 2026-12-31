package org.assemblyengine.studio.capture;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.assemblyengine.studio.view3d.PreviewReadiness;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.WorkspaceParts;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// One open window that a scenario arranges and the run then captures.
///
/// Scenario code runs off the event thread. Every method here moves its own work onto that thread,
/// and each wait names what it waits for, so a scenario that never gets ready fails with a reason.
final class CaptureStage {
  private static final long WAIT_MILLIS = 20_000;
  // The hidden test machine draws without graphics hardware. One frame there can take over six
  // seconds, and a view needs several before its tiles and water are all drawn.
  private static final long SCENE_WAIT_MILLIS = 60_000;
  private static final long POLL_MILLIS = 15;
  // Commands queue follow-up work that queues more. The chains in the workspace are shorter than
  // this, and a longer one only delays a condition that is polled anyway.
  private static final int QUEUE_TURNS = 6;

  private final JFrame frame;
  private final Dimension size;
  private final Path folder;

  CaptureStage(JFrame frame, Dimension size) {
    this(frame, size, null);
  }

  /// @param folder the run's own folder, where the scenario's site was written
  CaptureStage(JFrame frame, Dimension size, Path folder) {
    this.frame = frame;
    this.size = size;
    this.folder = folder;
  }

  Path folder() {
    return folder;
  }

  JFrame frame() {
    return frame;
  }

  WorkspaceView workspace() {
    if (frame.getContentPane() instanceof WorkspaceView view) return view;
    throw new IllegalStateException("This scenario has no workspace.");
  }

  /// Runs a command as its menu item would, then lets the work it queued finish.
  void run(String action) throws Exception {
    edt(() -> {
      var refusal = workspace().unavailableReason(action);
      if (refusal != null) throw new IllegalStateException(action + ": " + refusal);
      workspace().run(action);
    });
  }

  /// As [#run], for a command that opens a modal dialog and so does not return until it closes.
  void open(String action) throws Exception {
    open("a window from " + action, () -> workspace().run(action));
  }

  /// As [#open(String)], for a window that a control opens.
  void open(String what, Runnable opening) throws Exception {
    int before = ownedWindows();
    EventQueue.invokeLater(opening);
    await(what, () -> ownedWindows() > before);
    settle();
  }

  /// Waits for the dialog a scenario opens with, then closes it as its close button would, to show
  /// the window behind it.
  void dismissDialog() throws Exception {
    await("a dialog", () -> ownedWindows() > 0);
    ask(() -> {
      for (var window : frame.getOwnedWindows())
        if (window.isShowing())
          window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
      return null;
    });
    await("the dialog to close", () -> ownedWindows() == 0);
    settle();
  }

  /// Whether a visible label below `root` says `text`. Whether a visible label or text component
  /// under `root` contains `text`. Text that wraps or carries several lines is found by a part of
  /// it.
  static boolean mentions(Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label
          && label.getText() != null
          && label.getText().contains(text)) return true;
      if (child instanceof JTextComponent field && field.getText().contains(text)) return true;
      if (child instanceof Container nested && mentions(nested, text)) return true;
    }
    return false;
  }

  static boolean says(Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && text.equals(label.getText())) return true;
      if (child instanceof Container nested && says(nested, text)) return true;
    }
    return false;
  }

  private int ownedWindows() {
    int showing = 0;
    for (var window : frame.getOwnedWindows()) if (window.isShowing()) showing++;
    return showing;
  }

  void edt(Runnable work) throws Exception {
    ask(() -> {
      work.run();
      return null;
    });
    settle();
  }

  static <T> T ask(Callable<T> question) throws Exception {
    var task = new FutureTask<>(question);
    if (EventQueue.isDispatchThread()) task.run();
    else EventQueue.invokeLater(task);
    return task.get();
  }

  static void settle() throws Exception {
    for (int turn = 0; turn < QUEUE_TURNS; turn++) SwingUtilities.invokeAndWait(() -> {});
  }

  void await(String what, Callable<Boolean> ready) throws Exception {
    await(what, ready, WAIT_MILLIS);
  }

  void awaitScene(String what, View3dPane pane) throws Exception {
    await(what, () -> ready(pane), SCENE_WAIT_MILLIS);
  }

  private void await(String what, Callable<Boolean> ready, long millis) throws Exception {
    long deadline = System.nanoTime() + millis * 1_000_000;
    while (!ask(ready)) {
      if (System.nanoTime() > deadline)
        throw new IllegalStateException("Timed out waiting for " + what + ".");
      Thread.sleep(POLL_MILLIS);
    }
  }

  /// The visible component of this name below the window, or null.
  <T extends Component> T named(Class<T> type, String name) {
    return named(frame, type, name);
  }

  static <T extends Component> T named(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      var match = child instanceof Container nested ? named(nested, type, name) : null;
      if (match != null) return match;
    }
    return null;
  }

  /// The tree of the open site.
  JTree siteTree() throws Exception {
    return ask(() -> {
      var tree = find(frame);
      if (tree == null) throw new IllegalStateException("The site tree is not showing.");
      return tree;
    });
  }

  private static JTree find(Container root) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JTree tree) return tree;
      var match = child instanceof Container nested ? find(nested) : null;
      if (match != null) return match;
    }
    return null;
  }

  /// Presses the menu button at a point of a component, as a secondary click does.
  void secondaryClick(Component target, Point at) throws Exception {
    edt(() -> {
      for (int id : new int[] {MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED})
        mouse(target, id, at, InputEvent.BUTTON3_DOWN_MASK, MouseEvent.BUTTON3);
    });
  }

  /// Presses and releases the primary button at a point of a component.
  void click(Component target, Point at) throws Exception {
    edt(() -> {
      mouse(target, MouseEvent.MOUSE_PRESSED, at, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1);
      mouse(target, MouseEvent.MOUSE_RELEASED, at, 0, MouseEvent.BUTTON1);
    });
  }

  void hover(Component target, Point at) throws Exception {
    edt(() -> {
      mouse(target, MouseEvent.MOUSE_ENTERED, at, 0, MouseEvent.NOBUTTON);
      mouse(target, MouseEvent.MOUSE_MOVED, at, 0, MouseEvent.NOBUTTON);
    });
  }

  private static void mouse(Component target, int id, Point at, int modifiers, int button) {
    boolean popup = button == MouseEvent.BUTTON3 && id == MouseEvent.MOUSE_PRESSED;
    target.dispatchEvent(
        new MouseEvent(
            target, id, System.currentTimeMillis(), modifiers, at.x, at.y, 1, popup, button));
  }

  /// Captures the window with the popups and dialogs it owns. The scene is checked in the event
  /// that paints it, so a camera or size change cannot slip in between the two.
  BufferedImage capture(double scale) throws Exception {
    settle();
    Callable<Boolean> drawn = () -> preview() == null || ready(preview());
    await("the 3D view to draw this state", drawn, SCENE_WAIT_MILLIS);
    settle();
    await("the 3D view to stay drawn", drawn, SCENE_WAIT_MILLIS);
    // A kit's preview has a renderer of its own.
    await("the kit's preview to draw this state", this::kitPreviewDrawn);
    settle();
    return ask(() -> {
      var preview = preview();
      if (preview != null && !ready(preview))
        throw new IllegalStateException("The 3D view changed while it was being captured.");
      var content = frame.getRootPane();
      if (!content.getSize().equals(size))
        throw new IllegalStateException(
            "The window is " + content.getSize() + " where " + size + " was asked for.");
      var image = paint(content, scale);
      if (preview != null && PreviewReadiness.drawsScene(preview))
        checkScene(image, preview, content, scale);
      return image;
    });
  }

  private boolean kitPreviewDrawn() {
    var kit = named(JComponent.class, "kitPreviewCanvas");
    return kit == null || !kit.isShowing() || KitPreviewFixtures.settled(kit);
  }

  /// Paints the window as it is now, without waiting for the 3D view. A walkthrough step that
  /// leaves the view still loading is worth seeing as it is. Paints the window as it is this
  /// instant, without waiting for queued work, for frames taken during a transition.
  BufferedImage paintFrame() throws Exception {
    return ask(() -> paint(frame.getRootPane(), 1));
  }

  BufferedImage paintNow() throws Exception {
    settle();
    return ask(() -> paint(frame.getRootPane(), 1));
  }

  private static boolean ready(View3dPane preview) {
    return PreviewReadiness.current(preview);
  }

  /// The 3D view when this capture shows it, or null.
  private View3dPane preview() {
    if (!(frame.getContentPane() instanceof WorkspaceView view)) return null;
    var preview = WorkspaceParts.preview(view);
    return preview != null && preview.isShowing() && !preview.comparisonShowing() ? preview : null;
  }

  private static void checkScene(
      BufferedImage image, View3dPane preview, Component content, double scale) {
    var area =
        SwingUtilities.convertRectangle(
            preview, new Rectangle(preview.getWidth(), preview.getHeight()), content);
    var scaled =
        new Rectangle(
            (int) (area.x * scale),
            (int) (area.y * scale),
            (int) (area.width * scale),
            (int) (area.height * scale));
    var blank = PreviewReadiness.blank(image, scaled);
    if (blank != null) throw new IllegalStateException(blank);
  }

  private BufferedImage paint(Component content, double scale) {
    var image =
        new BufferedImage(
            (int) Math.round(size.width * scale),
            (int) Math.round(size.height * scale),
            BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.scale(scale, scale);
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      graphics.setColor(StudioTheme.color("surface-base"));
      graphics.fillRect(0, 0, size.width, size.height);
      content.printAll(graphics);
      var origin = content.getLocationOnScreen();
      eachShowing(
          frame,
          window -> {
            var layer = graphics.create();
            var at = window.getLocationOnScreen();
            layer.translate(at.x - origin.x, at.y - origin.y);
            // A window prints an opaque background first, which would hide what is behind a
            // translucent one. Its root pane paints only what the screen shows.
            var painted = window instanceof RootPaneContainer root ? root.getRootPane() : window;
            layer.translate(
                painted == window ? 0 : painted.getX(), painted == window ? 0 : painted.getY());
            painted.printAll(layer);
            layer.dispose();
          });
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void eachShowing(Window owner, Consumer<Window> visit) {
    for (var window : owner.getOwnedWindows()) {
      if (window.isShowing()) visit.accept(window);
      eachShowing(window, visit);
    }
  }
}
