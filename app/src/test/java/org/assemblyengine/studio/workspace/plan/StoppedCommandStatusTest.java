package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ApplyDryRun;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchRegistry;
import org.assemblyengine.studio.cli.FetchSnapshot;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.FormatCheck;
import org.assemblyengine.studio.cli.FormatRewrite;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.cli.ReceiptNote;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.ApplyReceiptFixture;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An engine launcher that exits with an error before the command starts, as one that cannot find
/// `HOME` does. Every command panel's status line says the engine stopped and points to Details,
/// rather than calling the command failed or its output unreadable.
class StoppedCommandStatusTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String HOME = "bin/ae: line 4: HOME: unbound variable";

  @TempDir Path temp;

  private Path site() throws Exception {
    return Files.createDirectories(temp.resolve("site")).toRealPath();
  }

  private Path ae() throws Exception {
    var script = temp.resolve("ae");
    if (!Files.exists(script)) {
      Files.writeString(script, "#!/bin/sh\necho '" + HOME + "' >&2\nexit 1\n");
      assertTrue(script.toFile().setExecutable(true));
    }
    return script.toRealPath();
  }

  @Test
  void createPlanSaysTheEngineStoppedInItsStatusLine() throws Exception {
    var engine = new Engine(ae());
    var panel = new AtomicReference<PlanGenerationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var p =
          new PlanGenerationPanel(
              site(temp),
              () ->
                  new PlanGenerationPanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      return new PlanGeneration().run(invocation);
                    }

                    public void cancel() {}
                  },
              () -> {});
      panel.set(p);
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(engine));
      ((JTextField) find(p, "planGenerationSnapshot")).setText("abc");
      ((JTextField) find(p, "planGenerationRegistry")).setText("def");
      ((JButton) find(p, "planGenerationRun")).doClick();
    });
    assertStatus(panel.get(), "planGenerationSummary");
  }

  @Test
  void checkSaysTheEngineStoppedInItsStatusLine() throws Exception {
    var engine = new Engine(ae());
    var site = site(temp);
    new ApplyReceiptFixture("r-123456789012", CommandFixture.PLAN_A, "sandbox").save(site);
    var panel = new AtomicReference<CheckEvidencePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var p =
          new CheckEvidencePanel(
              site,
              () ->
                  new CheckEvidencePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      return new CheckEvidence().run(invocation);
                    }

                    public void cancel() {}
                  },
              () -> {});
      panel.set(p);
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(engine));
      ((JTextField) find(p, "checkEvidenceReceipt")).setText("r-123456789012");
      ((JTextField) find(p, "checkEvidenceSnapshot")).setText("abc");
      ((JButton) find(p, "checkEvidenceRun")).doClick();
    });
    assertStatus(panel.get(), "checkEvidenceSummary");
  }

  /// The other commands share the status line of the panels above; each is run for real against the
  /// launcher and its entry read as its panel reads it.
  @Test
  void everyOtherCommandSaysTheEngineStoppedInItsStatusLine() throws Exception {
    var ae = ae();
    var engine = new Engine(ae);
    var site = site();
    // Beside the site, never in it: a servers file holds keys.
    var servers = temp.resolve("servers.json");
    var runs = new LocalCommandRuns();
    single(
        runs,
        "renderAll",
        RenderGeneration.invocation(ae, site, PLAN, "assets.zip", "iso", "change"),
        invocation -> new RenderGeneration().run(invocation));
    single(
        runs,
        "formatCheck",
        FormatCheck.invocation(ae, site),
        invocation -> new FormatCheck().run(invocation));
    single(
        runs,
        "formatRewrite",
        FormatRewrite.invocation(engine, site),
        invocation -> new FormatRewrite().run(invocation));
    single(
        runs,
        "receiptNote",
        ReceiptNote.invocation(
            ae,
            site,
            PLAN,
            "inspector",
            List.of(".ae/plans/" + PLAN + "/renders/side.before.png"),
            true),
        invocation -> new ReceiptNote().run(invocation));
    single(
        runs,
        "applyDryRun",
        ApplyDryRun.invocation(ae, site, servers, "main", PLAN),
        invocation -> new ApplyDryRun().run(invocation));
    single(
        runs,
        "fetchWorld",
        FetchSnapshot.invocation(ae, site, servers, "main", "minecraft:overworld", 0, 0, 1, 1),
        invocation -> new FetchSnapshot().run(invocation));
    single(
        runs,
        "fetchWorld",
        FetchRegistry.invocation(ae, site, servers, "main"),
        invocation -> new FetchRegistry().run(invocation));

    var fetches =
        FetchWorld.invocations(engine, site, servers, "main", "minecraft:overworld", "0,0,1,1");
    // A batch names the step that stopped, and says what it did before that step.
    batch(
        runs,
        "fetchWorld",
        fetches,
        () -> new FetchWorld(fetches).run(),
        "The world snapshot fetch stopped with an error before it started. Nothing was fetched."
            + " Open Details for its exit code and error output.");
    var renders =
        List.of(
            RenderGeneration.invocation(ae, site, PLAN, "assets.zip", "iso", "change")
                .with(engine));
    batch(
        runs,
        "renderAll",
        renders,
        () -> new RenderBatch(renders).run(),
        "No renders created. The first render stopped with an error before it started. Open"
            + " Details for its exit code and error output.");
  }

  /// Two views were rendered before the engine stopped on the third. The line keeps the count.
  @Test
  void renderAllKeepsTheRendersItCreatedBeforeTheEngineStopped() throws Exception {
    var ae = ae();
    var site = site();
    var renders =
        java.util.stream.Stream.of("iso", "top", "side")
            .map(view -> RenderGeneration.invocation(ae, site, PLAN, "assets.zip", view, "change"))
            .toList();
    var stopped = new RenderGeneration().run(renders.get(2));
    assertEquals(new CommandReport.Stopped(1), stopped.observation());
    var created = new CommandReport("Render created.", "", "");
    batch(
        new LocalCommandRuns(),
        "renderAll",
        renders,
        () ->
            new RenderBatch.Result(
                List.of(
                    new RenderBatch.Child(renders.get(0), RenderBatch.Status.RENDERED, created),
                    new RenderBatch.Child(renders.get(1), RenderBatch.Status.RENDERED, created),
                    new RenderBatch.Child(renders.get(2), RenderBatch.Status.STOPPED, stopped)),
                false,
                false),
        "2 renders created. The next render stopped with an error before it started. Open"
            + " Details for its exit code and error output.");
  }

  private void single(
      LocalCommandRuns runs,
      String operation,
      Invocation invocation,
      Function<Invocation, CommandReport> command)
      throws Exception {
    var entry =
        runs.submit(
            operation,
            invocation,
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation given) {
                return command.apply(given);
              }

              public void cancel() {}
            },
            10_000);
    assertStopped(operation, entry);
  }

  private void batch(
      LocalCommandRuns runs,
      String operation,
      List<Invocation> invocations,
      Supplier<RenderBatch.Result> run,
      String expected)
      throws Exception {
    var entry =
        CommandTestHooks.submitBatch(
            runs,
            operation,
            invocations,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return invocations;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                return run.get();
              }

              public void cancel() {}
            },
            10_000,
            () -> null);
    assertStopped(operation, entry, expected);
  }

  private static void assertStopped(String operation, LocalCommandRuns.Entry entry)
      throws Exception {
    assertStopped(operation, entry, CommandReport.Stopped.HEADLINE);
  }

  private static void assertStopped(String operation, LocalCommandRuns.Entry entry, String expected)
      throws Exception {
    waitFor(() -> !entry.running());
    assertFalse(entry.succeeded(), operation);
    assertEquals(
        expected, CommandTestHooks.friendlyResult(operation, entry, digest -> false), operation);
    var report =
        entry.report() != null
            ? entry.report()
            : entry.batchReport().children().stream()
                .map(RenderBatch.Child::report)
                .filter(child -> child.observation() instanceof CommandReport.Stopped)
                .findFirst()
                .orElseThrow();
    assertFalse(report.summary().contains("may have"), report.summary());
    assertTrue(report.stderr().contains("HOME: unbound variable"), report.stderr());
  }

  private static void assertStatus(LocalCommandPanel panel, String name) throws Exception {
    try {
      var summary = new AtomicReference<String>();
      waitFor(
          () -> {
            SwingUtilities.invokeAndWait(() -> summary.set(((Prose) find(panel, name)).getText()));
            return CommandReport.Stopped.HEADLINE.equals(summary.get());
          },
          () -> "status line: " + summary.get());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static Path site(Path temp) {
    try {
      return Files.createDirectories(temp.resolve("site")).toRealPath();
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private interface Check {
    boolean holds() throws Exception;
  }

  private static void waitFor(Check condition) throws Exception {
    waitFor(condition, () -> "the condition never held");
  }

  private static void waitFor(Check condition, Supplier<String> failure) throws Exception {
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (!condition.holds()) {
      if (System.nanoTime() > deadline) throw new AssertionError(failure.get());
      Thread.sleep(10);
    }
  }

  private static Component find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
