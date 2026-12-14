package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitListSize;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanBrowserScreenshotTest {
  @TempDir Path temporary;

  @Test
  void standalonePlanInEveryThemeAndSize() throws Exception {
    Path selected = OneBoxPlanFixture.copyDirectoryTo(temporary);
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var browser =
          onEdt(() -> {
            StudioTheme.install(theme);
            return new PlanBrowser(PlanBrowser.directoryBackend(selected), () -> {});
          });
      try {
        var list = onEdt(() -> list(browser));
        awaitListSize(onEdt(list::getModel), 1);
        awaitText(
            onEdt(() -> details(browser)),
            text -> text.contains("Saved plan"),
            () -> list.setSelectedIndex(0),
            "details of the standalone plan");
        var image = onEdt(() -> paintStandalonePlan(browser, selected));
        ImageIO.write(
            image,
            "png",
            output
                .resolve("standalone-plan-" + theme.id() + "-" + image.getWidth() + ".png")
                .toFile());
      } finally {
        SwingUtilities.invokeAndWait(browser::close);
      }
    }
  }

  private static BufferedImage paintStandalonePlan(PlanBrowser browser, Path selected) {
    var size = browser.getPreferredSize();
    assertEquals(DialogScaffold.Width.WIDE.pixels(), size.width);
    browser.setSize(size);
    layout(browser);
    var details = details(browser);
    var text = details.getText();
    assertTrue(text.contains(selected.toAbsolutePath().normalize().toString()), text);
    assertTrue(text.contains("Saved plan " + selected.getFileName()), text);
    var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, details);
    assertTrue(scroll.getViewport().getWidth() >= 100);
    assertTrue(scroll.getViewport().getHeight() >= 100);
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      browser.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static JList<?> list(ArtifactBrowser panel) {
    return WorkspaceTestSupport.component(panel, JList.class);
  }

  private static JTextArea details(Container root) {
    return ArtifactBrowserTest.named(root, JTextArea.class, "planBrowserDetails");
  }
}
