package org.assemblyengine.studio.workspace;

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
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

class PlanPreviewScreenshotTest {
  @Test
  void selectedPlanStatesInEveryThemeAndSize() throws Exception {
    Path plans =
        Path.of(getClass().getResource("/contracts/plan-directory/one-box/.ae/plans").toURI());
    Path directory;
    try (var stream = Files.newDirectoryStream(plans)) {
      directory = stream.iterator().next();
    }
    var populated = PlanInspection.inspectDirectory(directory);
    assertEquals(PlanCells.Status.AVAILABLE, populated.cells().status());
    var empty =
        new PlanInspection.Result(
            populated.status(),
            populated.reason(),
            populated.manifest(),
            new PlanCells.Result(PlanCells.Status.AVAILABLE, "Available", List.of()));
    var refused =
        new PlanInspection.Result(
            populated.status(),
            populated.reason(),
            populated.manifest(),
            new PlanCells.Result(
                PlanCells.Status.LIMIT_EXCEEDED,
                "Plan exceeds the preview cell limit.",
                List.of()));
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      for (var state : List.of("populated", "empty", "refused")) {
        for (var size :
            List.of(new Dimension(720, 480), new Dimension(480, 320), new Dimension(300, 480))) {
          var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
          SwingUtilities.invokeAndWait(() -> {
            StudioTheme.install(theme);
            var data = new PreviewData(new UnavailableLanguageServer(), false);
            var panel = new View3dPane(new TestScene(), ignored -> {});
            data.onPlanCells(cells -> {
              if (cells == null) panel.clearPlanCells();
              else panel.showPlanCells(cells);
            });
            data.onChange(() ->
                panel.showPlanState(
                    data.summary(), data.details(), View3dPane.SliceNotice.DETAILS));
            panel.setMode(ViewMode.PLAN);
            var result =
                state.equals("populated") ? populated : state.equals("empty") ? empty : refused;
            data.showPlan(directory.getParent(), populated.manifest().planId(), result);
            panel.setSize(size);
            layoutTree(panel);
            var sourceState = sourceState(panel);
            assertNotNull(sourceState);
            assertTrue(
                sourceState
                    .getText()
                    .contains(CommandDefaults.shortId(populated.manifest().planId())));
            assertFalse(sourceState.getText().contains(populated.manifest().planId()));
            assertTrue(sourceState.getToolTipText().contains(populated.manifest().planId()));
            assertTrue(
                sourceState
                    .getToolTipText()
                    .contains(
                        "The world and design files may have changed since this plan was made."));
            if (!data.reason().isEmpty())
              assertTrue(sourceState.getToolTipText().contains(data.reason()));
            assertNull(
                SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, sourceState));
            assertTrue(sourceState.getWidth() >= sourceState.getPreferredSize().width);
            assertTrue(sourceState.getHeight() > 0);
            if (state.equals("populated")) {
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
            var graphics = image.createGraphics();
            panel.paint(graphics);
            graphics.dispose();
            panel.close();
          });
          ImageIO.write(
              image,
              "png",
              output
                  .resolve(
                      "plan-preview-"
                          + theme.name().toLowerCase()
                          + "-"
                          + state
                          + "-"
                          + size.width
                          + "x"
                          + size.height
                          + ".png")
                  .toFile());
        }
      }
    }
  }

  private static javax.swing.JLabel sourceState(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JLabel label && "previewSourceState".equals(label.getName()))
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
