package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.HelpDialogs;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.setup.SetupTestHooks;
import org.assemblyengine.studio.workspace.site.TrustDialog;
import org.junit.jupiter.api.Test;

/// What every dialog has in common, checked on each of them in each theme: one of the two widths, a
/// height that fits its content, every button inside it at its preferred size and not on top of
/// another, a Close or Cancel that is always there, and a default button that exists.
///
/// Each dialog is also painted into `build/screenshots/dialog-<name>-<theme>.png`.
class DialogInvariantsTest {
  private static final ActionContext ACTIONS =
      new ActionContext() {
        public void run(String id) {}

        public String commandLine(String id) {
          return null;
        }

        public void status(String text) {}
      };

  private static Map<String, Supplier<DialogScaffold>> dialogs() {
    var dialogs = new LinkedHashMap<String, Supplier<DialogScaffold>>();
    dialogs.put("trust", () -> TrustDialog.createScaffold(Path.of("/sites/neotrains east")));
    dialogs.put(
        "load-extension",
        () ->
            ExtensionWorkspace.loadConfirmation(
                "Earthworks", "da40775adb27bde6a491fd9aefc35e6890cbbd10c70317a8d5d7354c88365e76"));
    dialogs.put("servers", () -> SetupTestHooks.serverConfigurationPanel(null));
    dialogs.put("about", () -> HelpDialogs.createAboutPanel());
    dialogs.put("shortcuts", () -> HelpDialogs.createShortcutsPanel(ACTIONS));
    dialogs.put("view-controls", () -> HelpDialogs.createViewControlsPanel(() -> {}));
    dialogs.put("engine-documentation", () -> HelpDialogs.createEngineDocumentationPanel());
    dialogs.put("settings", () -> SettingsDialog.createPanel(ACTIONS));
    return dialogs;
  }

  @Test
  void everyDialogHasTheSharedShapeInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        dialogs()
            .forEach((name, build) -> {
              var scaffold = build.get();
              var size = scaffold.getPreferredSize();
              assertTrue(
                  size.width == DialogScaffold.Width.COMPACT.pixels()
                      || size.width == DialogScaffold.Width.WIDE.pixels(),
                  name + " is " + size.width + " wide");
              scaffold.setSize(size);
              layout(scaffold);
              layout(scaffold);
              assertNotNull(scaffold.closeButton(), name);
              assertTrue(scaffold.closeButton().isVisible(), name + " has Close or Cancel");
              assertFalse(scaffold.headingText().isBlank(), name);
              var primary = scaffold.primaryButton();
              if (primary != null && primary.isVisible()) {
                assertTrue(scaffold.closeButton().getX() < primary.getX(), name);
                assertFalse(List.of("OK", "Yes", "No").contains(primary.getText()), name);
              }
              assertNotNull(scaffold.defaultButton(), name);
              var root = new JRootPane();
              root.setContentPane(scaffold);
              root.setDefaultButton(scaffold.defaultButton());
              var shown = new ArrayList<Rectangle>();
              for (var button : buttons(scaffold)) {
                if (!isVisible(button, scaffold)
                    || button.getParent() instanceof javax.swing.JScrollBar) continue;
                var at =
                    SwingUtilities.convertRectangle(
                        button.getParent(), button.getBounds(), scaffold);
                assertTrue(
                    new Rectangle(scaffold.getSize()).contains(at),
                    name + ": " + button.getText() + " is cut off at " + at);
                assertTrue(
                    button.getWidth() >= button.getPreferredSize().width,
                    name + ": " + button.getText() + " is narrower than it needs");
                for (var other : shown) {
                  assertFalse(other.intersects(at), name + ": " + button.getText() + " overlaps");
                }
                shown.add(at);
              }
              paint(scaffold, "dialog-" + name + "-" + theme.id());
            });
      });
    }
  }

  private static boolean isVisible(Component component, Component root) {
    for (var current = component;
        current != null && current != root.getParent();
        current = current.getParent()) {
      if (!current.isVisible()) return false;
    }
    return true;
  }

  private static List<JButton> buttons(Container root) {
    var found = new ArrayList<JButton>();
    for (var child : root.getComponents()) {
      if (child instanceof JButton button) found.add(button);
      if (child instanceof Container nested) found.addAll(buttons(nested));
    }
    return found;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void paint(DialogScaffold scaffold, String name) {
    try {
      var image =
          new BufferedImage(scaffold.getWidth(), scaffold.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      scaffold.printAll(graphics);
      graphics.dispose();
      var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }
}
