package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What a person reads in a finished command's result, for each way a command can end. The runs are
/// real runs of a controlled command against a disposable site, so no server is involved.
class MutationOutcomeCharacterizationTest {
  private static final String PLAN_STARTED =
      "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\"%s\"}\n";

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// A finished command, as the panel shows it once the person opens the earlier runs.
  private record Shown(String banner, String summary, String details) {}

  private static String started(String plan) {
    return PLAN_STARTED.formatted(plan);
  }

  private static String finished(String plan) {
    return started(plan)
        + "{\"event\":\"finished\",\"plan_id\":\""
        + plan
        + "\",\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\","
        + "\"cells\":2}\n";
  }

  private static String refused(String plan) {
    return started(plan)
        + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\",\"cause\":\"test\","
        + "\"message\":\"The server refused.\"}]}\n";
  }

  private static String failed(String plan) {
    return started(plan)
        + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\","
        + "\"message\":\"Broke.\",\"invariant\":\"x\"}}\n";
  }

  private static MutationEvidence.Result evidence(MutationEvidence.Status status) {
    return new MutationEvidence.Result(
        Instant.parse("2026-07-03T18:10:00Z"),
        status,
        status == MutationEvidence.Status.CONSISTENT
            ? "Saved receipts match the report."
            : "Saved receipts could not be matched.",
        null,
        null,
        List.of(),
        List.of(),
        List.of());
  }

  private static final BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result>
      CONSISTENT = (review, outcome) -> evidence(MutationEvidence.Status.CONSISTENT);
  private static final BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result>
      UNMATCHED = (review, outcome) -> evidence(MutationEvidence.Status.UNKNOWN);

  private static MutationRuns.Command command(ProcessRunner.Result result) {
    return new MutationRuns.Command() {
      public ProcessRunner.Result run(Invocation invocation) {
        return result;
      }

      public void cancel() {}
    };
  }

  private static Shown shownAfter(
      Path temporary,
      Function<String, ProcessRunner.Result> process,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var runs =
        MutationTestRuns.create(
            () -> command(process.apply(plan.id())), Duration.ofMinutes(1), inspections);
    var engine = fixture.engines.current().orElseThrow();
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY, engine, fixture.site, fixture.config, "sandbox", plan.id());
    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    return open(fixture, runs, run);
  }

  private static Shown open(StagedOperationFixture fixture, MutationRuns runs, MutationRuns.Run run)
      throws Exception {
    return open(fixture, runs, run, MutationReview.Mode.APPLY);
  }

  private static Shown open(
      StagedOperationFixture fixture,
      MutationRuns runs,
      MutationRuns.Run run,
      MutationReview.Mode mode)
      throws Exception {
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() ->
        panel.set(
            new MutationPanel(fixture.site, runs, mode, fixture.engines, MutationReview::capture)));
    try {
      awaitRuns(panel.get(), 1);
      return read(panel.get(), run);
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  private static void awaitRuns(MutationPanel panel, int count) throws Exception {
    SwingTestSignals.awaitState(
        () ->
            ((JComboBox<?>) ExtensionUiFixture.named(panel, "mutationHistory")).getItemCount()
                == count,
        "the history");
  }

  private static Shown read(MutationPanel panel, MutationRuns.Run run) throws Exception {
    var shown = new AtomicReference<Shown>();
    SwingUtilities.invokeAndWait(() -> {
      var history = (JComboBox<?>) ExtensionUiFixture.named(panel, "mutationHistory");
      history.setSelectedItem(run);
      var summary = (JTextComponent) ExtensionUiFixture.named(panel, "mutationSummary");
      var details = (JTextComponent) ExtensionUiFixture.named(panel, "mutationArguments");
      shown.set(new Shown(banner(panel), summary.getText(), details.getText()));
    });
    return shown.get();
  }

  /// Everything the panel says outside its details, starting with the heading.
  private static String banner(Component root) {
    var text = new ArrayList<String>();
    collect(root, text);
    return String.join("\n", text);
  }

  private static void collect(Component component, List<String> text) {
    if (!component.isVisible()) return;
    if (component instanceof JLabel label && label.getText() != null) text.add(label.getText());
    else if (component instanceof JTextComponent field
        && !"mutationArguments".equals(field.getName())) text.add(field.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }

  private static ProcessRunner.Evidence cutOff(String stdout) {
    return new ProcessRunner.Evidence(
        OptionalInt.empty(), stdout.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }

  @Test
  void doneWithSavedRecordsThatAgreeIsReportedAsCompletedNotAsProven(@TempDir Path temporary)
      throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Completed(finished(plan), "", ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Applied, not checked yet"), shown.banner());
    assertTrue(
        shown.summary().contains("This report does not prove the world’s current state."),
        shown.summary());
    assertTrue(shown.summary().contains("Record: "), shown.summary());
    assertFalse(shown.summary().contains("Inspect the records"), shown.summary());
  }

  @Test
  void doneWithRecordsThatDoNotAgreeSendsThePersonToInspectThem(@TempDir Path temporary)
      throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Completed(finished(plan), "", ProcessLifecycleFixtures.exited()),
            UNMATCHED);
    assertTrue(shown.banner().contains("Studio can’t tell if this finished"), shown.banner());
    assertTrue(shown.summary().contains("Inspect the records"), shown.summary());
    assertTrue(shown.summary().contains("couldn’t confirm it against the saved records"));
  }

  @Test
  void aRefusalSaysCellsMayHaveChanged(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Nonzero(1, refused(plan), "", ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertTrue(shown.summary().contains("Engine output: The server refused."), shown.summary());
    assertTrue(shown.details().contains("The engine reported a refusal."), shown.details());
  }

  /// The engine's recorded stream, naming the plan this site saved.
  private static String recorded(String name, String plan) {
    try (var in =
        MutationOutcomeCharacterizationTest.class.getResourceAsStream(
            "/cli/mutation/" + name + ".jsonl")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("p-fa33de085ac59a25", plan);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void aFailedApplyShowsWhyAndTheCellsItCouldNotPutBack(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Nonzero(
                    1,
                    recorded("apply-failed-not-put-back-json", plan),
                    "",
                    ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(
        shown
            .summary()
            .endsWith(
                "\n\nEngine output: The transaction failed: expectation_failed."
                    + "\nThe failed receipt r-000000000001 left cells that could not be put back:"
                    + " changed."
                    + "\nCells left: X\u00a01,\u00a0Y\u00a00,\u00a0Z\u00a00; X\u00a02,\u00a0Y\u00a00,\u00a0Z\u00a00."),
        shown.summary());
    assertTrue(shown.details().contains("Finding code: AE6019"), shown.details());
  }

  @Test
  void theCellsAnEarlierChangeLeftAreNotReportedAsThisRunFailing(@TempDir Path temporary)
      throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Nonzero(
                    1,
                    recorded("apply-reconciled-not-put-back-json", plan),
                    "",
                    ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped at an earlier change"), shown.banner());
    assertTrue(shown.summary().contains("Review the command again to go on."), shown.summary());
    assertTrue(
        shown.summary().contains("Cells left: X\u00a01,\u00a0Y\u00a00,\u00a0Z\u00a00"),
        shown.summary());
    for (var text : List.of(shown.banner(), shown.summary(), shown.details())) {
      assertFalse(text.contains("may already have changed"), text);
      assertFalse(text.contains("before trying again"), text);
      assertFalse(text.contains("Inspect before"), text);
    }
    assertFalse(shown.summary().contains("Inspect"), shown.summary());
  }

  // Plant: a result that drops the saved record's failure leaves a person with no place to look at.
  @Test
  void aStoppedApplyNamesTheBlockItsSavedRecordStoppedAt(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var recorded =
        Path.of("src/test/resources/contracts/receipt-store/failed-not-put-back/receipts");
    var result =
        new ProcessRunner.Nonzero(
            1,
            recorded("apply-failed-not-put-back-json", plan.id()),
            "",
            ProcessLifecycleFixtures.exited());
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    // The engine saves the failed change's record before it ends.
                    var saved = fixture.site.resolve("receipts/r-000000000001");
                    try {
                      Files.createDirectories(saved);
                      for (var name : List.of("receipt.json", "request.json"))
                        Files.copy(
                            recorded.resolve("r-000000000001").resolve(name), saved.resolve(name));
                    } catch (IOException e) {
                      throw new UncheckedIOException(e);
                    }
                    return result;
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1),
            MutationEvidence::inspect);
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);

    var shown = open(fixture, runs, run);
    assertTrue(
        shown
            .banner()
            .contains(
                "The block at 0, 0, 4 isn\u2019t what the apply expected there, which is"
                    + " minecraft:air. The engine doesn\u2019t report what stands there. Fetch the"
                    + " world to see what is there. Then put that place right or change the design,"
                    + " and solve again."),
        shown.banner());
  }

  @Test
  void aWarnedApplyShowsItsWarningsAndStillSucceeds(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Completed(
                    recorded("apply-warned-settings-json", plan),
                    "",
                    ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Applied, not checked yet"), shown.banner());
    assertTrue(
        shown
            .summary()
            .contains(
                "\nEngine warning: The sandbox differs from the live server live in"
                    + " random_tick_speed.\nEngine warning: The sandbox differs from the live server"
                    + " live in tile_drops."),
        shown.summary());
    assertTrue(shown.details().contains("Warning code: AE6004"), shown.details());
  }

  @Test
  void aWarnedStagedRollbackShowsItsWarningOnceAndStillSucceeds(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    var warning = "Rollback uses exact expectations (no_record).";
    var warned =
        "{\"event\":\"warned\",\"findings\":[{\"cause\":\"no_record\",\"code\":\"AE6021\","
            + "\"message\":\""
            + warning
            + "\",\"path\":\"receipts/r-00000000000%d\"}]}\n";
    var stage =
        "{\"event\":\"stage_finished\",\"stage\":%d,\"receipt_id\":\"r-00000000000%2$d\","
            + "\"path\":\"receipts/r-00000000000%2$d\",\"rolls_back\":\"r-00000000000%3$d\","
            + "\"cells\":%4$d}\n";
    var stream =
        "{\"event\":\"started\",\"command\":\"rollback\",\"server\":\"sandbox\","
            + "\"receipt_id\":\"r-000000000003\"}\n"
            + warned.formatted(3)
            + stage.formatted(2, 4, 3, 7)
            + warned.formatted(2)
            + stage.formatted(1, 5, 2, 10)
            + stage.formatted(0, 6, 1, 10)
            + "{\"event\":\"finished\",\"rolls_back\":\"r-000000000003\",\"cells\":27}\n";
    var result = new ProcessRunner.Completed(stream, "", ProcessLifecycleFixtures.exited());
    var runs = MutationTestRuns.create(() -> command(result), Duration.ofMinutes(1), CONSISTENT);
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.ROLLBACK_STAGED,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                StagedOperationFixture.SERVER,
                StagedOperationFixture.THIRD));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);

    var shown = open(fixture, runs, run, MutationReview.Mode.ROLLBACK_STAGED);
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, run.outcome().status());
    var line = "\nEngine warning: " + warning;
    assertEquals(shown.summary().indexOf(line), shown.summary().lastIndexOf(line), shown.summary());
    assertTrue(shown.summary().contains(line), shown.summary());
    var code = "\nWarning code: AE6021";
    assertEquals(shown.details().indexOf(code), shown.details().lastIndexOf(code), shown.details());
    assertTrue(shown.details().contains(code), shown.details());
  }

  @Test
  void showInViewClosesTheResultAndShowsTheFindingsCells(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var result =
        new ProcessRunner.Nonzero(
            1,
            recorded("apply-failed-not-put-back-json", plan.id()),
            "",
            ProcessLifecycleFixtures.exited());
    var runs = MutationTestRuns.create(() -> command(result), Duration.ofMinutes(1), CONSISTENT);
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var panel = new AtomicReference<MutationPanel>();
    var shownFindings = new ArrayList<EngineFinding>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              fixture.site,
              runs,
              MutationReview.Mode.APPLY,
              fixture.engines,
              MutationReview::capture));
      panel.get().onShowFinding(shownFindings::add);
    });
    try {
      awaitRuns(panel.get(), 1);
      read(panel.get(), run);
      SwingUtilities.invokeAndWait(() -> {
        var button = (JButton) ExtensionUiFixture.named(panel.get(), "mutationShowInView");
        assertEquals("Show in view", button.getText());
        assertEquals("scene.show-finding", button.getActionCommand());
        assertTrue(button.isVisible() && button.getParent().isVisible() && button.isFocusable());
        button.doClick(0);
      });
      assertTrue(panel.get().dismissed(), "the result closes to leave the view clear");
      assertEquals(List.of("AE6019"), shownFindings.stream().map(EngineFinding::code).toList());
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  /// Saves the records of three applied changes of another plan, as sent to `server`.
  private static void recordChanges(StagedOperationFixture fixture, String server)
      throws IOException {
    var applied = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(applied, 10, 10, 7);
    for (var id : List.of("r-000000000001", "r-000000000002", "r-000000000003")) {
      var record = fixture.site.resolve("receipts/" + id + "/receipt.json");
      Files.writeString(
          record, Files.readString(record).replace("\"sandbox\"", "\"" + server + "\""));
    }
  }

  /// The stream of an Apply that settled two earlier changes, both of which left cells.
  private static String settledTwo(String plan) {
    var one = recorded("apply-reconciled-not-put-back-json", plan);
    var finding = one.substring(one.indexOf("[{\"cause\"") + 1, one.lastIndexOf("]}"));
    return one.replace(
        finding, finding + "," + finding.replace("r-000000000001", "r-000000000002"));
  }

  /// The labels of the ways into the view that a finished Apply's result offers, then the finding
  /// the last of them showed, then whether they are still on show once the form is back.
  private record Offered(List<String> labels, List<String> shown, boolean afterEditing) {}

  private static Offered offeredFor(
      Path temporary, String recordedServer, Function<String, String> stream) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    recordChanges(fixture, recordedServer);
    var plan = fixture.savePlan(7, 7);
    var result =
        new ProcessRunner.Nonzero(
            1, stream.apply(plan.id()), "", ProcessLifecycleFixtures.exited());
    var runs =
        MutationTestRuns.create(
            () -> command(result), Duration.ofMinutes(1), MutationEvidence::inspect);
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var panel = new AtomicReference<MutationPanel>();
    var shownFindings = new ArrayList<EngineFinding>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              fixture.site,
              runs,
              MutationReview.Mode.APPLY,
              fixture.engines,
              MutationReview::capture));
      panel.get().onShowFinding(shownFindings::add);
    });
    try {
      awaitRuns(panel.get(), 1);
      read(panel.get(), run);
      var labels = new ArrayList<String>();
      var afterEditing = new AtomicReference<Boolean>();
      SwingUtilities.invokeAndWait(() -> {
        var buttons = new ArrayList<JButton>();
        buttons(panel.get(), buttons);
        for (var button : buttons) if (button.getParent().isVisible()) labels.add(button.getText());
        ((AbstractButton) ExtensionUiFixture.named(panel.get(), "mutationEdit")).doClick(0);
        afterEditing.set(buttons.stream().anyMatch(button -> button.getParent().isVisible()));
        if (!buttons.isEmpty()) buttons.getLast().doClick(0);
      });
      return new Offered(
          labels, shownFindings.stream().map(EngineFinding::name).toList(), afterEditing.get());
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  /// An Apply can settle two earlier changes that were cut off, and then names both.
  @Test
  void eachFindingWithCellsHasItsOwnWayIntoTheView(@TempDir Path temporary) throws Exception {
    var offered = offeredFor(temporary, "sandbox", MutationOutcomeCharacterizationTest::settledTwo);
    assertEquals(
        List.of("Show cells of r-000000000001 in view", "Show cells of r-000000000002 in view"),
        offered.labels());
    assertEquals(List.of("r-000000000002"), offered.shown());
    assertFalse(offered.afterEditing(), "no result is on show once the inputs are being edited");
  }

  /// The settled change went to another server, so its cells may be in another world.
  @Test
  void cellsOfAChangeSentElsewhereAreNotOfferedInTheView(@TempDir Path temporary) throws Exception {
    var elsewhere =
        offeredFor(
            Files.createDirectory(temporary.resolve("a")),
            "live",
            MutationOutcomeCharacterizationTest::settledTwo);
    assertEquals(List.of(), elsewhere.labels());
    var unrecorded =
        offeredFor(
            Files.createDirectory(temporary.resolve("b")),
            "sandbox",
            plan -> settledTwo(plan).replace("r-00000000000", "r-90000000000"));
    assertEquals(List.of(), unrecorded.labels());
    // A transaction this command sent went where the command says, whatever the records hold.
    var own =
        offeredFor(
            Files.createDirectory(temporary.resolve("c")),
            "live",
            plan -> recorded("apply-failed-not-put-back-json", plan));
    assertEquals(List.of("Show in view"), own.labels());
  }

  private static void buttons(Component component, List<JButton> found) {
    if (component instanceof JButton button && "mutationShowInView".equals(button.getName()))
      found.add(button);
    if (component instanceof Container container)
      for (var child : container.getComponents()) buttons(child, found);
  }

  /// The result is read from the top: how it ended, which command it was, what it means and the
  /// engine's own words. The next step is the button row's main button, not one inside the body.
  @Test
  void aStoppedApplyLeadsWithItsOutcomeAndEndsWithItsNextStep(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var result =
        new ProcessRunner.Nonzero(1, refused(plan.id()), "", ProcessLifecycleFixtures.exited());
    var runs = MutationTestRuns.create(() -> command(result), Duration.ofMinutes(1), CONSISTENT);
    var engine = fixture.engines.current().orElseThrow();
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                engine,
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var requests = new ArrayList<String>();
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              fixture.site,
              runs,
              MutationReview.Mode.APPLY,
              fixture.engines,
              MutationReview::capture));
      panel.get().attachActions(recording(requests), null);
    });
    try {
      awaitRuns(panel.get(), 1);
      read(panel.get(), run);
      SwingUtilities.invokeAndWait(() -> {
        var shown = panel.get();
        assertEquals("Apply stopped before it finished", shown.headingText());
        assertTrue(ExtensionUiFixture.named(shown, "dialogHeadingMark").isVisible());
        var caption = (JTextComponent) ExtensionUiFixture.named(shown, "mutationRunCaption");
        assertTrue(caption.getText().startsWith("Apply plan "), caption.getText());
        assertTrue(caption.getText().contains("Result seen by Studio on"), caption.getText());
        var summary = (JTextComponent) ExtensionUiFixture.named(shown, "mutationSummary");
        assertTrue(
            summary.getText().endsWith("\n\nEngine output: The server refused."),
            summary.getText());
        assertEquals("Fetch world…", shown.primaryButton().getText());
        // Return must not start it: the dialog is about a change to a world.
        assertNull(shown.defaultButton());
      });
      var size = SwingTestSignals.onEdt(panel.get()::getPreferredSize);
      ReviewScreenshotTest.shootEveryTheme("mutation-result-stopped", panel.get(), size);
      SwingUtilities.invokeAndWait(() -> {
        // Beside the list of runs, the line numbers the one on show.
        ((AbstractButton) ExtensionUiFixture.named(panel.get(), "mutationEarlierRuns")).doClick(0);
        var caption = (JTextComponent) ExtensionUiFixture.named(panel.get(), "mutationRunCaption");
        assertTrue(caption.getText().startsWith("Run 1 · "), caption.getText());
      });
      SwingUtilities.invokeAndWait(() -> panel.get().primaryButton().doClick(0));
      assertEquals(List.of("server.fetch-world"), requests);
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  private static ActionContext recording(List<String> requests) {
    return new ActionContext() {
      @Override
      public void run(String id) {
        requests.add(id);
      }

      @Override
      public String commandLine(String id) {
        return null;
      }

      @Override
      public void status(String text) {}
    };
  }

  @Test
  void aReportedFailureSaysCellsMayHaveChanged(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Nonzero(3, failed(plan), "", ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertTrue(shown.details().contains("The engine reported a failure."), shown.details());
  }

  @Test
  void aProcessThatEndsWithoutAReportLeavesTheOutcomeUnknown(@TempDir Path temporary)
      throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan -> new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertTrue(shown.details().contains("Studio couldn’t determine the result."), shown.details());
  }

  @Test
  void outputThatIsCutShortLeavesTheOutcomeUnknown(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.LimitExceeded(
                    cutOff(started(plan)), ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertTrue(
        shown.details().contains("Process output exceeded the capture limit; outcome is unknown."),
        shown.details());
  }

  @Test
  void aTruncatedReportThatEndsAfterAStageNeedsRecovery(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.LimitExceeded(
                    cutOff(
                        started(plan)
                            + "{\"event\":\"stage_finished\",\"stage\":1,"
                            + "\"receipt_id\":\"r-000000000001\","
                            + "\"path\":\"receipts/r-000000000001\",\"plan_id\":\""
                            + plan
                            + "\",\"cells\":2}\n"),
                    ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.summary().contains("Inspect the saved command results"), shown.summary());
    assertTrue(shown.summary().contains("Finished stages: 2"), shown.summary());
  }

  @Test
  void anInterruptedProcessLeavesTheOutcomeUnknown(@TempDir Path temporary) throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Cancelled(
                    cutOff(started(plan)), ProcessLifecycleFixtures.exited()),
            CONSISTENT);
    assertTrue(shown.banner().contains("Apply stopped before it finished"), shown.banner());
    assertTrue(shown.details().contains("The process was interrupted; outcome is unknown."));
  }

  @Test
  void aProcessThatCouldNotBeConfirmedStoppedIsStillPossiblyRunning(@TempDir Path temporary)
      throws Exception {
    var shown =
        shownAfter(
            temporary,
            plan ->
                new ProcessRunner.Nonzero(
                    1,
                    "",
                    "",
                    new ProcessRunner.Lifecycle(
                        ProcessRunner.Launch.LAUNCHED,
                        ProcessRunner.DirectTermination.UNKNOWN,
                        ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN,
                        true,
                        Optional.of(new CompletableFuture<Void>()))),
            CONSISTENT);
    assertTrue(shown.banner().contains("Studio can’t tell if this finished"), shown.banner());
    assertTrue(shown.summary().contains("may still be running on sandbox"), shown.summary());
  }

  @Test
  void aReviewThatFailedTheLastCheckSaysNoProcessWasLaunched(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var runs =
        MutationTestRuns.create(
            () -> command(new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited())),
            Duration.ofMinutes(1),
            CONSISTENT);
    var engine = fixture.engines.current().orElseThrow();
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY, engine, fixture.site, fixture.config, "sandbox", plan.id());
    Files.writeString(fixture.site.resolve("site.ae"), "site = { changed = true }\n");
    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var shown = open(fixture, runs, run);
    assertTrue(
        shown.details().contains("Local review refused the run; no process was launched."),
        shown.details());
    assertTrue(shown.banner().contains("Apply did not start"), shown.banner());
    assertFalse(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertTrue(shown.summary().contains("this command changed no cells"), shown.summary());
  }

  @Test
  void aCancelBeforeTheCommandStartedIsNotReportedAsAnUnknownOutcome(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var gate = new CountDownLatch(1);
    var runs =
        MutationTestRuns.create(
            () -> {
              try {
                gate.await();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
              }
              return command(
                  new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited()));
            },
            Duration.ofMinutes(1),
            CONSISTENT);
    var engine = fixture.engines.current().orElseThrow();
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY, engine, fixture.site, fixture.config, "sandbox", plan.id());
    var run = runs.submit(review);
    run.cancel();
    gate.countDown();
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var shown = open(fixture, runs, run);
    assertTrue(
        shown.details().contains("The command was cancelled before Studio started it."),
        shown.details());
    assertFalse(shown.summary().contains("Some cells may already have changed"), shown.summary());
    assertFalse(shown.details().contains("child processes"), shown.details());
    assertTrue(shown.banner().contains("Apply was cancelled before it started"), shown.banner());
    assertTrue(shown.summary().contains("this command changed no cells"), shown.summary());
  }

  @Test
  void aResultThatArrivesAfterThePanelClosedStillReachesWhoCarriesItThrough(@TempDir Path temporary)
      throws Exception {
    Path temp = temporary.toRealPath(), site = Files.createDirectory(temp.resolve("site"));
    var source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path exe = Files.writeString(temp.resolve("exe"), "fake"), config = temp.resolve("config");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var plan = "p-49bcd844612d72ac";
    var release = new CountDownLatch(1);
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    try {
                      release.await();
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                    }
                    return new ProcessRunner.Completed(
                        finished(plan), "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1),
            CONSISTENT);
    var delivered = new CompletableFuture<OperationFollowThrough.Operation>();
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              MutationReview::capture));
      panel.get().onCompleted((operation, refresh, settlement) -> delivered.complete(operation));
      ((JTextField) ExtensionUiFixture.named(panel.get(), "mutationConfiguration"))
          .setText(config.toString());
      ((JTextField) ExtensionUiFixture.named(panel.get(), "mutationServer")).setText("sandbox");
      ((JTextField) ExtensionUiFixture.named(panel.get(), "mutationArtifact")).setText(plan);
      ((JButton) ExtensionUiFixture.named(panel.get(), "mutationReview")).doClick();
    });
    var edit = (JButton) ExtensionUiFixture.named(panel.get(), "mutationEdit");
    SwingTestSignals.awaitEnabled(edit);
    SwingUtilities.invokeAndWait(() -> {
      ((JButton) ExtensionUiFixture.named(panel.get(), "mutationSubmit")).doClick();
      panel.get().close();
    });
    assertFalse(delivered.isDone());
    release.countDown();
    // The panel is closed, but the person confirmed this command, so its follow-through is not
    // lost.
    var operation = delivered.get(10, TimeUnit.SECONDS);
    assertTrue(operation.apply());
    assertEquals("sandbox", operation.server());
    assertEquals(List.of("r-000000000001"), operation.receipts());
  }

  /// The first command is refused at once. The second waits until the test lets it finish.
  private static MutationRuns refusedThenFinished(
      String plan, CountDownLatch started, CountDownLatch release) {
    var count = new AtomicInteger();
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                boolean one = count.incrementAndGet() == 1;
                if (!one)
                  try {
                    release.await();
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                started.countDown();
                return one
                    ? new ProcessRunner.Nonzero(
                        1, refused(plan), "", ProcessLifecycleFixtures.exited())
                    : new ProcessRunner.Completed(
                        finished(plan), "", ProcessLifecycleFixtures.exited());
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1),
        CONSISTENT);
  }

  @Test
  void aLateResultDoesNotReplaceTheRunThePersonIsReading(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var first = new CountDownLatch(1);
    var second = new CountDownLatch(1);
    var runs = refusedThenFinished(plan.id(), first, second);
    var engine = fixture.engines.current().orElseThrow();
    var one =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                engine,
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    one.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    var two =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                engine,
                fixture.site,
                fixture.config,
                "sandbox",
                plan.id()));
    first.await(10, TimeUnit.SECONDS);
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() ->
        panel.set(
            new MutationPanel(
                fixture.site,
                runs,
                MutationReview.Mode.APPLY,
                fixture.engines,
                MutationReview::capture)));
    try {
      awaitRuns(panel.get(), 2);
      var reading = read(panel.get(), one);
      assertTrue(reading.banner().contains("Apply stopped before it finished"));
      second.countDown();
      two.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
      // Every history read the panel applies installs a new list. Only a read started by this
      // refresh can be applied, and it starts after the second run settled, so the next list
      // is the one that carries the late result.
      var relisted = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        ExtensionUiFixture.named(panel.get(), "mutationHistory")
            .addPropertyChangeListener("model", event -> relisted.countDown());
        ((AbstractButton) ExtensionUiFixture.named(panel.get(), "mutationRefreshHistory"))
            .doClick(0);
      });
      assertTrue(relisted.await(10, TimeUnit.SECONDS), "The late result never reached the panel");
      var after = new AtomicReference<Shown>();
      SwingUtilities.invokeAndWait(() -> {
        var history = (JComboBox<?>) ExtensionUiFixture.named(panel.get(), "mutationHistory");
        assertSame(one, history.getSelectedItem());
        assertSame(two, history.getItemAt(1));
        assertFalse(two.running());
        var summary = (JTextComponent) ExtensionUiFixture.named(panel.get(), "mutationSummary");
        after.set(new Shown(banner(panel.get()), summary.getText(), ""));
      });
      assertEquals(reading.summary(), after.get().summary());
      assertTrue(after.get().banner().contains("Apply stopped before it finished"));
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }
}
