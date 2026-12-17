package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.WrapRow;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorPanelBannerLayoutTest {
  @TempDir Path temporaryDirectory;

  @Test
  void bannerFitsEditorTabAfterResizeAndFreshOpenWithoutCoveringEditor() throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site\n");
    var site = DemoSite.openLocal(temporaryDirectory);
    var panel = createPanel(site);
    try {
      openAndWait(panel);
      SwingUtilities.invokeAndWait(() -> {
        layoutPanel(panel, 760, 640);
        layoutPanel(panel, 340, 277);
        assertBannerAndEditorFit(panel);
      });
    } finally {
      dispose(panel);
    }

    // A new tab starts with no prior width to trigger revalidation, as after reopening a file.
    var reopened = createPanel(site);
    try {
      openAndWait(reopened);
      SwingUtilities.invokeAndWait(() -> {
        layoutPanel(reopened, 340, 277);
        assertBannerAndEditorFit(reopened);
      });
    } finally {
      dispose(reopened);
    }
  }

  @Test
  void diskConflictActionsWrapAtTheMinimumEditorWidth() throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site\n");
    var panel = createPanel(DemoSite.openLocal(temporaryDirectory));
    try {
      openAndWait(panel);
      SwingUtilities.invokeAndWait(() -> {
        var tab = panel.current();
        tab.buffer.showDiskChange("changed outside Studio");
        panel.refreshTab(tab);
        layoutPanel(panel, 760, 640);
        layoutPanel(panel, StudioTheme.px("dock-editor-min-width"), 277);
        var banner = find(tab, Banner.class);
        var actions = find(banner, WrapRow.class);
        assertEquals(3, actions.getComponentCount());
        for (var child : actions.getComponents()) {
          var button = (JButton) child;
          assertEquals(button.getPreferredSize(), button.getSize());
          assertWithin(banner, button);
        }
        assertTrue(actions.getComponent(2).getY() > actions.getComponent(0).getY());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void originalBorderLayoutHierarchyClipsBannerOnItsFirstNarrowPass() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var banner = sampleBanner();
      var legacyTab = new JPanel(new BorderLayout());
      var north = new JPanel();
      north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
      var crumb = new JPanel();
      crumb.setPreferredSize(new Dimension(10, 24));
      crumb.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
      var bannerSlot = new JPanel(new BorderLayout());
      bannerSlot.add(banner, BorderLayout.CENTER);
      north.add(crumb);
      north.add(bannerSlot);
      legacyTab.add(north, BorderLayout.NORTH);
      legacyTab.add(new JPanel(), BorderLayout.CENTER);

      legacyTab.setSize(760, 640);
      layoutRecursively(legacyTab);
      legacyTab.setSize(340, 640);
      legacyTab.doLayout();
      north.doLayout();
      bannerSlot.doLayout();
      var image = new BufferedImage(340, 640, BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      legacyTab.paint(graphics);
      graphics.dispose();

      assertTrue(
          bannerSlot.getHeight() < banner.preferredSizeForWidth(banner.getWidth()).height,
          "The original parent hierarchy should reproduce the narrow-width clip");
    });
  }

  private static EditorPanel createPanel(DemoSite site) throws Exception {
    var result = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      result.set(new EditorPanel(site, ignored -> {}, ignored -> sampleBanner()));
    });
    return result.get();
  }

  private static void openAndWait(EditorPanel panel) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (Path.of("site.ae").equals(panel.currentFile())) opened.countDown();
      });
      panel.open(Path.of("site.ae"));
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS), "editor tab did not open");
  }

  private static void layoutPanel(EditorPanel panel, int width, int height) {
    panel.setSize(width, height);
    for (int pass = 0; pass < 4; pass++) layoutRecursively(panel);
  }

  private static void assertBannerAndEditorFit(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    var tab = (Container) tabs.getSelectedComponent();
    var banner = find(tab, Banner.class);
    var slot = banner.getParent();
    var editor = tab.getComponent(2);
    var bannerBounds = SwingUtilities.convertRectangle(slot, banner.getBounds(), tab);
    var editorBounds = editor.getBounds();

    assertTrue(banner.getHeight() >= banner.preferredSizeForWidth(banner.getWidth()).height);
    assertTrue(tab.getMinimumSize().height <= tab.getHeight());
    assertTrue(editorBounds.y >= bannerBounds.y + bannerBounds.height);
    assertTrue(editorBounds.y + editorBounds.height <= tab.getHeight());
    var breadcrumb = find(tab.getComponent(0), JLabel.class);
    assertEquals(PaneContent.inset(), SwingUtilities.convertPoint(breadcrumb, 0, 0, tab).x);
    assertEquals(PaneContent.inset(), banner.getInsets().left);

    var title = find(banner, JLabel.class, "bannerHeadline");
    var detail = find(banner, JTextArea.class, "bannerDetail");
    assertWithin(banner, title);
    assertWithin(banner, detail);
    var paintedTab =
        new BufferedImage(tab.getWidth(), tab.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = paintedTab.createGraphics();
    tab.paint(graphics);
    graphics.dispose();
    assertLowerLinePainted(tab, banner, title, paintedTab);
    assertLowerLinePainted(tab, banner, detail, paintedTab);
    var textArea = find(editor, RSyntaxTextArea.class);
    assertTrue(textArea != null);
    var viewport = SwingUtilities.getAncestorOfClass(javax.swing.JViewport.class, textArea);
    assertTrue(viewport != null);
    assertTrue(
        viewport.getHeight() >= 90, "The editor viewport should remain usable at minimum height");
  }

  private static Banner sampleBanner() {
    return new Banner(
        Banner.Kind.INFO,
        "Language service unavailable.",
        "Local editing and saving are available while the service reconnects.",
        "Live diagnostics and completion need a language service. Retained command findings are available in Findings.",
        null);
  }

  private static void assertWithin(Container parent, Component child) {
    var location = SwingUtilities.convertPoint(child, 0, 0, parent);
    assertTrue(location.x + child.getWidth() <= parent.getWidth() - parent.getInsets().right);
    assertTrue(location.y + child.getHeight() <= parent.getHeight() - parent.getInsets().bottom);
  }

  private static void assertLowerLinePainted(
      Container tab, Banner banner, JComponent child, BufferedImage paintedTab) {
    var bounds = SwingUtilities.convertRectangle(child.getParent(), child.getBounds(), tab);
    int background = banner.getBackground().getRGB();
    for (int y = bounds.y + bounds.height / 2; y < bounds.y + bounds.height; y++) {
      for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
        if (paintedTab.getRGB(x, y) != background) return;
      }
    }
    throw new AssertionError("The wrapped text's lower line must be painted within its bounds");
  }

  private static void layoutRecursively(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layoutRecursively(container);
    }
  }

  private static void dispose(EditorPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(panel::dispose);
  }

  private static <T extends Component> T find(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var result = find(child, type);
        if (result != null) return result;
      }
    }
    return null;
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    if (type.isInstance(root) && name.equals(((JComponent) root).getName())) return type.cast(root);
    for (var child : root.getComponents()) {
      if (child instanceof Container container) {
        var result = find(container, type, name);
        if (result != null) return result;
      }
    }
    return null;
  }
}
