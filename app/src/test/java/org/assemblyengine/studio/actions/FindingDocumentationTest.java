package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class FindingDocumentationTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void findingHelpExplainsVersionDifferencesAndOffersEngineSources() throws Exception {
    var panelRef = new java.util.concurrent.atomic.AtomicReference<JPanel>();
    SwingUtilities.invokeAndWait(() -> panelRef.set(HelpDialogs.createFindingDocumentationPanel()));
    var panel = panelRef.get();
    var descriptions = findAll(panel, JTextArea.class);
    var text = descriptions.stream().map(JTextArea::getText).reduce("", (a, b) -> a + " " + b);
    assertTrue(text.contains("suggested fix"));
    assertTrue(text.contains("open the finding to go to that location"));
    assertTrue(text.contains("Your engine may use different finding codes or messages"));
    assertEquals(2, FindingDocumentation.sources().size());
    var paths =
        FindingDocumentation.sources().stream().map(source -> source.uri().getPath()).toList();
    assertEquals(
        List.of(
            "/AssemblyEngineers/assembly-engine/blob/main/contracts/findings.json",
            "/AssemblyEngineers/assembly-engine/blob/main/contracts/schemas/findings.schema.json"),
        paths);
    for (var source : FindingDocumentation.sources()) {
      assertTrue(
          source
              .uri()
              .toString()
              .startsWith("https://github.com/AssemblyEngineers/assembly-engine/"));
    }
    assertEquals(
        2,
        findAll(panel, JButton.class).stream()
            .filter(button -> button.getText().equals("Copy link"))
            .count());
    assertEquals(
        2,
        findAll(panel, JButton.class).stream()
            .filter(button -> "findingDocumentationOpenLink".equals(button.getName()))
            .count());
  }

  @Test
  void copyLinkFallsBackToSelectableExactUrlWhenClipboardIsUnavailable() throws Exception {
    var panelRef = new java.util.concurrent.atomic.AtomicReference<JPanel>();
    SwingUtilities.invokeAndWait(() -> panelRef.set(HelpDialogs.createFindingDocumentationPanel()));
    var panel = panelRef.get();
    var copies =
        findAll(panel, JButton.class).stream()
            .filter(button -> button.getText().equals("Copy link"))
            .toList();
    var urls =
        findAll(panel, JTextArea.class).stream()
            .filter(area -> "findingDocumentationLink".equals(area.getName()))
            .toList();
    var status =
        findAll(panel, JLabel.class).stream()
            .filter(label -> "findingDocumentationStatus".equals(label.getName()))
            .findFirst()
            .orElseThrow();

    assertEquals(FindingDocumentation.sources().size(), copies.size());
    assertEquals(FindingDocumentation.sources().size(), urls.size());
    for (int index = 0; index < copies.size(); index++) {
      if (index == 0) assertFalse(urls.getFirst().isVisible());
      var expectedUrl = FindingDocumentation.sources().get(index).uri().toString();
      var copy = copies.get(index);
      var url = urls.get(index);
      SwingUtilities.invokeAndWait(() -> {
        copy.doClick();
        assertTrue(url.isVisible());
        assertEquals(expectedUrl, url.getText());
        assertEquals(expectedUrl, url.getSelectedText());
        assertTrue(url.isFocusable());
        assertFalse(url.isEditable());
      });
    }
  }

  @Test
  void defaultBrowserActionRejectsHeadlessEnvironment() {
    assertTrue(GraphicsEnvironment.isHeadless());
    assertThrows(
        UnsupportedOperationException.class,
        () -> DocumentationPanel.openInBrowser(FindingDocumentation.sources().getFirst().uri()));
  }

  @Test
  void browserFailureLeavesCopyableUrlAndRestoresTheOpenAction() throws Exception {
    var browserStarted = new CountDownLatch(1);
    var finishBrowser = new CountDownLatch(1);
    var panelRef = new java.util.concurrent.atomic.AtomicReference<JPanel>();
    var pendingState = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() ->
        panelRef.set(
            HelpDialogs.createFindingDocumentationPanel(uri -> {
              browserStarted.countDown();
              finishBrowser.await();
              throw new UnsupportedOperationException("no browser");
            })));
    var panel = panelRef.get();
    var open =
        findAll(panel, JButton.class).stream()
            .filter(button -> "findingDocumentationOpenLink".equals(button.getName()))
            .findFirst()
            .orElseThrow();
    var status =
        findAll(panel, JLabel.class).stream()
            .filter(label -> "findingDocumentationStatus".equals(label.getName()))
            .findFirst()
            .orElseThrow();
    SwingUtilities.invokeAndWait(() -> {
      open.doClick();
      pendingState.set(!open.isEnabled() && status.getText().contains("Opening"));
    });
    assertTrue(browserStarted.await(2, TimeUnit.SECONDS));
    assertTrue(pendingState.get(), "the initiating action stays disabled while opening");
    finishBrowser.countDown();
    awaitStatus(status, "Studio couldn’t open the browser");
    assertTrue(open.isEnabled());
  }

  @Test
  void findingHelpRendersInAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var imageRef = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel = HelpDialogs.createFindingDocumentationPanel();
        panel.setSize(panel.getPreferredSize());
        layoutRecursively(panel);
        var image =
            new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        imageRef.set(image);
      });
      var file = output.resolve("finding-help-" + theme.name().toLowerCase() + ".png");
      ImageIO.write(imageRef.get(), "png", file.toFile());
      assertTrue(Files.size(file) > 0);
    }
  }

  private static void awaitStatus(JLabel status, String expectedPart) throws Exception {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (System.nanoTime() < deadline) {
      var current = new java.util.concurrent.atomic.AtomicReference<String>();
      SwingUtilities.invokeAndWait(() -> current.set(status.getText()));
      if (current.get().contains(expectedPart)) return;
      Thread.sleep(10);
    }
    throw new AssertionError("status did not contain: " + expectedPart);
  }

  private static <T extends Component> java.util.List<T> findAll(Container root, Class<T> type) {
    var matches = new java.util.ArrayList<T>();
    if (type.isInstance(root)) matches.add(type.cast(root));
    for (var child : root.getComponents()) {
      if (child instanceof Container container) matches.addAll(findAll(container, type));
    }
    return matches;
  }

  private static void layoutRecursively(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layoutRecursively(nested);
    }
  }
}
