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
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.assemblyengine.studio.view3d.View3dPane.SelectionNotice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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
  void aHeldSelectionActionCannotFollowANewNotice() throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      var shown = new AtomicInteger();
      var replacements = new AtomicInteger();
      notices.bindActions(shown::incrementAndGet, () -> {}, () -> ViewMode.SCENE, ignored -> {});
      notices.selection("post", "post is out of view");
      fixture.refresh(false);
      var action = assertInstanceOf(JButton.class, named(notices.slot(), "previewShowSelection"));

      invokeKey(action, "pressed SPACE");
      assertTrue(action.getModel().isPressed());
      notices.selectionOverride(
          new SelectionNotice(
              "rail is out of view",
              "view.show-selection",
              "Show rail",
              replacements::incrementAndGet));
      fixture.refresh(false);
      assertSame(action, named(notices.slot(), "previewShowSelection"));
      invokeKey(action, "released SPACE");
      assertEquals(0, shown.get());
      assertEquals(0, replacements.get());

      pressSpace(action);
      assertEquals(0, shown.get());
      assertEquals(1, replacements.get());
    });
  }

  @Test
  void aHeldTerrainActionCannotFollowANewNotice() throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      var toggles = new ArrayList<PreviewNotices.TerrainNotice>();
      notices.bindActions(() -> {}, () -> {}, () -> ViewMode.SCENE, toggles::add);
      notices.terrainNotice(PreviewNotices.TerrainNotice.BELOW_TERRAIN);
      fixture.refresh(false);
      var action =
          assertInstanceOf(JButton.class, named(notices.slot(), "previewToggleBuriedCells"));

      invokeKey(action, "pressed SPACE");
      assertTrue(action.getModel().isPressed());
      notices.terrainNotice(PreviewNotices.TerrainNotice.SEE_THROUGH);
      fixture.refresh(false);
      assertSame(action, named(notices.slot(), "previewToggleBuriedCells"));
      invokeKey(action, "released SPACE");
      assertTrue(toggles.isEmpty());

      pressSpace(action);
      assertEquals(List.of(PreviewNotices.TerrainNotice.SEE_THROUGH), toggles);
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

  @ParameterizedTest
  @EnumSource(Theme.class)
  void compactAssetStatusAndActionsFollowTheNoticeThroughRecoveryAndDismissal(Theme theme)
      throws Exception {
    onEdt(
        theme,
        fixture -> {
          var notices = fixture.notices;
          var choices = new AtomicInteger();
          var dismissals = new AtomicInteger();
          String choose = "Choose asset archive…";
          String id = "scene.choose-assets";
          notices.banner("Untextured preview", choose, id, choices::incrementAndGet, null);
          notices.assetHint(true);
          notices.dismissAssetWith(() -> {
            dismissals.incrementAndGet();
            notices.banner(null, null, null, () -> {}, null);
            fixture.refresh(false);
          });
          fixture.refresh(false);
          var banner = notices.slot();
          var status = assertInstanceOf(JLabel.class, named(banner, "previewBannerText"));
          var action = assertInstanceOf(JButton.class, named(banner, "previewBannerAction"));
          var dismiss = assertInstanceOf(JButton.class, named(banner, "previewDismissAssetHint"));
          var details = assertInstanceOf(JButton.class, named(banner, "previewBannerDetails"));
          assertAssetWords(banner, status, action, 250, "No textures", "Add textures…");
          int height = banner.getPreferredSize().height;
          assertAssetWords(banner, status, action, 380, "Untextured preview", choose);
          assertEquals(height, banner.getPreferredSize().height);
          assertAssetWords(banner, status, action, 250, "No textures", "Add textures…");
          assertEquals(choose, action.getAccessibleContext().getAccessibleName());
          assertEquals("Untextured preview", status.getAccessibleContext().getAccessibleName());
          assertEquals(id, action.getClientProperty("studio.actionId"));
          assertFalse(details.isVisible());
          assertStableAcrossWidths(banner, status, action, dismiss);
          pressSpace(action);
          assertEquals(1, choices.get());
          pressSpace(dismiss);
          assertEquals(1, dismissals.get());
          assertFalse(notices.hasNotice());

          String failed = "Studio couldn’t check the asset archive.";
          notices.banner(failed, choose, id, choices::incrementAndGet, "Invalid archive");
          fixture.refresh(false);
          assertAssetWords(banner, status, action, 250, "Archive error", "Choose…");
          assertEquals(failed, status.getToolTipText());
          assertEquals(failed, status.getAccessibleContext().getAccessibleName());
          assertFalse(dismiss.isVisible());
          assertNull(notices.progressUnavailable(ViewMode.SCENE, PreviewLoading.DETAILS));
          assertAssetWords(banner, status, action, 480, failed, choose);
          assertStableAcrossWidths(banner, status, action, details);
          pressSpace(action);
          assertEquals(2, choices.get());
        });
  }

  @Test
  void aDetailsOnlyBannerNeedsNoActionCopy() throws Exception {
    onEdt(fixture -> {
      var notices = fixture.notices;
      String message = "Archive error";
      notices.banner(message, null, "scene.choose-assets", () -> {}, "Invalid archive");
      fixture.refresh(false);
      var slot = notices.slot();
      slot.setSize(250, slot.getPreferredSize().height);
      layout(slot);
      var status = assertInstanceOf(JLabel.class, named(slot, "previewBannerText"));
      var action = assertInstanceOf(JButton.class, named(slot, "previewBannerAction"));
      assertEquals(message, status.getText());
      assertFits(status);
      assertFalse(action.isVisible());
      assertFits(assertInstanceOf(JButton.class, named(slot, "previewBannerDetails")));
      assertNull(notices.progressUnavailable(ViewMode.SCENE, PreviewLoading.DETAILS));
    });
  }

  private static void assertAssetWords(
      JPanel banner, JLabel status, JButton action, int width, String message, String label) {
    banner.setSize(width, banner.getPreferredSize().height);
    layout(banner);
    assertEquals(message, status.getText());
    assertEquals(label, action.getText());
    assertFits(status);
    assertFits(action);
  }

  private static void assertStableAcrossWidths(
      JPanel banner, JLabel status, JButton action, JButton trailing) {
    var changes = new AtomicInteger();
    PropertyChangeListener textChanged = event -> changes.incrementAndGet();
    status.addPropertyChangeListener("text", textChanged);
    action.addPropertyChangeListener("text", textChanged);
    try {
      for (int width = 250; width <= 480; width++) {
        banner.setSize(width, banner.getHeight());
        layout(banner);
        assertFits(status);
        assertFits(action);
        assertFits(trailing);
        changes.set(0);
        layout(banner);
        assertEquals(0, changes.get(), "Copy changed on a second layout at " + width);
      }
    } finally {
      status.removePropertyChangeListener("text", textChanged);
      action.removePropertyChangeListener("text", textChanged);
    }
  }

  private static void assertFits(JComponent component) {
    assertTrue(component.isVisible(), component.getName());
    assertTrue(
        component.getWidth() >= component.getPreferredSize().width,
        () ->
            component.getName()
                + " in "
                + component.getBounds()
                + " needs "
                + component.getPreferredSize().width);
    assertEquals(new Rectangle(component.getSize()), component.getVisibleRect());
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container nested) layout(nested);
    }
  }

  private static void pressSpace(JComponent component) {
    invokeKey(component, "pressed SPACE");
    invokeKey(component, "released SPACE");
  }

  private static void invokeKey(JComponent component, String key) {
    var binding = component.getInputMap().get(KeyStroke.getKeyStroke(key));
    assertNotNull(binding);
    component.getActionMap().get(binding).actionPerformed(new ActionEvent(component, 0, key));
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
    assertEquals("Studio couldn’t show the world snapshot in Top.", top.message());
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
    onEdt(Theme.DARK, test);
  }

  private static void onEdt(Theme theme, Consumer<Fixture> test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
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
        new PreviewNotices(new JPanel(), slices, (id, fallback) -> fallback.run(), () -> {});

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
