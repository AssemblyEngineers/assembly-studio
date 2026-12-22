package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class RenderPanelTest {
  private static final String PLAN = "p-0000000000000001";
  private static final String OTHER_PLAN = "p-0000000000000002";

  @Test
  void emptyStatesOpenPlanAndRenderConfirmations() throws Exception {
    var requested = new java.util.ArrayList<String>();
    var rendered = new AtomicReference<String>();
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return index(List.of());
              }
            });
    try {
      edt(() -> {
        panel.onNextStep(
            () -> requested.add("plan.again"),
            () -> requested.add("file.open-site"),
            "Engine settings",
            () -> requested.add("engine.settings"));
        panel.onRender(rendered::set);
        var plan = button(panel, "renderEmptyAction");
        assertTrue(plan.isVisible() && Buttons.acts(plan));
        assertEquals("Create plan…", plan.getText());
        assertNotNull(SwingUtilities.getAncestorOfClass(EmptyState.class, plan));
        plan.doClick();
        assertEquals(List.of("plan.again"), requested);
        panel.onShowPlan(() -> requested.add("view.plan"));
        panel.savedPlanAvailable(true);
        assertEquals("view.plan", plan.getClientProperty("studio.actionId"));
        plan.doClick();
        assertEquals(List.of("plan.again", "view.plan"), requested);
        assertNull(rendered.get());
        return null;
      });
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(details(panel).contains("No renders"));
        var render = button(panel, "renderEmptyAction");
        assertTrue(Buttons.acts(render));
        assertEquals("Render…", render.getText());
        assertNotNull(SwingUtilities.getAncestorOfClass(EmptyState.class, render));
        render.doClick();
        assertEquals(PLAN, rendered.get());
        return null;
      });
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  /// Empty pickers and a blocked size button would read as broken controls, so a plan with no
  /// renders hides them and the next plan with renders brings them back.
  @Test
  void pickersAndActualSizeShowOnlyWhileAPlanHasRenders() throws Exception {
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return id.equals(PLAN) ? index(List.of()) : super.inspect(id);
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(details(panel).contains("No renders"));
        assertFalse(visibleIn(panel, combo(panel, "renderViews")));
        assertFalse(visibleIn(panel, combo(panel, "renderImages")));
        assertFalse(visibleIn(panel, button(panel, "renderImageSize")));
        return null;
      });
      edt(() -> panel.showPlan(OTHER_PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(visibleIn(panel, combo(panel, "renderViews")));
        assertTrue(visibleIn(panel, combo(panel, "renderImages")));
        assertTrue(visibleIn(panel, button(panel, "renderImageSize")));
        return null;
      });
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertFalse(visibleIn(panel, combo(panel, "renderViews")));
        assertFalse(visibleIn(panel, button(panel, "renderImageSize")));
        return null;
      });
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  /// Whether `child` and each container between it and `root` are visible. The panel has no window
  /// here, so isShowing would be false for everything.
  private static boolean visibleIn(Container root, Component child) {
    for (Component c = child; c != null && c != root; c = c.getParent())
      if (!c.isVisible()) return false;
    return true;
  }

  @Test
  void renderWarningPersistsWhileInspectingAndClearsWithTheNextPlan() throws Exception {
    var panel = create(new TestBackend());
    var requests = new AtomicInteger();
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        panel.onNextStep(requests::incrementAndGet, () -> {}, "Engine settings", () -> {});
        panel.designChanged(true, null);
        assertTrue(find(panel, "renderPlanWarning").isVisible());
        assertEquals("p-00000000", ((javax.swing.JLabel) find(panel, "renderPlanId")).getText());
        assertEquals(PLAN, ((javax.swing.JLabel) find(panel, "renderPlanId")).getToolTipText());
        button(panel, "renderImageSize").doClick();
        assertTrue(find(panel, "renderPlanWarning").isVisible());
        button(panel, "renderCreatePlan").doClick();
        assertEquals(1, requests.get());
        panel.designChanged(true, "Fix the findings first.");
        var blocked = button(panel, "renderCreatePlan");
        BlockedButtons.assertInert(blocked);
        assertEquals(1, requests.get());
        assertEquals(
            "Fix the findings first.", blocked.getAccessibleContext().getAccessibleDescription());
        // The warning names what changed, which after a fetch is not the design.
        assertTrue(says(find(panel, "renderPlanWarning"), RenderPanel.DESIGN_CHANGED));
        String moved = "This plan was made from a different world snapshot than the site uses now.";
        panel.planOutOfDate(moved, null);
        var warning = find(panel, "renderPlanWarning");
        assertTrue(warning.isVisible());
        assertTrue(says(warning, moved));
        assertFalse(says(warning, RenderPanel.DESIGN_CHANGED));
        assertTrue(Buttons.acts(button(panel, "renderCreatePlan")));
        assertTrue(
            javax.swing.SwingUtilities.isDescendingFrom(
                button(panel, "renderCreatePlan"), warning));
        panel.planOutOfDate(null, null);
        assertFalse(find(panel, "renderPlanWarning").isVisible());
        panel.planOutOfDate(moved, null);
        return null;
      });
      edt(() -> panel.showPlan(OTHER_PLAN)).get(5, TimeUnit.SECONDS);
      assertFalse(edt(() -> find(panel, "renderPlanWarning").isVisible()));
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  private static RenderInspection.Rendered moved(String view, String image) {
    var base = rendered(view, image);
    return new RenderInspection.Rendered(
        view,
        image,
        base.provenance(),
        base.frame(),
        base.counts(),
        new RenderInspection.Camera(90, 15, 60, new RenderInspection.Position(1, 0, -2)));
  }

  private static void waitFor(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!edt(done::getAsBoolean)) {
      if (System.nanoTime() > end) fail("Timed out");
      Thread.sleep(10);
    }
  }

  @Test
  void openingAMovedCameraTileShowsThatImageWithANote() throws Exception {
    var shown = new AtomicReference<RenderInspection.Rendered>();
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return index(List.of(rendered("iso", "after"), moved("iso", "after")));
              }

              public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                shown.set(entry);
                return super.image(id, entry);
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      waitFor(() -> shown.get() != null);
      assertNull(shown.get().camera());
      edt(() -> {
        panel.selectRender("iso", "after", true);
        return null;
      });
      waitFor(() -> shown.get().camera() != null && details(panel).contains("Moved camera"));
      assertTrue(details(panel).contains("orbit 90°, tilt 15°, distance 60%"));
      edt(() -> {
        panel.selectRender("iso", "after", false);
        return null;
      });
      waitFor(() -> shown.get().camera() == null && !details(panel).contains("Moved camera"));
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void aMovedSelectionDoesNotCarryIntoTheNextPlan() throws Exception {
    var shown = new AtomicReference<RenderInspection.Rendered>();
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return index(List.of(rendered("iso", "after"), moved("iso", "after")));
              }

              public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                shown.set(entry);
                return super.image(id, entry);
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        panel.selectRender("iso", "after", true);
        return null;
      });
      waitFor(() -> shown.get().camera() != null);
      edt(() -> panel.showPlan(OTHER_PLAN)).get(5, TimeUnit.SECONDS);
      waitFor(() -> shown.get().camera() == null);
      assertFalse(edt(() -> details(panel).contains("Moved camera")));
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void aMovedCameraOnlyEntryOpensWithItsNote() throws Exception {
    var shown = new AtomicReference<RenderInspection.Rendered>();
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return index(List.of(moved("top", "change")));
              }

              public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                shown.set(entry);
                return super.image(id, entry);
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      waitFor(() -> shown.get() != null && details(panel).contains("Moved camera"));
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void renderAvailabilitySurvivesRefreshAndExplainsTheDisabledCommand() throws Exception {
    var panel = create(new TestBackend());
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        panel.setRenderUnavailableReason("Choose an asset archive first.");
        assertFalse(button(panel, "renderEmptyAction").isVisible());
        panel.onNextStep(() -> {}, () -> {}, "Engine settings", () -> {});
        assertEquals("Engine settings", button(panel, "renderEmptyAction").getText());
        assertEquals(
            "Choose an asset archive first.", button(panel, "renderEmptyAction").getToolTipText());
        return null;
      });
      edt(panel::refresh).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals("Engine settings", button(panel, "renderEmptyAction").getText());
        panel.setRenderUnavailableReason(null);
        assertEquals("Render…", button(panel, "renderEmptyAction").getText());
        return null;
      });
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void viewAndImagePickersShowMetadataFailuresAndBoundedImageResults() throws Exception {
    var unreadable = new java.util.concurrent.atomic.AtomicBoolean(true);
    var failed =
        new RenderInspection.Failed(
            "iso",
            "before",
            new EngineFinding(
                "AE7001", "unavailable", "Cannot render this view", null, null, null, null));
    var backend =
        new TestBackend() {
          public RenderInspection.Result inspect(String id) {
            return index(
                List.of(
                    rendered("iso", "after"),
                    failed,
                    rendered("iso", "change"),
                    rendered("top", "change")));
          }

          public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
            return entry.view().equals("top") && unreadable.get()
                ? new RenderImage.Result(RenderImage.Status.MALFORMED, "Invalid PNG CRC", null)
                : super.image(id, entry);
          }
        };
    var panel = create(backend);
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals("change", combo(panel, "renderImages").getSelectedItem());
        assertTrue(details(panel).contains("Asset archive:"));
        assertTrue(details(panel).contains("Difference hash:"));
        assertTrue(details(panel).contains("Image bounds: X 0, Y 0, Z 0"));
        assertTrue(details(panel).contains("Unknown cells near render bounds: 4"));
        button(panel, "renderImageSize").doClick();
        assertEquals("Fit image", button(panel, "renderImageSize").getText());
        assertTrue(
            find(panel, "renderImage")
                .getAccessibleContext()
                .getAccessibleName()
                .contains("actual size"));
        combo(panel, "renderImages").setSelectedItem("before");
        assertTrue(details(panel).contains("AE7001: Cannot render this view"));
        assertNotNull(panel.recoveryUnavailable("scene.retry-renders"));
        assertTrue(button(panel, "renderLoadDetails").isVisible());
        assertFalse(button(panel, "renderImageSize").isEnabled());
        combo(panel, "renderViews").setSelectedItem("top");
        return null;
      });
      await(() -> details(panel).contains("Invalid PNG CRC"));
      assertFalse(edt(() -> button(panel, "renderImageSize").isEnabled()));
      unreadable.set(false);
      edt(() -> {
        assertTrue(button(panel, "renderRetry").isFocusable());
        button(panel, "renderRetry").doClick();
        return null;
      });
      await(() -> button(panel, "renderImageSize").isEnabled());
      assertEquals("top", edt(() -> combo(panel, "renderViews").getSelectedItem()));
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void refreshRetainsSelectionAndMarksAnOldImageStaleUntilRemoval() throws Exception {
    var version = new AtomicInteger();
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return switch (version.get()) {
                  case 1 ->
                      new RenderInspection.Result(
                          RenderInspection.Status.PENDING,
                          "Render publication is pending",
                          List.of());
                  case 2 ->
                      new RenderInspection.Result(
                          RenderInspection.Status.ABSENT, "Render index is absent", List.of());
                  case 3 -> throw new IllegalStateException("Index read failed");
                  default -> index(List.of(rendered("iso", "after"), rendered("top", "change")));
                };
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        combo(panel, "renderViews").setSelectedItem("top");
        return null;
      });
      await(() -> details(panel).contains("Image unverified"));
      version.set(1);
      edt(panel::refresh).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals("top", combo(panel, "renderViews").getSelectedItem());
        assertTrue(details(panel).contains("Render publication is pending"));
        assertTrue(find(panel, "renderLoadFailure").isVisible());
        assertNull(panel.recoveryUnavailable("scene.retry-renders"));
        assertTrue(Buttons.acts(button(panel, "renderImageSize")));
        return null;
      });
      version.set(3);
      edt(panel::refresh).get(5, TimeUnit.SECONDS);
      assertTrue(edt(() -> details(panel).contains("Index read failed")));
      assertTrue(edt(() -> find(panel, "renderLoadFailure").isVisible()));
      version.set(0);
      edt(() -> {
        button(panel, "renderRetry").doClick();
        return null;
      });
      await(() ->
          find(panel, "renderLoadFailure") == null && button(panel, "renderImageSize").isEnabled());
      assertEquals("top", edt(() -> combo(panel, "renderViews").getSelectedItem()));
      version.set(2);
      edt(panel::refresh).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(0, combo(panel, "renderViews").getItemCount());
        assertFalse(button(panel, "renderImageSize").isEnabled());
        assertTrue(details(panel).contains("No renders for this plan"));
        return null;
      });
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void savedPlanChoiceAndRenderProblemFitTheDock(Theme theme) throws Exception {
    var panel =
        edt(() -> {
          StudioTheme.install(theme);
          return new RenderPanel(
              new TestBackend() {
                public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                  return new RenderImage.Result(
                      RenderImage.Status.MALFORMED, "Invalid PNG CRC", null);
                }
              },
              id -> {});
        });
    try {
      edt(() -> {
        panel.onShowPlan(() -> {});
        panel.savedPlanAvailable(true);
        panel.setSize(390, 280);
        Layouts.layout(panel);
        Layouts.paint(panel, "preview-render-no-selection-" + theme.id());
        return null;
      });
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        Layouts.layout(panel);
        var retry = button(panel, "renderRetry");
        assertTrue(retry.isFocusable() && retry.isVisible());
        assertTrue(retry.getWidth() >= retry.getPreferredSize().width);
        Layouts.paint(panel, "preview-render-image-unavailable-" + theme.id());
        return null;
      });
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void newerPlanSelectionWinsEvenWhenAnOlderInspectionIgnoresCancellation() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                if (id.equals(PLAN)) {
                  started.countDown();
                  ignoreInterrupts(release);
                  finished.countDown();
                }
                return new RenderInspection.Result(RenderInspection.Status.ABSENT, id, List.of());
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN));
      assertTrue(started.await(5, TimeUnit.SECONDS));
      edt(() -> panel.showPlan(OTHER_PLAN)).get(5, TimeUnit.SECONDS);
      release.countDown();
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      edt(() -> {
        assertEquals(OTHER_PLAN, panel.selectedPlanId());
        assertTrue(details(panel).contains(OTHER_PLAN));
        assertFalse(details(panel).contains(PLAN));
        return null;
      });
    } finally {
      release.countDown();
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  @Test
  void clearingSelectionAndClosingCancelPendingImagesWithoutRepublishingThem() throws Exception {
    for (boolean closing : new boolean[] {false, true}) {
      var started = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      var finished = new CountDownLatch(1);
      var panel =
          create(
              new TestBackend() {
                public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                  started.countDown();
                  ignoreInterrupts(release);
                  finished.countDown();
                  return super.image(id, entry);
                }
              });
      try {
        CompletableFuture<Void> loading = edt(() -> panel.showPlan(PLAN));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        edt(() -> {
          if (closing) panel.close();
          else panel.clearPlan();
          return null;
        });
        loading.get(5, TimeUnit.SECONDS);
        release.countDown();
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        edt(() -> {
          assertFalse(button(panel, "renderImageSize").isEnabled());
          assertFalse(button(panel, "renderEmptyAction").isVisible());
          if (!closing) assertNull(panel.selectedPlanId());
          assertFalse(details(panel).contains("Image unverified"));
          return null;
        });
      } finally {
        release.countDown();
        edt(() -> {
          panel.close();
          return null;
        });
      }
    }
  }

  @Test
  void switchingImagesDisablesActualSizeUntilTheNewImageHasDecoded() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel =
        create(
            new TestBackend() {
              public RenderInspection.Result inspect(String id) {
                return index(List.of(rendered("iso", "after"), rendered("iso", "change")));
              }

              public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                if (entry.image().equals("after")) {
                  started.countDown();
                  ignoreInterrupts(release);
                }
                return super.image(id, entry);
              }
            });
    try {
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(Buttons.acts(button(panel, "renderImageSize")));
        combo(panel, "renderImages").setSelectedItem("after");
        assertFalse(button(panel, "renderImageSize").isEnabled());
        return null;
      });
      assertTrue(started.await(5, TimeUnit.SECONDS));
      release.countDown();
      await(() -> button(panel, "renderImageSize").isEnabled());
    } finally {
      release.countDown();
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  private static class TestBackend implements RenderPanel.Backend {
    public RenderInspection.Result inspect(String id) {
      return index(List.of(rendered("iso", "change")));
    }

    public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
      return new RenderImage.Result(
          RenderImage.Status.UNVERIFIED,
          "Image unverified",
          new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB));
    }
  }

  private static RenderInspection.Result index(List<RenderInspection.Entry> entries) {
    return new RenderInspection.Result(
        RenderInspection.Status.UNVERIFIED, "Index unverified", entries);
  }

  private static RenderInspection.Rendered rendered(String view, String image) {
    var point = new RenderInspection.Position(0, 0, 0);
    return new RenderInspection.Rendered(
        view,
        image,
        new RenderInspection.Provenance("sha256:" + "0".repeat(64), "0".repeat(16)),
        new RenderInspection.Frame(point, point),
        new RenderInspection.Counts(1, 2, 3, 4));
  }

  private static RenderPanel create(RenderPanel.Backend backend) throws Exception {
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      return new RenderPanel(backend, id -> {});
    });
  }

  private static void ignoreInterrupts(CountDownLatch latch) {
    while (latch.getCount() > 0) {
      try {
        latch.await();
      } catch (InterruptedException ignored) {
        /* Exercise a late result despite cancellation. */
      }
    }
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      if (edt(condition::getAsBoolean)) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for render state");
  }

  private static <T> T edt(Callable<T> task) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(task.call());
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
    return result.get();
  }

  private static JComboBox<?> combo(Container root, String name) {
    return (JComboBox<?>) find(root, name);
  }

  private static JButton button(Container root, String name) {
    return (JButton) find(root, name);
  }

  private static String details(Container root) {
    return ((JTextArea) find(root, "renderDetails")).getText();
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean says(java.awt.Component root, String words) {
    if (root instanceof javax.swing.JLabel label
        && label.getText() != null
        && label.getText().contains(words)) return true;
    if (root instanceof javax.swing.text.JTextComponent text && text.getText().contains(words))
      return true;
    if (root instanceof java.awt.Container container)
      for (var child : container.getComponents()) if (says(child, words)) return true;
    return false;
  }
}
