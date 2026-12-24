package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.kits.KitEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Where a kit's grid, its text and the keys are in a real window, which the dock decides.
class KitWindowTest {
  @TempDir Path temporary;

  // Plant: a switch to the text that leaves the maximized grid over the editor.
  @Test
  void openAsTextFromAMaximizedGridShowsTheText() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var frame = show(site);
      try {
        var grid = openGrid(site);
        maximize(site);
        edt(() -> {
          ((AbstractButton) site.inPane("kitOpenAsText")).doClick();
          return null;
        });
        awaitTheText(site);

        edt(() -> {
          site.view.run("kit.switch-view");
          return null;
        });
        until("the keys back on the grid", () -> focusOwner() == grid.grid());
        maximize(site);
        // The dock leaves the keys on the pane it moved, not on the grid.
        edt(() -> {
          site.view.run("kit.switch-view");
          return null;
        });
        awaitTheText(site);
      } finally {
        dispose(frame);
      }
    }
  }

  // Plant: a grid that gives the keys to the toolbar when the kit stops reading.
  @Test
  void aRepairedKitGivesItsGridTheKeysBack() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      var frame = show(site);
      try {
        var grid = openGrid(site);
        var kit = site.root.resolve(KitSite.KIT);
        Files.writeString(kit, KitSite.TEXT + "!broken\n");
        until("the findings", () -> site.inPane("kitFindings") != null);
        until("the keys in the pane", () -> focusOwner() == site.inPane("kitPage"));

        Files.writeString(kit, KitSite.TEXT.replace("|s.|", "|ww|"));
        until("the keys back on the grid", () -> focusOwner() == grid.grid());
      } finally {
        dispose(frame);
      }
    }
  }

  private static JFrame show(KitSite site) throws Exception {
    return edt(() -> {
      var window = new JFrame("Kits");
      window.setContentPane(site.view);
      window.setSize(1440, 900);
      window.setVisible(true);
      window.toFront();
      return window;
    });
  }

  private static KitEditor openGrid(KitSite site) throws Exception {
    var grid = site.openGrid();
    until("the keys on the grid", () -> focusOwner() == grid.grid());
    return grid;
  }

  private static void maximize(KitSite site) throws Exception {
    edt(() -> {
      site.view.run("pane.maximize");
      return null;
    });
    until(
        "the grid's pane over the editor, with the keys in it",
        () ->
            site.view.dockHost().maximizedPane() != null
                && !textArea(site).isShowing()
                && site.view
                    .dockHost()
                    .maximizedPane()
                    .equals(site.view.dockHost().paneContaining(focusOwner())));
  }

  private static void awaitTheText(KitSite site) throws Exception {
    until(
        "the text on screen with the keys",
        () -> textArea(site).isShowing() && focusOwner() == textArea(site));
    edt(() -> {
      assertNull(site.view.dockHost().maximizedPane());
      return null;
    });
  }

  private static Component textArea(KitSite site) {
    return site.tab().editor.area();
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
  }

  private static void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(condition)) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "Timed out waiting for "
                + what
                + ", with the keys on "
                + edt(KitWindowTest::focusOwner));
      Thread.sleep(20);
    }
  }

  private static void dispose(JFrame frame) throws Exception {
    SwingUtilities.invokeAndWait(frame::dispose);
  }
}
