package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.BuiltSnapshots;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.artifacts.WorldPlanFixtures;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.lsp.EngineNotice;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class PlanFreshnessWorkspaceTest {
  private static final String SOLVED = "bay/data/solved/grade.solved";
  private static final String GROUND = "bay/data/stores/earthworks/grade/ground.aeground";
  private static final String SOLVE_STEP = "Solve bay.grade first.";
  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void repeatAndCreateOfferTheSameSolveForASavedEdit(boolean saveBeforeRepeat) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = fixture.world();
    var view = fixture.open(Theme.LIGHT, model);
    var engine = (LanguageServerSession) model.lsp();
    // A stop is cleared when the next check publishes, so a failure message that asks afterwards
    // finds nothing. The notice reads the engine's output when asked, so late lines are kept too.
    var lastNotice = new AtomicReference<EngineNotice>();
    var unwatch = engine.onChange(() -> engine.problemNotice().ifPresent(lastNotice::set));
    var forms = new LinkedBlockingQueue<PlanGenerationPanel>();
    try {
      openGrade(view, engine, fixture);
      SwingUtilities.invokeAndWait(() ->
          view.configurePlanPanel(path -> {
            var panel = PlanTestHooks.planGenerationPanel(new SiteScope(model), () -> {});
            forms.add(panel);
            return panel;
          }));
      runWhenAvailable(view, CommandFlow.PLAN);
      var form = forms.poll(30, TimeUnit.SECONDS);
      assertNotNull(form, "the first Create plan form");
      try {
        startForm(form, "planGenerationRun");
        var initial = completed(view, fixture.site(), "planGeneration").planConfirmation();
        assertNotNull(initial, "the initial plan confirmation");
        // History can finish before the form hands off its result and the Plan pane shows a match.
        awaitState(form::dismissed, "Create plan to hand off its result");
        awaitCurrent(view, initial.planId());
      } finally {
        SwingUtilities.invokeAndWait(form::close);
      }

      if (saveBeforeRepeat) {
        saveWiderGrade(view, engine);
        runWhenAvailable(view, "plan.repeat");
      } else {
        onEdt(() -> {
          assertEquals(PlanTestHooks.PLAN_IS_CURRENT, view.unavailableReason("plan.repeat"));
          widenGrade(view);
          assertTrue(view.editorPanel().hasUnsavedDesignFiles());
          view.run("plan.repeat");
          return null;
        });
      }
      awaitRepeatOutcome(view, lastNotice, forms);
      assertEquals(
          1,
          onEdt(() -> view.commandRuns().history(fixture.site(), "planGeneration").size()),
          "Only the initial Create plan command should have launched.");
      assertEquals(SOLVE_STEP, onEdt(() -> view.statusBar().message()));
      assertNull(onEdt(() -> view.unavailableReason("solve.for-plan")));
      SwingUtilities.invokeAndWait(() -> view.statusBar().message(null));
      runWhenAvailable(view, CommandFlow.PLAN);
      assertEquals(SOLVE_STEP, onEdt(() -> view.statusBar().message()));
      assertNull(onEdt(() -> view.unavailableReason("solve.for-plan")));
      assertTrue(forms.isEmpty(), "Neither command should open a planning form.");
    } finally {
      unwatch.run();
      SwingUtilities.invokeAndWait(() -> {
        forms.forEach(PlanGenerationPanel::close);
        view.dispose();
      });
    }
  }

  /// The apply and the fetch after it are stood in for by the records they leave: a finished
  /// receipt, and a snapshot with the plan's blocks in it. The Engine judges the solve itself.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void afterAnApplyTheNextStepSaysTheBuildIsThereUnlessTheWorldChangedToo(boolean alsoChanged)
      throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var site = fixture.site();
    var model = fixture.world();
    var view = fixture.open(Theme.LIGHT, model);
    var engine = (LanguageServerSession) model.lsp();
    try {
      openGrade(view, engine, fixture);
      editAndAccept(view, engine);
      // With no stage limit, one receipt finishes the whole plan.
      var plan = createPlan(view, site, "");
      awaitCurrent(view, plan);

      var world = model.world().orElseThrow().format();
      var before = EarthworksSite.digest(site.resolve(".ae-world/snapshots"));
      var blocks = new ArrayList<>(BuiltSnapshots.of(world, plan));
      // Under the pad, where the grade's solve reads the ground and the plan writes nothing.
      if (alsoChanged) blocks.add(new BuiltSnapshots.Block(2, -64, 2, "minecraft:gold_block"));
      var fetched = BuiltSnapshots.save(world, before, blocks);
      WorldPlanFixtures.recordApply(world, plan, SiteArtifacts.snapshotTick(world, fetched));
      var registry = EarthworksSite.selector(site.resolve(".ae-world/registry"));
      new EarthworksWorkspaceFixture.Inputs(fetched.substring(0, 12), registry).select(engine);
      SwingUtilities.invokeAndWait(view::refreshArtifacts);

      var expected =
          alsoChanged
              ? SOLVE_STEP
              : "The build is in the world. Solve bay.grade once more before the next plan.";
      try {
        awaitState(
            () -> needsSolve(engine) && expected.equals(view.currentDesignPlan().text()),
            "the Plan pane to say " + expected,
            60);
      } catch (AssertionError failure) {
        throw new AssertionError(
            onEdt(() ->
                "Pane: "
                    + view.currentDesignPlan().text()
                    + " | findings: "
                    + engine.diagnostics()
                    + " | status: "
                    + view.statusBar().message()),
            failure);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitRepeatOutcome(
      WorkspaceView view,
      AtomicReference<EngineNotice> lastNotice,
      LinkedBlockingQueue<PlanGenerationPanel> forms)
      throws Exception {
    try {
      awaitState(
          () -> SOLVE_STEP.equals(view.statusBar().message()) || !forms.isEmpty(),
          "Repeat to offer the solve or open a planning form");
    } catch (AssertionError failure) {
      throw new AssertionError(
          onEdt(() ->
              "Repeat status: "
                  + view.statusBar().message()
                  + "\nCurrent design: "
                  + view.currentDesignPlan().text()
                  + "\nUnsaved design files: "
                  + view.editorPanel().hasUnsavedDesignFiles()
                  + "\nLast engine notice details: "
                  + Optional.ofNullable(lastNotice.get())
                      .map(EngineNotice::details)
                      .orElse("none")),
          failure);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void undoingAndRedoingASolveUpdatesTheSavedPlanAndTheCurrentDesign(Theme theme) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var site = fixture.site();
    var model = fixture.world();
    var earlier = solution(site);
    var standIns = new StandIns();
    var view = fixture.open(theme, model, fixture.executable(), new SessionOperations(), standIns);
    var engine = (LanguageServerSession) model.lsp();
    String plan;
    try {
      openGrade(view, engine, fixture);
      editAndAccept(view, engine);
      var accepted = solution(site);
      byte[] source = Files.readAllBytes(site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN));
      plan = createPlan(view, site);
      assertEquals(
          List.of(SOLVED),
          PlanDesignInputs.read(model.world().orElseThrow().format(), plan).dataFiles());
      renderPlan(view, site, plan);
      awaitCurrent(view, plan);

      checkUndoWhileReading(view, standIns, engine, plan, theme);
      earlier.assertRestored(site);
      assertArrayEquals(
          source, Files.readAllBytes(site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN)));
      assertUndoStatus(view, plan, theme);
      assertApplySetup(view, fixture, engine, plan, theme);

      checkRedoWhileReading(view, standIns, engine, plan, theme);
      accepted.assertRestored(site);
      assertArrayEquals(
          source, Files.readAllBytes(site.resolve(EarthworksWorkspaceFixture.WORLD_DESIGN)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }

    var reopened = fixture.open(theme, fixture.world());
    try {
      WorkspaceTestSupport.awaitLoaded(reopened);
      awaitCurrent(reopened, plan);
    } finally {
      SwingUtilities.invokeAndWait(reopened::dispose);
    }
  }

  private static void checkUndoWhileReading(
      WorkspaceView view, StandIns standIns, LanguageServerSession engine, String plan, Theme theme)
      throws Exception {
    var catalogs = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      // History must invalidate the plan on its own, even when there is no file watcher.
      view.stopWatchingSiteForTest();
      standIns.catalog.set(catalogs::add);
      ((AbstractButton) named(view.planPane(), "planDetailsDisclosure")).doClick(0);
      view.refreshArtifacts();
    });
    var beforeUndo = nextCatalog(catalogs);
    runWhenAvailable(view, "proposal.undo-accept");
    var afterUndo = nextCatalog(catalogs);
    awaitState(() -> needsSolve(engine), "Undo to restore the design's need for a solve", 60);
    onEdt(() -> {
      beforeUndo.run();
      assertChecking(view, plan);
      assertEquals(SOLVE_STEP, view.currentDesignPlan().text());
      screenshot(view, theme, "undo-pending");
      afterUndo.run();
      return null;
    });
    awaitState(
        () -> PlanDesignMatch.CHANGED.note().equals(planNote(view)),
        "the post-Undo catalog to replace the pending plan evidence");
  }

  private static void checkRedoWhileReading(
      WorkspaceView view, StandIns standIns, LanguageServerSession engine, String plan, Theme theme)
      throws Exception {
    var catalogs = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> standIns.catalog.set(catalogs::add));
    runWhenAvailable(view, "edit.redo-workspace-edit");
    var afterRedo = nextCatalog(catalogs);
    awaitState(() -> solved(engine), "Redo to restore the solved design", 60);
    onEdt(() -> {
      assertChecking(view, plan);
      assertEquals(PlanDesignMatch.CHECKING.note(), view.currentDesignPlan().text());
      screenshot(view, theme, "redo-pending");
      afterRedo.run();
      standIns.catalog.set(Runnable::run);
      return null;
    });
    awaitCurrent(view, plan);
  }

  private static Runnable nextCatalog(LinkedBlockingQueue<Runnable> results)
      throws InterruptedException {
    var catalog = results.poll(30, TimeUnit.SECONDS);
    assertNotNull(catalog, "a completed catalog awaiting publication");
    return catalog;
  }

  private static void assertChecking(WorkspaceView view, String plan) {
    assertEquals(PlanDesignMatch.CHECKING.note(), planNote(view));
    assertNull(view.currentDesignPlan().id());
    assertTrue(view.planOutOfDateSentence(plan).contains(PlanDesignMatch.CHECKING.note()));
    assertFalse(view.toolbarCommands().contains(CommandFlow.APPLY));
    var savedApply = (JButton) named(view.planPane(), "applyPlan");
    assertTrue(savedApply.isEnabled(), "The saved plan remains available for deliberate review.");
  }

  private static void openGrade(
      WorkspaceView view, LanguageServerSession engine, EarthworksWorkspaceFixture fixture)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(30, TimeUnit.SECONDS);
    fixture.selectWorldInputs(engine);
    EarthworksWorkspaceFixture.awaitWorldGrade(engine, 60);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
    awaitState(
        () -> EarthworksWorkspaceFixture.WORLD_DESIGN.equals(view.editorPanel().currentFile()),
        "the grade design file",
        30);
  }

  private static void editAndAccept(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    saveWiderGrade(view, engine);
    runWhenAvailable(view, CommandFlow.PLAN);
    runWhenAvailable(view, "solve.for-plan");
    SolvePreviewSteps.start(view);
    runWhenAvailable(view, "proposal.accept");
    awaitState(
        () -> solved(engine) && !view.proposals().isOpen() && view.primaryCommand(CommandFlow.PLAN),
        "the accepted solve to be ready for planning",
        60);
  }

  private static void saveWiderGrade(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      widenGrade(view);
      view.run("file.save");
    });
    awaitState(
        () ->
            !view.editorPanel().dirty()
                && !view.editorPanel().isBusy()
                && engine.designCurrent()
                && !engine.checkingDesign()
                && SOLVE_STEP.equals(view.currentDesignPlan().text()),
        "the engine to check the saved edit and report that grade needs a solve",
        60);
  }

  private static void widenGrade(WorkspaceView view) {
    var editor = view.editorPanel().selectedEditor().area();
    String before = editor.getText();
    String wider = before.replace("max = [10, -56, 10]", "max = [11, -56, 10]");
    assertFalse(before.equals(wider), before);
    editor.setText(wider);
  }

  /// Whether the findings and the engine's status both say the design waits for a solve. They
  /// arrive in separate notifications, and the window reads the status count when there is one, so
  /// waiting for the findings alone can leave the window on the earlier count.
  private static boolean needsSolve(LanguageServer engine) {
    return solveFinding(engine) && new PendingSolves(engine).any();
  }

  /// Whether the findings and the engine's status both say no solve is pending.
  private static boolean solved(LanguageServer engine) {
    return !solveFinding(engine) && !new PendingSolves(engine).any();
  }

  private static boolean solveFinding(LanguageServer engine) {
    return engine.diagnostics().stream().anyMatch(d -> "AE3005".equals(d.code()));
  }

  private static void runWhenAvailable(WorkspaceView view, String action) throws Exception {
    try {
      awaitState(
          () -> {
            if (view.unavailableReason(action) != null) return false;
            view.run(action);
            return true;
          },
          action + " to be available",
          30);
    } catch (AssertionError failure) {
      throw new AssertionError(
          onEdt(() -> view.unavailableReason(action) + " " + view.statusBar().message()), failure);
    }
  }

  private static String createPlan(WorkspaceView view, Path site) throws Exception {
    return createPlan(view, site, "5");
  }

  private static String createPlan(WorkspaceView view, Path site, String stageLimit)
      throws Exception {
    var defaults = openForm(view, CommandForm.PLAN, CommandFlow.PLAN, null);
    var panel =
        onEdt(() ->
            prepare(PlanTestHooks.planGenerationPanel(defaults.scope(), () -> {}), view, defaults));
    try {
      SwingUtilities.invokeAndWait(() -> field(panel, "planGenerationStage").setText(stageLimit));
      startForm(panel, "planGenerationRun");
      var completed = completed(view, site, "planGeneration");
      assertNotNull(completed.planConfirmation(), completed.report().summary());
      assertNotNull(completed.planConfirmation().designFingerprint());
      return completed.planConfirmation().planId();
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void renderPlan(WorkspaceView view, Path site, String id) throws Exception {
    var defaults = openForm(view, CommandForm.RENDER, CommandFlow.RENDER, id);
    var archive = RealTerrainFixture.archive();
    var assets =
        Files.isRegularFile(archive)
            ? archive
            : Path.of(System.getProperty("studio.root"))
                .resolve(
                    "app/src/test/resources/org/assemblyengine/studio/view3d/scene-tiles/assets.zip");
    var panel =
        onEdt(() -> {
          var render = prepare(PlanTestHooks.renderAllPanel(site, () -> {}), view, defaults);
          field(render, "renderAllAssets").setText(assets.toString());
          ((JButton) named(render, "renderAllLoad")).doClick(0);
          return render;
        });
    try {
      awaitState(
          () -> ((JComboBox<?>) named(panel, "renderAllView")).getItemCount() > 1,
          "the saved plan's render views");
      SwingUtilities.invokeAndWait(
          () -> ((JComboBox<?>) named(panel, "renderAllView")).setSelectedItem("iso"));
      startForm(panel, "renderAllRun");
      completed(view, site, "renderAll");
      assertTrue(
          Files.isRegularFile(site.resolve(".ae-world/plans/" + id + "/renders/iso.change.png")));
      SwingUtilities.invokeAndWait(() -> {
        view.selectStoredPlan(id);
        view.view3dPane().setMode(ViewMode.RENDER);
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static CommandDefaults openForm(
      WorkspaceView view, CommandForm expected, String action, String plan) throws Exception {
    var shown = new CompletableFuture<CommandDefaults>();
    SwingUtilities.invokeAndWait(() -> {
      view.configureLocalCommand((form, defaults) -> {
        if (form == expected) shown.complete(defaults);
      });
      if (plan != null) view.selectStoredPlan(plan);
      view.run(action);
    });
    return shown.get(30, TimeUnit.SECONDS);
  }

  private static <T extends LocalCommandPanel> T prepare(
      T panel, WorkspaceView view, CommandDefaults defaults) {
    LocalCommandPanel.withOwner(panel, view.commandRuns());
    LocalCommandPanel.withEngine(panel, view.engines());
    return LocalCommandPanel.withDefaults(panel, defaults);
  }

  private static JTextField field(Container root, String name) {
    return (JTextField) named(root, name);
  }

  private static void startForm(LocalCommandPanel panel, String button) throws Exception {
    var start = (JButton) onEdt(() -> named(panel, button));
    SwingTestSignals.awaitEnabled(start);
    SwingUtilities.invokeAndWait(() -> start.doClick(0));
  }

  private static LocalCommandRuns.Entry completed(WorkspaceView view, Path site, String operation)
      throws Exception {
    awaitState(
        () -> view.commandRuns().history(site, operation).stream().anyMatch(e -> !e.running()),
        operation + " to finish",
        90);
    var result = view.commandRuns().history(site, operation).getLast();
    assertTrue(
        result.succeeded(), () -> result.report() == null ? operation : result.report().summary());
    return result;
  }

  private static void awaitCurrent(WorkspaceView view, String plan) throws Exception {
    assertNotNull(plan);
    awaitState(
        () ->
            plan.equals(view.currentDesignPlan().id())
                && view.planOutOfDateSentence(plan).isBlank()
                && planNote(view).equals(PlanDesignMatch.CONFIRMED.note()),
        "the plan to match the saved inputs",
        60);
  }

  private static void assertUndoStatus(WorkspaceView view, String plan, Theme theme)
      throws Exception {
    awaitState(
        () -> named(view.view3dPane().renders(), "renderImageSize").isEnabled(),
        "the saved render to be visible with the stale plan warning",
        15);
    onEdt(() -> {
      assertNull(view.currentDesignPlan().id());
      assertEquals(SOLVE_STEP, view.currentDesignPlan().text());
      assertEquals(PlanDesignMatch.CHANGED.note(), planNote(view));
      assertFalse(view.toolbarCommands().contains(CommandFlow.APPLY));
      var savedApply = (JButton) named(view.planPane(), "applyPlan");
      assertTrue(savedApply.isEnabled(), "The saved plan remains available for deliberate review.");
      assertEquals(PlanDesignMatch.CHANGED.note(), view.planOutOfDateSentence(plan));
      String summary = ((JTextArea) named(view.planPane(), "selectedPlanSnapshotLine")).getText();
      assertTrue(summary.contains(SOLVE_STEP), summary);
      assertTrue(summary.contains("Apply opens a review for this saved plan."), summary);
      screenshot(view, theme, "undo");
      return null;
    });
  }

  private static String planNote(WorkspaceView view) {
    return ((JTextArea) named(view.planPane(), "selectedPlanDesign")).getText();
  }

  private static void assertApplySetup(
      WorkspaceView view,
      EarthworksWorkspaceFixture fixture,
      LanguageServerSession engine,
      String id,
      Theme theme)
      throws Exception {
    var target = onEdt(() -> view.commandTarget(CommandForm.APPLY, id));
    var state = onEdt(() -> view.siteMemory().state());
    var defaults =
        CommandTestHooks.loadDefaults(
            target.scope(),
            fixture.preferences(),
            engine.context().orElseThrow(),
            state,
            Set.of(CommandForm.APPLY));
    var selection = CommandTestHooks.readTarget(CommandForm.APPLY, target, defaults);
    assertNull(selection.refusal());
    onEdt(() -> {
      var panel =
          new MutationPanel(
              fixture.site(),
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              view.engines(),
              (mode, engineChoice, site, config, server, artifact) -> {
                throw new AssertionError("Server setup must come before command review.");
              });
      try {
        panel.planNotice(view::applyPlanNotice);
        panel.openSelection(selection);
        var notice = (JTextArea) named(panel, "mutationSelectedPlanNotice");
        assertTrue(notice.isVisible());
        assertEquals(PlanDesignMatch.CHANGED.note() + " " + SOLVE_STEP, notice.getText());
        var server = (JTextArea) named(panel, "mutationConfigurationProblem");
        assertTrue(server.isVisible());
        assertEquals("No servers file found.", server.getText());
        var picker = (JComboBox<?>) named(panel, "mutationArtifactPicker");
        assertEquals(id, picker.getSelectedItem());
        assertEquals(
            "<html>Plan "
                + id
                + "<br>Confirmed "
                + Dates.format(Instant.ofEpochMilli(state.planned().createdAt()))
                + "<br>This site has no record of an Apply.</html>",
            picker.getToolTipText());
        assertFalse(WorldChangeTestHooks.button(panel, "mutationReview").isEnabled());
        assertEquals("", view.applyPlanNotice(target.inspected("sha256:" + "0".repeat(64))));
        panel.setSize(panel.getPreferredSize());
        screenshotPanel(panel, theme, "apply-setup");
      } finally {
        panel.close();
      }
      return null;
    });
  }

  private static void screenshot(WorkspaceView view, Theme theme, String state) throws Exception {
    view.setSize(1440, 900);
    screenshotPanel(view, theme, state);
  }

  private static void screenshotPanel(Container panel, Theme theme, String state) throws Exception {
    layout(panel);
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      panel.paint(graphics);
    } finally {
      graphics.dispose();
    }
    var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
    ImageIO.write(
        image,
        "png",
        output.resolve("plan-freshness-" + state + "-" + theme.id() + ".png").toFile());
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var component : root.getComponents())
      if (component instanceof Container child) layout(child);
  }

  private static Solution solution(Path site) throws Exception {
    return new Solution(
        Files.readAllBytes(site.resolve(SOLVED)), Files.readAllBytes(site.resolve(GROUND)));
  }

  private record Solution(byte[] solved, byte[] ground) {
    void assertRestored(Path site) throws Exception {
      assertArrayEquals(solved, Files.readAllBytes(site.resolve(SOLVED)));
      assertArrayEquals(ground, Files.readAllBytes(site.resolve(GROUND)));
    }
  }
}
