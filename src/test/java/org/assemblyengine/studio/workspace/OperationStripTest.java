package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.OperationFollowThrough.ComparisonFailure;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.OperationFollowThrough.State;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OperationStripTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void rollbackComparisonShowsTheComparisonOnlyRetry(Theme theme) throws Exception {
    var capture = new FutureTask<>(() -> captureRetry(theme));
    SwingUtilities.invokeAndWait(capture);
    var folder = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
    assertTrue(
        ImageIO.write(
            capture.get(),
            "png",
            folder.resolve("rollback-retry-" + theme.id() + ".png").toFile()));
  }

  private static BufferedImage captureRetry(Theme theme) {
    StudioTheme.install(theme);
    var site = DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath());
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      var view = new WorkspaceView(site);
      try {
        return captureRetry(view);
      } finally {
        view.dispose();
      }
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static BufferedImage captureRetry(WorkspaceView view) {
    var desk = (StudioDesk) view.dockHost();
    var operation =
        new Operation(
            false,
            "sandbox",
            List.of(),
            List.of("r-000000000002"),
            Path.of("/bin/ae"),
            Path.of("/sites/rail-yard"));
    String snapshot = "ab".repeat(32);
    desk.operationChanged(
        new State(
            operation, Phase.VERIFYING, snapshot, List.of(), "Comparing rollback positions."));
    var strip = StudioDeskTest.find(view, OperationStrip.class, "operationProgress");
    assertNotNull(strip);
    assertNull(StudioDeskTest.find(strip, JButton.class, "operation.verify"));
    desk.operationChanged(
        new State(
            operation,
            Phase.COMPARISON_FAILED,
            snapshot,
            List.of(),
            OperationStatusText.comparisonFailed(operation, ComparisonFailure.TIMEOUT)));
    var retry = StudioDeskTest.find(strip, JButton.class, "operation.verify");
    assertNotNull(retry);
    assertEquals("Retry rollback comparison", retry.getAccessibleContext().getAccessibleName());
    return paint(strip);
  }

  private static BufferedImage paint(OperationStrip strip) {
    strip.setSize(960, strip.getPreferredSize().height);
    strip.doLayout();
    for (var component : strip.getComponents()) component.doLayout();
    var image = new BufferedImage(strip.getWidth(), strip.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      strip.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }
}
