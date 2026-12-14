package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.artifacts.PlanComparison;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class PlanComparisonBrowserTest {
  @org.junit.jupiter.api.BeforeAll
  static void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static final String A = "p-0000000000000001";
  private static final String B = "p-0000000000000002";

  @Test
  void initialMissingPlansDirectoryShowsAbsenceWithoutStaleObservation() throws Exception {
    var ref = new AtomicReference<PlanComparisonBrowser>();
    var count = new java.util.concurrent.atomic.AtomicInteger();
    var dispatched = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanComparisonBrowser(
              new PlanComparisonBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  return count.get() == 0
                      ? new PlanInspection.Discovery(
                          PlanInspection.DiscoveryStatus.ABSENT,
                          "Plans directory is absent",
                          List.of())
                      : new PlanInspection.Discovery(
                          PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(A));
                }

                public PlanInspection.Result inspect(String id) {
                  throw new AssertionError();
                }
              });
      ref.set(panel);
      panel.attachActions(
          new org.assemblyengine.studio.actions.ActionContext() {
            public void run(String id) {
              dispatched.set(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
    });
    try {
      await(() -> details(ref.get()).getText().startsWith("No saved plans"));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Refresh", readButton(ref.get()).getText());
        assertFalse(combo(ref.get(), "planComparisonA").isEnabled());
        assertNull(find(ref.get(), "planComparisonRawDetails"));
        var create = (JButton) find(ref.get(), "planComparisonNext");
        assertEquals("Create plan…", create.getText());
        assertTrue(create.isVisible() && create.isFocusable());
        create.doClick();
        assertEquals("plan.again", dispatched.get());
      });
      screenshots(ref.get(), "empty");
      count.set(1);
      refresh(ref.get());
      await(() -> details(ref.get()).getText().startsWith("Save one more plan"));
      screenshots(ref.get(), "one-plan");
    } finally {
      SwingUtilities.invokeAndWait(() -> ref.get().close());
    }
  }

  @Test
  void bothReviewsFollowSwapAndAChangedPairCannotDispatch() throws Exception {
    var current = new AtomicReference<PlanComparisonBrowser>();
    var calls = new java.util.ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanComparisonBrowser(
              new PlanComparisonBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(A, B));
                }

                public PlanInspection.Result inspect(String id) {
                  return new PlanInspection.Result(
                      PlanInspection.Status.UNVERIFIED,
                      "Saved plan details read",
                      new PlanInspection.Manifest(
                          id,
                          false,
                          1,
                          new PlanInspection.Provenance("a", "b", "c"),
                          List.of("iso")));
                }
              });
      current.set(panel);
      panel.seed(A, B);
      panel.attachActions(
          new org.assemblyengine.studio.actions.ActionContext() {
            public void run(String id) {
              panel.invoke(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
      panel.route((action, target) -> calls.add(action + " " + target), target -> null);
    });
    var panel = current.get();
    try {
      await(() -> panel.unavailable(PlanComparisonBrowser.RENDER) == null);
      SwingUtilities.invokeAndWait(() -> {
        panel.invoke(PlanComparisonBrowser.RENDER);
        panel.invoke(PlanComparisonBrowser.APPLY);
        panel.invoke(PlanComparisonBrowser.SWAP);
        panel.invoke(PlanComparisonBrowser.APPLY);
        assertEquals(B, combo(panel, "planComparisonA").getSelectedItem());
        assertEquals(A, combo(panel, "planComparisonB").getSelectedItem());
        assertEquals(List.of("plan.render " + B, "server.apply " + B), calls);
      });
      await(() -> panel.unavailable(PlanComparisonBrowser.APPLY) == null);
      SwingUtilities.invokeAndWait(() -> {
        panel.invoke(PlanComparisonBrowser.RENDER);
        panel.invoke(PlanComparisonBrowser.APPLY);
        combo(panel, "planComparisonA").setSelectedItem(A);
        panel.invoke(PlanComparisonBrowser.RENDER);
        panel.invoke(PlanComparisonBrowser.APPLY);
        assertEquals(
            List.of(
                "plan.render " + B, "server.apply " + B, "plan.render " + A, "server.apply " + A),
            calls);
        assertTrue(details(panel).getText().contains("two different plans"));
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void comparisonAndUnavailableScreenshots() throws Exception {
    var ready = new CountDownLatch(1);
    var shown = new CountDownLatch(1);
    var refused = new CountDownLatch(1);
    var missing = new AtomicBoolean();
    var ref = new AtomicReference<PlanComparisonBrowser>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanComparisonBrowser(
              new PlanComparisonBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(A, B));
                }

                public PlanInspection.Result inspect(String id) {
                  if (id.equals(B) && missing.get())
                    return new PlanInspection.Result(
                        PlanInspection.Status.ABSENT, "Manifest absent", null);
                  return new PlanInspection.Result(
                      PlanInspection.Status.UNVERIFIED,
                      "Saved plan details read",
                      new PlanInspection.Manifest(
                          id,
                          false,
                          id.equals(B) ? 3 : 2,
                          new PlanInspection.Provenance(
                              "sha256:" + "1".repeat(64),
                              "sha256:" + "2".repeat(64),
                              "sha256:" + "3".repeat(64)),
                          java.util.List.of("iso", "top")));
                }
              });
      ref.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                String text = details(panel).getText();
                if (text.contains("Select two plans to compare")) ready.countDown();
                if (text.contains("Saved plan details only")) shown.countDown();
                if (text.contains("Saved plan is missing files.")) refused.countDown();
              }));
    });
    assertTrue(ready.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      combo(ref.get(), "planComparisonA").setSelectedIndex(1);
      combo(ref.get(), "planComparisonB").setSelectedIndex(2);
    });
    assertTrue(shown.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(details(ref.get()).getText().contains("Element count: different"));
      assertTrue(details(ref.get()).getText().contains("does not compare individual cells"));
      assertFalse(details(ref.get()).getText().contains("sha256:" + "1".repeat(64)));
      assertTrue(rawDetails(ref.get()).getText().contains("sha256:" + "1".repeat(64)));
    });
    screenshots(ref.get(), "success");
    missing.set(true);
    SwingUtilities.invokeAndWait(() -> {
      combo(ref.get(), "planComparisonB").setSelectedIndex(0);
      combo(ref.get(), "planComparisonB").setSelectedIndex(2);
    });
    assertTrue(refused.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(details(ref.get()).getText().contains(A));
      assertTrue(details(ref.get()).getText().contains(B));
      assertTrue(details(ref.get()).getText().startsWith("Studio couldn't compare"));
      assertFalse(details(ref.get()).getText().contains("Manifest absent"));
      assertTrue(rawDetails(ref.get()).getText().contains("Manifest absent"));
      var choose = (JButton) find(ref.get(), "planComparisonNext");
      assertEquals("Choose another plan…", choose.getText());
      assertTrue(choose.isVisible() && choose.isFocusable());
    });
    screenshots(ref.get(), "absent");
    SwingUtilities.invokeAndWait(() -> ref.get().close());
  }

  @Test
  void recordsActualDifferencesAndUnavailableStates() {
    var first =
        new PlanInspection.Result(
            PlanInspection.Status.UNVERIFIED,
            "unverified",
            new PlanInspection.Manifest(
                A,
                false,
                1,
                new PlanInspection.Provenance("model-a", "snapshot-a", "build-a"),
                java.util.List.of("iso", "top")));
    var second =
        new PlanInspection.Result(
            PlanInspection.Status.UNVERIFIED,
            "unverified",
            new PlanInspection.Manifest(
                B,
                true,
                2,
                new PlanInspection.Provenance("model-b", "snapshot-b", "build-b"),
                java.util.List.of("iso", "top")));
    String comparison = PlanComparison.describe(A, first, B, second);
    for (String label :
        List.of(
            "Blocking findings",
            "Element count",
            "Design fingerprint",
            "World snapshot fingerprint",
            "Engine build fingerprint")) assertTrue(comparison.contains(label + ": different"));
    var refused = new PlanInspection.Result(PlanInspection.Status.REFUSED, "Refused path", null);
    String failure = PlanComparison.describe(A, first, B, refused);
    assertFalse(failure.contains("Refused path"));
    assertTrue(failure.startsWith("Studio couldn't compare"));
    assertFalse(failure.contains("Blocking findings: different"));
    assertTrue(PlanComparison.describe(B, first, B, second).contains("no longer matches"));
  }

  @Test
  void obsoleteSelectionCannotReplaceNewResult() throws Exception {
    var ready = new CountDownLatch(1);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var latest = new CountDownLatch(1);
    var ref = new AtomicReference<PlanComparisonBrowser>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanComparisonBrowser(
              new PlanComparisonBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.AVAILABLE,
                      "Available",
                      List.of(A, B, "p-0000000000000003"));
                }

                public PlanInspection.Result inspect(String id) {
                  if (id.equals(A)) {
                    started.countDown();
                    while (release.getCount() > 0) {
                      try {
                        release.await();
                      } catch (InterruptedException ignored) {
                      }
                    }
                    finished.countDown();
                  }
                  return new PlanInspection.Result(PlanInspection.Status.ABSENT, id, null);
                }
              });
      ref.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                String text = details(panel).getText();
                if (text.contains("Select two plans to compare")) ready.countDown();
                if (text.contains("Plan A: " + B) && text.startsWith("Studio couldn't compare"))
                  latest.countDown();
              }));
    });
    try {
      assertTrue(ready.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        combo(ref.get(), "planComparisonA").setSelectedIndex(1);
        combo(ref.get(), "planComparisonB").setSelectedIndex(2);
      });
      assertTrue(started.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Loading the two saved plans", details(ref.get()).getText());
        assertEquals("Cancel", readButton(ref.get()).getText());
        assertTrue(readButton(ref.get()).isFocusable());
      });
      screenshots(ref.get(), "progress");
      SwingUtilities.invokeAndWait(() -> {
        readButton(ref.get()).doClick();
        assertEquals("Reading saved plans cancelled.", details(ref.get()).getText());
        combo(ref.get(), "planComparisonA").setSelectedIndex(2);
        assertTrue(details(ref.get()).getText().contains("two different plans"));
        combo(ref.get(), "planComparisonB").setSelectedIndex(3);
      });
      assertTrue(latest.await(5, TimeUnit.SECONDS));
      release.countDown();
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(
          () -> assertTrue(details(ref.get()).getText().contains("Plan A: " + B)));
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> ref.get().close());
    }
  }

  @Test
  void closingRejectsLateDiscovery() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(1);
    var ref = new AtomicReference<PlanComparisonBrowser>();
    SwingUtilities.invokeAndWait(() ->
        ref.set(
            new PlanComparisonBrowser(
                new PlanComparisonBrowser.Backend() {
                  public PlanInspection.Discovery discover() {
                    started.countDown();
                    while (release.getCount() > 0) {
                      try {
                        release.await();
                      } catch (InterruptedException ignored) {
                      }
                    }
                    done.countDown();
                    return new PlanInspection.Discovery(
                        PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(A));
                  }

                  public PlanInspection.Result inspect(String id) {
                    throw new AssertionError();
                  }
                })));
    assertTrue(started.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> ref.get().close());
    release.countDown();
    assertTrue(done.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(
        () -> assertEquals(0, combo(ref.get(), "planComparisonA").getItemCount()));
  }

  @Test
  void refreshRetainsPairOnFailureAndReinspectsUntilRemoval() throws Exception {
    var backend = new ComparisonCatalog();
    var browser = onEdt(() -> new PlanComparisonBrowser(backend));
    try {
      awaitState(
          () -> combo(browser, "planComparisonA").getItemCount() == 3, "both saved plan IDs");
      assertFailureBeforeSelection(browser, backend);
      assertFailedRefreshKeepsComparison(browser, backend);
      assertInspectionRetryAndRemoval(browser, backend);
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  private enum CatalogState {
    AVAILABLE,
    LISTING_FAILED,
    PLAN_REMOVED,
    MANIFEST_MISSING,
    MANIFEST_UNREADABLE,
    INSPECTION_THROWN
  }

  private static final class ComparisonCatalog implements PlanComparisonBrowser.Backend {
    private volatile CatalogState state = CatalogState.AVAILABLE;
    private final AtomicInteger scans = new AtomicInteger();
    private final AtomicInteger inspections = new AtomicInteger();

    public PlanInspection.Discovery discover() {
      scans.incrementAndGet();
      var current = state;
      if (current == CatalogState.LISTING_FAILED)
        throw new IllegalStateException("read failed\n/path/to/plans");
      return new PlanInspection.Discovery(
          PlanInspection.DiscoveryStatus.AVAILABLE,
          "Available",
          current == CatalogState.PLAN_REMOVED ? List.of(A) : List.of(A, B));
    }

    public PlanInspection.Result inspect(String id) {
      inspections.incrementAndGet();
      return switch (id.equals(B) ? state : CatalogState.AVAILABLE) {
        case MANIFEST_MISSING ->
            new PlanInspection.Result(PlanInspection.Status.ABSENT, "Manifest is missing", null);
        case MANIFEST_UNREADABLE ->
            new PlanInspection.Result(
                PlanInspection.Status.UNREADABLE,
                "Cannot read plan: java.io.IOException: temporary read error\nsecond line",
                null);
        case INSPECTION_THROWN ->
            throw new IllegalArgumentException("Unexpected read error\nsecond line");
        default ->
            new PlanInspection.Result(
                PlanInspection.Status.UNVERIFIED,
                "Saved details only",
                new PlanInspection.Manifest(
                    id,
                    false,
                    id.equals(B) ? 3 : 1,
                    new PlanInspection.Provenance("design-" + id, "snapshot", "build"),
                    List.of("iso")));
      };
    }
  }

  private static void assertFailureBeforeSelection(
      PlanComparisonBrowser browser, ComparisonCatalog backend) throws Exception {
    backend.state = CatalogState.LISTING_FAILED;
    refreshUntilDetailsStartWith(browser, "Studio couldn't list");
    SwingUtilities.invokeAndWait(
        () -> assertFalse(details(browser).getText().contains("Showing the last comparison")));
    backend.state = CatalogState.AVAILABLE;
    refreshUntilDetailsStartWith(browser, "Select two");
    awaitText(
        onEdt(() -> details(browser)),
        text -> text.contains("Element count: different"),
        () -> {
          combo(browser, "planComparisonA").setSelectedItem(A);
          combo(browser, "planComparisonB").setSelectedItem(B);
        },
        "comparison of the selected plans");
  }

  private static void assertFailedRefreshKeepsComparison(
      PlanComparisonBrowser browser, ComparisonCatalog backend) throws Exception {
    backend.state = CatalogState.LISTING_FAILED;
    refreshUntilDetailsStartWith(browser, "Studio couldn't list");
    String failedText =
        onEdt(() -> {
          assertEquals(A, combo(browser, "planComparisonA").getSelectedItem());
          assertEquals(B, combo(browser, "planComparisonB").getSelectedItem());
          assertEquals("Retry", readButton(browser).getText());
          var text = details(browser).getText();
          assertTrue(text.contains("Showing the last comparison."), text);
          assertTrue(text.contains("Element count: different"), text);
          assertFalse(text.contains("IllegalStateException"), text);
          assertTrue(
              rawDetails(browser)
                  .getText()
                  .startsWith("java.lang.IllegalStateException: read failed\n/path/to/plans"));
          return text;
        });
    refreshUntilDetailsStartWith(browser, "Studio couldn't list");
    assertEquals(failedText, onEdt(() -> details(browser).getText()));
    screenshots(browser, "refresh-failure");
    SwingUtilities.invokeAndWait(() -> {
      ((JToggleButton) find(browser, "planComparisonRawDetails")).doClick();
      var copy = (JButton) find(browser, "planComparisonRawDetailsCopy");
      assertTrue(copy.isFocusable());
      assertEquals("edit.copy", copy.getActionCommand());
      copy.doClick();
      var raw = rawDetails(browser);
      assertEquals(raw.getText(), raw.getSelectedText());
      raw.select(0, 0);
    });
    screenshots(browser, "refresh-details");
  }

  private static void assertInspectionRetryAndRemoval(
      PlanComparisonBrowser browser, ComparisonCatalog backend) throws Exception {
    int before = backend.inspections.get();
    backend.state = CatalogState.AVAILABLE;
    refresh(browser);
    awaitState(
        () ->
            backend.inspections.get() >= before + 2
                && readButton(browser).getText().equals("Refresh")
                && details(browser).getText().contains("Element count: different"),
        "a fresh inspection of both plans");

    backend.state = CatalogState.MANIFEST_MISSING;
    awaitText(
        onEdt(() -> details(browser)),
        text -> text.contains("Saved plan is missing files."),
        () -> readButton(browser).doClick(),
        "the missing manifest message");
    SwingUtilities.invokeAndWait(
        () -> assertTrue(details(browser).getText().contains("Element count: different")));

    backend.state = CatalogState.MANIFEST_UNREADABLE;
    refreshUntilReadLabel(browser, "Retry");
    int scansBeforeRetry = backend.scans.get();
    backend.state = CatalogState.AVAILABLE;
    refreshUntilReadLabel(browser, "Refresh");
    assertEquals(scansBeforeRetry, backend.scans.get(), "Retry only reinspects the selected pair");

    backend.state = CatalogState.INSPECTION_THROWN;
    refreshUntilReadLabel(browser, "Retry");
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(details(browser).getText().contains("Unexpected read error"));
      assertTrue(
          rawDetails(browser)
              .getText()
              .contains("java.lang.IllegalArgumentException: Unexpected read error\nsecond line"));
    });
    backend.state = CatalogState.AVAILABLE;
    refreshUntilReadLabel(browser, "Refresh");

    backend.state = CatalogState.PLAN_REMOVED;
    refresh(browser);
    awaitState(
        () -> combo(browser, "planComparisonB").getSelectedItem() == null,
        "the removed plan to clear from the comparison");
    SwingUtilities.invokeAndWait(
        () -> assertEquals(A, combo(browser, "planComparisonA").getSelectedItem()));
  }

  private static void refreshUntilDetailsStartWith(PlanComparisonBrowser browser, String expected)
      throws Exception {
    awaitText(
        onEdt(() -> details(browser)),
        text -> text.startsWith(expected),
        () -> readButton(browser).doClick(),
        expected);
  }

  private static void refreshUntilReadLabel(PlanComparisonBrowser browser, String expected)
      throws Exception {
    refresh(browser);
    awaitState(() -> readButton(browser).getText().equals(expected), "read button " + expected);
  }

  private static void refresh(Container root) throws Exception {
    SwingUtilities.invokeAndWait(() -> readButton(root).doClick());
  }

  private static JButton readButton(Container root) {
    return (JButton) find(root, "planComparisonRead");
  }

  private static JTextArea rawDetails(Container root) {
    return (JTextArea) find(root, "planComparisonRawDetailsOutput");
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    awaitState(condition, "comparison browser state");
  }

  @Test
  void demoIsUnavailable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new PlanComparisonBrowser(null);
      assertTrue(details(panel).getText().contains("Open a site to compare saved plans"));
      panel.close();
    });
  }

  private static JTextArea details(Container root) {
    return (JTextArea) find(root, "planComparisonDetails");
  }

  private static JComboBox<?> combo(Container root, String name) {
    return (JComboBox<?>) find(root, name);
  }

  private static Component find(Container root, String name) {
    for (var c : root.getComponents()) {
      if (name.equals(c.getName())) return c;
      if (c instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static DocumentListener listener(Runnable action) {
    return new DocumentListener() {
      public void insertUpdate(DocumentEvent e) {
        action.run();
      }

      public void removeUpdate(DocumentEvent e) {
        action.run();
      }

      public void changedUpdate(DocumentEvent e) {
        action.run();
      }
    };
  }

  private static void screenshots(PlanComparisonBrowser panel, String state) throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        SwingUtilities.updateComponentTreeUI(panel);
        recolor(panel);
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        var size = panel.getPreferredSize();
        panel.setSize(size);
        layout(panel);
        assertTrue(
            combo(panel, "planComparisonA").getBounds().getMaxX()
                <= combo(panel, "planComparisonA").getParent().getWidth());
        assertTrue(
            combo(panel, "planComparisonB").getBounds().getMaxY()
                <= combo(panel, "planComparisonB").getParent().getHeight());
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel.printAll(graphics);
        graphics.dispose();
      });
      javax.imageio.ImageIO.write(
          image.get(),
          "png",
          output.resolve("plan-comparison-" + state + "-" + theme.id() + ".png").toFile());
    }
  }

  private static void recolor(Component component) {
    if (component instanceof JComponent styled) {
      if (styled.getClientProperty("studio.fg") instanceof String token)
        styled.setForeground(StudioTheme.color(token));
      if (styled.getClientProperty("studio.bg") instanceof String token)
        styled.setBackground(StudioTheme.color(token));
    }
    if (component instanceof Container container)
      for (var child : container.getComponents()) recolor(child);
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
