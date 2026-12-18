package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.accessibility.AccessibleContext;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanUse;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class PlanStagingWorkspaceTest {
  /// Each window's answers to what it asks, kept until the window is gone.
  private static final Map<WorkspaceView, StandIns> STAND_INS =
      Collections.synchronizedMap(new WeakHashMap<>());

  private static StandIns standIns(WorkspaceView view) {
    return STAND_INS.get(view);
  }

  private enum RepeatHandoff {
    SAVE,
    DEFAULTS,
    SUBMISSION
  }

  private enum RepeatInterruption {
    SOLVE_REPORTED,
    DESIGN_CHANGED,
    SITE_CLOSED
  }

  private static final String SINGLE = "";
  private static final String LIMIT = "100";
  private static final String WIDER = "128";
  private static final List<String> DATA = List.of("data/ground.json", "data/solved.json");
  private static final Path FIXTURES = Path.of("src/test/resources/contracts/plan-directory");
  private static final Path ONE_BOX = FIXTURES.resolve("one-box");
  private static final Path TEMPLATE = ONE_BOX.resolve(".ae/plans/p-49bcd844612d72ac");
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void runShowsTheCompletedCreatePlanAndOpensItsSavedResult(Theme theme) throws Exception {
    var site = Site.create(temporary);
    var view = site.open(theme);
    try {
      var panel = site.form(view, () -> MenuBars.dispatch(view, CommandFlow.PLAN));
      try {
        assertTrue(view.commandRuns().history(site.root(), "planGeneration").isEmpty());
        site.submit(view, panel, LIMIT);
        awaitState(panel::dismissed, "Create plan to close after opening its result");
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
      site.awaitCurrent(view, LIMIT);
      openPlanRow(view, site.id(SINGLE));

      SwingUtilities.invokeAndWait(() -> view.run("view.runs"));
      var entry = view.commandRuns().history(site.root(), "planGeneration").getFirst();
      onEdt(() -> {
        assertFalse(CommandTestHooks.backgrounded(entry));
        assertEquals(1, view.runLog().runs().size());
        var run = view.runLog().selected();
        assertEquals(entry, RunTestHooks.localEntry(run));
        assertEquals("Create plan", run.title());
        assertEquals(RunLog.State.FINISHED, run.state());
        assertFalse(run.recorded());
        var command = (JTextArea) named(view, "runCommand");
        assertEquals(entry.invocation.preview(), command.getText());
        assertTrue(((JTextArea) named(view, "runLocalOutput")).getText().contains("Plan created."));
        var show = (JButton) named(view, "runLocalResultAction");
        assertTrue(show.isVisible());
        assertEquals("Show plan", show.getText());
        var runPane = (RunPane) SwingUtilities.getAncestorOfClass(RunPane.class, command);
        screenshot(runPane, "run-completed-plan-" + theme.id(), 1150, 220);
        show.doClick(0);
        return null;
      });
      awaitState(
          () -> site.id(LIMIT).equals(view.planPane().selectedPlanId()),
          "the result of Create plan");
      openPlanRow(view, site.id(SINGLE));
      inspectPreferredPlanAfterClearing(view, theme);
      awaitState(
          () -> site.id(LIMIT).equals(view.planPane().selectedPlanId()),
          "the preferred plan to open from the empty Run drawer");
      assertTrue(site.runs().isEmpty(), "Opening the result must not launch another command.");
      assertEquals(List.of(entry), view.commandRuns().history(site.root(), "planGeneration"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void inspectPreferredPlanAfterClearing(WorkspaceView view, Theme theme)
      throws Exception {
    onEdt(() -> {
      view.run("view.runs");
      assertEquals("run", view.dockHost().selectedDrawerPane());
      assertFalse(view.dockHost().bottomExpanded());
      assertTrue(view.toolbarCommands().contains(CommandFlow.APPLY));
      assertNull(view.siteMemory().state().server());

      var clear = (JButton) named(view, "runClear");
      var pane = (RunPane) SwingUtilities.getAncestorOfClass(RunPane.class, clear);
      clear.doClick(0);
      RunTestHooks.flush(pane);
      assertTrue(view.runLog().runs().isEmpty());
      view.setSize(1150, 750);
      layout(view);
      screenshot(pane, "run-cleared-plan-" + theme.id(), pane.getWidth(), pane.getHeight());

      var inspect = (JButton) named(pane, "runNext");
      assertTrue(inspect.isVisible() && Buttons.acts(inspect) && inspect.isFocusable());
      assertEquals("Open preferred plan", inspect.getText());
      assertEquals(inspect.getText(), inspect.getAccessibleContext().getAccessibleName());
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(inspect));
      assertEquals(Buttons.Height.COMPACT.pixels(), inspect.getHeight());
      assertEquals(inspect.getSize(), inspect.getVisibleRect().getSize());
      inspect.doClick(0);
      assertTrue(view.runLog().runs().isEmpty());
      return null;
    });
  }

  @Test
  void aFailedPlanOnlyAppearsAfterTheReviewedCommandIsApproved() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    var attempts = new LinkedBlockingQueue<Invocation>();
    var stopped = new CommandReport.Stopped(23);
    var report =
        new CommandReport(
            CommandReport.Stopped.FACT + "\nExit code 23.",
            "",
            "The fixture engine could not start planning.",
            new ProcessRunner.Lifecycle(
                ProcessRunner.Launch.LAUNCHED,
                ProcessRunner.DirectTermination.EXIT_OBSERVED,
                ProcessRunner.Descendants.NONE_OBSERVED,
                true),
            stopped);
    try {
      var panel =
          site.form(
              view,
              () -> MenuBars.dispatch(view, CommandFlow.PLAN),
              () ->
                  new PlanTestHooks.GenerationRun() {
                    public CommandReport run(Invocation invocation) {
                      attempts.add(invocation);
                      return report;
                    }

                    public void cancel() {}
                  });
      try {
        SwingUtilities.invokeAndWait(() -> {
          view.run("view.runs");
          assertTrue(view.runLog().runs().isEmpty());
          assertTrue(attempts.isEmpty());
          assertTrue(
              ((JTextArea) named(panel, "planGenerationPreview"))
                  .getText()
                  .contains("--json plan"));
          button(panel, "Run").doClick(0);
        });
        var approved = attempts.poll(10, TimeUnit.SECONDS);
        assertNotNull(approved);
        awaitState(
            () -> view.runLog().runs().stream().anyMatch(run -> run.state() == RunLog.State.FAILED),
            "the approved failure to reach Run");
        onEdt(() -> {
          assertFalse(panel.dismissed());
          assertEquals(1, view.runLog().runs().size());
          assertEquals(approved.preview(), ((JTextArea) named(view, "runCommand")).getText());
          var output = ((JTextArea) named(view, "runLocalOutput")).getText();
          assertTrue(output.contains("Exit code 23."), output);
          assertTrue(output.contains(report.stderr()), output);
          assertFalse(((JButton) named(view, "runLocalResultAction")).isVisible());
          assertFalse(view.runLog().cancellable());
          return null;
        });
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aFailedDefaultsReadRequiresAnotherRequestToRepeat() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.create(view, CommandFlow.PLAN, "", LIMIT);
      site.awaitCurrent(view, LIMIT);
      editFloor(view);
      saveFloor(view);
      var manifests = Files.writeString(site.root().resolve(".ae/manifests"), "Not a directory");
      SwingUtilities.invokeAndWait(() -> view.run("plan.repeat"));
      awaitState(
          () ->
              view.statusBar().hasAction("status.details")
                  && view.statusBar().message().startsWith("Studio couldn’t read saved files"),
          "Repeat to report the failed defaults read");
      Files.delete(manifests);
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      awaitState(() -> !view.loading(), "the repaired site to refresh");
      assertEquals(
          1, onEdt(() -> view.commandRuns().history(site.root(), "planGeneration").size()));
      var form = site.form(view, () -> view.run("plan.repeat"));
      try {
        assertNotNull(site.runs().poll(10, TimeUnit.SECONDS), "the new Repeat to launch");
        assertEquals(
            2, onEdt(() -> view.commandRuns().history(site.root(), "planGeneration").size()));
      } finally {
        SwingUtilities.invokeAndWait(form::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void repeatedClicksDuringSaveAndOpeningSubmitThePreviousSettingsOnce() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    var saves = new LinkedBlockingQueue<Runnable>();
    var forms = new LinkedBlockingQueue<PlanGenerationPanel>();
    try {
      site.create(view, CommandFlow.PLAN, "", LIMIT);
      site.awaitCurrent(view, LIMIT);
      editFloor(view);
      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(view.editorPanel(), saves::add);
        view.configurePlanPanel(path -> {
          var panel = PlanTestHooks.planGenerationPanel(path, site::adapter, () -> {});
          forms.add(panel);
          view.run("plan.repeat");
          return panel;
        });
        view.run("plan.repeat");
        view.run("plan.repeat");
      });
      var saved = saves.poll(10, TimeUnit.SECONDS);
      assertNotNull(saved, "Repeat to write the edited design");
      SwingUtilities.invokeAndWait(saved);
      var run = site.runs().poll(10, TimeUnit.SECONDS);
      assertNotNull(run, "Repeat to launch a plan");
      assertEquals(
          List.of(
              "--json",
              "plan",
              "--snapshot",
              site.snapshot(),
              "--registry",
              site.registry(),
              "--stage",
              LIMIT),
          run.arguments());
      assertEquals(
          2, onEdt(() -> view.commandRuns().history(site.root(), "planGeneration").size()));
      assertEquals(1, forms.size());
      assertTrue(saves.isEmpty());
      assertFalse(onEdt(() -> view.editorPanel().hasUnsavedDesignFiles()));
      assertTrue(Files.readString(site.root().resolve("floor.ae")).endsWith("\n\n"));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        forms.forEach(PlanGenerationPanel::close);
        view.dispose();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(RepeatHandoff.class)
  void repeatStopsWhenASolveIsReportedAtAHandoff(RepeatHandoff handoff) throws Exception {
    checkRepeatHandoff(handoff, RepeatInterruption.SOLVE_REPORTED);
  }

  @ParameterizedTest
  @EnumSource(RepeatHandoff.class)
  void repeatRejectsAChangedDesignWithoutOfferingItsSolve(RepeatHandoff handoff) throws Exception {
    checkRepeatHandoff(handoff, RepeatInterruption.DESIGN_CHANGED);
  }

  @ParameterizedTest
  @EnumSource(
      value = RepeatHandoff.class,
      names = {"SAVE", "SUBMISSION"})
  void repeatDoesNotSubmitAfterTheSiteCloses(RepeatHandoff handoff) throws Exception {
    checkRepeatHandoff(handoff, RepeatInterruption.SITE_CLOSED);
  }

  private void checkRepeatHandoff(RepeatHandoff handoff, RepeatInterruption interruption)
      throws Exception {
    var site = Site.create(temporary);
    var findings = new AtomicReference<List<LanguageServer.Diagnostic>>(List.of());
    var view = site.open(Theme.LIGHT, findings::get);
    var saves = new LinkedBlockingQueue<Runnable>();
    var forms = new LinkedBlockingQueue<PlanGenerationPanel>();
    Runnable publish =
        () -> {
          if (interruption == RepeatInterruption.SITE_CLOSED) view.dispose();
          else {
            if (interruption == RepeatInterruption.DESIGN_CHANGED)
              view.editorPanel().selectedEditor().area().append("\n");
            findings.set(solveFinding());
          }
        };
    try {
      site.create(view, CommandFlow.PLAN, "", LIMIT);
      site.awaitCurrent(view, LIMIT);
      editFloor(view);
      if (handoff != RepeatHandoff.SAVE) saveFloor(view);

      SwingUtilities.invokeAndWait(() -> {
        EditorTestHooks.saveDelivery(view.editorPanel(), saves::add);
        view.configurePlanPanel(path -> {
          var panel = PlanTestHooks.planGenerationPanel(path, site::adapter, () -> {});
          forms.add(panel);
          if (handoff == RepeatHandoff.SUBMISSION) publish.run();
          return panel;
        });
        assertNull(view.unavailableReason("plan.repeat"));
        view.run("plan.repeat");
        if (handoff == RepeatHandoff.DEFAULTS) publish.run();
      });
      if (handoff == RepeatHandoff.SAVE) {
        var saved = saves.poll(10, TimeUnit.SECONDS);
        assertNotNull(saved, "Repeat to write the edited design");
        SwingUtilities.invokeAndWait(() -> {
          publish.run();
          saved.run();
        });
      }

      assertRepeatNotice(view, interruption);
      assertEquals(
          1, onEdt(() -> view.commandRuns().history(site.root(), "planGeneration").size()));
      assertTrue(site.runs().isEmpty(), "Repeat must not launch a plan.");
      if (handoff == RepeatHandoff.SUBMISSION) {
        assertNotNull(forms.peek(), "Repeat to reach the form before submission");
        assertTrue(onEdt(forms.peek()::dismissed));
      } else {
        assertTrue(forms.isEmpty(), "Repeat must stop before opening the form.");
      }
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        forms.forEach(PlanGenerationPanel::close);
        view.dispose();
      });
    }
  }

  private static void assertRepeatNotice(WorkspaceView view, RepeatInterruption interruption)
      throws Exception {
    if (interruption == RepeatInterruption.SITE_CLOSED) {
      awaitState(
          () -> "This site is closed.".equals(view.unavailableReason("plan.repeat")),
          "the site to close");
      return;
    }
    boolean changed = interruption == RepeatInterruption.DESIGN_CHANGED;
    var notice = changed ? "The design or world data changed." : "Solve floor first.";
    awaitState(() -> view.statusBar().message().startsWith(notice), notice);
    assertEquals(changed, onEdt(() -> view.unavailableReason("solve.for-plan") != null));
  }

  private static List<LanguageServer.Diagnostic> solveFinding() {
    return List.of(
        new LanguageServer.Diagnostic(
            "floor.ae",
            0,
            0,
            1,
            1,
            "AE3005",
            "",
            "stale",
            "Needs a solve.",
            null,
            "",
            "",
            "floor",
            true,
            "pending"));
  }

  private static void editFloor(WorkspaceView view) throws Exception {
    var floor = Path.of("floor.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(floor));
    awaitState(
        () -> floor.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy(),
        "the floor design file to open");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append("\n"));
  }

  private static void saveFloor(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    awaitState(
        () ->
            !view.editorPanel().hasUnsavedDesignFiles()
                && view.unavailableReason("plan.repeat") == null,
        "the saved design to be ready for Repeat");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewingThePreviousStageKeepsItsConfirmedDesign(Theme theme) throws Exception {
    var site = Site.create(temporary);
    var initial = site.open(theme);
    try {
      site.createTwoLimits(initial);
      site.reopenChoice(initial, WIDER, LIMIT);
    } finally {
      SwingUtilities.invokeAndWait(initial::dispose);
    }
    var view = site.open(theme);
    try {
      site.awaitCurrent(view, LIMIT);
      String previous = site.id(LIMIT);
      assertEquals(previous, onEdt(view::selectedPlanId));
      site.reopenChoice(view, LIMIT, WIDER);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(stagingOffered(view));
        selectAdjacentRow(view, previous);
      });
      awaitState(
          () -> previous.equals(view.planPane().selectedPlanId()),
          "the previous stage to open from the list");
      onEdt(() -> {
        var disclosure = (AbstractButton) named(view.planPane(), "planDetailsDisclosure");
        disclosure.doClick(0);
        var design = (JTextArea) named(view.planPane(), "selectedPlanDesign");
        assertEquals(PlanDesignMatch.CONFIRMED.note(), design.getText());
        assertEquals("", view.applyPlanNotice(view.commandTarget(CommandForm.APPLY, previous)));
        assertEquals(site.id(WIDER), view.currentDesignPlan().id());
        assertFalse(stagingOffered(view));
        assertFalse(named(view.planPane(), "selectedPlanAgain").getParent().isVisible());
        screenshot(view.planPane(), "plan-staging-previous-" + theme.id(), 350, 650);
        assertEquals(rowIndex(view, previous), planRows(view).getSelectedIndex());
        assertRow(view, previous, ", Has block changes");
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void lateDesignEvidenceUpdatesTheNonpreferredRowWithoutMovingSelection() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      String previous = site.id(LIMIT);
      String preferred = site.id(WIDER);
      var delivery = new LinkedBlockingQueue<Runnable>();
      var selectionEvents = new AtomicInteger();
      var visibleDataEvents = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        standIns(view).catalog.set(delivery::add);
        planRows(view).addListSelectionListener(event -> selectionEvents.incrementAndGet());
        planRows(view)
            .getAccessibleContext()
            .addPropertyChangeListener(event -> {
              if (AccessibleContext.ACCESSIBLE_VISIBLE_DATA_PROPERTY.equals(
                  event.getPropertyName())) visibleDataEvents.incrementAndGet();
            });
        view.dockHost().showPane("site");
      });
      var input = site.root().resolve(DATA.getFirst());
      var original = Files.readAllBytes(input);
      Files.writeString(input, "{\"ground\":1}");
      var changed = publishAfterInputWrite(view, delivery);
      onEdt(() -> {
        assertRow(view, previous, ". " + PlanDesignMatch.CHECKING.note());
        int events = visibleDataEvents.get();
        changed.run();
        assertRow(view, previous, ", Design differs. " + PlanDesignMatch.CHANGED.note());
        assertFalse(stagingOffered(view));
        assertTrue(visibleDataEvents.get() > events);
        return null;
      });
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      var superseded = nextCatalog(delivery);
      Files.write(input, original);
      var restored = publishAfterInputWrite(view, delivery);
      onEdt(() -> {
        assertRow(view, previous, ". " + PlanDesignMatch.CHECKING.note());
        superseded.run();
        assertRow(view, previous, ". " + PlanDesignMatch.CHECKING.note());
        restored.run();
        assertRow(view, previous, ", Has block changes");
        assertTrue(stagingOffered(view));
        assertEquals(preferred, view.selectedPlanId());
        assertEquals(rowIndex(view, preferred), planRows(view).getSelectedIndex());
        assertEquals(0, selectionEvents.get());
        assertEquals("site", view.dockHost().selectedTaskPane());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aReplacementWithTheSameIdAndDateNeedsItsOwnCellRead() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      String previous = site.id(LIMIT);
      String preferred = site.id(WIDER);
      var manifest = site.planFile(LIMIT, "manifest.json");
      var original = Files.readString(manifest);
      var originalPlan = PlanInspection.inspect(site.root(), previous);
      var build = originalPlan.manifest().provenance().engineBuild();
      var replacement = original.replace(build, "sha256:" + "d".repeat(64));
      assertNotEquals(original, replacement);
      var date = FileTime.from(Instant.now().plusSeconds(120));
      Files.setLastModifiedTime(manifest, date);
      var delivery = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> standIns(view).catalog.set(delivery::add));
      rescan(view, delivery);
      openPlanRow(view, previous);
      openPlanRow(view, preferred);
      var scope = onEdt(() -> view.siteMemory().state().planned());
      onEdt(() -> {
        assertRow(view, previous, ", Has block changes");
        view.dockHost().showPane("site");
        return null;
      });
      Files.writeString(manifest, replacement);
      Files.setLastModifiedTime(manifest, date);
      var replacementVersion = PlanInspection.inspect(site.root(), previous).version();
      assertNotNull(replacementVersion);
      assertNotEquals(originalPlan.version(), replacementVersion);
      rescan(view, delivery);
      onEdt(() -> {
        assertEquals(PlanDesignMatch.DATES, view.planFreshness().facts().design(previous));
        assertRow(view, previous, ", Cells not read");
        assertEquals(preferred, view.selectedPlanId());
        assertEquals("site", view.dockHost().selectedTaskPane());
        assertEquals(scope, view.siteMemory().state().planned());
        return null;
      });
      openPlanRow(view, previous);
      assertEquals(replacementVersion, onEdt(() -> displayedVersion(view, previous)));
      assertEquals(PlanDesignMatch.DATES.note(), onEdt(() -> displayedDesign(view)));
      Files.writeString(manifest, original);
      Files.setLastModifiedTime(manifest, date);
      assertCatalogPublishesBeforeInspection(view, delivery, previous, replacementVersion);
      awaitState(
          () ->
              originalPlan.version().equals(displayedVersion(view, previous))
                  && PlanDesignMatch.CONFIRMED.note().equals(displayedDesign(view)),
          "the restored manifest to be inspected and display its confirmed design");
      onEdt(() -> {
        assertRow(view, previous, ", Has block changes");
        assertEquals("", view.applyPlanNotice(view.commandTarget(CommandForm.APPLY, previous)));
        assertTrue(displayedDate(view).startsWith("Confirmed "), displayedDate(view));
        assertEquals(scope, view.siteMemory().state().planned());
        assertEquals(rowIndex(view, previous), planRows(view).getSelectedIndex());
        assertEquals("site", view.dockHost().selectedTaskPane());
        return null;
      });
      renderReplacementWithReceiptSelected(site, view, delivery, date);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void renderReplacementWithReceiptSelected(
      Site site, WorkspaceView view, LinkedBlockingQueue<Runnable> delivery, FileTime older)
      throws Exception {
    var id = site.id(WIDER);
    var manifest = site.planFile(WIDER, "manifest.json");
    var original = PlanInspection.inspect(site.root(), id);
    var build = original.manifest().provenance().engineBuild();
    var replacement = Files.readString(manifest).replace(build, "sha256:" + "e".repeat(64));
    var date = FileTime.from(older.toInstant().plusSeconds(1));
    Files.setLastModifiedTime(manifest, date);
    var receipt = "r-000000000001";
    new ApplyReceiptFixture(receipt, site.id(LIMIT), "sandbox").save(site.root());
    rescan(view, delivery);
    openPlanRow(view, id);
    assertEquals(original.version(), onEdt(() -> displayedVersion(view, id)));
    var details = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      standIns(view).detail.set(details::add);
      view.selectStoredPlan(id);
      assertTrue(view.toolbarCommands().contains(CommandFlow.APPLY));
      assertNull(view.toolbarWaitReason(CommandFlow.APPLY));
    });
    var lateInspection = nextDetail(details);
    SwingUtilities.invokeAndWait(() -> view.openReceipt(receipt));
    SwingUtilities.invokeAndWait(nextDetail(details));

    Files.writeString(manifest, replacement);
    Files.setLastModifiedTime(manifest, date);
    var version = PlanInspection.inspect(site.root(), id).version();
    assertNotNull(version);
    assertNotEquals(original.version(), version);
    rescan(view, delivery);
    SwingUtilities.invokeAndWait(nextDetail(details));

    var opened = new LinkedBlockingQueue<CommandDefaults>();
    SwingUtilities.invokeAndWait(() -> {
      lateInspection.run();
      assertEquals(receipt, view.selectedReceiptId());
      assertTrue(PlanTestHooks.isReceiptShowing(view.planPane()));
      assertEquals(id, view.newestPlanId());
      assertEquals(version, view.planFreshness().planVersion(id));
      assertEquals(version, view.commandTarget(CommandForm.RENDER, id).version());
      assertRow(view, id, ", Cells not read");
      view.configureLocalCommand((form, choices) -> {
        assertEquals(CommandForm.RENDER, form);
        opened.add(choices);
      });
      var render = (JButton) named(view, "workspaceRender");
      assertTrue(render.isVisible());
      assertTrue(Buttons.acts(render));
      render.doClick(0);
    });
    var choices = opened.poll(5, TimeUnit.SECONDS);
    assertNotNull(choices, () -> view.statusBar().message());
    assertEquals(id, choices.plans().preferred());
    assertReplacementRead(view, details, id, version);
  }

  private static void assertReplacementRead(
      WorkspaceView view, LinkedBlockingQueue<Runnable> details, String id, String version)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.selectStoredPlan(id);
      assertTrue(view.toolbarCommands().contains(CommandFlow.APPLY));
      assertEquals(PlanUse.READING_PLAN, view.toolbarWaitReason(CommandFlow.APPLY));
    });
    SwingUtilities.invokeAndWait(nextDetail(details));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(PlanTestHooks.isReceiptShowing(view.planPane()));
      assertEquals(version, displayedVersion(view, id));
      assertRow(view, id, ", Has block changes");
      assertNull(view.toolbarWaitReason(CommandFlow.APPLY));
    });
  }

  private static Runnable nextDetail(LinkedBlockingQueue<Runnable> details)
      throws InterruptedException {
    var read = details.poll(5, TimeUnit.SECONDS);
    assertNotNull(read, "A completed detail should be waiting to publish.");
    return read;
  }

  private static void assertCatalogPublishesBeforeInspection(
      WorkspaceView view, LinkedBlockingQueue<Runnable> delivery, String id, String oldVersion)
      throws Exception {
    SwingUtilities.invokeAndWait(view::refreshArtifacts);
    var restored = nextCatalog(delivery);
    SwingUtilities.invokeAndWait(() -> {
      restored.run();
      assertEquals(PlanDesignMatch.CONFIRMED, view.planFreshness().facts().design(id));
      assertEquals(oldVersion, displayedVersion(view, id));
      assertEquals(PlanDesignMatch.UNKNOWN.note(), displayedDesign(view));
      assertTrue(displayedDate(view).startsWith("File modified "), displayedDate(view));
      var summary = (JTextArea) named(view.planPane(), "selectedPlanSnapshotLine");
      assertTrue(summary.getText().startsWith(PlanDesignMatch.UNKNOWN.note()), summary::getText);
      assertFalse(named(view.planPane(), "selectedPlanAgain").getParent().isVisible());
      assertFalse(stagingOffered(view));
      assertRow(view, id, ", Cells not read");
      view.configureLocalCommand((form, choices) -> {
        throw new AssertionError("Render opened for an inspection of the replaced plan.");
      });
      ((JButton) named(view.planPane(), "renderPlan")).doClick(0);
    });
    awaitState(
        () -> view.statusBar().message().startsWith("This plan changed."),
        "Render to refuse the replaced inspection");
  }

  private static String displayedVersion(WorkspaceView view, String id) {
    return view.commandTarget(CommandForm.APPLY, id).version();
  }

  private static String displayedDesign(WorkspaceView view) {
    return ((JTextArea) named(view.planPane(), "selectedPlanDesign")).getText();
  }

  private static String displayedDate(WorkspaceView view) {
    return ((JLabel) named(view.planPane(), "selectedPlanDate")).getText();
  }

  private static Runnable publishAfterInputWrite(
      WorkspaceView view, LinkedBlockingQueue<Runnable> delivery) throws Exception {
    SwingUtilities.invokeAndWait(() ->
        view.reviewedSiteChanged(new SiteDiskChange.Written(List.of(Path.of(DATA.getFirst())))));
    return nextCatalog(delivery);
  }

  private static void rescan(WorkspaceView view, LinkedBlockingQueue<Runnable> delivery)
      throws Exception {
    SwingUtilities.invokeAndWait(view::refreshArtifacts);
    SwingUtilities.invokeAndWait(nextCatalog(delivery));
  }

  private static Runnable nextCatalog(LinkedBlockingQueue<Runnable> delivery)
      throws InterruptedException {
    var result = delivery.poll(10, TimeUnit.SECONDS);
    assertNotNull(result, "A completed catalog should be waiting to publish.");
    return result;
  }

  private static void openPlanRow(WorkspaceView view, String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> planRows(view).setSelectedIndex(rowIndex(view, id)));
    awaitState(() -> id.equals(view.planPane().selectedPlanId()), "the selected plan " + id);
  }

  private static boolean stagingOffered(WorkspaceView view) {
    return named(view.planPane(), "selectedPlanChangeStageLimit").getParent().isVisible();
  }

  private static void selectAdjacentRow(WorkspaceView view, String id) {
    var list = planRows(view);
    int distance = rowIndex(view, id) - list.getSelectedIndex();
    assertEquals(1, Math.abs(distance), "The two confirmed stages should be adjacent.");
    String action = distance > 0 ? "selectNextRow" : "selectPreviousRow";
    list.getActionMap()
        .get(action)
        .actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, action));
  }

  private static JList<?> planRows(WorkspaceView view) {
    return (JList<?>) named(view.planPane(), "planRecords");
  }

  private static int rowIndex(WorkspaceView view, String id) {
    var model = planRows(view).getModel();
    for (int i = 0; i < model.getSize(); i++)
      if (PlanTestHooks.isRow(model.getElementAt(i), id)) return i;
    throw new AssertionError("No row for " + id);
  }

  private static void assertRow(WorkspaceView view, String id, String expectedStatus) {
    var list = planRows(view);
    int index = rowIndex(view, id);
    list.setSize(350, list.getPreferredSize().height);
    var child = list.getAccessibleContext().getAccessibleChild(index);
    var name = child.getAccessibleContext().getAccessibleName();
    assertTrue(name.endsWith(expectedStatus), name);
    var cell = list.getCellBounds(index, index);
    var hover =
        new MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, cell.x + 1, cell.y + 1, 0, false);
    assertEquals(name, list.getToolTipText(hover));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void opensConfirmedLimitsAndTheSingleStageAfterTheInputDatesAdvance(Theme theme)
      throws Exception {
    var site = Site.create(temporary);
    var view = site.open(theme);
    try {
      site.create(view, CommandFlow.PLAN, "", SINGLE);
      site.awaitCurrent(view, SINGLE);
      assertEquals(
          PlanTestHooks.PLAN_IS_CURRENT, onEdt(() -> view.unavailableReason("plan.repeat")));
      site.create(view, CommandFlow.STAGING, SINGLE, LIMIT);
      site.awaitCurrent(view, LIMIT);
      assertEquals(
          new PlanInspection.Staging(3, 100),
          PlanInspection.inspect(site.root(), site.id(LIMIT)).manifest().staging().orElseThrow());
      var first = onEdt(() -> view.siteMemory().state().planned());
      site.advanceInputDates();
      site.create(view, CommandFlow.STAGING, LIMIT, WIDER);
      site.awaitCurrent(view, WIDER);
      assertEquals(
          PlanDesignMatch.CONFIRMED,
          onEdt(() -> view.planFreshness().facts().design(site.id(LIMIT))));
      assertNull(onEdt(() -> PlanTestHooks.compare(view.planFreshness(), site.id(LIMIT), false)));
      site.reopenChoice(view, WIDER, LIMIT);
      assertEquals(first.createdAt(), onEdt(() -> view.siteMemory().state().planned().createdAt()));
      assertEquals(
          first.manifestFingerprint(),
          onEdt(() -> view.siteMemory().state().planned().manifestFingerprint()));
      site.clearStagingFromSummary(view, theme);
      site.awaitCurrent(view, SINGLE);
      assertTrue(
          PlanInspection.inspect(site.root(), site.id(SINGLE)).manifest().staging().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    site.assertReuseAfterReopen(theme);
  }

  @Test
  void newestPlanGoesToTheReusedPlanRatherThanTheFirstListed() throws Exception {
    var site = Site.create(temporary);
    site.write(LIMIT);
    site.write(WIDER);
    Files.setLastModifiedTime(
        site.planFile(LIMIT, "manifest.json"), FileTime.from(Instant.ofEpochSecond(1)));
    Files.setLastModifiedTime(
        site.planFile(WIDER, "manifest.json"), FileTime.from(Instant.ofEpochSecond(2)));
    var view = site.open(Theme.LIGHT);
    try {
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), site.id(WIDER)), "the default saved plan");
      site.completeInBackground(view, LIMIT);
      site.awaitCurrent(view, LIMIT);
      openPlanRow(view, site.id(WIDER));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            site.id(WIDER),
            SiteArtifacts.read(site.root()).plans().getFirst().id(),
            "the first listed plan");
        assertEquals(site.id(LIMIT), view.newestPlanId());
        view.run("go.newest-plan");
        assertEquals(site.id(LIMIT), view.selectedPlanId());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aCompletedPlanCanReuseAnOlderPublicationWithoutTakingOverDeliberateBrowsing()
      throws Exception {
    var site = Site.create(temporary);
    site.write(LIMIT);
    site.write(WIDER);
    var older = site.planFile(LIMIT, "manifest.json");
    var olderDate = FileTime.from(Instant.ofEpochSecond(1));
    Files.setLastModifiedTime(older, olderDate);
    Files.setLastModifiedTime(
        site.planFile(WIDER, "manifest.json"), FileTime.from(Instant.ofEpochSecond(2)));
    var version = PlanDesignInputs.read(site.root(), site.id(LIMIT)).manifestFingerprint();
    var view = site.open(Theme.LIGHT);
    try {
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), site.id(WIDER)), "the default saved plan");
      var preview = onEdt(() -> view.previewData().displayedPlan());
      site.completeInBackground(view, LIMIT);
      site.awaitCurrent(view, LIMIT);
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), site.id(LIMIT)),
          "the reused plan in the summary");
      assertEquals(olderDate, Files.getLastModifiedTime(older));
      assertEquals(
          version, PlanDesignInputs.read(site.root(), site.id(LIMIT)).manifestFingerprint());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(site.id(LIMIT), view.selectedPlanId());
        assertEquals(preview, view.previewData().displayedPlan());
      });

      openPlanRow(view, site.id(WIDER));
      site.completeInBackground(view, SINGLE);
      site.awaitCurrent(view, SINGLE);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(site.id(WIDER), view.selectedPlanId());
        assertEquals(site.id(WIDER), view.previewData().displayedPlan().id());
        assertEquals(site.id(SINGLE), view.newestPlanId());
        view.run("go.newest-plan");
        assertEquals(site.id(SINGLE), view.selectedPlanId());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aCompletedRunWithUnconfirmedDesignBytesStillAllowsChangingTheLimit() throws Exception {
    var site = Site.create(temporary);
    site.write(LIMIT);
    var manifest = PlanDesignInputs.read(site.root(), site.id(LIMIT));
    var uncertain =
        new SiteState.Planned(
            site.id(LIMIT),
            null,
            System.currentTimeMillis(),
            site.snapshot(),
            site.registry(),
            manifest.manifestFingerprint());
    SiteStateStore.open(site.preferences().siteStatesDirectory(), site.root())
        .save(SiteState.empty().withPlanned(uncertain));
    var view = site.open(Theme.LIGHT);
    try {
      assertEquals(
          PlanDesignMatch.UNCONFIRMED,
          onEdt(() -> view.planFreshness().facts().design(site.id(LIMIT))));
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          assertEquals(LIMIT, limit(panel).getText());
          assertTrue(
              Buttons.acts(button(panel, "Run")), "Unconfirmed inputs need a command review.");
          assertNull(named(panel, "planGenerationOpenSaved"));
          return null;
        });
        site.submit(view, panel, SINGLE);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
      site.awaitCurrent(view, SINGLE);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anOlderExactConfirmationCanLearnItsStageFromTheSameManifest() throws Exception {
    var site = Site.create(temporary);
    site.write(LIMIT);
    var manifest = PlanDesignInputs.read(site.root(), site.id(LIMIT));
    var old =
        new SiteState.Planned(
            site.id(LIMIT),
            CommandTestHooks.designFingerprint(
                site.root(), DemoSite.scanFiles(site.root()), manifest),
            1L,
            site.snapshot(),
            site.registry(),
            manifest.manifestFingerprint());
    SiteStateStore.open(site.preferences().siteStatesDirectory(), site.root())
        .save(SiteState.empty().withPlanned(old));
    var view = site.open(Theme.LIGHT);
    try {
      site.awaitCurrent(view, LIMIT);
      site.create(view, CommandFlow.STAGING, LIMIT, WIDER);
      site.awaitCurrent(view, WIDER);
      site.reopenChoice(view, WIDER, LIMIT);
      assertEquals(old.createdAt(), onEdt(() -> view.siteMemory().state().planned().createdAt()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {SINGLE, LIMIT})
  void aReturnedStageMustMatchTheFrozenCommandWithFullPrefixedSelectors(String requested)
      throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      var command =
          PlanGeneration.invocation(
              site.root().resolve("ae"),
              site.root(),
              "sha256:" + site.snapshot(),
              "sha256:" + site.registry(),
              requested);
      var completed =
          view.commandRuns()
              .submit("planGeneration", command, site.adapterReturning(LIMIT), 10_000);
      assertNotNull(completed);
      assertEquals(command, site.runs().poll(10, TimeUnit.SECONDS));
      site.awaitCurrent(view, LIMIT);
      boolean matching = requested.equals(LIMIT);
      assertEquals(
          matching ? new SiteState.StageChoice(100) : SiteState.StageChoice.UNKNOWN,
          completed.planConfirmation().stageChoice());
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          assertEquals(LIMIT, limit(panel).getText());
          assertEquals(!matching, canCreate(panel));
          assertEquals(matching, button(panel, "OpenSaved") != null);
          return null;
        });
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aChangedCompanionIsNeverOpenedAsTheMatchingPlan() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.create(view, CommandFlow.PLAN, "", LIMIT);
      site.awaitCurrent(view, LIMIT);
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        Files.writeString(site.planFile(LIMIT, "stages.json"), "{}");
        onEdt(() -> {
          button(panel, "OpenSaved").doClick(0);
          return null;
        });
        awaitState(() -> result(panel).contains(PlanTestHooks.CHANGED), "the changed-plan refusal");
        assertTrue(site.runs().isEmpty(), "Opening a matching plan must never launch ae.");
        assertFalse(onEdt(panel::dismissed));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aReplacedAlternateManifestNeedsItsOwnNewConfirmation() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      var original = PlanDesignInputs.read(site.root(), site.id(LIMIT)).manifestFingerprint();
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          limit(panel).setText(LIMIT);
          assertNotNull(button(panel, "OpenSaved"));
          return null;
        });
        var replaced = site.planFile(LIMIT, "manifest.json");
        Files.writeString(
            replaced, Files.readString(replaced).replace(site.snapshot(), "d".repeat(64)));
        assertNotNull(PlanInspection.inspect(site.root(), site.id(LIMIT)).manifest());
        SwingUtilities.invokeAndWait(() -> button(panel, "OpenSaved").doClick(0));
        awaitState(() -> canCreate(panel), "a reviewed compile to replace the unavailable choice");
        assertEquals(site.id(WIDER), onEdt(() -> view.currentDesignPlan().id()));
        assertTrue(site.runs().isEmpty());
        site.submit(view, panel, LIMIT);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
      site.awaitCurrent(view, LIMIT);
      var confirmed = onEdt(() -> view.siteMemory().state().planned());
      assertNotEquals(original, confirmed.manifestFingerprint());
      assertEquals(
          PlanDesignInputs.read(site.root(), site.id(LIMIT)).manifestFingerprint(),
          confirmed.manifestFingerprint());
      site.reopenChoice(view, LIMIT, WIDER);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void changedDataStartsANewSetEvenWhenTheManifestAndModelStayIdentical() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      var before = onEdt(() -> view.siteMemory().state().planned());
      Files.writeString(site.root().resolve(DATA.getFirst()), "{\"ground\":1}");
      SwingUtilities.invokeAndWait(() -> view.refreshArtifacts());
      awaitState(
          () -> view.planFreshness().facts().design(site.id(WIDER)) == PlanDesignMatch.CHANGED,
          "the changed ground to invalidate the previous scope");
      site.create(view, CommandFlow.PLAN, "", WIDER);
      site.awaitCurrent(view, WIDER);
      var after = onEdt(() -> view.siteMemory().state().planned());
      assertEquals(before.manifestFingerprint(), after.manifestFingerprint());
      assertNotEquals(before.designFingerprint(), after.designFingerprint());
      assertTrue(after.alternatives().isEmpty());
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          limit(panel).setText(LIMIT);
          assertTrue(canCreate(panel));
          assertNull(button(panel, "OpenSaved"));
          return null;
        });
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void delayedReadsCannotOpenAnEarlierChoiceOrOpenAfterClose() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      var completed = new LinkedBlockingQueue<Runnable>();
      try {
        SwingUtilities.invokeAndWait(() -> {
          PlanTestHooks.reuseDeliveryForTest(panel, completed::add);
          limit(panel).setText(LIMIT);
          button(panel, "OpenSaved").doClick(0);
        });
        var earlier = nextReuse(completed);
        SwingUtilities.invokeAndWait(() -> {
          limit(panel).setText(WIDER);
          earlier.run();
          assertFalse(panel.dismissed());
          assertEquals(site.id(WIDER), view.currentDesignPlan().id());
          assertTrue(Buttons.acts(button(panel, "OpenSaved")));
          button(panel, "OpenSaved").doClick(0);
        });
        var closed = nextReuse(completed);
        SwingUtilities.invokeAndWait(() -> {
          panel.close();
          closed.run();
          assertFalse(panel.dismissed());
          assertEquals(site.id(WIDER), view.currentDesignPlan().id());
        });
        assertTrue(site.runs().isEmpty());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aDelayedMatchCannotOpenAfterTheOriginChanges() throws Exception {
    var site = Site.create(temporary);
    var view = site.open(Theme.LIGHT);
    try {
      site.createTwoLimits(view);
      var panel = site.form(view, () -> view.run(CommandFlow.STAGING));
      var completed = new LinkedBlockingQueue<Runnable>();
      try {
        SwingUtilities.invokeAndWait(() -> {
          PlanTestHooks.reuseDeliveryForTest(panel, completed::add);
          limit(panel).setText(LIMIT);
          button(panel, "OpenSaved").doClick(0);
        });
        var before = nextReuse(completed);
        var origin = site.planFile(WIDER, "manifest.json");
        Files.writeString(
            origin, Files.readString(origin).replace(site.snapshot(), "d".repeat(64)));
        SwingUtilities.invokeAndWait(view::refreshArtifacts);
        var version = PlanDesignInputs.read(site.root(), site.id(WIDER)).manifestFingerprint();
        awaitState(
            () ->
                version.equals(
                    PlanTestHooks.plan(view.planFreshness(), site.id(WIDER))
                        .designInputs()
                        .manifestFingerprint()),
            "the replacement origin to reach the workspace");
        SwingUtilities.invokeAndWait(before);
        assertFalse(onEdt(panel::dismissed));
        assertTrue(site.runs().isEmpty());
        assertEquals(site.id(WIDER), onEdt(() -> view.siteMemory().state().planned().planId()));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static Runnable nextReuse(LinkedBlockingQueue<Runnable> reads)
      throws InterruptedException {
    var ready = reads.poll(10, TimeUnit.SECONDS);
    assertNotNull(ready, "A completed read should be waiting to publish.");
    return ready;
  }

  private static boolean canCreate(PlanGenerationPanel panel) {
    var create = button(panel, "Run");
    return create != null && create.isEnabled();
  }

  private static void awaitConfirmed(WorkspaceView view, String plan) throws Exception {
    awaitState(
        () ->
            plan.equals(view.currentDesignPlan().id())
                && view.planFreshness().facts().design(plan) == PlanDesignMatch.CONFIRMED,
        "the current confirmed plan " + plan);
    assertEquals(
        PlanTestHooks.PLAN_IS_CURRENT, onEdt(() -> view.unavailableReason(CommandFlow.PLAN)));
    assertNull(onEdt(() -> view.unavailableReason(CommandFlow.STAGING)));
  }

  private static JButton button(PlanGenerationPanel panel, String suffix) {
    return (JButton) named(panel, "planGeneration" + suffix);
  }

  private static JTextField limit(PlanGenerationPanel panel) {
    return (JTextField) named(panel, "planGenerationStage");
  }

  private static String result(PlanGenerationPanel panel) {
    return ((JTextArea) named(panel, "planGenerationSummary")).getText();
  }

  private static void screenshot(JComponent panel, String name, int width, int height)
      throws IOException {
    panel.setSize(width, height);
    layout(panel);
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      panel.paint(graphics);
    } finally {
      graphics.dispose();
    }
    var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
    ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
  }

  private static void layout(Container component) {
    component.doLayout();
    for (var child : component.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static DemoSite localModel(
      Path root,
      String snapshot,
      String registry,
      Supplier<List<LanguageServer.Diagnostic>> findings) {
    var context =
        new LanguageContext(
            1,
            new LanguageContext.Input(snapshot, "client"),
            new LanguageContext.Input(registry, "client"));
    var fallback = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "context", "chosenContext" -> Optional.of(context);
                      case "diagnostics" -> findings.get();
                      default -> method.invoke(fallback, args);
                    });
    return DemoSiteFixture.localWithFakeLanguage(root, language, DemoSite.scanFiles(root));
  }

  private record Site(
      Path root,
      StudioPreferences preferences,
      String snapshot,
      String registry,
      Map<String, SavedPlan> plans,
      LinkedBlockingQueue<Invocation> runs) {
    static Site create(Path temporary) throws Exception {
      var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
      for (var name : List.of("floor.ae", "site.ae"))
        Files.copy(ONE_BOX.resolve(name), root.resolve(name));
      for (var name : DATA) {
        var file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{}");
      }
      var stagePlan = SiteArtifacts.read(FIXTURES.resolve("staged")).plans().getFirst();
      var snapshot = stagePlan.snapshot();
      var registry = stagePlan.registry();
      Files.writeString(
          Files.createDirectories(root.resolve(".ae/snapshots")).resolve(snapshot + ".json"), "{}");
      Files.copy(
          TEMPLATE.resolve("registry.json"),
          Files.createDirectories(root.resolve(".ae/registry")).resolve(registry + ".json"));
      var preferences = new StudioPreferences(temporary.resolve("preferences/settings.properties"));
      var plans =
          Map.of(
              SINGLE, SavedPlan.create(null),
              LIMIT, SavedPlan.create("{\"max_cells\":100,\"stages\":[100,100,56]}"),
              WIDER, SavedPlan.create("{\"max_cells\":128,\"stages\":[128,128]}"));
      var site =
          new Site(root, preferences, snapshot, registry, plans, new LinkedBlockingQueue<>());
      // On a filesystem without change time, the worker learns dependency paths before the run
      // from an existing manifest. Its old date leaves the normal Create plan action available.
      site.write(SINGLE);
      Files.setLastModifiedTime(
          site.planFile(SINGLE, "manifest.json"), FileTime.from(Instant.EPOCH));
      return site;
    }

    WorkspaceView open(Theme theme) throws Exception {
      return open(theme, List::of);
    }

    WorkspaceView open(Theme theme, Supplier<List<LanguageServer.Diagnostic>> findings)
        throws Exception {
      var model = localModel(root, snapshot, registry, findings);
      var standIns = new StandIns();
      var view =
          onEdt(() -> {
            StudioTheme.install(theme);
            var mutations = new MutationRuns();
            return WorkspaceView.of(model)
                .changeTheme(changed -> {})
                .preferences(preferences)
                .mutationRuns(mutations)
                .engine(WorkspaceEngine.fixed(new Engine(root.resolve("ae"))))
                .prompts(standIns.prompts())
                .deliveries(standIns.deliveries())
                .build();
          });
      STAND_INS.put(view, standIns);
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
      return view;
    }

    PlanGenerationPanel form(WorkspaceView view, Runnable action) throws Exception {
      return form(view, action, this::adapter);
    }

    PlanGenerationPanel form(
        WorkspaceView view, Runnable action, Supplier<PlanTestHooks.GenerationRun> worker)
        throws Exception {
      var panels = new LinkedBlockingQueue<PlanGenerationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        view.configurePlanPanel(path -> {
          var panel = PlanTestHooks.planGenerationPanel(path, worker, () -> {});
          panels.add(panel);
          return panel;
        });
        action.run();
      });
      var panel = panels.poll(10, TimeUnit.SECONDS);
      assertNotNull(panel, () -> "The plan form did not open: " + view.statusBar().message());
      // The factory publishes the identity. Drain the event that applies the real form defaults.
      SwingUtilities.invokeAndWait(() -> {});
      return panel;
    }

    void create(WorkspaceView view, String action, String initial, String stage) throws Exception {
      var panel = form(view, () -> MenuBars.dispatch(view, action));
      try {
        assertEquals(initial, onEdt(() -> limit(panel).getText()));
        submit(view, panel, stage);
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }

    void createTwoLimits(WorkspaceView view) throws Exception {
      create(view, CommandFlow.PLAN, "", LIMIT);
      awaitCurrent(view, LIMIT);
      create(view, CommandFlow.STAGING, LIMIT, WIDER);
      awaitCurrent(view, WIDER);
    }

    void completeInBackground(WorkspaceView view, String stage) throws Exception {
      var finish = new CountDownLatch(1);
      var invocation =
          PlanGeneration.invocation(root.resolve("ae"), root, snapshot, registry, stage);
      var adapter = adapter();
      try {
        SwingUtilities.invokeAndWait(() -> {
          var entry =
              view.commandRuns()
                  .submit(
                      "planGeneration",
                      invocation,
                      new PlanTestHooks.GenerationRun() {
                        @Override
                        public CommandReport run(Invocation requested) {
                          try {
                            assertTrue(finish.await(10, TimeUnit.SECONDS));
                          } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(interrupted);
                          }
                          return adapter.run(requested);
                        }

                        @Override
                        public void cancel() {
                          finish.countDown();
                        }
                      },
                      15_000);
          assertTrue(CommandTestHooks.background(entry));
        });
      } finally {
        finish.countDown();
      }
      assertEquals(invocation, runs.poll(10, TimeUnit.SECONDS));
    }

    void clearStagingFromSummary(WorkspaceView view, Theme theme) throws Exception {
      awaitState(
          () ->
              buttonInSummary(view).getParent().isVisible()
                  && Actions.get(CommandFlow.STAGING)
                      .name()
                      .equals(buttonInSummary(view).getText()),
          "the stage action in the current plan summary");
      var panel = form(view, () -> buttonInSummary(view).doClick(0));
      try {
        onEdt(() -> {
          screenshot(view.planPane(), "plan-staging-summary-" + theme.id(), 300, 560);
          assertEquals(LIMIT, limit(panel).getText());
          assertTrue(button(panel, "OpenSaved").getParent().isVisible());
          assertNull(named(panel, "planGenerationRun"));
          String open = "Keep these choices to verify and open the saved plan.";
          assertEquals(open, panel.introText().getText());
          assertEquals(open, panel.introText().getAccessibleContext().getAccessibleName());
          limit(panel).setText("");
          var size = panel.getPreferredSize();
          screenshot(panel, "plan-staging-single-saved-" + theme.id(), size.width, size.height);
          assertNotNull(named(panel, "planGenerationOpenSaved"));
          button(panel, "OpenSaved").doClick(0);
          return null;
        });
        awaitState(panel::dismissed, "the saved single-stage plan to open");
        assertTrue(runs.isEmpty());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }

    private static JButton buttonInSummary(WorkspaceView view) {
      return (JButton) named(view.planPane(), "selectedPlanChangeStageLimit");
    }

    void assertReuseAfterReopen(Theme theme) throws Exception {
      var reopened = open(theme);
      try {
        awaitCurrent(reopened, SINGLE);
        assertEquals(id(SINGLE), onEdt(reopened::selectedPlanId));
        var panel = form(reopened, () -> reopened.run(CommandFlow.STAGING));
        try {
          onEdt(() -> {
            assertEquals("", limit(panel).getText());
            assertNull(named(panel, "planGenerationRun"));
            assertTrue(button(panel, "OpenSaved").getParent().isVisible());
            limit(panel).setText(WIDER);
            var size = panel.getPreferredSize();
            screenshot(panel, "plan-staging-open-saved-" + theme.id(), size.width, size.height);
            assertEquals(id(SINGLE), reopened.currentDesignPlan().id());
            button(panel, "OpenSaved").doClick(0);
            return null;
          });
          awaitState(
              () ->
                  panel.dismissed()
                      && reopened.statusBar().message().contains("Opened the saved plan"),
              "the matching plan to open");
          assertEquals(id(WIDER), onEdt(reopened::selectedPlanId));
          assertTrue(runs.isEmpty());
          assertTrue(reopened.commandRuns().history(root, "planGeneration").isEmpty());
        } finally {
          SwingUtilities.invokeAndWait(panel::close);
        }
      } finally {
        SwingUtilities.invokeAndWait(reopened::dispose);
      }
    }

    void reopenChoice(WorkspaceView view, String current, String choice) throws Exception {
      var panel = form(view, () -> view.run(CommandFlow.STAGING));
      try {
        onEdt(() -> {
          assertEquals(current, limit(panel).getText());
          limit(panel).setText(choice);
          assertEquals(id(current), view.currentDesignPlan().id());
          button(panel, "OpenSaved").doClick(0);
          return null;
        });
        awaitState(panel::dismissed, "the saved stage choice to open");
        awaitCurrent(view, choice);
        assertTrue(runs.isEmpty());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }

    void awaitCurrent(WorkspaceView view, String stage) throws Exception {
      awaitConfirmed(view, id(stage));
    }

    String id(String stage) {
      return plans.get(stage).id();
    }

    Path planFile(String stage, String file) {
      return root.resolve(".ae/plans").resolve(id(stage)).resolve(file);
    }

    void advanceInputDates() throws IOException {
      var later = FileTime.from(Instant.now().plusSeconds(60));
      for (var name : DATA) Files.setLastModifiedTime(root.resolve(name), later);
    }

    private void submit(WorkspaceView view, PlanGenerationPanel panel, String stage)
        throws Exception {
      var args =
          new ArrayList<>(
              List.of("--json", "plan", "--snapshot", snapshot, "--registry", registry));
      if (!stage.isEmpty()) args.addAll(List.of("--stage", stage));
      assertTrue(runs.isEmpty());
      SwingUtilities.invokeAndWait(() -> {
        limit(panel).setText(stage);
        assertTrue(Buttons.acts(button(panel, "Run")));
        assertTrue(panel.introText().getText().startsWith("Create a plan from saved design files"));
        var command = (JTextArea) named(panel, "planGenerationPreview");
        assertTrue(command.getText().contains(String.join(" ", args)), command::getText);
        button(panel, "Run").doClick(0);
      });
      var invocation = runs.poll(10, TimeUnit.SECONDS);
      assertNotNull(invocation, () -> "No command started: " + onResult(panel));
      assertEquals(args, invocation.arguments());
      awaitState(
          () ->
              view.commandRuns().history(root, "planGeneration").stream()
                  .anyMatch(entry ->
                      entry.invocation == invocation
                          && entry.succeeded()
                          && id(stage).equals(entry.planConfirmation().planId())),
          "the exact reviewed command to complete");
    }

    private static String onResult(PlanGenerationPanel panel) {
      try {
        return onEdt(() -> result(panel));
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    }

    private PlanTestHooks.GenerationRun adapter() {
      return adapterReturning(null);
    }

    private PlanTestHooks.GenerationRun adapterReturning(String returnedStage) {
      return new PlanTestHooks.GenerationRun() {
        @Override
        public CommandReport run(Invocation invocation) {
          assertFalse(SwingUtilities.isEventDispatchThread());
          runs.add(invocation);
          var args = invocation.arguments();
          String stage =
              returnedStage != null
                  ? returnedStage
                  : args.contains("--stage") ? args.getLast() : SINGLE;
          try {
            write(stage);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
          return new CommandReport(
              "Plan created.",
              "",
              "",
              ProcessRunner.Lifecycle.notLaunched(),
              new CommandReport.Plan(
                  new PlanEvents.Finished(id(stage), ".ae/plans/" + id(stage), List.of())));
        }

        @Override
        public void cancel() {}
      };
    }

    private void write(String stage) throws IOException {
      var saved = plans.get(stage);
      var destination = planFile(stage, "manifest.json").getParent();
      if (Files.exists(destination)) return;
      Files.createDirectories(destination.resolve("cells"));
      for (var file : List.of("cells/c.0.0.json", "order.json", "registry.json"))
        Files.copy(TEMPLATE.resolve(file), destination.resolve(file));
      if (saved.stages() != null)
        Files.writeString(destination.resolve("stages.json"), saved.stages());
      Files.writeString(destination.resolve("manifest.json"), saved.manifest());
    }
  }

  /// The alternatives have the same cells, order, model and inputs. Only the stages companion
  /// changes the content-addressed identity.
  private record SavedPlan(String id, String manifest, String stages) {
    static SavedPlan create(String stages) throws NoSuchAlgorithmException {
      var manifest = new TreeMap<>(Json.object(Json.read(TEMPLATE.resolve("manifest.json"))));
      var info = manifest.remove("info");
      manifest.remove("plan_id");
      manifest.put("data_files", DATA);
      if (stages != null) {
        var files = new TreeMap<>(Json.object(manifest.get("files")));
        files.put("stages.json", "sha256:" + digest(stages));
        manifest.put("files", files);
      }
      var id = "p-" + digest(Json.encode(manifest)).substring(0, 16);
      manifest.put("plan_id", id);
      manifest.put("info", info);
      return new SavedPlan(id, Json.encode(manifest), stages);
    }

    private static String digest(String value) throws NoSuchAlgorithmException {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
  }
}
