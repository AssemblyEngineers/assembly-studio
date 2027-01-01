package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitEnabled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.ReceiptNote;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.WorldOpening;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/// The workspace's normal archive commands, with a synthetic saved world and texture pack.
class SceneArchiveIntegrationTest {
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String BLOCK_LIST =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String ASSETS =
      "sha256:5bfeac6b3091e878888dc76a9d6ba78ac96998845f80141e872b24f561524db5";
  private static final String PLAN = "p-49bcd844612d72ac";
  private static final int STONE_RGBA = 0x7D7D7DFF;
  private static final Path RESOURCES = TestEngine.projectRoot().resolve("app/src/test/resources");

  @TempDir Path temp;

  @Test
  void previewAndRenderShareChoicesWithoutRetargetingAnOpenReview() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "The pinned Engine is required");
    var root = syntheticSite();
    var archive =
        Files.copy(
            RESOURCES.resolve("org/assemblyengine/studio/view3d/scene-tiles/assets.zip"),
            temp.resolve("Synthetic textures.zip"));
    var replacement = Files.copy(archive, temp.resolve("Builder's second textures.zip"));
    var preferences = new StudioPreferences(temp.resolve("preferences/studio.properties"));
    preferences.setSiteTrust(root, true);
    preferences.setEnginePath(engine);
    WorldServeFixture.convert(engine, root);
    var scope = WorldServeFixture.scope(engine, root);
    var id = plan(Engine.of(engine), scope.inspection());
    var defaults =
        CommandTestHooks.loadDefaults(scope, preferences, null, null, Set.of(CommandForm.RENDER));
    assertEquals(List.of(id), defaults.plans().ids());
    var site = DemoSite.openWorld(scope.inspection());
    var session = (LanguageServerSession) site.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site).changeTheme(theme -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitResponsive(session, 30);
      session
          .setContext(Change.select(SNAPSHOT), Change.select(BLOCK_LIST))
          .get(30, TimeUnit.SECONDS);
      var store =
          AssetArchiveStore.forSite(preferences, root, site.world().orElseThrow().format().world());
      verifyHandoff(view, defaults, store, archive, replacement);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_WORLD_TESTS", matches = "true")
  void aConvertedCopyOpensItsTerrainPlansRendersAndInspection() throws Exception {
    var root = syntheticSite();
    copyHistory(root);
    var engine = Engine.of(TestEngine.runtime().resolve("ae"));
    var preferences = new StudioPreferences(temp.resolve("preferences/studio.properties"));
    preferences.setSiteTrust(root, true);
    preferences.setEnginePath(engine.executable());
    var session =
        new ConversionSession(
            preferences,
            CompletableFuture.completedFuture(true),
            new WorkspaceWriters(),
            ignored -> {});
    var conversion = new WorldConversion(engine, root, new MutationRuns(), session);
    try (var review = conversion.convert("bay")) {
      assertTrue(review.refusals().isEmpty(), review.refusals()::toString);
      var outcome = review.confirm();
      assertEquals("converted", outcome.report().orElseThrow().status());
    }
    var site = WorldOpening.WORLDS.read(root.resolve("bay"), preferences);
    var world = site.world().orElseThrow();
    assertTrue(world.sameScope(WorldOpening.WORLDS.read(root, preferences).world().orElseThrow()));
    var id = plan(engine, world);
    renderAndReview(engine, world, id);
    var display = SiteArtifactReads.PlanDisplay.read(new SiteScope(site), id);
    assertEquals(
        PlanInspection.Status.UNVERIFIED, display.plan().status(), display.plan().reason());
    assertEquals(
        InspectionRecordInspection.Status.UNVERIFIED,
        display.record().status(),
        display.record().reason());
    var catalog = SiteArtifacts.read(world.format(), "sandbox");
    assertEquals(2, catalog.plans().size());
    var applied =
        catalog.plans().stream().filter(SiteArtifacts.Plan::applied).findFirst().orElseThrow();
    assertEquals(PLAN, applied.id());
    assertTrue(applied.historical());
    var receiptId = catalog.receipts().getFirst().id();
    var receipt = ReceiptInspection.inspect(world.format(), receiptId);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, receipt.status(), receipt.reason());
    assertEquals(PLAN, receipt.receipt().planId());
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site).changeTheme(theme -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitResponsive(site.lsp(), 30);
      awaitWorld(view, false);
      showChanges(view, id, display.plan());
      edt(() -> view.view3dPane().renders().showPlan(id)).get(20, TimeUnit.SECONDS);
      assertEquals(id, edt(() -> view.view3dPane().renders().selectedPlanId()));
      showChanges(view, PLAN, PlanInspection.inspect(world.format(), PLAN));
      SwingUtilities.invokeAndWait(() -> view.openReceipt(receiptId));
      assertEquals(receiptId, edt(view::selectedReceiptId));
      assertTrue(edt(() -> PlanTestHooks.isReceiptShowing(view.planPane())));
      openReview(view, root);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openReview(WorkspaceView view, Path root) throws Exception {
    var proposals = ReviewTestHooks.proposals(view.proposals());
    var turn = edt(proposals::prepareAgentTurn).get(20, TimeUnit.SECONDS);
    var file = root.resolve("bay/floor.ae");
    Files.writeString(file, Files.readString(file) + "\n# Review this change\n");
    edt(() -> proposals.finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    assertTrue(edt(proposals::isOpen));
    var review = edt(() -> proposals.pane().review());
    assertEquals(
        List.of("bay/floor.ae"), review.files().stream().map(fileDiff -> fileDiff.path()).toList());
    assertTrue(review.files().getFirst().after().contains("# Review this change"));
  }

  private static void showChanges(WorkspaceView view, String id, PlanInspection.Result plan)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.showInspectedPlan(id, plan));
    var layer =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () -> {
              while (true) {
                var state = edt(() -> view.sceneLayers().plan().state());
                if (state != null && id.startsWith(state.plan())) return state;
                Thread.sleep(20);
              }
            });
    assertTrue(layer.added() + layer.replaced() > 0, layer::failure);
    assertTrue(
        layer.changes().groups().stream().anyMatch(group -> "bay.floor".equals(group.element())));
  }

  private static void copyHistory(Path root) throws IOException {
    var source = RESOURCES.resolve("contracts/plan-directory/one-box");
    Files.copy(source.resolve("floor.ae"), root.resolve("floor.ae"));
    for (var file : List.of("manifest.json", "registry.json", "order.json", "cells/c.0.0.json"))
      copySaved(source, root, ".ae/plans/" + PLAN + "/" + file);
    var applied = RESOURCES.resolve("contracts/receipt-store/applied");
    for (var file : List.of("receipt.json", "request.json"))
      copySaved(applied, root, "receipts/r-000000000001/" + file);
    // The applied receipt names this manifest and chunk. The fixture's extra notes file is
    // unrelated.
    var index = RESOURCES.resolve("ownership-index/unknown-file");
    copySaved(index, root, "index/manifest.json");
    copySaved(index, root, "index/minecraft/overworld/r.0.0/c.0.0.own");
  }

  private static void copySaved(Path source, Path root, String path) throws IOException {
    var file = root.resolve(path);
    Files.createDirectories(file.getParent());
    Files.copy(source.resolve(path), file);
  }

  private static String plan(Engine engine, WorldInspection.World world) {
    var invocation =
        PlanGeneration.invocation(
            engine.executable(), world.format().root(), SNAPSHOT, BLOCK_LIST, "", world.format());
    var report = new PlanGeneration(world).run(invocation.with(engine));
    var plan = assertInstanceOf(CommandReport.Plan.class, report.observation(), report::summary);
    return assertInstanceOf(PlanEvents.Finished.class, plan.result(), report::summary).planId();
  }

  private static void renderAndReview(Engine engine, WorldInspection.World world, String id) {
    var root = world.format().root();
    var assets = RESOURCES.resolve("org/assemblyengine/studio/view3d/scene-tiles/assets.zip");
    var render =
        RenderGeneration.invocation(
                engine.executable(), root, id, assets.toString(), "iso", "change")
            .inWorld(world)
            .with(engine);
    var outcome = new RenderGeneration().runOutcome(render);
    assertTrue(outcome.rendered(), outcome.report()::summary);
    var images = RenderInspection.inspect(world.format(), id);
    var entry =
        assertInstanceOf(
            RenderInspection.Rendered.class, images.entries().getFirst(), images::reason);
    var image = RenderImage.read(world.format(), id, entry);
    assertEquals(RenderImage.Status.UNVERIFIED, image.status(), image.reason());
    var path = ".ae-world/plans/" + id + "/renders/" + entry.filename();
    var hash = InspectionRecordInspection.worldImageFingerprint(world.format(), path).orElseThrow();
    var note =
        ReceiptNote.invocation(
                engine.executable(), root, id, "builder", List.of(path), false, world)
            .with(engine);
    new ReceiptNote(List.of(new InspectionRecordInspection.Render(path, hash))).run(note);
  }

  private static void verifyHandoff(
      WorkspaceView view,
      CommandDefaults defaults,
      AssetArchiveStore store,
      Path archive,
      Path replacement)
      throws Exception {
    var untextured = awaitWorld(view, false);
    var panel = edt(() -> renderForm(view, defaults, replacement));
    try {
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert(button(panel, "renderAllRun"));
        assertTrue(view.localScene().offeringAssets());
        view.localScene().chooseWith(() -> Optional.of(archive));
        view.run("scene.choose-assets");
      });
      var textured = awaitWorld(view, true);
      assertTrue(untextured.isClosed());
      assertStoneInAtlas(textured);
      awaitEnabled(edt(() -> button(panel, "renderAllRun")));
      assertReviewedArchive(panel, defaults.scope().inspection(), archive);

      SwingUtilities.invokeAndWait(() -> view.run("scene.clear-assets"));
      var cleared = awaitWorld(view, false);
      assertTrue(textured.isClosed());
      assertReviewedArchive(panel, defaults.scope().inspection(), archive);
      assertEquals(Optional.empty(), store.read());
      SwingUtilities.invokeAndWait(() -> button(panel, "renderAllAssetsChoose").doClick(0));

      var updated = awaitWorld(view, true);
      assertTrue(cleared.isClosed());
      assertStoneInAtlas(updated);
      assertReviewedArchive(panel, defaults.scope().inspection(), replacement);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Optional.of(replacement), view.localScene().selectedArchive());
        assertFalse(view.localScene().offeringAssets());
      });
      assertEquals(Optional.of(replacement), store.read());
      assertFalse(Files.exists(defaults.site().resolve("asset-archives")));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static LocalCommandPanel renderForm(
      WorkspaceView view, CommandDefaults defaults, Path replacement) {
    var panel =
        PlanTestHooks.renderAllPanel(
            defaults.site(),
            () -> {},
            (site, plan) -> fail("Render must inspect the world plan"),
            commands -> fail("Changing the archive must not start a render"));
    PlanTestHooks.shareArchiveChoice(panel, view.localScene().archiveChoices());
    LocalCommandPanel.withEngine(panel, view.engines());
    LocalCommandPanel.withDefaults(panel, defaults);
    PlanTestHooks.archiveBrowser(
        panel,
        new FileBrowser() {
          public Optional<Path> folder(Component parent, String title, String result, Path start) {
            return fail("Render chooses an archive file");
          }

          public Optional<Path> file(
              Component parent, String title, String result, Path start, String extension) {
            return Optional.of(replacement);
          }
        });
    return panel;
  }

  private static void assertReviewedArchive(
      LocalCommandPanel panel, WorldInspection.World world, Path archive) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(Buttons.acts(button(panel, "renderAllRun")));
      var commands = PlanTestHooks.invocations(panel);
      assertEquals(2, commands.size());
      for (var invocation : commands) {
        assertTrue(world.sameScope(invocation.world()));
        assertEquals(archive.toString(), invocation.arguments().get(4));
      }
    });
  }

  private static JButton button(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container nested) {
        var found = button(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void assertStoneInAtlas(TileStreamer streamer) {
    var atlas = streamer.atlas();
    assertTrue(atlas.lineage().startsWith(ASSETS + "@"), atlas.lineage());
    var pixels = atlas.rgba().duplicate().order(ByteOrder.BIG_ENDIAN);
    assertTrue(
        IntStream.range(0, atlas.filled() * atlas.width())
            .anyMatch(pixel -> pixels.getInt(pixel * Integer.BYTES) == STONE_RGBA),
        "the synthetic stone texture reached the atlas");
  }

  private Path syntheticSite() throws IOException {
    var source = RESOURCES.resolve("contracts/plan-directory/one-box");
    var root = Files.createDirectory(temp.resolve("Synthetic site")).toRealPath();
    Files.copy(source.resolve("site.ae"), root.resolve("site.ae"));
    copyInput(source, root, "snapshots", SNAPSHOT);
    copyInput(source, root, "registry", BLOCK_LIST);
    return root;
  }

  private static void copyInput(Path source, Path root, String folder, String digest)
      throws IOException {
    var directory = Path.of(".ae", folder);
    var file = directory.resolve(digest + ".json");
    Files.createDirectories(root.resolve(directory));
    Files.copy(source.resolve(file), root.resolve(file));
  }

  private static TileStreamer awaitWorld(WorkspaceView view, boolean textured) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    do {
      var current = edt(() -> view.localScene().streamer());
      if (current.isPresent() && hasWorld(current.get(), textured)) return current.get();
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    throw new AssertionError(
        "Timed out waiting for " + (textured ? "textured" : "untextured") + " terrain");
  }

  private static boolean hasWorld(TileStreamer streamer, boolean textured) {
    var meshes = streamer.meshes();
    if (meshes.isEmpty()) return false;
    return meshes.stream()
        .flatMapToInt(mesh -> {
          var vertices = mesh.vertices();
          return IntStream.range(0, mesh.quadCount())
              .map(quad ->
                  vertices.getShort(
                      quad * VertexLayout.BYTES_PER_QUAD + VertexLayout.OFFSET_FLAGS));
        })
        .filter(flags -> (flags & VertexLayout.FLAG_BACKSTOP) == 0)
        .anyMatch(flags -> ((flags & VertexLayout.FLAG_UNTEXTURED) == 0) == textured);
  }
}
