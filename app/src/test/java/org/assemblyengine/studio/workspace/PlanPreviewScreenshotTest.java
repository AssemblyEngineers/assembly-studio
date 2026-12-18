package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.Test;

class PlanPreviewScreenshotTest {
  @Test
  void selectedPlanStatesInEveryThemeAndSize() throws Exception {
    Path directory = OneBoxPlanFixture.directory();
    var plan = PlanInspection.inspectDirectory(directory);
    assertEquals(PlanCells.Status.AVAILABLE, plan.cells().status());
    var scenarios =
        List.of(
            new PreviewScenario("populated", plan, true),
            new PreviewScenario(
                "empty", withCells(plan, PlanCells.Status.AVAILABLE, "Available"), false),
            new PreviewScenario(
                "refused",
                withCells(
                    plan, PlanCells.Status.LIMIT_EXCEEDED, "Plan exceeds the preview cell limit."),
                false));
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      for (var scenario : scenarios) {
        for (var size :
            List.of(new Dimension(720, 480), new Dimension(480, 320), new Dimension(300, 480))) {
          var image = onEdt(() -> paintPreview(directory, theme, plan, scenario, size));
          ImageIO.write(image, "png", output.resolve(scenario.filename(theme, size)).toFile());
        }
      }
    }
  }

  private record PreviewScenario(String state, PlanInspection.Result plan, boolean hasCells) {
    String filename(Theme theme, Dimension size) {
      return "plan-preview-"
          + theme.name().toLowerCase(Locale.ROOT)
          + "-"
          + state
          + "-"
          + size.width
          + "x"
          + size.height
          + ".png";
    }
  }

  private static PlanInspection.Result withCells(
      PlanInspection.Result plan, PlanCells.Status status, String reason) {
    return new PlanInspection.Result(
        plan.status(),
        plan.reason(),
        plan.manifest(),
        new PlanCells.Result(status, reason, List.of()));
  }

  private static BufferedImage paintPreview(
      Path directory,
      Theme theme,
      PlanInspection.Result populated,
      PreviewScenario scenario,
      Dimension size) {
    StudioTheme.install(theme);
    var data = new PreviewData(new UnavailableLanguageServer(), false);
    var panel = new View3dPane(new TestScene(), ignored -> {});
    try {
      data.onPlanCells(cells -> {
        if (cells == null) panel.clearPlanCells();
        else panel.showPlanCells(cells);
      });
      data.onChange(() ->
          panel.showPlanState(data.summary(), data.details(), View3dPane.SliceNotice.DETAILS));
      panel.setMode(ViewMode.PLAN);
      panel.setSize(size);
      var planId = populated.manifest().planId();
      data.showPlan(
          directory.getParent(), PlanProvenance.fromInspection(planId, null, populated), populated);
      layoutTree(panel);
      assertKeyboardSelection(panel);
      if (!scenario.hasCells()) {
        var inspection = scenario.plan();
        data.showPlan(
            directory.getParent(),
            PlanProvenance.fromInspection(planId, null, inspection),
            inspection);
        layoutTree(panel);
        assertNull(panel.sliceView().selectedPlanCell());
        assertNull(selectedCellDetails(panel));
        assertNotNull(panel.planCellDetailsUnavailable());
        assertFalse(panel.readoutText().contains("Owner: floor"));
      }
      assertSourceState(panel, planId, PreviewTestHooks.reason(data));

      var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      try {
        panel.paint(graphics);
      } finally {
        graphics.dispose();
      }
      return image;
    } finally {
      panel.close();
    }
  }

  private static void assertSourceState(View3dPane panel, String planId, String reason) {
    var state = sourceState(panel);
    assertNotNull(state);
    assertTrue(state.getText().contains(CommandDefaults.shortId(planId)));
    assertFalse(state.getText().contains(planId));
    assertTrue(state.getToolTipText().contains(planId));
    assertTrue(
        state
            .getToolTipText()
            .contains("The world and design files may have changed since this plan was made."));
    if (!reason.isEmpty()) assertTrue(state.getToolTipText().contains(reason));
    assertNull(SwingUtilities.getAncestorOfClass(JScrollPane.class, state));
    assertTrue(state.getWidth() >= state.getPreferredSize().width);
    assertTrue(state.getHeight() > 0);
  }

  private static void assertKeyboardSelection(View3dPane panel) {
    panel.sliceView().getActionMap().get("RIGHT").actionPerformed(null);
    assertNotNull(panel.sliceView().selectedPlanCell());
    layoutTree(panel);
    var cellDetails = selectedCellDetails(panel);
    assertNotNull(cellDetails);
    assertTrue(cellDetails.isFocusable());
    assertTrue(cellDetails.getWidth() >= cellDetails.getPreferredSize().width);
    assertTrue(
        panel
            .sliceView()
            .getAccessibleContext()
            .getAccessibleDescription()
            .contains("Owner: floor"));
  }

  private static JLabel sourceState(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && "previewSourceState".equals(label.getName()))
        return label;
      if (child instanceof Container container) {
        var found = sourceState(container);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JButton selectedCellDetails(Container root) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JButton button
          && "scene.plan-cell-details".equals(button.getClientProperty("studio.actionId")))
        return button;
      if (child instanceof Container container) {
        var found = selectedCellDetails(container);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layoutTree(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layoutTree(child);
    }
  }
}
