package org.assemblyengine.studio.actions;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Captures the Swing menu widgets; the system menu bar is rendered by macOS instead.
final class MenuBarsScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void studioMenus(Theme theme) throws Exception {
    var image = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var field = new JTextField("example");
      field.selectAll();
      var bar = MenuBars.build(new MenuContext(), () -> field);
      var view = bar.getMenu(2);
      var panel = new JPanel();
      panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
      int gap = StudioTheme.px("space-8");
      panel.setBorder(BorderFactory.createEmptyBorder(gap, gap, gap, gap));
      for (var menu :
          List.of(
              bar.getMenu(0),
              bar.getMenu(1),
              view,
              submenu(view, "Preview"),
              submenu(submenu(view, "Preview"), "Show"),
              submenu(view, "Theme"),
              bar.getMenu(3),
              bar.getMenu(7),
              bar.getMenu(bar.getMenuCount() - 1))) {
        var column = new JPanel(new BorderLayout());
        column.setAlignmentY(Component.TOP_ALIGNMENT);
        var title = new JLabel(menu.getText());
        var popup = menu.getPopupMenu();
        popup.setSize(popup.getPreferredSize());
        layout(popup);
        var preview =
            new JPanel() {
              @Override
              protected void paintComponent(java.awt.Graphics graphics) {
                super.paintComponent(graphics);
                popup.printAll(graphics);
              }
            };
        preview.setPreferredSize(popup.getSize());
        column.add(title, BorderLayout.PAGE_START);
        column.add(preview, BorderLayout.CENTER);
        column.setMaximumSize(column.getPreferredSize());
        if (panel.getComponentCount() > 0) {
          panel.add(Box.createHorizontalStrut(gap));
        }
        panel.add(column);
      }
      panel.setSize(panel.getPreferredSize());
      layout(panel);
      image[0] = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image[0].createGraphics();
      try {
        panel.printAll(graphics);
      } finally {
        graphics.dispose();
      }
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image[0], "png", output.resolve("studio-menus-" + theme.id() + ".png").toFile());
  }

  private static JMenu submenu(JMenu menu, String title) {
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenu child && child.getText().equals(title)) return child;
    }
    throw new AssertionError("Missing submenu: " + title);
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static final class MenuContext implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public boolean hasOpenTab() {
      return true;
    }

    @Override
    public boolean isActionSelected(String id) {
      return id.equals("scene.mode-plan")
          || id.equals("scene.toggle-plan")
          || id.equals("scene.toggle-design");
    }
  }
}
