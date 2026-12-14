package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanBrowserScreenshotTest {
  @TempDir Path temporary;

  @Test
  void standalonePlanInEveryThemeAndSize() throws Exception {
    Path source =
        Path.of(getClass().getResource("/contracts/plan-directory/one-box/.ae/plans").toURI());
    Path original;
    try (var children = Files.newDirectoryStream(source)) {
      original = children.iterator().next();
    }
    Path selected = temporary.resolve(original.getFileName());
    try (var paths = Files.walk(original)) {
      for (Path path : paths.toList()) {
        Path target = selected.resolve(original.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var browser = new AtomicReference<PlanBrowser>();
      var discovered = new CountDownLatch(1);
      var inspected = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel = new PlanBrowser(PlanBrowser.directoryBackend(selected), () -> {});
        browser.set(panel);
        list(panel)
            .getModel()
            .addListDataListener(
                new ListDataListener() {
                  public void intervalAdded(ListDataEvent event) {
                    discovered.countDown();
                  }

                  public void intervalRemoved(ListDataEvent event) {}

                  public void contentsChanged(ListDataEvent event) {}
                });
        details(panel)
            .getDocument()
            .addDocumentListener(
                new DocumentListener() {
                  private void check() {
                    if (details(panel).getText().contains("Saved plan")) inspected.countDown();
                  }

                  public void insertUpdate(DocumentEvent event) {
                    check();
                  }

                  public void removeUpdate(DocumentEvent event) {
                    check();
                  }

                  public void changedUpdate(DocumentEvent event) {
                    check();
                  }
                });
      });
      try {
        assertTrue(discovered.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> list(browser.get()).setSelectedIndex(0));
        assertTrue(inspected.await(5, TimeUnit.SECONDS));
        // Swing sizes are read on the event thread, where the browser's own updates run.
        var preferred = new java.awt.Dimension[1];
        SwingUtilities.invokeAndWait(() -> preferred[0] = browser.get().getPreferredSize());
        for (var size : List.of(preferred[0])) {
          assertTrue(size.width == org.assemblyengine.studio.ui.DialogScaffold.Width.WIDE.pixels());
          var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
          SwingUtilities.invokeAndWait(() -> {
            var panel = browser.get();
            panel.setSize(size);
            layout(panel);
            var text = details(panel).getText();
            assertTrue(text.contains(selected.toAbsolutePath().normalize().toString()));
            assertTrue(text.contains("Saved plan " + selected.getFileName()));
            var scroll =
                (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, details(panel));
            assertTrue(scroll.getViewport().getWidth() >= 100);
            assertTrue(scroll.getViewport().getHeight() >= 100);
            var graphics = image.createGraphics();
            panel.printAll(graphics);
            graphics.dispose();
          });
          ImageIO.write(
              image,
              "png",
              output.resolve("standalone-plan-" + theme.id() + "-" + size.width + ".png").toFile());
        }
      } finally {
        SwingUtilities.invokeAndWait(() -> browser.get().close());
      }
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  @SuppressWarnings("unchecked")
  private static JList<String> list(ArtifactBrowser panel) {
    return (JList<String>)
        org.assemblyengine.studio.WorkspaceTestSupport.component(panel, JList.class);
  }

  private static JTextArea details(Container root) {
    return ArtifactBrowserTest.named(root, JTextArea.class, "planBrowserDetails");
  }
}
