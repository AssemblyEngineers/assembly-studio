package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the pinned engine for real: a plan, a default render, then a moved camera from the render
/// panel. Skipped when the Earthworks fixture, the pinned runtime or the terrain asset archive is
/// missing.
class RenderCameraLiveTest {
  private static final String ORBIT_RIGHT = "render.orbit-right";

  @TempDir Path temp;

  private Path site;
  private SiteScope scope;
  private Engine engine;
  private Path archive;
  private String plan;
  private RenderPanel panel;

  @BeforeEach
  void prepare() throws Exception {
    archive = RealTerrainFixture.archive();
    assumeTrue(Files.isRegularFile(archive), RealTerrainFixture.instructions());
    var earthworks = EarthworksSite.copyTo(temp.resolve("site"));
    site = earthworks.site();
    engine = Engine.of(earthworks.engine());
    WorldServeFixture.convert(engine.executable(), site);
    scope = WorldServeFixture.scope(engine.executable(), site);
    plan = makePlan();
    renderDefault();
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var created = new RenderPanel(null, id -> {});
          created.useWorld(scope.world());
          created.onCameraRun(
              new RenderCameraRuns(
                  scope, () -> Optional.of(engine), () -> archive, new SiteCommandOwnership()));
          return created;
        });
  }

  @AfterEach
  void close() throws Exception {
    if (panel == null) return;
    edt(() -> {
      panel.close();
      return null;
    });
  }

  @Test
  void movingTheCameraDrawsTheCameraImageBesideTheDefaultImage() throws Exception {
    var renders = site.resolve(".ae-world/plans").resolve(plan).resolve("renders");
    byte[] defaultImage = Files.readAllBytes(renders.resolve("iso.after.png"));
    edt(() -> panel.showPlan(plan)).get(30, TimeUnit.SECONDS);
    await(() -> panel.cameraUnavailable(ORBIT_RIGHT) == null);

    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> details().contains("Moved camera: orbit 15°, tilt 0°, distance 100%"));

    assertTrue(Files.isRegularFile(renders.resolve("iso.after.camera.png")));
    assertArrayEquals(
        defaultImage, Files.readAllBytes(renders.resolve("iso.after.png")), "default image moved");
    assertNull(edt(() -> find(panel, "renderLoadFailure")), "the panel shows a failure");
    assertTrue(edt(() -> details().contains("--orbit")), "the effective command is shown");
    assertTrue(edt(() -> details().contains("PNG SHA-256: sha256:")), "the image was read back");
    var index = Json.parse(Files.readString(renders.resolve("renders.json")));
    assertTrue(index.toString().contains("camera"), "the engine recorded the camera");

    // Reset shows the default image again and runs nothing.
    edt(() -> {
      panel.runCamera("render.reset-camera");
      return null;
    });
    await(() -> !details().contains("Moved camera"));
    assertArrayEquals(
        defaultImage, Files.readAllBytes(renders.resolve("iso.after.png")), "default image moved");
  }

  @Test
  void aBrokenRendersFolderIsRefusedInPlainWords() throws Exception {
    var renders = site.resolve(".ae-world/plans").resolve(plan).resolve("renders");
    edt(() -> panel.showPlan(plan)).get(30, TimeUnit.SECONDS);
    await(() -> panel.cameraUnavailable(ORBIT_RIGHT) == null);
    // A listed image that is gone breaks a rule of the folder, which a default run would repair.
    Files.delete(renders.resolve("top.after.png"));

    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> find(panel, "renderLoadFailure") != null);
    var banner = find(panel, "renderLoadFailure");
    assertTrue(says(banner, "The camera was not moved"), "plain words");
    assertTrue(edt(() -> details().contains("AE7002")), "the finding stays visible");
    assertFalse(Files.exists(renders.resolve("iso.after.camera.png")));
    assertTrue(Files.isRegularFile(renders.resolve("iso.after.png")));
  }

  private String makePlan() throws Exception {
    var snapshot = digest(EarthworksSite.inputFile(site.resolve(".ae-world/snapshots")));
    var registry = digest(EarthworksSite.inputFile(site.resolve(".ae-world/registry")));
    var invocation =
        PlanGeneration.invocation(engine.executable(), site, snapshot, registry, "", scope.world())
            .with(engine);
    var report = new PlanGeneration(scope.inspection()).run(invocation);
    var planned = assertInstanceOf(CommandReport.Plan.class, report.observation(), report::summary);
    return assertInstanceOf(PlanEvents.Finished.class, planned.result(), report::summary).planId();
  }

  private void renderDefault() {
    for (var view : List.of("iso", "top")) {
      var invocation =
          RenderGeneration.invocation(
                  engine.executable(), site, plan, archive.toString(), view, "after")
              .inWorld(scope.inspection())
              .with(engine);
      var outcome = new RenderGeneration().runOutcome(invocation);
      assertTrue(outcome.rendered(), outcome.report().summary());
    }
  }

  private static String digest(Path file) {
    return file.getFileName().toString().replace(".json", "");
  }

  private String details() {
    return ((JTextArea) find(panel, "renderDetails")).getText();
  }

  private static void await(Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < deadline) {
      if (edt(condition)) return;
      Thread.sleep(50);
    }
    fail("Timed out waiting for the render panel");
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

  private static boolean says(Component root, String words) {
    if (root instanceof javax.swing.JLabel label
        && label.getText() != null
        && label.getText().contains(words)) return true;
    if (root instanceof javax.swing.text.JTextComponent text && text.getText().contains(words))
      return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (says(child, words)) return true;
    return false;
  }
}
