package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The Undo link beside a status message and the Edit menu titled for the act, in each theme.
class UndoScreenshotTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.root", ".")).resolve("app/build/screenshots");
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theLinkAndTheMenu(Theme theme) throws Exception {
    var open = ExtensionUiFixture.open(temporary, theme);
    var view = open.view();
    try {
      var file = open.site().root().toRealPath().resolve("closed.ae");
      Files.writeString(file, "before\n");
      SwingUtilities.invokeAndWait(() -> {
        view.setSize(new Dimension(1440, 900));
        layout(view);
      });
      WorkspaceTestSupport.awaitLoaded(view);
      DesignEditUndoTest.apply(view, file, "before", "after");
      try (var focus = new DesignEditUndoTest.Focus()) {
        SwingUtilities.invokeAndWait(() -> {
          view.status("Area 2 added. " + Actions.designUndoHint());
          layout(view);
          var status = find(view, StatusBar.class);
          save(status, "undo-link", theme);

          focus.focus(find(view, JButton.class));
          var bar = MenuBars.build(view);
          JMenu edit = bar.getMenu(1);
          for (var listener : edit.getMenuListeners()) listener.menuSelected(new MenuEvent(edit));
          var popup = edit.getPopupMenu();
          popup.setSize(popup.getPreferredSize());
          layout(popup);
          save(popup, "undo-edit-menu", theme);
          var undo = edit.getItem(0);
          assertEquals("Undo Edit design", undo.getText());
          assertTrue(undo.isEnabled());
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void save(Component component, String name, Theme theme) {
    int w = Math.max(1, component.getWidth());
    int h = Math.max(1, component.getHeight());
    var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    component.printAll(graphics);
    graphics.dispose();
    try {
      Files.createDirectories(OUT);
      ImageIO.write(image, "png", OUT.resolve(name + "-" + theme.id() + ".png").toFile());
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static <T extends Component> T find(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component root) {
    root.invalidate();
    root.doLayout();
    if (root instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
