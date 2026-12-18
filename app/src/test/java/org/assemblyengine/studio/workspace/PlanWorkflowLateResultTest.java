package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A plan or solve result that arrives late reaches the site, design and request it was made for,
/// or is dropped. It is never applied to whatever the window shows when it arrives.
class PlanWorkflowLateResultTest {
  private static final String DIGEST = "a".repeat(64);
  private static final String PLAN = "p-0123456789abcdef";
  private static final String GRADE = "grade";
  @TempDir Path temporary;
  private Path site;
  private final AtomicReference<List<LanguageServer.Diagnostic>> diagnostics =
      new AtomicReference<>(List.of());
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

  @BeforeEach
  void site() throws Exception {
    site = temporary.toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(site.resolve(".ae/manifests/" + DIGEST + ".json"), "{}");
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/registry/" + DIGEST + ".json"), "{}");
  }

  @Test
  void aPlanFinishingAfterTheDesignChangedOpensThatPlanAndSaysTheDesignMovedOn() throws Exception {
    var runs = runs();
    var view = open(runs);
    try {
      var release = new CountDownLatch(1);
      var run = startPlan(runs, release);
      // The window sees the run start before the design changes.
      await(() -> !view.commandRuns().history(site, "planGeneration").isEmpty());
      flush();
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().open(Path.of("site.ae"));
        view.editorPanel().selectedEditor().area().append("# edited while planning\n");
      });
      release.countDown();
      await(() -> !run.running());

      SwingUtilities.invokeAndWait(() -> view.commandResultAction(run));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(PLAN, view.selectedPlanId(), "the plan the run made");
        assertEquals(PlanWorkflow.CHANGED_SINCE_RUN, view.statusBar().message());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPlanFinishingWithTheDesignUnchangedSaysNothingAboutIt() throws Exception {
    var runs = runs();
    var view = open(runs);
    try {
      var release = new CountDownLatch(1);
      var run = startPlan(runs, release);
      await(() -> !view.commandRuns().history(site, "planGeneration").isEmpty());
      flush();
      release.countDown();
      await(() -> !run.running());
      SwingUtilities.invokeAndWait(() -> view.commandResultAction(run));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(PLAN, view.selectedPlanId());
        assertFalse(view.statusBar().message().contains(PlanWorkflow.CHANGED_SINCE_RUN));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPlanFinishingAfterTheWindowClosedIsDroppedThereAndKeptByTheSite() throws Exception {
    var runs = runs();
    var closed = open(runs);
    var release = new CountDownLatch(1);
    var run = startPlan(runs, release);
    await(() -> !closed.commandRuns().history(site, "planGeneration").isEmpty());
    flush();
    SwingUtilities.invokeAndWait(closed::dispose);
    release.countDown();
    await(() -> !run.running());

    // A result opened in the closed window, as its form or run list would, changes nothing there.
    SwingUtilities.invokeAndWait(() -> {
      var before = closed.statusBar().message();
      closed.commandResultAction(run);
      assertNull(closed.selectedPlanId());
      assertEquals(before, closed.statusBar().message());
    });

    var reopened = open(runs);
    try {
      await(() ->
          reopened.unavailableReason("plan.compare") != null
              && reopened.unavailableReason("plan.compare").startsWith("One saved plan."));
      SwingUtilities.invokeAndWait(() -> assertNull(reopened.unavailableReason("plan.render")));
    } finally {
      SwingUtilities.invokeAndWait(reopened::dispose);
    }
  }

  /// Create plan stops for a solve. The person selects another element while the solve runs. When
  /// it is done, the plan is offered again, and the selection stays where the person put it.
  @Test
  void aSolveFinishingAfterTheSelectionChangedOffersThePlanAndKeepsTheSelection() throws Exception {
    diagnostics.set(List.of(solveNeeded()));
    var view = open(runs());
    try {
      await(() -> view.unavailableReason("plan.again") == null);
      var opened = new AtomicReference<CommandForm>();
      SwingUtilities.invokeAndWait(() -> {
        view.configureLocalCommand((form, defaults) -> opened.set(form));
        view.run("plan.again");
        assertEquals("Solve grade first.", view.statusBar().message());
        assertTrue(view.statusBar().hasAction("solve.for-plan"));
        view.selectElementForTest("other");
      });

      diagnostics.set(List.of());
      listeners.forEach(Runnable::run);
      await(() -> PlanWorkflow.AFTER_SOLVE.equals(view.statusBar().message()));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("other", view.selectedElementForTest());
        assertNull(opened.get(), "the plan waits for the person");
        assertTrue(view.statusBar().hasAction(CommandFlow.PLAN));
        view.statusBar().runAction(CommandFlow.PLAN);
      });
      await(() -> opened.get() == CommandForm.PLAN);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A request waiting for a solve ends with its window, so a closed window offers nothing.
  @Test
  void aRequestWaitingForASolveEndsWithTheWindow() throws Exception {
    diagnostics.set(List.of(solveNeeded()));
    var view = open(runs());
    await(() -> view.unavailableReason("plan.again") == null);
    SwingUtilities.invokeAndWait(() -> view.run("plan.again"));
    SwingUtilities.invokeAndWait(view::dispose);
    diagnostics.set(List.of());
    listeners.forEach(Runnable::run);
    flush();
    SwingUtilities.invokeAndWait(
        () -> assertFalse(PlanWorkflow.AFTER_SOLVE.equals(view.statusBar().message())));
  }

  private static LanguageServer.Diagnostic solveNeeded() {
    return new LanguageServer.Diagnostic(
        "site.ae",
        0,
        0,
        4,
        2,
        "AE3005",
        "",
        "stale",
        "grade is out of date.",
        null,
        "",
        "",
        GRADE,
        true);
  }

  private LocalCommandRuns runs() {
    return new LocalCommandRuns(new MutationRuns().ownership());
  }

  private LocalCommandRuns.Entry startPlan(LocalCommandRuns runs, CountDownLatch release) {
    return runs.submit(
        "planGeneration",
        new Invocation(Path.of("/ae"), site, List.of("--json", "plan")),
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation invocation) {
            try {
              release.await(30, TimeUnit.SECONDS);
              PlanConfirmationTest.writeManifest(site, PLAN, DIGEST, DIGEST, null, Instant.now());
            } catch (Exception failure) {
              throw new AssertionError(failure);
            }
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
                    new PlanEvents.Finished(PLAN, ".ae/plans/" + PLAN, List.of())));
          }

          public void cancel() {}
        },
        30_000);
  }

  private WorkspaceView open(LocalCommandRuns commands) throws Exception {
    var unavailable = new UnavailableLanguageServer();
    var elements =
        List.of(
            new LanguageServer.Element(GRADE, "grade", "core", "site.ae", 0, 0, null),
            new LanguageServer.Element("other", "pad", "core", "site.ae", 1, 1, null));
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "diagnostics" -> diagnostics.get();
                      case "elements" -> elements;
                      case "onChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      default -> method.invoke(unavailable, args);
                    });
    var local = DemoSiteFixture.localWithFakeLanguage(site, language, List.of(Path.of("site.ae")));
    var engines = WorkspaceEngine.none();
    var mutations = new MutationRuns();
    var created = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      created.set(
          WorkspaceView.of(local)
              .changeTheme(picked -> {})
              .mutationRuns(mutations)
              .commandRuns(commands)
              .engine(engines)
              .build());
      engines.use(new Engine(site.resolve("ae")));
    });
    var view = created.get();
    WorkspaceTestSupport.awaitLoaded(view);
    return view;
  }

  private static void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static void await(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    var holds = new AtomicReference<>(false);
    while (System.nanoTime() < end) {
      SwingUtilities.invokeAndWait(() -> holds.set(condition.getAsBoolean()));
      if (holds.get()) return;
      Thread.sleep(50);
    }
    throw new AssertionError("The workspace did not reach the expected state in time");
  }
}
