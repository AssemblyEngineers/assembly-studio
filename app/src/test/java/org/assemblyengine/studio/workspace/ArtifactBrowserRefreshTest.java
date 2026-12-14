package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ArtifactBrowserTest.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ArtifactBrowserRefreshTest {
  @Test
  void refreshAndRemovedSelectionClearPublishedObservation() throws Exception {
    var scans = new AtomicInteger();
    var published = new AtomicReference<String>();
    var browser = new AtomicReference<ArtifactBrowser>();
    SwingUtilities.invokeAndWait(() ->
        browser.set(
            new ArtifactBrowser(
                "Plan",
                new ArtifactBrowser.Backend() {
                  public ArtifactBrowser.Listing discover() {
                    return scans.incrementAndGet() == 1
                        ? new ArtifactBrowser.Listing(List.of("old"), "Ready")
                        : new ArtifactBrowser.Listing(List.of(), "Removed");
                  }

                  public String inspect(String id) {
                    return "Evidence " + id;
                  }
                },
                () -> {},
                new ArtifactBrowser.SelectionListener() {
                  public void clear() {
                    published.set(null);
                  }

                  public void inspected(String id, Object payload) {
                    published.set(id);
                  }
                })));
    try {
      awaitDetails(browser.get(), text -> text.equals("Ready"), () -> {});
      assertNull(published.get());
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence old"),
          () -> ids(browser.get()).setSelectedValue("old", true));
      SwingUtilities.invokeAndWait(() -> assertEquals("old", published.get()));
      awaitDetails(
          browser.get(),
          text -> text.equals("Removed"),
          () -> {
            refresh(browser.get()).doClick();
            assertNull(published.get());
          });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(published.get());
        assertNull(ids(browser.get()).getSelectedValue());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  @Test
  void refreshInspectionFailureRetainsOnlyNonblankEvidence() throws Exception {
    var inspections = new AtomicInteger();
    var browser = new AtomicReference<ArtifactBrowser>();
    SwingUtilities.invokeAndWait(() ->
        browser.set(
            new ArtifactBrowser(
                "Plan",
                new ArtifactBrowser.Backend() {
                  public ArtifactBrowser.Listing discover() {
                    return new ArtifactBrowser.Listing(List.of("alpha"), "Ready");
                  }

                  public String inspect(String id) {
                    return switch (inspections.incrementAndGet()) {
                      case 1 -> " ";
                      case 2, 4 -> throw new IllegalStateException("Inspection unavailable");
                      default -> "Evidence alpha";
                    };
                  }
                },
                () -> {})));
    try {
      awaitDetails(browser.get(), text -> text.equals("Ready"), () -> {});
      awaitDetails(
          browser.get(),
          text -> text.equals(" "),
          () -> ids(browser.get()).setSelectedValue("alpha", true));
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read plan "),
          () -> refresh(browser.get()).doClick());
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(details(browser.get()).getText().contains("Previous result"));
        assertEquals("Retry", refresh(browser.get()).getText());
      });
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence alpha"),
          () -> refresh(browser.get()).doClick());
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read plan "),
          () -> refresh(browser.get()).doClick());
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(details(browser.get()).getText().contains("Previous result may be out of date"));
        assertTrue(details(browser.get()).getText().contains("Evidence alpha"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  @Test
  void failedRefreshDoesNotCarryObservationAcrossSelection() throws Exception {
    var scans = new AtomicInteger();
    var browser = new AtomicReference<ArtifactBrowser>();
    SwingUtilities.invokeAndWait(() ->
        browser.set(
            new ArtifactBrowser(
                "Plan",
                new ArtifactBrowser.Backend() {
                  public ArtifactBrowser.Listing discover() {
                    return scans.incrementAndGet() == 1
                        ? new ArtifactBrowser.Listing(List.of("alpha", "beta"), "Ready")
                        : new ArtifactBrowser.Listing(List.of(), "Unavailable", false);
                  }

                  public String inspect(String id) {
                    return "Evidence " + id;
                  }
                },
                () -> {})));
    try {
      awaitDetails(browser.get(), text -> text.equals("Ready"), () -> {});
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence alpha"),
          () -> ids(browser.get()).setSelectedValue("alpha", true));
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read the plan folder."),
          () -> refresh(browser.get()).doClick());
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence beta"),
          () -> ids(browser.get()).setSelectedValue("beta", true));
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read the plan folder."),
          () -> refresh(browser.get()).doClick());
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read the plan folder."),
          () -> refresh(browser.get()).doClick());
      SwingUtilities.invokeAndWait(() -> {
        String text = details(browser.get()).getText();
        assertTrue(text.contains("Evidence beta"));
        assertFalse(text.contains("Evidence alpha"));
        assertEquals(text.indexOf("Previous result"), text.lastIndexOf("Previous result"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  @Test
  void typedDiscoveryFailuresRetainSelectionAndAvailableEmptyClearsIt() throws Exception {
    {
      var scans = new AtomicInteger();
      var browser = new AtomicReference<ArtifactBrowser>();
      String id = "p-0000000000000001";
      SwingUtilities.invokeAndWait(() -> {
        browser.set(
            new PlanBrowser(
                new PlanBrowser.Backend() {
                  public PlanInspection.Discovery discover() {
                    int scan = scans.incrementAndGet();
                    return new PlanInspection.Discovery(
                        scan == 2
                            ? PlanInspection.DiscoveryStatus.TOO_LARGE
                            : scan == 3
                                ? PlanInspection.DiscoveryStatus.ABSENT
                                : PlanInspection.DiscoveryStatus.AVAILABLE,
                        scan == 2 ? "Entry limit" : "Available",
                        scan == 1 ? List.of(id) : List.of());
                  }

                  public PlanInspection.Result inspect(String selected) {
                    return new PlanInspection.Result(
                        PlanInspection.Status.REFUSED, "Evidence", null);
                  }
                }));
      });
      try {
        awaitDetails(browser.get(), text -> text.startsWith("Select a"), () -> {});
        awaitDetails(
            browser.get(),
            text -> text.startsWith("Studio couldn't read plan "),
            () -> ids(browser.get()).setSelectedValue(id, true));
        awaitDetails(
            browser.get(),
            text -> text.contains("may be out of date"),
            () -> refresh(browser.get()).doClick());
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(List.of(id), values(ids(browser.get())));
          assertEquals(id, ids(browser.get()).getSelectedValue());
          assertFalse(details(browser.get()).getText().contains("Evidence"));
          var raw = named(browser.get(), JTextArea.class, "planBrowserRawDetailsOutput");
          assertEquals("Entry limit", raw.getText());
        });
        awaitDetails(
            browser.get(),
            text -> text.startsWith("Saved plans"),
            () -> refresh(browser.get()).doClick());
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(values(ids(browser.get())).isEmpty());
          assertNull(ids(browser.get()).getSelectedValue());
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> browser.get().close());
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void refreshRetainsContextReinspectsSelectionAndRecoversFromFailure(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var scans = new AtomicInteger();
    var inspections = new AtomicInteger();
    var refreshStarted = new CountDownLatch(1);
    var releaseRefresh = new CountDownLatch(1);
    var browser = new AtomicReference<ArtifactBrowser>();
    SwingUtilities.invokeAndWait(() ->
        browser.set(
            new ArtifactBrowser(
                "Plan",
                new ArtifactBrowser.Backend() {
                  public ArtifactBrowser.Listing discover() {
                    return switch (scans.incrementAndGet()) {
                      case 1 ->
                          new ArtifactBrowser.Listing(List.of("alpha", "beta"), "Initial IDs");
                      case 2 -> {
                        refreshStarted.countDown();
                        try {
                          if (!releaseRefresh.await(5, TimeUnit.SECONDS))
                            throw new AssertionError("Refresh not released");
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                          throw new AssertionError(e);
                        }
                        yield new ArtifactBrowser.Listing(
                            List.of("beta", "gamma"), "Refreshed IDs");
                      }
                      case 3 ->
                          throw new UncheckedIOException(
                              new java.io.IOException("Folder unavailable"));
                      case 4 -> new ArtifactBrowser.Listing(List.of("beta", "gamma"), "Recovered");
                      default ->
                          new ArtifactBrowser.Listing(
                              List.of("gamma"), "Selected plan was removed");
                    };
                  }

                  public String inspect(String id) {
                    return "Evidence " + id + " read " + inspections.incrementAndGet();
                  }
                },
                () -> {})));
    try {
      awaitDetails(browser.get(), text -> text.equals("Initial IDs"), () -> {});
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence beta read 1"),
          () -> ids(browser.get()).setSelectedValue("beta", true));
      SwingUtilities.invokeAndWait(() -> refresh(browser.get()).doClick());
      assertTrue(refreshStarted.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("alpha", "beta"), values(ids(browser.get())));
        assertEquals("beta", ids(browser.get()).getSelectedValue());
        assertTrue(details(browser.get()).getText().startsWith("Loading"));
        assertEquals("Cancel", refresh(browser.get()).getText());
        assertTrue(refresh(browser.get()).isFocusable());
        assertTrue(details(browser.get()).getText().contains("Evidence beta read 1"));
        assertTrue(details(browser.get()).getText().contains("may be out of date"));
      });
      capture(browser.get(), theme, "progress");
      awaitDetails(
          browser.get(), text -> text.equals("Evidence beta read 2"), releaseRefresh::countDown);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("beta", "gamma"), values(ids(browser.get())));
        assertEquals("beta", ids(browser.get()).getSelectedValue());
      });
      awaitDetails(
          browser.get(),
          text -> text.startsWith("Studio couldn't read the plan folder."),
          () -> refresh(browser.get()).doClick());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("beta", "gamma"), values(ids(browser.get())));
        assertEquals("beta", ids(browser.get()).getSelectedValue());
        assertTrue(details(browser.get()).getText().contains("may be out of date"));
        assertTrue(details(browser.get()).getText().contains("Evidence beta read 2"));
        assertEquals("Retry", refresh(browser.get()).getText());
        assertFalse(details(browser.get()).getText().contains("Folder unavailable"));
      });
      capture(browser.get(), theme, "refresh-failure");
      SwingUtilities.invokeAndWait(() -> {
        var toggle = named(browser.get(), javax.swing.JToggleButton.class, "planBrowserRawDetails");
        toggle.doClick();
        var copy = named(browser.get(), JButton.class, "planBrowserRawDetailsCopy");
        assertEquals("edit.copy", copy.getActionCommand());
        assertTrue(copy.isFocusable());
        copy.doClick();
        var raw = named(browser.get(), JTextArea.class, "planBrowserRawDetailsOutput");
        assertEquals(
            "java.io.UncheckedIOException: java.io.IOException: Folder unavailable",
            raw.getSelectedText());
      });
      capture(browser.get(), theme, "refresh-details");
      awaitDetails(
          browser.get(),
          text -> text.equals("Evidence beta read 3"),
          () -> refresh(browser.get()).doClick());
      awaitDetails(
          browser.get(),
          text -> text.equals("Selected plan was removed"),
          () -> refresh(browser.get()).doClick());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("gamma"), values(ids(browser.get())));
        assertNull(ids(browser.get()).getSelectedValue());
        assertFalse(details(browser.get()).getText().contains("Evidence beta"));
        assertEquals(3, inspections.get());
      });
    } finally {
      releaseRefresh.countDown();
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  static void capture(ArtifactBrowser browser, Theme theme, String state) throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    var image = new AtomicReference<BufferedImage>();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          org.assemblyengine.studio.ui.DialogScaffold.Width.WIDE.pixels(),
          browser.getPreferredSize().width);
      var size = browser.getPreferredSize();
      browser.setSize(size);
      layout(browser);
      assertTrue(details(browser).getParent().getWidth() >= 100);
      assertTrue(details(browser).getParent().getHeight() > 0);
      assertTrue(refresh(browser).isShowing() || refresh(browser).getWidth() > 0);
      image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
      var graphics = image.get().createGraphics();
      browser.printAll(graphics);
      graphics.dispose();
    });
    ImageIO.write(
        image.get(),
        "png",
        output.resolve("artifact-" + state + "-" + theme.id() + ".png").toFile());
  }

  private static void layout(Container container) {
    container.doLayout();
    for (Component child : container.getComponents()) {
      if (child instanceof Container nested) layout(nested);
    }
  }

  private static void awaitDetails(
      ArtifactBrowser browser, Predicate<String> expected, Runnable action) throws Exception {
    var ready = new CountDownLatch(1);
    DocumentListener listener =
        new DocumentListener() {
          private void check() {
            if (expected.test(details(browser).getText())) ready.countDown();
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
        };
    SwingUtilities.invokeAndWait(() -> {
      details(browser).getDocument().addDocumentListener(listener);
      action.run();
      if (expected.test(details(browser).getText())) ready.countDown();
    });
    try {
      assertTrue(ready.await(5, TimeUnit.SECONDS), "Expected details were not published");
    } finally {
      SwingUtilities.invokeAndWait(
          () -> details(browser).getDocument().removeDocumentListener(listener));
    }
  }

  private static List<String> values(JList<?> list) {
    return java.util.stream.IntStream.range(0, list.getModel().getSize())
        .mapToObj(index -> list.getModel().getElementAt(index).toString())
        .toList();
  }

  private static JList<?> ids(Container root) {
    return find(root, JList.class);
  }

  private static JTextArea details(Container root) {
    return named(root, JTextArea.class, "planBrowserDetails");
  }

  private static JButton refresh(Container root) {
    return named(root, JButton.class, "planBrowserRead");
  }

  private static <T> T find(Container root, Class<T> type) {
    for (Component component : root.getComponents()) {
      if (type.isInstance(component)) return type.cast(component);
      if (component instanceof Container container) {
        T found = find(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
