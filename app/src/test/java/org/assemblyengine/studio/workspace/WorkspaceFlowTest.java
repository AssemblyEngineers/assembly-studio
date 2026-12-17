package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.FakeServers;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/// The toolbar follows files that appear on disk, with no command run and no engine connection.
class WorkspaceFlowTest {
  private static final String DIGEST = "a".repeat(64);
  private static final String PLAN = "p-0123456789abcdef";
  @TempDir Path site;
  @RegisterExtension final FakeServers servers = new FakeServers();

  @Test
  void toolbarAdvancesAsStoredFilesPlansRendersAndReceiptsAppear() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    var view = openLocalWorkspaceWithEngine();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspaceFetchWorld");
      assertFalse(button(view, "workspacePlanAgain").isVisible());
      assertFalse(button(view, "workspaceRender").isVisible());
      assertFalse(button(view, "workspaceApply").isVisible());

      Files.createDirectories(site.resolve(".ae/manifests"));
      Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
      Files.createDirectories(site.resolve(".ae/registry"));
      Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
      awaitNext(view, "workspacePlanAgain");

      var plan = applicablePlan();
      awaitNext(view, "workspaceApply");
      assertTrue(button(view, "workspaceRender").isVisible());
      await(() -> APPLICABLE.equals(view.selectedPlanId()));
      assertToolbarReviewsPlanWithoutNavigating(view, plan);

      new ApplyReceiptFixture("r-000000000001", APPLICABLE, "sandbox").save(site);
      assertAppliedPlanOffersRollback(view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Opens with a selectable local engine while leaving file changes to the test.
  private WorkspaceView openLocalWorkspaceWithEngine() throws Exception {
    var engines = WorkspaceEngine.none();
    var runs = new MutationRuns();
    var created = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      created.set(
          new WorkspaceView(
              DemoSite.openLocal(site),
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines));
      engines.use(new Engine(site.resolve("ae")));
    });
    return created.get();
  }

  /// Apply targets the recorded plan from the toolbar without selecting it in the Plan pane.
  private static void assertToolbarReviewsPlanWithoutNavigating(WorkspaceView view, Path plan)
      throws Exception {
    var renders = Files.createDirectories(plan.resolve("renders"));
    ImageIO.write(
        new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB),
        "png",
        renders.resolve("iso.change.png").toFile());
    Files.writeString(renders.resolve("renders.json"), index());
    awaitNext(view, "workspaceApply");
    // Apply is open once the plan's files are read, and that is read off the event thread.
    await(() -> pressable(view, "workspaceApply"));
    SwingUtilities.invokeAndWait(() -> {
      view.clearInspectedPlan();
      var target = new AtomicReference<String>();
      view.configureMutationReview((root, prefs, owner, mode, id) -> {
        target.set(id);
        return () -> {};
      });
      button(view, "workspaceApply").doClick(0);
      assertEquals(APPLICABLE, target.get());
      assertNull(view.selectedPlanId(), "Toolbar review does not navigate the Plan tab");
    });
  }

  /// The toolbar and Plan pane share the Apply receipt, which becomes the rollback target.
  private static void assertAppliedPlanOffersRollback(WorkspaceView view) throws Exception {
    // The Plan pane learns of the Apply from the same read as the toolbar, so in the turn the
    // toolbar's Apply goes, the pane's is off for that plan too.
    var applied = PlanEvidence.applied("r-000000000001");
    await(() -> {
      if (primaryCount(view) != 0) return false;
      var pane = view.planPane();
      if (APPLICABLE.equals(pane.selectedPlanId()))
        BlockedButtons.assertInert((AbstractButton) find(view, "applyPlan"));
      assertEquals(applied, pane.applyReason(APPLICABLE, null));
      return true;
    });
    assertFalse(button(view, "workspacePlanAgain").isVisible());
    assertTrue(button(view, "workspaceRender").isVisible());
    await(() -> APPLICABLE.equals(view.planPane().selectedPlanId()));
    var reviewed = new AtomicReference<MutationReview.Mode>();
    SwingUtilities.invokeAndWait(() -> {
      BlockedButtons.assertInert((AbstractButton) find(view, "applyPlan"));
      assertEquals(applied, find(view, "applyPlan").getToolTipText());
      // Apply by the menu is refused with the same words.
      view.configureMutationReview((root, prefs, owner, mode, id) -> {
        assertEquals("r-000000000001", id, "Rollback targets the receipt of the selected plan");
        reviewed.set(mode);
        return () -> {};
      });
      view.run(CommandFlow.APPLY);
      assertNull(reviewed.get());
      // The next step it offers is to roll the Apply back.
      var next = find(view, "selectedPlanNext");
      assertTrue(next.getParent().isVisible());
      assertEquals("Roll back…", next.getText());
      next.doClick(0);
    });
    await(() -> reviewed.get() != null);
    assertEquals(MutationReview.Mode.ROLLBACK, reviewed.get());
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.selectedReceiptId(), "Review does not navigate the Plan tab");
      assertEquals(APPLICABLE, view.selectedPlanId());
    });
  }

  @Test
  void aDesignEditedAfterThePlanMakesPlanTheNextStepAgain() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    PlanConfirmationTest.writeManifest(site, PLAN, DIGEST, DIGEST, null, Instant.now());
    var engines = WorkspaceEngine.none();
    var runs = new MutationRuns();
    var created = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      created.set(
          new WorkspaceView(
              DemoSite.openLocal(site),
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines));
      engines.use(new Engine(site.resolve("ae")));
    });
    var view = created.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspaceApply");
      Files.setLastModifiedTime(
          site.resolve("site.ae"), FileTime.from(Instant.now().plusSeconds(60)));
      await(() -> "primary".equals(style(view, "workspacePlanAgain")));
      assertFalse("primary".equals(style(view, "workspaceRender")));
      assertNull(view.unavailableReason("plan.again"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The Plan pane leads with the current design: what its next plan would change, where Apply
  /// would send it, and the step to take. Saved plans and receipts follow as history.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void planPaneLeadsWithTheCurrentDesignAndWhereApplyWouldSendIt(Theme theme) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    var state = new AtomicReference<>(LanguageServer.State.READY);
    var view = stoppable(state, new java.util.concurrent.CopyOnWriteArrayList<>(), theme, true);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspacePlanAgain");
      await(() -> !view.planPane().planLead().sentence().isEmpty());
      SwingUtilities.invokeAndWait(() -> {
        var lead = view.planPane().planLead();
        assertTrue(lead.isVisible());
        assertEquals(view.currentDesignPlan().text(), lead.sentence());
        assertEquals("Apply asks for a server. None is chosen for this site.", lead.destination());
        assertEquals("Create plan…", lead.step().getText());
        assertTrue(Buttons.acts(lead.step()));
        assertFalse(
            find(view.planPane(), "selectedPlanCreate").isVisible(), "one Create plan button");
        // Compare, beside the history, says why it waits in text a reader can reach.
        var compare = find(view.planPane(), "planHistoryCompare");
        BlockedButtons.assertInert(compare);
        assertEquals(
            view.unavailableReason("plan.compare"),
            compare.getAccessibleContext().getAccessibleDescription());
      });
      ReviewScreenshotTest.shoot(
          "plan-pane-lead", theme, view.planPane(), new java.awt.Dimension(420, 520));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A plan is offered because the engine reports a design with no error. A stopped engine reports
  /// nothing, so Create plan goes from the toolbar and says why in the menus and the palette. The
  /// steps that work on saved files stay.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void createPlanWaitsForAnEngineThatIsStoppedOrStarting(Theme theme) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    var state = new AtomicReference<>(LanguageServer.State.READY);
    var listeners = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    var view = stoppable(state, listeners, theme, true);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspacePlanAgain");
      SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));

      for (var stopped :
          java.util.List.of(LanguageServer.State.STOPPED, LanguageServer.State.RELOADING)) {
        state.set(stopped);
        listeners.forEach(Runnable::run);
        await(() -> !pressable(view, "workspacePlanAgain"));
        String waits =
            stopped == LanguageServer.State.STOPPED
                ? "The engine is stopped. Restart it before creating a plan."
                : "The engine is starting.";
        ReviewScreenshotTest.shoot(
            "toolbar-plan-waits-" + stopped.name().toLowerCase(java.util.Locale.ROOT),
            theme,
            view.workspaceToolbar(),
            new java.awt.Dimension(1200, 44));
        SwingUtilities.invokeAndWait(() -> {
          // The step keeps its place, so a restart neither empties the toolbar nor makes it
          // flicker. It cannot be pressed and says what it waits for.
          var step = button(view, "workspacePlanAgain");
          assertTrue(step.isVisible());
          assertEquals(waits, step.getToolTipText());
          assertEquals(waits, view.toolbarWaitReason("plan.again"));
          assertEquals(1, visibleSteps(view), "nothing else takes its place");
          assertEquals(
              stopped == LanguageServer.State.STOPPED
                  ? "The engine is stopped. Restart it before creating a plan."
                  : "The engine is starting.",
              view.unavailableReason("plan.again"));
          assertFalse(view.toolbarCommands().contains("plan.again"));
          assertFalse(view.primaryCommand("plan.again"));
          // Fetch world, Render and Apply run on saved files and need no design check. This site
          // has no saved plan yet, which is all that stops Render.
          for (var saved : java.util.List.of("server.fetch-world", "server.apply"))
            assertNull(view.unavailableReason(saved), saved);
          assertEquals(
              "No saved plans to render yet. Create a plan first.",
              view.unavailableReason("plan.render"));
        });
      }

      state.set(LanguageServer.State.READY);
      listeners.forEach(Runnable::run);
      awaitNext(view, "workspacePlanAgain");
      SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A design error stops a plan. Create plan keeps its place in the toolbar, disabled, and says
  /// why, where before it went away with nothing to say what the builder had to do.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void createPlanStaysDisabledWhileTheDesignHasAnError(Theme theme) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    var state = new AtomicReference<>(LanguageServer.State.READY);
    var listeners = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    var diagnostics =
        new AtomicReference<java.util.List<LanguageServer.Diagnostic>>(java.util.List.of());
    var view = stoppable(state, listeners, theme, true, diagnostics);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspacePlanAgain");
      diagnostics.set(
          java.util.List.of(
              new LanguageServer.Diagnostic(
                  "site.ae", 0, 0, 4, 1, "AE1001", "", "", "Unexpected token.", null)));
      listeners.forEach(Runnable::run);
      await(() -> !pressable(view, "workspacePlanAgain"));
      ReviewScreenshotTest.shoot(
          "toolbar-plan-design-error",
          theme,
          view.workspaceToolbar(),
          new java.awt.Dimension(1200, 44));
      SwingUtilities.invokeAndWait(() -> {
        var step = button(view, "workspacePlanAgain");
        assertTrue(step.isVisible());
        assertEquals(PlanSource.FIX_DESIGN_ERRORS, step.getToolTipText());
        assertEquals(PlanSource.FIX_DESIGN_ERRORS, view.unavailableReason("plan.again"));
        assertEquals(1, visibleSteps(view), "nothing else takes its place");
      });
      diagnostics.set(java.util.List.of());
      listeners.forEach(Runnable::run);
      await(() -> pressable(view, "workspacePlanAgain"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Editing hides a stale finding before the new check completes. The restarted engine's first
  /// check settles every file, including clean files it omits from diagnostics.
  @Test
  void createPlanWaitsForTheCheckOfAnErrorTypedOverThroughARestart() throws Exception {
    try (var live = typedOver()) {
      var server = live.server();
      var view = checking(server);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        await(() ->
            PlanSource.CHECK_BEFORE_PLAN.equals(view.unavailableReason("plan.again"))
                && !pressable(view, "workspacePlanAgain"));
        SwingUtilities.invokeAndWait(() -> assertPlanningWaits(view, PlanSource.CHECK_BEFORE_PLAN));

        // The engine stops before its check comes back, and starts again.
        long stopped = server.connectionGeneration();
        server.request("test/stop", java.util.Map.of());
        await(() ->
            server.connectionGeneration() != stopped
                && server.state() == LanguageServer.State.READY
                && PlanSource.CHECK_BEFORE_PLAN.equals(
                    button(view, "workspacePlanAgain").getToolTipText()));
        SwingUtilities.invokeAndWait(() -> assertPlanningWaits(view, PlanSource.CHECK_BEFORE_PLAN));

        // Its first check finds the file clean, and says nothing of it.
        server
            .request("test/status", java.util.Map.of("versions", server.fileVersions()))
            .get(3, TimeUnit.SECONDS);
        await(() -> pressable(view, "workspacePlanAgain"));
        SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static void assertPlanningWaits(WorkspaceView view, String reason) {
    assertEquals(reason, view.unavailableReason(CommandFlow.PLAN));
    assertEquals(reason, view.toolbarWaitReason(CommandFlow.PLAN));
    var step = button(view, "workspacePlanAgain");
    assertTrue(step.isVisible());
    // Blocked, not disabled: a keyboard user reaches the step and hears what it waits for.
    assertTrue(step.isEnabled() && step.isFocusable());
    assertTrue(org.assemblyengine.studio.ui.Buttons.isBlocked(step));
    assertEquals(reason, step.getAccessibleContext().getAccessibleDescription());
    assertEquals(reason, step.getToolTipText());
    view.run(CommandFlow.PLAN);
    assertEquals(reason, view.statusBar().message());
  }

  /// A stopped check leaves Create plan waiting for the action that starts another check.
  @Test
  void createPlanSaysWhatStartsACheckWhenTheCheckOfTheLastChangeStopped() throws Exception {
    try (var live = typedOver()) {
      var server = live.server();
      var view = checking(server);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        long stopped = server.connectionGeneration();
        server.request("test/stop", java.util.Map.of());
        await(() ->
            server.connectionGeneration() != stopped
                && server.state() == LanguageServer.State.READY);
        // A check of the new text is under way: Create plan waits for it.
        server.changeDocument(Path.of("site.ae"), "site = {\n}\n\n");
        await(() ->
            server.checkingDesign()
                && PlanSource.CHECK_BEFORE_PLAN.equals(view.unavailableReason("plan.again")));

        // The compile process exits: no check runs, and waiting would not start one.
        server.request("test/compile-stopped", java.util.Map.of()).get(3, TimeUnit.SECONDS);
        await(() ->
            PlanSource.CHECK_STOPPED_RETRY.equals(view.unavailableReason("plan.again"))
                && PlanSource.CHECK_STOPPED_RETRY.equals(
                    button(view, "workspacePlanAgain").getToolTipText()));
        assertTrue(server.holdingBackErrors(), "the typed-over error is still held");
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  /// If a restarted engine refuses the snapshot, its check cannot settle planning evidence. Create
  /// plan names the refusal and the action that chooses a new snapshot.
  @Test
  void createPlanNamesTheWayOnWhenARestartedEngineRefusedTheStoredFiles() throws Exception {
    try (var live = typedOver()) {
      var server = live.server();
      server
          .setContext(
              org.assemblyengine.studio.lsp.LanguageContext.Change.select(DIGEST),
              org.assemblyengine.studio.lsp.LanguageContext.Change.KEEP)
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors());
      var view = checking(server);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        server.request("test/refuse-context", java.util.Map.of()).get(3, TimeUnit.SECONDS);
        long stopped = server.connectionGeneration();
        server.request("test/stop", java.util.Map.of());
        await(() ->
            server.connectionGeneration() != stopped
                && server.state() == LanguageServer.State.READY
                && server.savedInputFailure().isPresent()
                && !server.selectingSavedInputs());
        // The new process's check, of the text Studio holds and no files, finds nothing.
        server
            .request("test/status", java.util.Map.of("versions", server.fileVersions()))
            .get(3, TimeUnit.SECONDS);
        assertTrue(server.holdingBackErrors(), "a check of no files says nothing of the error");

        var expected =
            "The engine couldn’t use the selected world snapshot. Use "
                + org.assemblyengine.studio.actions.Actions.get("engine.change-snapshot").name()
                + " so the engine can check your last change.";
        await(() ->
            expected.equals(view.unavailableReason("plan.again"))
                && expected.equals(button(view, "workspacePlanAgain").getToolTipText()));
        SwingUtilities.invokeAndWait(() -> assertFalse(pressable(view, "workspacePlanAgain")));
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  /// Choosing a replacement snapshot still leaves planning blocked until a block list is chosen and
  /// a check completes with both inputs.
  @Test
  void createPlanNamesTheInputStillToBeChosenAgain() throws Exception {
    try (var live = typedOver()) {
      var server = live.server();
      server
          .setContext(
              org.assemblyengine.studio.lsp.LanguageContext.Change.select(DIGEST),
              org.assemblyengine.studio.lsp.LanguageContext.Change.select("registry-a"))
          .get(3, TimeUnit.SECONDS);
      assertTrue(server.holdingBackErrors());
      var view = checking(server);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        server
            .request("test/refuse-snapshot", java.util.Map.of("selector", DIGEST))
            .get(3, TimeUnit.SECONDS);
        long stopped = server.connectionGeneration();
        server.request("test/stop", java.util.Map.of());
        await(() ->
            server.connectionGeneration() != stopped
                && server.state() == LanguageServer.State.READY
                && server.savedInputFailure().isPresent()
                && !server.selectingSavedInputs());

        // Another snapshot is chosen, and the block list, which this process never had, is kept.
        server
            .setContext(
                org.assemblyengine.studio.lsp.LanguageContext.Change.select("snapshot-b"),
                org.assemblyengine.studio.lsp.LanguageContext.Change.KEEP)
            .get(3, TimeUnit.SECONDS);
        server
            .request("test/status", java.util.Map.of("versions", server.fileVersions()))
            .get(3, TimeUnit.SECONDS);
        var expected =
            "No block list is chosen. Use "
                + org.assemblyengine.studio.actions.Actions.get("engine.change-block-list").name()
                + " so the engine can check your last change.";
        await(() ->
            expected.equals(view.unavailableReason("plan.again"))
                && expected.equals(button(view, "workspacePlanAgain").getToolTipText()));
        assertTrue(server.holdingBackErrors(), "a check with no block list says nothing");
        SwingUtilities.invokeAndWait(() -> assertFalse(pressable(view, "workspacePlanAgain")));

        // With the block list chosen again, the check of the text finds the file clean.
        server
            .setContext(
                org.assemblyengine.studio.lsp.LanguageContext.Change.KEEP,
                org.assemblyengine.studio.lsp.LanguageContext.Change.select("registry-a"))
            .get(3, TimeUnit.SECONDS);
        server
            .request("test/status", java.util.Map.of("versions", server.fileVersions()))
            .get(3, TimeUnit.SECONDS);
        await(() -> pressable(view, "workspacePlanAgain"));
        SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  /// The check of saved text can settle planning even after the editor tab closes.
  @Test
  void createPlanWaitsForTheCheckOfAnErrorTypedOverInAFileClosedSince() throws Exception {
    try (var live = typedOver()) {
      var server = live.server();
      var view = checking(server);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        await(() -> !pressable(view, "workspacePlanAgain"));
        int last = server.fileVersions().get("site.ae");
        server.closeDocument(Path.of("site.ae"));
        SwingUtilities.invokeAndWait(
            () -> assertEquals(PlanSource.CHECK_BEFORE_PLAN, view.unavailableReason("plan.again")));

        // The check of the last text comes back clean after the close.
        server
            .request(
                "test/publish",
                java.util.Map.of(
                    "uri",
                    site.resolve("site.ae").toUri().toString(),
                    "version",
                    last,
                    "findings",
                    java.util.List.of()))
            .get(3, TimeUnit.SECONDS);
        await(() -> pressable(view, "workspacePlanAgain"));
        SwingUtilities.invokeAndWait(() -> assertNull(view.unavailableReason("plan.again")));
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private record Live(LiveLanguageServer server) implements AutoCloseable {
    @Override
    public void close() {
      server.close();
    }
  }

  /// A site whose engine found an error in `site.ae`, which the builder has typed over since and
  /// the engine has yet to check.
  private Live typedOver() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    Path script = site.resolve(".ae/placed.py");
    Files.writeString(script, FakeServers.PLACED_SCRIPT);
    var server =
        servers.track(
            new LiveLanguageServer(java.util.List.of("python3", script.toString()), site));
    var live = new Live(server);
    await(() -> server.state() == LanguageServer.State.READY);
    server.openDocument(Path.of("site.ae"), "site = {\n");
    server
        .request(
            "test/publish",
            java.util.Map.of(
                "uri",
                site.resolve("site.ae").toUri().toString(),
                "version",
                1,
                "findings",
                java.util.List.of(java.util.List.<Object>of("Expected } to close site", 1, 0, 0))))
        .get(3, TimeUnit.SECONDS);
    await(() -> server.diagnostics().size() == 1);
    server.changeDocument(Path.of("site.ae"), "site = {\n}\n");
    assertTrue(server.holdingBackErrors());
    assertTrue(server.diagnostics().isEmpty());
    return live;
  }

  /// A workspace whose engine's state, findings and held back errors are those of `server`.
  private WorkspaceView checking(LiveLanguageServer server) throws Exception {
    var unavailable = new org.assemblyengine.studio.lsp.UnavailableLanguageServer();
    var language =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state",
                          "diagnostics",
                          "holdingBackErrors",
                          "onChange",
                          "checkStop",
                          "checkingDesign",
                          "savedInputFailure",
                          "selectingSavedInputs",
                          "unchosenSavedInput" ->
                          method.invoke(server, args);
                      default -> method.invoke(unavailable, args);
                    });
    return workspace(language, Theme.DARK, true);
  }

  /// A workspace on the site whose engine is in the state the reference holds.
  ///
  /// @param chosen whether the site has an engine chosen at all
  private WorkspaceView stoppable(
      AtomicReference<LanguageServer.State> state,
      java.util.concurrent.CopyOnWriteArrayList<Runnable> listeners,
      Theme theme,
      boolean chosen)
      throws Exception {
    return stoppable(state, listeners, theme, chosen, new AtomicReference<>(java.util.List.of()));
  }

  private WorkspaceView stoppable(
      AtomicReference<LanguageServer.State> state,
      java.util.concurrent.CopyOnWriteArrayList<Runnable> listeners,
      Theme theme,
      boolean chosen,
      AtomicReference<java.util.List<LanguageServer.Diagnostic>> diagnostics)
      throws Exception {
    var unavailable = new org.assemblyengine.studio.lsp.UnavailableLanguageServer();
    var language =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> state.get();
                      case "diagnostics" -> diagnostics.get();
                      case "onChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      default -> method.invoke(unavailable, args);
                    });
    return workspace(language, theme, chosen);
  }

  private WorkspaceView workspace(LanguageServer language, Theme theme, boolean chosen)
      throws Exception {
    var local =
        DemoSiteFixture.localWithFakeLanguage(
            site.toRealPath(), language, List.of(Path.of("site.ae")));
    var engines = WorkspaceEngine.none();
    var runs = new MutationRuns();
    var created = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      created.set(
          new WorkspaceView(
              local,
              path -> {},
              picked -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines));
      if (chosen) engines.use(new Engine(site.resolve("ae")));
    });
    return created.get();
  }

  /// A site with no engine chosen has no step that waits for one: the plan form is what sends it to
  /// the engine's settings, so the toolbar shows no disabled Create plan for it.
  @Test
  void noStepWaitsInTheToolbarOfASiteWithNoEngine() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    var state = new AtomicReference<>(LanguageServer.State.STOPPED);
    var view =
        stoppable(state, new java.util.concurrent.CopyOnWriteArrayList<>(), Theme.DARK, false);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.toolbarWaitReason("plan.again"));
        var step = button(view, "workspacePlanAgain");
        assertTrue(!step.isVisible() || step.isEnabled());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static int visibleSteps(WorkspaceView view) {
    int count = 0;
    for (var name :
        java.util.List.of(
            "workspaceFetchWorld", "workspacePlanAgain", "workspaceRender", "workspaceApply"))
      if (button(view, name).isVisible()) count++;
    return count;
  }

  private static String index() {
    return "{\"images\":[{\"assets\":\"sha256:"
        + DIGEST
        + "\",\"dhash\":\"0123456789abcdef\",\"fallbacks\":0,\"frame\":{\"max\":[1,1,1],\"min\":[0,0,0]},"
        + "\"image\":\"change\",\"plan_fallbacks\":0,\"unknown\":0,\"unknown_margin\":0,\"view\":\"iso\"}],"
        + "\"plan_id\":\""
        + PLAN
        + "\"}";
  }

  @Test
  void emptyPlanExplainsWhyApplyIsUnavailableWithoutPromotingIt() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    String id = "p-b378ba7fd977ab4c";
    var solved = Files.createDirectories(site.resolve("data/solved"));
    Files.writeString(solved.resolve("grade.solved"), "Recorded test solve");
    var plan = Files.createDirectories(site.resolve(".ae/plans/" + id));
    Files.writeString(
        plan.resolve("manifest.json"),
        "{\"blocking\":false,\"data_files\":[\"data/solved/grade.solved\"],\"dimension\":"
            + "\"minecraft:overworld\",\"elements\":[\"berm\",\"grade\"],\"files\":{\"order.json\":"
            + "\"sha256:4e4d3e3621e5f53c45f827e3b7c53929b87963fc2e4971ec0d6c219c9429cfaf\","
            + "\"registry.json\":"
            + "\"sha256:20ced67f5287ecf35f03f5d281ac188daf997b3ad0d44ba37c5bc0a31aba90f8\"},"
            + "\"info\":{\"engine\":{\"build\":"
            + "\"sha256:2c901e7c9f69c5d2ed43aff87feffbc774e3dfa3fcb2b195cb5f93db971cb372\"},"
            + "\"snapshot\":"
            + "\"sha256:6eb8a0c9f7f49cb351c994728667e83eb0ec3fa7ae64f79f6b62aed43e21df27\"},"
            + "\"model\":\"sha256:b8a7c9ee94b6f8cec6b94163ec833444ceb40907dfa5acb15c23afaf14a2b5f0\","
            + "\"plan_id\":\"p-b378ba7fd977ab4c\",\"roles\":{}}");
    Files.writeString(plan.resolve("order.json"), "{\"units\":[]}");
    Files.writeString(
        plan.resolve("registry.json"),
        "{\"blocks\":{\"minecraft:air\":{\"mod\":\"minecraft\",\"states\":{\"default\":{},"
            + "\"properties\":{}},\"traits\":{\"block_entity\":false}},\"minecraft:dirt\":{\"mod\":"
            + "\"minecraft\",\"states\":{\"default\":{},\"properties\":{}},\"traits\":{\"block_entity\":"
            + "false,\"sturdy\":[{\"faces\":[\"down\",\"up\",\"north\",\"south\",\"west\",\"east\"],"
            + "\"when\":{}}]}},\"minecraft:stone\":{\"mod\":\"minecraft\",\"states\":{\"default\":{},"
            + "\"properties\":{}},\"traits\":{\"block_entity\":false,\"sturdy\":[{\"faces\":[\"down\","
            + "\"up\",\"north\",\"south\",\"west\",\"east\"],\"when\":{}}]}}},\"game\":\"1.20.1\","
            + "\"mods\":{\"minecraft\":\"1.20.1\"}}");
    var view = openLocalWorkspaceWithEngine();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      await(() -> id.equals(view.selectedPlanId()));
      var opened = new AtomicReference<String>();
      SwingUtilities.invokeAndWait(() ->
          view.configureMutationReview((root, prefs, owner, mode, target) -> {
            opened.set(target);
            return () -> {};
          }));
      await(() -> PlanEvidence.NO_CELLS.equals(find(view, "applyPlan").getToolTipText()));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(button(view, "workspaceApply").isVisible());
        assertFalse(button(view, "workspaceRender").isVisible());
        BlockedButtons.assertInert((AbstractButton) find(view, "applyPlan"));
        view.run(CommandFlow.APPLY);
        assertNull(opened.get());
        assertEquals(PlanEvidence.NO_CELLS, view.statusBar().message());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  // A recorded plan that writes cells, and the id it has once it blocks nothing. A plan's id is a
  // digest of its manifest, which says whether it blocks.
  private static final String RECORDED = "p-6078b9ce6df0ac89";
  private static final String APPLICABLE = "p-400d5cd59a7c6859";

  /// A copy of a recorded plan that writes cells, made to block nothing, so Apply is open for it.
  private Path applicablePlan() throws Exception {
    var from =
        Path.of(System.getProperty("studio.root", "."))
            .resolve("demo/sites/neotrains-east/.ae/plans/" + RECORDED);
    var to = site.resolve(".ae/plans/" + APPLICABLE);
    Files.createDirectories(to.resolve("cells"));
    for (var name : List.of("order.json", "registry.json"))
      Files.copy(from.resolve(name), to.resolve(name));
    try (var cells = Files.list(from.resolve("cells"))) {
      for (var cell : cells.toList())
        Files.copy(cell, to.resolve("cells").resolve(cell.getFileName()));
    }
    // Written last and whole, so the plan is never read half written.
    // Beside the plans, not in the plan: a file the plan doesn't list makes it not valid.
    var manifest = site.resolve(".ae/manifest.json.part");
    Files.writeString(
        manifest,
        Files.readString(from.resolve("manifest.json"))
            .replace("\"blocking\":true", "\"blocking\":false")
            .replace(RECORDED, APPLICABLE));
    Files.move(manifest, to.resolve("manifest.json"), StandardCopyOption.ATOMIC_MOVE);
    return to;
  }

  /// A plan read while its manifest was still being written reads as not valid. Once the manifest
  /// is whole the plan is read again, and Apply opens, with no plan chosen by hand.
  @Test
  void aPlanReadWhileItWasWrittenIsReadAgainOnceWhole() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
    var plan = applicablePlan();
    var whole = Files.readString(plan.resolve("manifest.json"));
    Files.writeString(plan.resolve("manifest.json"), whole.substring(0, whole.length() / 2));
    var engines = WorkspaceEngine.none();
    var runs = new MutationRuns();
    var created = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      created.set(
          new WorkspaceView(
              DemoSite.openLocal(site),
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines));
      engines.use(new Engine(site.resolve("ae")));
    });
    var view = created.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitNext(view, "workspacePlanAgain");
      await(() ->
          !button(view, "workspaceApply").isVisible()
              && !Buttons.acts((AbstractButton) find(view, "applyPlan"))
              && "The saved plan is not valid.".equals(find(view, "applyPlan").getToolTipText()));
      var part = site.resolve(".ae/manifest.json.part");
      Files.writeString(part, whole);
      Files.move(
          part,
          plan.resolve("manifest.json"),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
      await(() -> pressable(view, "workspaceApply"));
      assertEquals(APPLICABLE, view.selectedPlanId());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitNext(WorkspaceView view, String name) throws Exception {
    await(() -> "primary".equals(style(view, name)) && primaryCount(view) == 1);
  }

  private static void await(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + 15_000_000_000L;
    var holds = new AtomicReference<>(false);
    while (System.nanoTime() < end) {
      SwingUtilities.invokeAndWait(() -> holds.set(condition.getAsBoolean()));
      if (holds.get()) return;
      Thread.sleep(50);
    }
    throw new AssertionError("The workspace did not reach the expected state in time");
  }

  private static String style(WorkspaceView view, String name) {
    return button(view, name).isVisible()
        ? (String) button(view, name).getClientProperty(FlatClientProperties.STYLE_CLASS)
        : null;
  }

  private static int primaryCount(WorkspaceView view) {
    int count = 0;
    for (var name :
        new String[] {
          "workspaceFetchWorld", "workspacePlanAgain", "workspaceRender", "workspaceApply"
        }) if ("primary".equals(style(view, name))) count++;
    return count;
  }

  /// Whether a toolbar step can be pressed: a step that waits is blocked, not disabled.
  private static boolean pressable(WorkspaceView view, String name) {
    var step = button(view, name);
    return step.isEnabled() && !org.assemblyengine.studio.ui.Buttons.isBlocked(step);
  }

  private static JButton button(WorkspaceView view, String name) {
    var found = find(view.workspaceToolbar(), name);
    if (found == null) throw new IllegalArgumentException(name);
    return found;
  }

  private static JButton find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
