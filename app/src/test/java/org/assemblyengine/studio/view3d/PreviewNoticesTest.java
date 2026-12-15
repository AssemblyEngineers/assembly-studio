package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.junit.jupiter.api.Test;

class PreviewNoticesTest {
  @Test
  void aFindingThenSaveThenLoadingTakeTheSlotBeforeOtherMessages() throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      var finding = new JLabel("A finding");
      finding.putClientProperty(View3dPane.FINDING_NOTICE, true);
      notices.designMessage(finding);
      notices.editSave("Saving the edit", null, null);
      notices.loading().world(new PreviewProgress("Loading the world", 0, 0, null, () -> {}, null));
      notices.selection("post", "post is out of view");

      fixture.refresh(false);
      assertTrue(SwingUtilities.isDescendingFrom(finding, notices.slot()));
      assertNull(notices.progressUnavailable(ViewMode.SCENE, PreviewLoading.CANCEL));

      var address = new JLabel("Open a design file");
      notices.designMessage(address);
      fixture.refresh(false);
      assertNotNull(named(notices.slot(), "previewSavingEdit"));

      notices.editSave(null, null, null);
      fixture.refresh(false);
      assertNotNull(named(notices.slot(), "previewLoadingText"));
      assertFalse(fixture.readout.isVisible());

      notices.loading().world(null);
      fixture.refresh(true);
      assertTrue(SwingUtilities.isDescendingFrom(address, notices.slot()));
      notices.designMessage(null);
      fixture.refresh(true);
      assertFalse(notices.hasNotice());
      assertTrue(fixture.readout.isVisible());

      fixture.refresh(false);
      assertNotNull(named(notices.slot(), "previewOutOfView"));
    });
  }

  @Test
  void standingReportsKeepTheReadoutAndOnlyTheMountedBannerOffersFallbackDetails()
      throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      notices.banner(
          "Overlay unavailable", "Retry", "scene.retry-overlay", () -> {}, "exact error");
      fixture.refresh(false);
      assertNull(notices.progressUnavailable(ViewMode.SCENE, PreviewLoading.DETAILS));
      assertFalse(fixture.readout.isVisible());

      notices.selection("post", "post is out of view");
      fixture.refresh(false);
      assertNotNull(notices.progressUnavailable(ViewMode.SCENE, PreviewLoading.DETAILS));
      notices.loading().standingProblem("budget", progress("Less ground is shown"));
      fixture.refresh(false);
      assertTrue(fixture.readout.isVisible());
      assertEquals("Less ground is shown", notices.progressDetails(ViewMode.SCENE));
    });
  }

  @Test
  void pathHelpSharesTheFooterWithPassiveNoticesWhileProblemsAndRecoveryKeepPriority()
      throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      notices.solveOwners(List.of("prepare", "grade", "finish"));
      fixture.refreshPathHint(ViewMode.ELEVATION, true);
      var guidance =
          assertInstanceOf(JTextArea.class, named(notices.slot(), "previewSolvingElements"));
      assertEquals(
          "Go to prepare, grade, or finish for this element’s solve controls.", guidance.getText());
      var owner =
          assertInstanceOf(JButton.class, named(notices.slot(), "previewGoToSolvingElement"));
      assertEquals("scene.go-to-solving-element", owner.getClientProperty("studio.actionId"));
      assertTrue(fixture.readout.isVisible());
      fixture.refreshPathHint(ViewMode.ELEVATION, false);
      assertNotNull(named(notices.slot(), "previewSolvingElements"));
      assertFalse(fixture.readout.isVisible());

      var recovery = new JLabel("Open design file");
      notices.designMessage(recovery);
      fixture.refreshPathHint(ViewMode.ELEVATION, true);
      assertTrue(SwingUtilities.isDescendingFrom(recovery, notices.slot()));
      assertFalse(fixture.readout.isVisible());

      notices.designMessage(null);
      notices.solveOwners(List.of());
      notices.banner(
          "Untextured preview", "Choose asset archive", "scene.choose-assets", () -> {}, null);
      notices.assetHint(true);
      fixture.refreshPathHint(ViewMode.SCENE, true);
      assertTrue(notices.hasNotice());
      assertTrue(fixture.readout.isVisible());

      notices.loading().world(progress("Could not load the world"));
      fixture.refreshPathHint(ViewMode.SCENE, true);
      assertNotNull(named(notices.slot(), "previewLoadingText"));
      assertFalse(fixture.readout.isVisible());
    });
  }

  @Test
  void graphicsAndSliceFailuresKeepTheirOwnActionsAcrossViewSwitches() {
    var loading = new PreviewLoading();
    var world = progress("The world could not load");
    var budget = progress("Some tiles were left out");
    var texture = progress("Some textures were left out");
    loading.standingProblem("budget", budget);
    loading.standingProblem("texture", texture);
    assertSame(texture, loading.display(ViewMode.SCENE).progress());
    loading.standingProblem("budget", budget);
    assertSame(budget, loading.display(ViewMode.SCENE).progress(), "latest owner update wins");
    loading.standingProblem("budget", null);
    assertSame(texture, loading.display(ViewMode.SCENE).progress());

    loading.world(world);
    loading.graphicsFailed("No graphics context");
    var retries = new AtomicInteger();
    loading.sliceFailed(
        ViewMode.PLAN,
        new IllegalStateException("Tile unavailable"),
        () -> {
          retries.incrementAndGet();
          loading.retryingSlice();
        });
    var top = loading.forAction(ViewMode.PLAN, PreviewLoading.RETRY, null);
    assertEquals("Could not show the world snapshot in Top.", top.message());
    assertNull(PreviewLoading.unavailable(PreviewLoading.RETRY, top));
    top.retry().run();
    assertEquals(1, retries.get());
    assertEquals("Loading the world", loading.display(ViewMode.PLAN).progress().message());
    assertNotNull(
        PreviewLoading.unavailable(
            PreviewLoading.RETRY, loading.display(ViewMode.PLAN).progress()));
    assertEquals("No graphics context", loading.display(ViewMode.SCENE).progress().details());
    assertSame(world, loading.display(ViewMode.RENDER).progress());
    assertNull(loading.display(ViewMode.PROFILE));
    assertTrue(loading.slicePainted());
    assertSame(world, loading.display(ViewMode.PLAN).progress());
    loading.world(null);
    assertTrue(loading.display(ViewMode.ELEVATION).standing());
    assertNull(loading.display(ViewMode.RENDER));
  }

  private static PreviewProgress progress(String message) {
    return new PreviewProgress(message, 0, 0, message, null, null);
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var match = named(child, name);
        if (match != null) return match;
      }
    return null;
  }

  private static void onEdt(Consumer<Fixture> test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new Fixture();
      try {
        test.accept(fixture);
      } finally {
        fixture.notices.close();
        fixture.slices.close();
      }
    });
  }

  private static final class Fixture {
    private final SlicePane slices = new SlicePane(ignored -> {}, ignored -> {});
    private final JPanel readout = new JPanel();
    private final PreviewNotices notices =
        new PreviewNotices(new JPanel(), slices, (id, fallback) -> fallback.run());

    private void refresh(boolean leads) {
      refresh(
          new PreviewNotices.Context(
              ViewMode.SCENE, false, true, false, false, leads, false, DesignState.Facts.empty()));
    }

    private void refreshPathHint(ViewMode mode, boolean hint) {
      var ready =
          new DesignState.Facts(
              DesignState.Engine.READY,
              1,
              0,
              0,
              0,
              false,
              false,
              Optional.empty(),
              DesignState.Cells.HERE,
              false,
              null,
              true);
      refresh(new PreviewNotices.Context(mode, false, true, false, hint, false, false, ready));
    }

    private void refresh(PreviewNotices.Context context) {
      notices.refreshProgress(context.mode());
      notices.syncBanner(context);
      notices.refresh(context, readout);
    }
  }
}
