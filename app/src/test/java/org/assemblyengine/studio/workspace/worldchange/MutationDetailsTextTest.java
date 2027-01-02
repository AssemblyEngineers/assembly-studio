package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The details a frozen review and a saved run show, character for character. Both name the server
/// and the plan or receipt in the same words, so a change to one must not change the other.
class MutationDetailsTextTest {
  @TempDir Path temporary;
  private StagedOperationFixture fixture;
  private StagedOperationFixture.Plan plan;

  @BeforeEach
  void stagedSite() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    fixture = new StagedOperationFixture(temporary);
    plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
  }

  @Test
  void anApplyReviewAndItsSavedRunNameTheSameServerAndPlan() throws Exception {
    var review = capture(MutationReview.Mode.APPLY);
    var command =
        preview("--json", "apply", plan.id(), "--servers", root() + "/servers.json", "--server")
            + server(plan.id())
            + "\nRecorded dimension: minecraft:overworld"
            + "\nRecorded cells: 27"
            + "\nRecorded stages: 3"
            + "\nUnit counts by stage: [10, 10, 7]"
            + "\nBlocking findings recorded: false"
            + "\nStage counts describe the stored plan, not the scope that will execute.";
    assertEquals(command + LEFT_OUT, reviewDetails(review));
    assertSavedRun(command, savedRunDetails(review));
  }

  @Test
  void aRollBackReviewAndItsSavedRunNameTheSameServerAndReceipt() throws Exception {
    var review = capture(MutationReview.Mode.ROLLBACK);
    var command =
        preview("--json", "rollback", THIRD, "--servers", root() + "/servers.json", "--server")
            + server(THIRD)
            + receipt();
    assertEquals(command + LEFT_OUT, reviewDetails(review));
    assertSavedRun(command, savedRunDetails(review));
  }

  @Test
  void aStagedRollBackReviewAndItsSavedRunListTheStagesInRollBackOrder() throws Exception {
    var review = capture(MutationReview.Mode.ROLLBACK_STAGED);
    var command =
        preview(
                "--json",
                "rollback",
                "--stage",
                THIRD,
                "--servers",
                root() + "/servers.json",
                "--server")
            + server(THIRD)
            + receipt()
            + "\nApplied changes in rollback order"
            + "\nStage 3 · r-000000000003 · 7 cells"
            + "\nStage 2 · r-000000000002 · 10 cells"
            + "\nStage 1 · r-000000000001 · 10 cells";
    assertEquals(command + LEFT_OUT, reviewDetails(review));
    assertSavedRun(command, savedRunDetails(review));
  }

  private static final String THIRD = StagedOperationFixture.THIRD;

  private static final String LEFT_OUT =
      "\n\nStudio checked the engine, the servers file and the site’s saved files, and checks them"
          + " again just before the command runs. It leaves out caches and annotations, engine job"
          + " files, stores named by their contents such as snapshots, unfinished fetches, the"
          + " plan’s renders, a top-level .git folder, and any plan this command does not apply."
          + " File hashes can reveal changes, but cannot prove who created a file or which world it"
          + " belongs to. The server may change before this runs. The engine checks again. Refusal,"
          + " failure or cancellation can happen after some changes; a staged command may change"
          + " only part of the world.";

  @Test
  void aSavedRunSaysWhatItDidNotKeep() throws Exception {
    var output =
        "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
            + plan.id()
            + "\"}\n{\"event\":\"refused\",\"findings\":["
            + String.join(
                ",",
                Collections.nCopies(
                    1_500, "{\"code\":\"AE6007\",\"cause\":\"test\",\"message\":\"Refused.\"}"))
            + "]}\n";
    var review = capture(MutationReview.Mode.APPLY);
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Nonzero(
                        1, output, "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20));

    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);

    var said = MutationRunText.reported(run.outcome(), review).text();
    assertTrue(said.contains("\nMore findings not shown: 1300."), said);
    var details = MutationRunText.savedRunDetails(run, "");
    assertTrue(
        details.contains(
            "\nStudio read the command’s output and kept only the start of it with this result."),
        details);
  }

  @Test
  void aSavedRunSaysThatItsOutputWasTooLargeToRead() throws Exception {
    var output = "x".repeat(70_000);
    var kept =
        "\nThe command’s output was too large for Studio to read in full."
            + "\nStudio kept only the start of the command’s output with this result.";

    var details = savedDetails(output, new OutOfMemoryError("synthetic"));
    assertTrue(details.contains(kept), details);
    assertFalse(details.contains("Studio read the command"), details);

    details = savedDetails(output, new StackOverflowError("synthetic"));
    assertTrue(details.contains("\nStudio kept only the start of the command’s output"), details);
    assertFalse(details.contains("too large"), details);
    assertFalse(details.contains("Studio read the command"), details);
  }

  private String savedDetails(String output, Error whileReading) throws Exception {
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Completed(
                        output, "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20));
    MutationTestRuns.failReading(runs, whileReading);
    var run = runs.submit(capture(MutationReview.Mode.APPLY));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    return MutationRunText.savedRunDetails(run, "");
  }

  /// A saved run leads with its result, which other tests pin, and ends with the command it ran.
  private static void assertSavedRun(String command, String details) {
    assertTrue(
        details.startsWith(
            "Saved command result. This does not prove the world’s current state.\n"),
        details);
    assertTrue(details.endsWith("\n\nCommand:\n" + command), details);
  }

  private String root() {
    return fixture.root.toString();
  }

  /// The command's preview; the server name is always the last argument.
  private String preview(String... arguments) {
    var text =
        new StringBuilder("Executable: \"")
            .append(root())
            .append("/ae\"\nWorking directory: \"")
            .append(root())
            .append("/site\"\nArguments:\n");
    for (var argument : arguments) text.append('"').append(argument).append("\"\n");
    return text.append("\"sandbox\"\nEnvironment: ")
        .append(new TreeMap<>(Engine.ENVIRONMENT))
        .toString();
  }

  private String server(String artifact) {
    return "\n\nServer: sandbox\nLoopback port: 1\nSandbox: true\nSites: ["
        + root()
        + "/site]\nPlan or applied change: "
        + artifact;
  }

  private String receipt() {
    return "\nRecorded kind/state: apply / done"
        + "\nOriginal server: sandbox"
        + "\nSelected server: sandbox"
        + "\nRecorded plan: "
        + plan.id()
        + "\nRecorded dimension: minecraft:overworld"
        + "\nOriginal Apply request: 7 cells"
        + "\nRecorded stage: 3"
        + "\nLive review present: false";
  }

  private MutationReview capture(MutationReview.Mode mode) throws Exception {
    var id = mode == MutationReview.Mode.APPLY ? plan.id() : StagedOperationFixture.THIRD;
    return MutationReview.capture(
        mode,
        fixture.engines.current().orElseThrow(),
        fixture.site,
        fixture.config,
        StagedOperationFixture.SERVER,
        id);
  }

  /// The details a form shows for the review, which a capture returns as it is.
  private String reviewDetails(MutationReview review) throws Exception {
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              fixture.site,
              new MutationRuns(),
              review.mode(),
              fixture.engines,
              (mode, engine, site, config, server, id) -> review));
      fill(panel.get(), review);
      panel.get().button("mutationReview").doClick();
    });
    try {
      await(() -> panel.get().button("mutationSubmit").isVisible());
      return onEdt(() -> details(panel.get()));
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  /// The details a form shows for a finished run of the review, picked from its history.
  private String savedRunDetails(MutationReview review) throws Exception {
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Nonzero(2, "", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(5));
    runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() ->
        panel.set(
            new MutationPanel(
                fixture.site,
                runs,
                review.mode(),
                fixture.engines,
                (mode, engine, site, config, server, id) -> review)));
    try {
      await(() -> ((JComboBox<?>) named(panel.get(), "mutationHistory")).getItemCount() == 1);
      SwingUtilities.invokeAndWait(() -> {
        var history = (JComboBox<?>) named(panel.get(), "mutationHistory");
        history.setSelectedIndex(-1);
        history.setSelectedIndex(0);
      });
      await(() -> named(panel.get(), "mutationSummary").isVisible());
      return onEdt(() -> details(panel.get()));
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  private static void fill(MutationPanel panel, MutationReview review) {
    ((JTextField) named(panel, "mutationConfiguration")).setText(review.config().toString());
    ((JTextField) named(panel, "mutationServer")).setText(review.server().name());
    ((JTextField) named(panel, "mutationArtifact")).setText(review.artifact());
    if (review.mode() == MutationReview.Mode.ROLLBACK_STAGED)
      for (var box : components(panel))
        if (box instanceof JCheckBox check && check.getText().startsWith("Roll back all"))
          check.setSelected(true);
  }

  private static String details(MutationPanel panel) {
    var block =
        (CommandBlock)
            SwingUtilities.getAncestorOfClass(CommandBlock.class, named(panel, "mutationPreview"));
    return block.details().getText();
  }

  private static Component named(Container root, String name) {
    for (var component : components(root)) if (name.equals(component.getName())) return component;
    return null;
  }

  private static List<Component> components(Container root) {
    var all = new ArrayList<Component>();
    var pending = new ArrayList<Component>(List.of(root));
    while (!pending.isEmpty()) {
      var next = pending.removeLast();
      all.add(next);
      if (next instanceof Container nested) pending.addAll(List.of(nested.getComponents()));
    }
    return all;
  }

  private interface Check {
    boolean met();
  }

  private static void await(Check condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var met = new AtomicReference<>(false);
    while (System.nanoTime() < end) {
      SwingUtilities.invokeAndWait(() -> met.set(condition.met()));
      if (met.get()) return;
      Thread.sleep(10);
    }
    throw new AssertionError("timed out");
  }

  private interface Read<T> {
    T read();
  }

  private static <T> T onEdt(Read<T> read) throws Exception {
    var value = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> value.set(read.read()));
    return value.get();
  }
}
