package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The plan and finding layers drawn by the renderer in each theme: over the built-in scene, as a
/// demo site shows them, and over the demo's own recorded plan and floating fence. The screenshots
/// are for looking at; the assertions say each layer reaches the screen at all.
class LayersScreenshotTest {
  private static final Path DEMO = Path.of("..", "demo", "sites", "neotrains-east");

  private static int differing(BufferedImage a, BufferedImage b) {
    int count = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) count++;
    return count;
  }

  /// Paints until the view differs from `before` by at least `pixels`, since the frame that holds a
  /// layer arrives some frames after the layer is built.
  private static BufferedImage paintUntilDiffers(View3dPane pane, BufferedImage before, int pixels)
      throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var image = View3dPaneTest.paint(pane);
    while (differing(before, image) <= pixels && System.nanoTime() < deadline) {
      Thread.sleep(20);
      image = View3dPaneTest.paint(pane);
    }
    return image;
  }

  private static void await(java.util.function.BooleanSupplier ready) throws InterruptedException {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
    assertTrue(ready.getAsBoolean(), "the layer was built");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void bothLayersOverTheBuiltInSceneInEachTheme(Theme theme) throws Exception {
    var scene = new LayeredScene(new TestScene());
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      pane[0].frameCamera(new Camera(16, 2, 6, Math.toRadians(150), Math.toRadians(40), 26));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var plain = View3dPaneTest.paint(pane[0]);

      // A plan that writes a floor over the ground and a doorway through the brick tower, and
      // clears a row of the stone base.
      var cells = new ArrayList<PlanLayer.Cell>();
      for (int x = 13; x < 22; x++)
        for (int z = 2; z < 6; z++) cells.add(new PlanLayer.Cell(x, 1, z, PlanLayer.Kind.WRITE));
      for (int y = 1; y < 4; y++) cells.add(new PlanLayer.Cell(8, y, 8, PlanLayer.Kind.CLEAR));
      for (int x = 2; x < 6; x++) cells.add(new PlanLayer.Cell(x, 2, 2, PlanLayer.Kind.CLEAR));
      scene.plan().load("p-sample", () -> new PlanLayer.Loaded(cells, false, null));
      await(() -> scene.plan().state() != null && !scene.plan().meshes().isEmpty());
      var withPlan = paintUntilDiffers(pane[0], plain, 800);
      View3dPaneTest.write(withPlan, "view3d-plan-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(differing(plain, withPlan) > 800, "the plan's boxes reach the screen");

      scene
          .findings()
          .show(
              List.of(
                  new FindingLayer.Marker(0, "error", List.of(new FindingLayer.Cell(16, 1, 3))),
                  new FindingLayer.Marker(1, "warning", List.of(new FindingLayer.Cell(19, 1, 4))),
                  new FindingLayer.Marker(2, "info", List.of(new FindingLayer.Cell(14, 1, 2))),
                  // Inside the brick tower, where a wall hides it from this side.
                  new FindingLayer.Marker(3, "error", List.of(new FindingLayer.Cell(8, 4, 9)))));
      await(() -> !scene.findings().meshes().isEmpty());
      var both = paintUntilDiffers(pane[0], withPlan, 300);
      View3dPaneTest.write(both, "view3d-layers-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(differing(withPlan, both) > 300, "the finding markers reach the screen");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
      scene.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theDemosRecordedPlanAndFloatingFenceInEachTheme(Theme theme) throws Exception {
    var read =
        PlanCellFiles.read(DEMO.resolve(".ae").resolve("plans").resolve("p-6078b9ce6df0ac89"));
    var cells = new ArrayList<PlanLayer.Cell>();
    for (var change : read.cells())
      cells.add(
          new PlanLayer.Cell(
              change.x(),
              change.y(),
              change.z(),
              change.kind() == PlanCellFiles.Kind.REMOVED
                  ? PlanLayer.Kind.CLEAR
                  : PlanLayer.Kind.WRITE));
    var markers = new ArrayList<FindingLayer.Marker>();
    var site = DemoSite.open(DEMO);
    var findings = Findings.of(site, Findings.Source.LIVE_AND_PLAN);
    for (int i = 0; i < findings.size(); i++) {
      var finding = findings.get(i);
      if (finding.cells().isEmpty()) continue;
      markers.add(
          new FindingLayer.Marker(
              i,
              finding.severity(),
              finding.cells().cells().stream()
                  .map(c -> new FindingLayer.Cell(c.x(), c.y(), c.z()))
                  .toList()));
    }
    assertTrue(!markers.isEmpty(), "the demo has a finding with cells");

    var scene = new LayeredScene(new TestScene());
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      // Where the plan is, which the built-in scene is not near.
      pane[0].frameCamera(new Camera(120, 64, -34, Math.toRadians(150), Math.toRadians(45), 90));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var plain = View3dPaneTest.paint(pane[0]);
      scene.plan().load("p-004b639a", () -> new PlanLayer.Loaded(cells, false, null));
      scene.findings().show(markers);
      await(() ->
          scene.plan().state() != null
              && !scene.plan().meshes().isEmpty()
              && !scene.findings().meshes().isEmpty());
      var drawnLayers = paintUntilDiffers(pane[0], plain, 1500);
      View3dPaneTest.write(
          drawnLayers, "view3d-demo-layers-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(
          differing(plain, drawnLayers) > 1500,
          "the demo's plan and floating fence reach the screen");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
      scene.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void recordedAnnotationPinsInEachTheme(Theme theme) throws Exception {
    var notes =
        org.assemblyengine.studio.proposal.Annotations.parse(
            java.nio.file.Files.readString(
                DEMO.getParent().getParent().resolve("annotations/neotrains-east.json")));
    try (var recorded = org.assemblyengine.studio.demo.DemoScene.open(DEMO);
        var scene = new LayeredScene(recorded)) {
      await(() -> !recorded.meshes().isEmpty());
      var pane = new View3dPane[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        pane[0] = View3dPaneTest.sized(scene);
        pane[0].moveTo(org.assemblyengine.studio.demo.DemoScene.home());
      });
      try {
        View3dPaneTest.awaitFrame(pane[0]);
        var plain = View3dPaneTest.paint(pane[0]);
        scene.annotations().show(notes);
        await(() -> !scene.annotationMeshes().isEmpty());
        var withPins = paintUntilDiffers(pane[0], plain, 40);
        View3dPaneTest.write(withPins, "view3d-annotations-" + theme.id());
        assertTrue(differing(plain, withPins) > 40, "annotation pins reach the 3D view");
      } finally {
        SwingUtilities.invokeAndWait(pane[0]::close);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void annotationPinsKeepTheirVisibleSizeAtDistancesTwoFiftyAndFiveHundred(Theme theme)
      throws Exception {
    try (var scene = new LayeredScene(new TestScene())) {
      scene
          .annotations()
          .show(
              org.assemblyengine.studio.proposal.Annotations.parse(
                  """
                  {"version":1,"annotations":[
                    {"id":"a1","at":[8,4,9],"note":"Inside the tower","status":"open"}
                  ]}
                  """));
      await(() -> !scene.annotationMeshes().isEmpty());
      var pane = new View3dPane[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        pane[0] = View3dPaneTest.sized(scene);
      });
      try {
        View3dPaneTest.awaitFrame(pane[0]);
        int fill = StudioTheme.color("accent-text").getRGB();
        int radius = StudioTheme.px("annotation-pin-radius");
        int height = StudioTheme.px("annotation-pin-height");
        int stroke = StudioTheme.px("stroke-selection");
        for (int distance : new int[] {2, 50, 500}) {
          long before = pane[0].framesDrawn();
          SwingUtilities.invokeAndWait(
              () -> pane[0].moveTo(new Camera(8.5, 4.5, 9.5, 1.0, 0.5, distance)));
          View3dPaneTest.awaitFrames(pane[0], before + 1);
          var image = View3dPaneTest.paint(pane[0]);
          var bounds = pinBounds(image, fill, height);
          // The frame is multisampled, so the pin's outermost pixel on each side blends with what
          // lies behind it and is no longer the exact fill: one pixel more each way than before.
          assertTrue(
              bounds.width >= 2 * (radius - stroke) - 4,
              "the pin has a clearly visible width at distance " + distance + ": " + bounds);
          assertTrue(
              bounds.height >= height - 3 * stroke - 4,
              "the pin has a clearly visible height at distance " + distance + ": " + bounds);
          assertTrue(
              bounds.width <= 2 * radius + 2 && bounds.height <= height + 2,
              "the pin stays screen-sized even at distance " + distance + ": " + bounds);
          View3dPaneTest.write(image, "view3d-annotation-distance-" + distance + "-" + theme.id());
        }
      } finally {
        SwingUtilities.invokeAndWait(pane[0]::close);
      }
    }
  }

  private static java.awt.Rectangle pinBounds(BufferedImage image, int color, int height) {
    int left = image.getWidth();
    int right = -1;
    int top = image.getHeight();
    int bottom = -1;
    int centerX = image.getWidth() / 2;
    int centerY = image.getHeight() / 2;
    for (int y = centerY - 2 * height; y <= centerY + height; y++) {
      for (int x = centerX - height; x <= centerX + height; x++) {
        if (image.getRGB(x, y) != color) continue;
        left = Math.min(left, x);
        right = Math.max(right, x);
        top = Math.min(top, y);
        bottom = Math.max(bottom, y);
      }
    }
    return right < left
        ? new java.awt.Rectangle()
        : new java.awt.Rectangle(left, top, right - left + 1, bottom - top + 1);
  }
}
