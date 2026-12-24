package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.plan.FormSlots;
import org.assemblyengine.studio.workspace.plan.PlanForm;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanStanding;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Repeat reuses the last plan's settings for the saved design, so it saves unsaved design files
/// first, and asks for no save the editor would refuse. Built without a window: the editor is a
/// stand-in for what [DesignDocuments] offers.
class PlanWorkflowRepeatTest {
  @TempDir Path site;

  @Test
  void repeatSavesUnsavedDesignFilesFirstAndNeverWhileTheEditorRefusesASave() throws Exception {
    var blocked = new AtomicBoolean(true);
    var saves = new AtomicInteger();
    var documents =
        new DesignDocuments() {
          @Override
          public boolean hasUnsavedDesignFiles() {
            return true;
          }

          @Override
          public void saveDesignFiles(Consumer<EditorPanel.SaveOutcome> done) {
            saves.incrementAndGet();
          }

          @Override
          public boolean isBusy() {
            return blocked.get();
          }

          @Override
          public boolean fileOperationBlocked() {
            return blocked.get();
          }

          @Override
          public long designEditGeneration() {
            return 0;
          }
        };
    var runs = new LocalCommandRuns(new MutationRuns().ownership());
    var lastPlan = finishedPlan(runs);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var workflow = workflow(documents, runs);
      workflow.submitted(new PlanGenerationPanel.Settings("snapshot", "blocks", "1"), lastPlan);

      workflow.repeat();
      assertEquals(0, saves.get(), "Repeat asked for a save the editor refuses.");

      blocked.set(false);
      workflow.repeat();
      assertEquals(1, saves.get(), "Repeat reused the settings without saving the design first.");
    });
  }

  @Test
  void aRepeatStoppedByRefusedPaintingSaysWhyInTheForm() {
    var refused =
        new EditorPanel.SaveOutcome(
            null,
            null,
            new IOException("The engine refused it. Nothing was painted."),
            null,
            EditorPanel.SaveCompletion.NOT_PAINTED,
            null);
    assertEquals(
        "The engine refused it. Nothing was painted. Check the plan in the form.",
        PlanWorkflow.reviewAfter(refused));
  }

  private PlanWorkflow workflow(DesignDocuments documents, LocalCommandRuns runs) {
    var language = new UnavailableLanguageServer();
    var status = new StatusBar();
    var inputs = new SiteInputs(language, null, site);
    var pending = new PendingSolves(language);
    var standing =
        new PlanStanding(
            site,
            new SavedArtifactCatalog(),
            inputs,
            pending,
            documents::hasUnsavedDesignFiles,
            null,
            () -> false,
            null,
            null);
    var form =
        new PlanForm(new FormSlots(null, status, null, null), site, runs, null, null, null, null);
    return new PlanWorkflow(
        language, pending, documents, inputs, standing, null, null, form, status, () -> null);
  }

  private LocalCommandRuns.Entry finishedPlan(LocalCommandRuns runs) throws Exception {
    var entry =
        runs.submit(
            "planGeneration",
            new Invocation(Path.of("/ae"), site, List.of("--json", "plan")),
            new LocalCommandPanel.Run() {
              @Override
              public CommandReport run(Invocation invocation) {
                return new CommandReport(
                    "Plan created",
                    "",
                    "",
                    new ProcessRunner.Lifecycle(
                        ProcessRunner.Launch.LAUNCHED,
                        ProcessRunner.DirectTermination.EXIT_OBSERVED,
                        ProcessRunner.Descendants.NONE_OBSERVED,
                        true),
                    new CommandReport.Plan(
                        new PlanEvents.Finished("plan-1", ".ae/plans/plan-1", List.of())));
              }

              @Override
              public void cancel() {}
            },
            30_000);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (entry.running() && System.nanoTime() < deadline) Thread.sleep(10);
    SwingUtilities.invokeAndWait(() -> {});
    assertTrue(entry.succeeded(), "The plan run did not finish with a plan.");
    return entry;
  }
}
