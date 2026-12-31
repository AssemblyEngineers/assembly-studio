package org.assemblyengine.studio.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.SharedEngine;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.ConversionSession;
import org.assemblyengine.studio.workspace.WorkspaceWriters;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/// Opt in with AE_WORLD_TESTS=true, a format 2 Engine and a saved legacy fixture. The ordinary test
/// runtime still serves original sites.
@EnabledIfEnvironmentVariable(named = "AE_WORLD_TESTS", matches = "true")
@SharedEngine.OwnProcess
class RealWorldOpeningTest {
  @TempDir Path temp;
  private Path root;
  private Engine engine;
  private StudioPreferences preferences;
  private WorldConversion conversion;
  private DemoSite original;
  private WorldConversion.Layout reopening;

  @BeforeEach
  void copySite() throws IOException {
    var fixture = EarthworksSite.copyRequiredTo(temp.resolve("site"));
    root = fixture.site();
    engine = Engine.of(fixture.engine());
    preferences = fixture.preferences(temp.resolve("state"));
    original = WorldOpening.WORLDS.read(root, preferences);
    assertTrue(original.world().isEmpty());
    var session =
        new ConversionSession(
            preferences,
            CompletableFuture.completedFuture(true),
            new WorkspaceWriters(),
            layout -> reopening = layout);
    conversion = new WorldConversion(engine, root, new MutationRuns(), session);
  }

  private WorldInspection.World convert() throws IOException {
    String name;
    try (var review = WorldConversionDialog.CONVERT.prepare(conversion, "bay")) {
      var site = assertInstanceOf(WorldInspection.Convertible.class, review.inspection());
      name = site.name();
      var preview = review.preview().orElseThrow();
      assertEquals(name, preview.world());
      assertEquals("bay", preview.assembly());
      assertTrue(WorldConversionDialog.details(review).contains(preview.canonical()));
      assertTrue(review.refusals().isEmpty(), review.refusals()::toString);
      assertEquals("converted", review.confirm().report().orElseThrow().status());
    }
    var opened = WorldOpening.WORLDS.reopen(reopening, preferences);
    assertEquals(name, opened.name());
    var world = opened.world().orElseThrow();
    assertTrue(world.format().converted());
    assertEquals("bay", world.assembly().name());
    assertEquals(root, opened.root());
    assertTrue(opened.editorFiles().contains(Path.of("bay/assembly.ae")));
    return world;
  }

  @Test
  void editingAConvertedWorldEndsTheOpeningNotice() throws IOException {
    var world = convert();
    assertTrue(WorldConversion.undoAvailableOnOpen(engine, world));
    Files.writeString(root.resolve("bay/changed.ae"), "# A design edit\n");
    var edited = WorldOpening.WORLDS.read(root, preferences).world().orElseThrow();
    assertTrue(edited.format().converted());
    assertFalse(WorldConversion.undoAvailableOnOpen(engine, edited));
    try (var review = conversion.undo()) {
      assertFalse(review.refusals().isEmpty());
    }
  }

  @Test
  void reconversionAfterAnEditGetsItsOwnNotice() throws IOException {
    var first = convert();
    var state =
        SiteMemory.prepare(preferences.siteStatesDirectory(), new SiteScope(root, first)).store();
    assertTrue(state.needsConversionNotice(first.format()));
    assertTrue(WorldConversion.undoAvailableOnOpen(engine, first));
    assertTrue(state.claimConversionNotice(first.format()));
    assertFalse(state.claimConversionNotice(first.format()));
    assertFalse(state.needsConversionNotice(first.format()));
    state.rememberConversionNotice(first.format());
    SiteStateStore.flushWrites().join();

    try (var review = conversion.undo()) {
      assertEquals("restored", review.confirm().report().orElseThrow().status());
    }
    Files.writeString(root.resolve("changed.ae"), "# A site edit\n");
    var second = convert();
    var reopened =
        SiteMemory.prepare(preferences.siteStatesDirectory(), new SiteScope(root, second)).store();
    assertEquals(state.directory(), reopened.directory());
    assertNotEquals(
        first.format().declarationFingerprint(), second.format().declarationFingerprint());
    assertFalse(reopened.needsConversionNotice(first.format()));
    assertTrue(reopened.needsConversionNotice(second.format()));
    assertTrue(WorldConversion.undoAvailableOnOpen(engine, second));
    assertTrue(reopened.claimConversionNotice(second.format()));
    assertFalse(reopened.needsConversionNotice(second.format()));
  }

  @Test
  void undoRestoresTheOriginalSiteAndReopensItsDocuments() throws IOException {
    var header = Files.readString(root.resolve("site.ae"));
    var documents = original.editorFiles();
    convert();
    try (var review = WorldConversionDialog.UNDO.prepare(conversion, null)) {
      assertTrue(review.refusals().isEmpty(), review.refusals()::toString);
      assertEquals("restored", review.confirm().report().orElseThrow().status());
    }
    var opened = WorldOpening.WORLDS.reopen(reopening, preferences);
    assertTrue(opened.world().isEmpty());
    assertEquals(documents, opened.editorFiles());
    assertEquals(header, Files.readString(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve("world.ae")));
  }

  @Test
  void openingTheAssemblyStartsServeWithTheInspectedWorld() throws IOException {
    var world = convert();
    var assembly = root.resolve("bay");
    var selected = WorldOpening.WORLDS.read(assembly, preferences);
    assertTrue(world.sameScope(selected.world().orElseThrow()));
    var session = new LanguageServerSession();
    try {
      new SiteScope(selected).connect(session, engine);
      assertTimeoutPreemptively(
          Duration.ofSeconds(90),
          () -> {
            while (session.state() == LanguageServer.State.RELOADING) Thread.sleep(50);
          });
      assertEquals(LanguageServer.State.READY, session.state(), session.exit()::toString);
      assertEquals(root, session.connection().orElseThrow().site());
      assertTrue(world.sameScope(session.world().orElseThrow()));
    } finally {
      session.close();
      assertTrue(LiveLanguageServer.awaitSite(root, Duration.ofSeconds(30)));
    }
  }

  @Test
  void scopedPlanIsReadableFromTheConvertedWorld() throws IOException {
    var world = convert();
    var store = root.resolve(".ae-world");
    var snapshot = EarthworksSite.digest(store.resolve("snapshots"));
    var registry = EarthworksSite.digest(store.resolve("registry"));
    var invocation =
        PlanGeneration.invocation(
            engine.executable(), root, snapshot, registry, "", world.format());
    var report = new PlanGeneration(world).run(invocation.with(engine));
    var plan = assertInstanceOf(CommandReport.Plan.class, report.observation(), report::summary);
    var finished = assertInstanceOf(PlanEvents.Finished.class, plan.result(), report::summary);
    assertEquals(".ae-world/plans/" + finished.planId(), finished.path());
    assertEquals(List.of(finished.planId()), PlanInspection.discover(world.format()).planIds());
    var result = PlanInspection.inspect(world.format(), finished.planId());
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertFalse(result.manifest().historical());
    assertEquals(finished.planId(), result.manifest().planId());
  }
}
