package org.assemblyengine.studio.workspace.plan;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.text.Position;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanComparison;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanComparisonBrowserTest {
  @BeforeAll
  static void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static final String A = "p-0000000000000001";
  private static final String B = "p-0000000000000002";
  private static final String C = "p-0000000000000003";

  @Test
  void asksOnlyForTheMissingRoleAndKeepsExactIdsForTyping() throws Exception {
    var backend = new ComparisonCatalog();
    var browser =
        onEdt(() -> {
          var panel = new PlanComparisonBrowser(backend);
          panel.seed(null, B);
          return panel;
        });
    try {
      await(() -> details(browser).getText().startsWith("Choose Plan A to compare"));
      screenshots(browser, "choose-a");
      SwingUtilities.invokeAndWait(() -> {
        var left = combo(browser, "planComparisonA");
        var right = combo(browser, "planComparisonB");
        assertNull(left.getSelectedItem());
        assertEquals(B, right.getSelectedItem());
        assertEquals("Choose plan A…", browser.defaultButton().getText());
        assertEquals("Choose plan A…", closedValue(left));
        assertEquals(B, closedValue(right));
        assertEquals(0, backend.inspections.get());
        assertEquals(details(browser).getText(), browser.unavailable(PlanComparisonBrowser.RENDER));
        assertEquals(1, popupList(left).getNextMatch(A, 0, Position.Bias.Forward));
        assertEquals(2, popupList(left).getNextMatch(B, 0, Position.Bias.Forward));
        assertTrue(left.selectWithKeyChar('p'));
        assertEquals(A, left.getSelectedItem());
        assertEquals(B, right.getSelectedItem());
      });
      await(() -> details(browser).getText().contains("Element count: different"));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(2, backend.inspections.get());
        assertEquals(A + ", 0 cells", rowName(combo(browser, "planComparisonA"), 1));
        combo(browser, "planComparisonB").setSelectedItem(null);
        assertEquals("Choose plan B…", browser.defaultButton().getText());
        assertEquals("Choose plan B…", closedValue(combo(browser, "planComparisonB")));
        assertEquals(
            "Choose Plan B as the destination for the comparison.", details(browser).getText());
        assertEquals(A, combo(browser, "planComparisonA").getSelectedItem());
      });
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void aPlanCountedButNotListedShowsItsWholeCellCount() throws Exception {
    var tally = new PlanCells.Tally(102_400, 0, 0, 102_400, 0, 0, 0, Map.of(), List.of());
    var cells =
        new PlanCells.Result(PlanCells.Status.LIMIT_EXCEEDED, "Too many to list", List.of(), tally);
    var backend =
        new PlanComparisonBrowser.Backend() {
          public PlanInspection.Discovery discover() {
            return new PlanInspection.Discovery(
                PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(A, B));
          }

          public PlanInspection.Result inspect(String id) {
            return new PlanInspection.Result(
                PlanInspection.Status.UNVERIFIED,
                "Saved details only",
                new PlanInspection.Manifest(
                    id,
                    false,
                    1,
                    new PlanInspection.Provenance("design", "snapshot", "build"),
                    List.of("iso")),
                cells);
          }
        };
    var browser =
        onEdt(() -> {
          var panel = new PlanComparisonBrowser(backend);
          panel.seed(A, B);
          return panel;
        });
    try {
      await(() -> details(browser).getText().contains("Element count"));
      SwingUtilities.invokeAndWait(
          () -> assertEquals(A + ", 102400 cells", rowName(combo(browser, "planComparisonA"), 1)));
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void displaysCatalogFactsAndMissingFilesInTheCompactPicker(@TempDir Path site) throws Exception {
    var plans = Files.createDirectories(site.resolve(".ae/plans"));
    Files.createDirectory(plans.resolve(A));
    Files.writeString(Files.createDirectory(plans.resolve(B)).resolve("manifest.json"), "{}");
    var removed = Files.createDirectory(plans.resolve(C));
    var modified = Instant.parse("2026-11-15T15:58:00Z");
    var catalog =
        new AtomicReference<>(
            List.of(
                new SiteArtifacts.Plan(B, modified, true, true, null, null, null, null, 3),
                new SiteArtifacts.Plan(C, modified.minusSeconds(3600), false, true)));
    var browser =
        onEdt(() -> {
          var panel =
              PlanComparisonBrowser.local(
                  site,
                  () -> {
                    assertTrue(SwingUtilities.isEventDispatchThread());
                    return catalog.get();
                  });
          panel.seed(null, B);
          return panel;
        });
    try {
      assertCatalogRowsAndInspectMissingPlan(browser, modified);
      Files.delete(removed);
      var newerDate = modified.plusSeconds(60);
      catalog.set(
          List.of(new SiteArtifacts.Plan(B, newerDate, false, true), catalog.get().getLast()));
      refreshUntilDetailsStartWith(browser, "Choose Plan A to compare");
      SwingUtilities.invokeAndWait(() -> {
        var left = combo(browser, "planComparisonA");
        assertNull(left.getSelectedItem());
        assertEquals(B, combo(browser, "planComparisonB").getSelectedItem());
        assertEquals(3, left.getItemCount());
        assertEquals("Saved details unavailable", rowDescription(left, 1));
        assertEquals(B, rowName(left, 2));
        assertEquals(ArtifactDate.fileTime(newerDate), rowDescription(left, 2));
      });
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  private static void assertCatalogRowsAndInspectMissingPlan(
      PlanComparisonBrowser browser, Instant modified) throws Exception {
    await(() -> details(browser).getText().startsWith("Choose Plan A to compare"));
    SwingUtilities.invokeAndWait(() -> {
      var left = combo(browser, "planComparisonA");
      var right = combo(browser, "planComparisonB");
      assertEquals("Saved details unavailable", rowDescription(left, 1));
      assertEquals(ArtifactDate.fileTime(modified), rowDescription(left, 2));
      assertEquals(B + ", 3 stages", rowName(left, 2));
      assertFalse(right.getToolTipText().contains("Apply"));
    });
    pickerScreenshots(browser);
    SwingUtilities.invokeAndWait(() -> combo(browser, "planComparisonA").setSelectedItem(A));
    await(() -> details(browser).getText().startsWith("Studio couldn’t compare"));
    SwingUtilities.invokeAndWait(() -> {
      var left = combo(browser, "planComparisonA");
      assertEquals("Plan files are missing.", rowDescription(left, 1));
      assertEquals(
          "This saved plan isn’t valid. Its files may be damaged.", rowDescription(left, 2));
      left.setSelectedItem(null);
    });
  }

  private static <T> String closedValue(JComboBox<T> picker) {
    var list = new JList<T>();
    var value = picker.getItemAt(picker.getSelectedIndex());
    var component =
        picker.getRenderer().getListCellRendererComponent(list, value, -1, false, false);
    return ((JLabel) component).getText();
  }

  private static String rowName(JComboBox<?> picker, int index) {
    return popupRow(picker, index).getAccessibleContext().getAccessibleName();
  }

  private static String rowDescription(JComboBox<?> picker, int index) {
    return popupRow(picker, index).getAccessibleContext().getAccessibleDescription();
  }

  private static Component popupRow(JComboBox<?> picker, int index) {
    var list = popupList(picker);
    return list.getCellRenderer()
        .getListCellRendererComponent(
            list, list.getModel().getElementAt(index), index, false, false);
  }

  private static JList<Object> popupList(JComboBox<?> picker) {
    return ((ComboPopup) picker.getAccessibleContext().getAccessibleChild(0)).getList();
  }

  @Test
  void initialMissingPlansDirectoryShowsAbsenceWithoutStaleObservation() throws Exception {
    var ref = new AtomicReference<PlanComparisonBrowser>();
    var count = new AtomicInteger();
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
          new ActionContext() {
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
    var calls = new ArrayList<String>();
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
          new ActionContext() {
            public void run(String id) {
              panel.invoke(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
      panel.route(
          (form, target) ->
              calls.add(
                  (form == CommandForm.RENDER ? "plan.render" : "server.apply")
                      + " "
                      + target.id()),
          (form, target) -> null);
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
                          List.of("iso", "top")));
                }
              });
      ref.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                String text = details(panel).getText();
                if (text.startsWith("Choose Plan A, then")) ready.countDown();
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
      assertTrue(details(ref.get()).getText().startsWith("Studio couldn’t compare"));
      assertFalse(details(ref.get()).getText().contains("Manifest absent"));
      assertTrue(rawDetails(ref.get()).getText().contains("Manifest absent"));
      var choose = (JButton) find(ref.get(), "planComparisonNext");
      assertEquals("Choose plan B…", choose.getText());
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
                List.of("iso", "top")));
    var second =
        new PlanInspection.Result(
            PlanInspection.Status.UNVERIFIED,
            "unverified",
            new PlanInspection.Manifest(
                B,
                true,
                2,
                new PlanInspection.Provenance("model-b", "snapshot-b", "build-b"),
                List.of("iso", "top")));
    String comparison = PlanComparison.describe(A, first, B, second);
    for (String label :
        List.of(
            "Blocking findings",
            "Element count",
            "Engine model ID",
            "World snapshot fingerprint",
            "Engine build fingerprint")) assertTrue(comparison.contains(label + ": different"));
    var refused = new PlanInspection.Result(PlanInspection.Status.REFUSED, "Refused path", null);
    String failure = PlanComparison.describe(A, first, B, refused);
    assertFalse(failure.contains("Refused path"));
    assertTrue(failure.startsWith("Studio couldn’t compare"));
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
                if (text.startsWith("Choose Plan A, then")) ready.countDown();
                if (text.contains("Plan A: " + B) && text.startsWith("Studio couldn’t compare"))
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
                    List.of("iso")),
                new PlanCells.Result(PlanCells.Status.AVAILABLE, "Saved cells", List.of()));
      };
    }
  }

  private static void assertFailureBeforeSelection(
      PlanComparisonBrowser browser, ComparisonCatalog backend) throws Exception {
    backend.state = CatalogState.LISTING_FAILED;
    refreshUntilDetailsStartWith(browser, "Studio couldn’t list");
    SwingUtilities.invokeAndWait(
        () -> assertFalse(details(browser).getText().contains("Showing the last comparison")));
    backend.state = CatalogState.AVAILABLE;
    refreshUntilDetailsStartWith(browser, "Choose Plan A, then");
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
    refreshUntilDetailsStartWith(browser, "Studio couldn’t list");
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
    refreshUntilDetailsStartWith(browser, "Studio couldn’t list");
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

  private static void await(BooleanSupplier condition) throws Exception {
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
      var image = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        StudioTheme.refreshTree(panel);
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
      ImageIO.write(
          image.get(),
          "png",
          output.resolve("plan-comparison-" + state + "-" + theme.id() + ".png").toFile());
    }
  }

  private static void pickerScreenshots(PlanComparisonBrowser panel) throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = onEdt(() -> paintCompactPicker(panel, theme));
      ImageIO.write(
          image,
          "png",
          output.resolve("plan-comparison-compact-choose-" + theme.id() + ".png").toFile());
    }
  }

  private static BufferedImage paintCompactPicker(PlanComparisonBrowser panel, Theme theme) {
    StudioTheme.install(theme);
    StudioTheme.refreshTree(panel);
    int width = StudioTheme.px("dialog-width-compact");
    int height = panel.getPreferredSize().height;
    panel.setSize(width, height);
    layout(panel);
    var picker = combo(panel, "planComparisonA");
    assertTrue(picker.getWidth() < width / 2);
    assertTrue(picker.getWidth() > picker.getPreferredSize().width);
    var rows = popupList(picker);
    rows.setSize(picker.getWidth(), rows.getPreferredSize().height);
    rows.setSelectedIndex(3);
    var below = SwingUtilities.convertPoint(picker, 0, picker.getHeight(), panel);
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.translate(below.x, below.y);
    rows.printAll(graphics);
    graphics.dispose();
    return image;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
