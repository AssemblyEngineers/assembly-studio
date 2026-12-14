package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteTreeScreenshotTest {
  @Test
  void authoringRowsAndMenuInEveryTheme(@TempDir Path directory) throws Exception {
    var site = SiteTreeTest.authoringSite(directory);
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pane =
            SiteTreeTest.authoringTree(
                site,
                new SiteTree.FileActions(
                    file -> {}, file -> {}, element -> {}, element -> {}, Runnable::run, null),
                action -> {});
        pane.setDirtyFiles(List.of(Path.of("walkways.ae")));
        var tree = SiteTreeTest.tree(pane);
        pane.selectElement("ramp", Path.of("walkways.ae"));
        pane.setSize(StudioTheme.px("dock-navigation-width"), 364);
        layout(pane);
        var hover = SiteTreeTest.path(tree, "element:path_turn");
        var hoverBounds = tree.getPathBounds(hover);
        tree.dispatchEvent(
            new MouseEvent(
                tree,
                MouseEvent.MOUSE_MOVED,
                0,
                0,
                0,
                hoverBounds.y + hoverBounds.height / 2,
                0,
                false));
        var image = paint(pane);
        assertRowEdges(pane, image, tree, tree.getSelectionPath(), "surface-selected");
        assertEquals(1, tree.getSelectionCount());
        int hoverColor = rowEdge(pane, image, tree, hover);
        int selectedColor = StudioTheme.color("surface-selected").getRGB();
        int base = StudioTheme.color("surface-panel").getRGB();
        assertNotEquals(base, hoverColor);
        assertTrue(colorDistance(base, hoverColor) < colorDistance(base, selectedColor));
        assertEquals(base, rowEdge(pane, image, tree, SiteTreeTest.path(tree, "element:landing")));
        save(image, output.resolve("site-tree-" + theme.id() + ".png"));

        var file = SiteTreeTest.path(tree, "file:walkways.ae");
        tree.setSelectionPath(file);
        tree.putClientProperty(
            FlatClientProperties.COMPONENT_FOCUS_OWNER, (Predicate<JComponent>) ignored -> true);
        assertRowEdges(pane, paint(pane), tree, file, "surface-selected-focus");
        var menu = pane.menuFor(file);
        ((JMenuItem) menu.getComponent(1)).getModel().setArmed(true);
        menu.setSize(menu.getPreferredSize());
        layout(menu);
        var row = tree.getPathBounds(file);
        var anchor = SwingUtilities.convertPoint(tree, row.x, row.y + row.height, pane);
        int menuX = pane.getWidth() - StudioTheme.px("space-24");
        var withMenu =
            new BufferedImage(
                menuX + menu.getWidth() + StudioTheme.px("space-8"),
                pane.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        var graphics = withMenu.createGraphics();
        try {
          graphics.setColor(StudioTheme.color("surface-editor"));
          graphics.fillRect(0, 0, withMenu.getWidth(), withMenu.getHeight());
          pane.printAll(graphics);
          graphics.translate(menuX, anchor.y);
          menu.printAll(graphics);
        } finally {
          graphics.dispose();
        }
        save(withMenu, output.resolve("site-tree-menu-" + theme.id() + ".png"));
      });
    }
  }

  private static void assertRowEdges(
      Container pane,
      BufferedImage image,
      javax.swing.JTree tree,
      javax.swing.tree.TreePath path,
      String token) {
    var bounds = tree.getPathBounds(path);
    var start = SwingUtilities.convertPoint(tree, 0, bounds.y + bounds.height / 2, pane);
    int color = StudioTheme.color(token).getRGB();
    assertEquals(color, image.getRGB(start.x, start.y), "Left edge of " + path);
    assertEquals(
        color, image.getRGB(start.x + tree.getWidth() - 1, start.y), "Right edge of " + path);
  }

  private static int rowEdge(
      Container pane, BufferedImage image, javax.swing.JTree tree, javax.swing.tree.TreePath path) {
    var bounds = tree.getPathBounds(path);
    var point = SwingUtilities.convertPoint(tree, 0, bounds.y + bounds.height / 2, pane);
    int color = image.getRGB(point.x, point.y);
    assertEquals(color, image.getRGB(point.x + tree.getWidth() - 1, point.y));
    return color;
  }

  private static int colorDistance(int a, int b) {
    return Math.abs((a & 0xff) - (b & 0xff))
        + Math.abs(((a >> 8) & 0xff) - ((b >> 8) & 0xff))
        + Math.abs(((a >> 16) & 0xff) - ((b >> 16) & 0xff));
  }

  private static BufferedImage paint(Container component) {
    var image =
        new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      component.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void save(BufferedImage image, Path file) {
    try {
      ImageIO.write(image, "png", file.toFile());
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static void layout(Container root) {
    root.doLayout();
    for (Component child : root.getComponents())
      if (child instanceof Container nested) layout(nested);
  }
}
