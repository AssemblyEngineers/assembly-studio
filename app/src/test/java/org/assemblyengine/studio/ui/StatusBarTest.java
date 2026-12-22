package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StatusBarTest {
  @Test
  void progressAndTransientOutcomesDoNotDiscardUnresolvedProblems() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      var refresh = new AtomicInteger();
      var cancel = new AtomicInteger();
      bar.persistentProblem(
          "watcher",
          "Automatic changes are off.",
          "file.refresh-site",
          "Refresh site files",
          refresh::incrementAndGet);
      bar.problem("worker", "Read failed.", "status.retry", "Retry", refresh::incrementAndGet);
      bar.progress("Reading", "file.cancel-refresh", "Cancel", cancel::incrementAndGet);
      assertFalse(bar.hasAction("status.retry"));
      bar.runAction("file.cancel-refresh");
      assertEquals(1, cancel.get());
      bar.message("Read complete.");
      bar.progress(null);
      assertEquals("Read complete.", bar.message());
      bar.message(null);
      assertEquals("Read failed.", bar.message());
      bar.clearProblem("worker");
      assertEquals("Automatic changes are off.", bar.message());
      assertEquals("Refresh site files", bar.actionLabel("file.refresh-site"));
      bar.runAction("file.refresh-site");
      assertEquals(1, refresh.get());
      bar.clear();
      assertFalse(bar.hasAction("file.refresh-site"));
      assertTrue(bar.message().isEmpty());
    });
  }

  /// A component takes back only its own stale notice, never one posted after it.
  @Test
  void clearingAMessageByTextLeavesANewerMessage() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      bar.message("Drawing tools will load after the design check finishes.");
      bar.message("Copied 1, 2, 3.");
      bar.clearMessage("Drawing tools will load after the design check finishes.");
      assertEquals("Copied 1, 2, 3.", bar.message());
      bar.clearMessage("Copied 1, 2, 3.");
      assertTrue(bar.message().isEmpty());
    });
  }

  /// A result must outlive the command form so the builder can still find the output.
  @Test
  void aCommandsResultStaysUntilReplacedOrDismissed() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      bar.message("Copied 1, 2, 3.");
      assertTrue(bar.messageTimed(), "a short outcome leaves by itself");
      bar.result("Render finished: the iso view of plan p-1.");
      assertFalse(bar.messageTimed(), "the result left by itself");
      assertEquals("Render finished: the iso view of plan p-1.", bar.message());
      assertEquals("Dismiss", bar.actionLabel(StatusBar.DISMISS));
      bar.runAction(StatusBar.DISMISS);
      assertTrue(bar.message().isEmpty(), "Dismiss left the result");
      bar.result("Plan created with 1 finding.");
      bar.message("Copied 1, 2, 3.");
      assertEquals("Copied 1, 2, 3.", bar.message(), "the next message did not replace it");
      assertFalse(bar.hasAction(StatusBar.DISMISS));
    });
  }

  /// A new problem takes precedence over a kept result until the problem clears.
  @Test
  void aProblemShowsAheadOfAKeptResult() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      var refresh = new AtomicInteger();
      bar.result("Render finished: the iso view of plan p-1.");
      bar.persistentProblem(
          "watcher",
          "Automatic changes are off.",
          "file.refresh-site",
          "Refresh site files",
          refresh::incrementAndGet);
      assertEquals("Automatic changes are off.", bar.message());
      assertEquals("Refresh site files", bar.actionLabel("file.refresh-site"));
      assertFalse(bar.hasAction(StatusBar.DISMISS));
      bar.runAction("file.refresh-site");
      assertEquals(1, refresh.get());
      bar.persistentProblem("watcher", null, null, null, null);
      assertEquals("Render finished: the iso view of plan p-1.", bar.message());
      assertTrue(bar.hasAction(StatusBar.DISMISS));

      bar.problem("worker", "Read failed.", "status.retry", "Retry", () -> {});
      bar.result("Plan created with 1 finding.");
      assertEquals("Read failed.", bar.message(), "the result hid an earlier problem");
      assertEquals("Retry", bar.actionLabel("status.retry"));
      bar.clearProblem("worker");
      assertEquals("Plan created with 1 finding.", bar.message());
      assertFalse(bar.messageTimed(), "the result left by itself");
    });
  }

  /// A result naming a plan is taken back by its key once the plan is gone, and only that one.
  @Test
  void aResultIsTakenBackOnlyByItsOwnKey() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      bar.result("plan p-1", "Plan created with 1 finding.");
      bar.clearResult("plan p-2");
      assertEquals("Plan created with 1 finding.", bar.message());
      bar.clearResult("plan p-1");
      assertTrue(bar.message().isEmpty());
      assertFalse(bar.hasAction(StatusBar.DISMISS));
    });
  }

  @Test
  void theLoadingSentenceIsRepeatedOnlyWhileThePreviewIsHidden() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      bar.previewHidden(false);
      bar.siteOpening("Loading the world: 30%", 3, 10);
      assertNull(shown(bar, "Loading the world: 30%"), "the preview says it");
      bar.previewHidden(true);
      assertNotNull(shown(bar, "Loading the world: 30%"), "the hidden preview cannot");
      bar.siteOpening("Still loading the world after 20 s: 30%", 3, 10);
      assertNull(shown(bar, "Loading the world: 30%"));
      assertNotNull(shown(bar, "Still loading the world after 20 s: 30%"));
      bar.siteOpening(null, 0, 0);
      assertNull(shown(bar, "Still loading the world after 20 s: 30%"));
      bar.previewHidden(false);
      assertNull(shown(bar, "Still loading the world after 20 s: 30%"));
    });
  }

  @Test
  void aMessageCanCarryOneActionThatGoesWithIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var bar = new StatusBar();
      var undone = new AtomicInteger();
      var middle = bar.getComponent(1);
      var context = ((javax.accessibility.Accessible) middle).getAccessibleContext();
      var changes = new java.util.ArrayList<java.beans.PropertyChangeEvent>();
      context.addPropertyChangeListener(changes::add);
      bar.message("Area 2 added.", "edit.undo-workspace-edit", "Undo", undone::incrementAndGet);
      assertEquals("Area 2 added.", bar.message());
      assertEquals("Undo", bar.actionLabel("edit.undo-workspace-edit"));
      javax.swing.JButton undo = null;
      for (int i = 0; i < context.getAccessibleChildrenCount(); i++) {
        var child = context.getAccessibleChild(i);
        if (child instanceof javax.swing.JButton button && "Undo".equals(button.getText()))
          undo = button;
      }
      assertNotNull(undo, "Undo is in the accessible tree");
      var undoControl = undo;
      assertTrue(changes.stream().anyMatch(e -> e.getNewValue() == undoControl));
      assertTrue(undo.isFocusable());
      assertEquals("Undo", undo.getAccessibleContext().getAccessibleName());
      assertEquals("edit.undo-workspace-edit", undo.getClientProperty("studio.actionId"));
      undo.doClick(0);
      assertEquals(1, undone.get());
      bar.runAction("edit.undo-workspace-edit");
      assertEquals(2, undone.get());

      bar.message("Bench interval updated.");
      assertTrue(changes.stream().anyMatch(e -> e.getOldValue() == undoControl));
      assertFalse(bar.hasAction("edit.undo-workspace-edit"), "The next message has no link.");

      bar.message("Area 3 added.", "edit.undo-workspace-edit", "Undo", undone::incrementAndGet);
      bar.message(null);
      assertFalse(bar.hasAction("edit.undo-workspace-edit"), "A cleared message has no link.");

      bar.problem("worker", "Read failed.", "status.retry", "Retry", () -> {});
      bar.message("Area 4 added.", "edit.undo-workspace-edit", "Undo", undone::incrementAndGet);
      assertTrue(bar.hasAction("edit.undo-workspace-edit"));
      assertFalse(bar.hasAction("status.retry"), "The outcome comes before the problem.");
      bar.message(null);
      assertTrue(bar.hasAction("status.retry"), "The problem is back when the outcome ends.");
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void statusActionRestHoverAndFocusInEveryTheme(Theme theme) throws Exception {
    var previous = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new TestFocus();
    try {
      for (var state : java.util.List.of("rest", "hover", "focus")) {
        var image = new java.util.concurrent.atomic.AtomicReference<java.awt.image.BufferedImage>();
        SwingUtilities.invokeAndWait(() -> {
          java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
          StudioTheme.install(theme);
          var bar = new StatusBar();
          bar.message("earthwork_1 added.", "edit.undo-workspace-edit", "Undo", () -> {});
          bar.setSize(800, StudioTheme.px("status-height"));
          layout(bar);
          var action = button(bar, "Undo");
          if (state.equals("hover")) action.getModel().setRollover(true);
          if (state.equals("focus")) focus.give(action);
          image.set(paint(bar));
          focus.give(null);
        });
        write(image.get(), "status-action-" + state + "-" + theme.id());
      }
    } finally {
      SwingUtilities.invokeAndWait(
          () -> java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(previous));
    }
  }

  private static JButton button(java.awt.Container root, String name) {
    var found = findButton(root, name);
    if (found == null) throw new AssertionError("Missing status action " + name);
    return found;
  }

  private static JButton findButton(java.awt.Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button
          && (name.equals(button.getText())
              || name.equals(button.getAccessibleContext().getAccessibleName()))) return button;
      if (child instanceof java.awt.Container container) {
        var found = findButton(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layout(java.awt.Component component) {
    if (component instanceof java.awt.Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static java.awt.image.BufferedImage paint(java.awt.Component component) {
    var image =
        new java.awt.image.BufferedImage(
            component.getWidth(), component.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    component.printAll(graphics);
    graphics.dispose();
    return image;
  }

  private static void write(java.awt.image.BufferedImage image, String name) throws Exception {
    var out = java.nio.file.Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    java.nio.file.Files.createDirectories(out);
    javax.imageio.ImageIO.write(image, "png", out.resolve(name + ".png").toFile());
  }

  private static final class TestFocus extends java.awt.DefaultKeyboardFocusManager {
    void give(java.awt.Component component) {
      setGlobalFocusOwner(component);
    }
  }

  /// The label with this text, only when it and everything above it is visible.
  private static javax.swing.JLabel shown(java.awt.Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof javax.swing.JLabel label && text.equals(label.getText())) return label;
      if (child instanceof java.awt.Container container) {
        var found = shown(container, text);
        if (found != null) return found;
      }
    }
    return null;
  }
}
