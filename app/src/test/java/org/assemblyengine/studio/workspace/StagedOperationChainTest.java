package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.DIMENSION;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.FIFTH;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.FIRST;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.FOURTH;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.REVERSAL;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.SECOND;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.SERVER;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.THIRD;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.acknowledge;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.awaitReview;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.button;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.named;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.picker;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.review;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.stageRows;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.stagedRollback;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.text;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.whenSubmitEnabled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StagedOperationChainTest {
  private record Stage(int number, String apply, String rollback, long cells) {
    String row() {
      return "Stage " + number + ": r-" + number + " · " + cells + " cells";
    }
  }

  private static final Stage LAST = new Stage(3, THIRD, FOURTH, 7);
  private static final List<Stage> REMAINING =
      List.of(new Stage(2, SECOND, FIFTH, 10), new Stage(1, FIRST, REVERSAL, 10));
  private static final List<Stage> ALL = List.of(LAST, REMAINING.getFirst(), REMAINING.getLast());

  @TempDir Path temporary;
  private StagedOperationFixture fixture;
  private StagedOperationFixture.Plan plan;
  private StudioPreferences preferences;
  private DemoSite site;
  private WorkspaceView view;
  private final StandIns standIns = new StandIns();
  private final MutationRuns runs = new MutationRuns();
  private final List<Map<String, Object>> comparisonQueries = new ArrayList<>();
  private final List<List<String>> applyChecks = new ArrayList<>();

  @BeforeEach
  void openSite() throws Exception {
    fixture = new StagedOperationFixture(temporary);
    plan = fixture.savePlan(27, 10, 10, 7);
    fixture.comparisonReply(Map.of());
    preferences = new StudioPreferences(fixture.root.resolve("preferences/settings.properties"));
    preferences.setSiteTrust(fixture.site, true);
    SiteStateStore.open(preferences.siteStatesDirectory(), fixture.site)
        .save(
            SiteState.empty()
                .withServers(fixture.config, SERVER, new SiteState.ServerFacts(true, 1))
                .withRegion(new SiteState.Region(DIMENSION, 0, 0, 1, 1)));
    site = DemoSite.openLocal(fixture.site);
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site)
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .engine(fixture.engines)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
        });
    awaitLoaded(view);
    awaitState(() -> EngineReadiness.accepts(site.lsp().state()), "the synthetic engine");
    SwingUtilities.invokeAndWait(() ->
        standIns.followUpRead.set(command -> fail("Unexpected second confirmation: " + command)));
  }

  @AfterEach
  void closeSite() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void appliesAndRollsBackAllThreeStagesInOneSession() throws Exception {
    applyPlan();
    assertReceiptChoices(List.of());

    fixture.prepareReversal(plan, true);
    fixture.reportAllStagesReversed();
    var snapshot = fixture.allowRefresh();
    fixture.comparisonReply(compared(27, 40));
    var command = rollBack(ALL, Set.of(FIRST, SECOND, THIRD));
    assertCompared(snapshot, ALL, 27);
    assertAdapterCommands(command, List.of());
    assertFetchGroup(2);
    assertReceiptChoices(ALL);
    assertRunModes(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK_STAGED);
  }

  @Test
  void rollsBackSevenThenReviewsAndSubmitsTheRemainingTwenty() throws Exception {
    applyPlan();
    fixture.prepareReversal(plan, false);
    fixture.reportLastStageReversed();
    var partial = fixture.allowRefreshAfterLastStageReversal();
    fixture.comparisonReply(compared(7, 40));
    var single = rollBack(List.of(LAST), Set.of(FIRST, SECOND, THIRD));
    assertCompared(partial, List.of(LAST), 7);
    assertAdapterCommands(single, List.of());
    assertFetchGroup(2);
    assertReceiptChoices(List.of(LAST));

    fixture.prepareRemainingReversal(plan);
    fixture.withholdSnapshotReply();
    var remaining = rollBack(REMAINING, Set.of(FIRST, SECOND));
    var restored = retryRemainingRead(remaining);
    assertCompared(restored, REMAINING, 20);
    assertAdapterCommands(afterFailedSnapshot(remaining), List.of());
    assertFetchGroup(4);
    assertReceiptChoices(ALL);
    assertRunModes(
        MutationReview.Mode.APPLY,
        MutationReview.Mode.ROLLBACK,
        MutationReview.Mode.ROLLBACK_STAGED);
  }

  private void applyPlan() throws Exception {
    var snapshot = fixture.allowRefreshAfterApply();
    fixture.prepareStagedApply(plan, snapshot.manifestDigest());
    var panel = openReview(CommandForm.APPLY, plan.id());
    var command =
        List.of(
            "--json",
            "apply",
            plan.id(),
            "--servers",
            fixture.config.toString(),
            "--server",
            SERVER);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "Apply plan " + CommandDefaults.shortId(plan.id()) + " to sandbox?", panel.headingText());
      assertTrue(text(panel, "mutationEffect").getText().startsWith("Changes 27 cells in "));
      assertEquals(
          List.of(
              "Stage 1: 10 plan units. Pending.",
              "Stage 2: 10 plan units. Pending.",
              "Stage 3: 7 plan units. Pending."),
          stageRows(panel));
    });
    submit(panel, command);
    awaitStatus("All 3 applied changes match");
    var stages = ALL.reversed();
    var added = stages.stream().map(Stage::apply).toList();
    var evidence = recorded(added, List.of());
    for (var stage : stages) {
      assertReceipt(stage.apply(), "apply", "done", null, stage.cells());
      var saved = evidence.store().receipts().get(stage.number() - 1);
      assertEquals(stage.apply(), saved.id());
      assertEquals(stage.number() - 1, saved.stage().orElseThrow());
      applyChecks.add(
          List.of("--json", "check", stage.apply(), "--snapshot", snapshot.manifestDigest()));
    }
    assertAdapterCommands(command, applyChecks);
    assertFetchGroup(1);
  }

  private List<String> rollBack(List<Stage> stages, Set<String> eligible) throws Exception {
    var receipt = stages.getFirst().apply();
    var panel = openReview(CommandForm.ROLLBACK, receipt);
    assertEquals(eligible, onEdt(() -> pickerItems(picker(panel, "mutationArtifactPicker"))));
    var aggregate = stages.size() > 1;
    if (aggregate) {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.button(panel, "mutationEdit").doClick(0);
        assertFalse(stagedRollback(panel).isSelected());
        stagedRollback(panel).doClick(0);
        assertTrue(stagedRollback(panel).isSelected());
      });
      review(panel);
    }
    var cells = stages.stream().mapToLong(Stage::cells).sum();
    var heading =
        aggregate
            ? "Roll back " + stages.size() + " stages on sandbox?"
            : "Roll back applied change " + CommandDefaults.shortId(receipt) + " on sandbox?";
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(heading, panel.headingText());
      var effect = text(panel, "mutationEffect").getText();
      assertTrue(effect.contains("up to " + cells + " cells."), effect);
      assertEquals(
          aggregate ? stages.stream().map(Stage::row).toList() : List.of(), stageRows(panel));
      if (stages.equals(REMAINING)) {
        // A file notification can arrive between reviewing the remaining stages and confirming.
        panel.siteFilesMayHaveChanged(List.of());
        assertFalse(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
      }
    });
    var command = fixture.rollbackArguments(receipt, aggregate);
    submit(panel, command);
    return command;
  }

  private StagedOperationFixture.Refresh retryRemainingRead(List<String> mutation)
      throws Exception {
    awaitStatus("Studio couldn’t refresh the world.");
    assertEquals(afterFailedSnapshot(mutation), fixture.arguments());
    assertEquals(comparisonQueries, fixture.comparisons());
    var restored = fixture.allowRefreshAfterRemainingReversal();
    fixture.comparisonReply(compared(20, 60));
    var reviewedReads = preview(fetchArguments());
    var confirmations = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      standIns.followUpRead.set(command -> {
        assertTrue(command.endsWith(reviewedReads), command);
        assertEquals(1, confirmations.incrementAndGet());
        return true;
      });
      view.statusBar().runAction("operation.verify");
    });
    assertEquals(1, confirmations.get());
    return restored;
  }

  private List<String> afterFailedSnapshot(List<String> mutation) {
    var attempted = new ArrayList<>(mutation);
    attempted.addAll(fixture.fetchArguments("snapshot"));
    return List.copyOf(attempted);
  }

  private MutationPanel openReview(CommandForm form, String id) throws Exception {
    boolean apply = form == CommandForm.APPLY;
    SwingUtilities.invokeAndWait(() -> {
      if (apply) view.selectStoredPlan(id);
      else view.openReceipt(id);
    });
    awaitState(
        () ->
            apply
                ? PlanTestHooks.readWhole(view.planPane(), id)
                : button(view.planPane(), "receiptRollback").isEnabled(),
        "the inspected target " + id);
    var target = reviewTarget(form, id);
    var selection = CommandTestHooks.readTarget(form, target, choices(form));
    assertNull(selection.refusal());
    var panel =
        onEdt(() -> {
          var review =
              new MutationPanel(
                  fixture.site,
                  runs,
                  apply ? MutationReview.Mode.APPLY : MutationReview.Mode.ROLLBACK,
                  fixture.engines,
                  MutationReview::capture);
          view.mutationFormForTest(review);
          review.openSelection(selection);
          return review;
        });
    awaitReview(panel);
    return panel;
  }

  private CommandTarget reviewTarget(CommandForm form, String id) throws Exception {
    var apply = form == CommandForm.APPLY;
    return onEdt(() -> {
      var requested = new AtomicReference<CommandTarget>();
      // Replace the native dialog opener while retaining action dispatch and a versioned target.
      view.configureMutationReview((root, settings, owner, mode, target) -> {
        assertEquals(fixture.site, root);
        assertEquals(runs, owner);
        assertEquals(apply ? MutationReview.Mode.APPLY : MutationReview.Mode.ROLLBACK, mode);
        assertEquals(id, target);
        requested.set(view.commandTarget(form, target));
        return () -> {};
      });
      view.run(apply ? "server.apply" : "server.rollback");
      assertNotNull(requested.get(), view.statusBar().message());
      return requested.get();
    });
  }

  private void submit(MutationPanel panel, List<String> command) throws Exception {
    int before = runs.history(fixture.site).size();
    whenSubmitEnabled(
        panel,
        submit -> {
          assertEquals(preview(List.of(command)), text(panel, "mutationPreview").getText());
          assertEquals(
              preview(fetchArguments()), text(panel, "mutationFollowCommandPreview").getText());
          var follow =
              named(panel, JCheckBox.class, check -> "mutationFollowUp".equals(check.getName()));
          assertTrue(follow.isVisible() && follow.isSelected());
          assertFalse(acknowledge(panel).isVisible());
          assertEquals(before, runs.history(fixture.site).size());
          submit.doClick(0);
          assertFalse(submit.isEnabled());
          submit.doClick(0);
        });
    assertEquals(before + 1, runs.history(fixture.site).size());
  }

  private void assertCompared(
      StagedOperationFixture.Refresh snapshot, List<Stage> stages, int cells) throws Exception {
    awaitStatus(cells + " rollback positions match");
    var added = stages.stream().map(Stage::rollback).toList();
    var changed = stages.stream().map(Stage::apply).sorted().toList();
    var evidence = recorded(added, changed);
    var pairs = new ArrayList<Map<String, Object>>();
    for (var stage : stages) {
      assertReceipt(stage.apply(), "apply", "rolled_back", null, stage.cells());
      var reversal =
          assertReceipt(stage.rollback(), "rollback", "done", stage.apply(), stage.cells());
      pairs.add(
          Map.of(
              "receipt_id", stage.rollback(),
              "rolls_back", stage.apply(),
              "request", reversal.requestFingerprint()));
    }
    assertEquals(added, evidence.reversals().stream().map(reversal -> reversal.id()).toList());
    comparisonQueries.add(
        Map.of(
            "plan_id",
            plan.id(),
            "server",
            SERVER,
            "snapshot",
            snapshot.manifestDigest(),
            "receipts",
            pairs));
    assertEquals(comparisonQueries, fixture.comparisons());
  }

  private MutationEvidence.Result recorded(List<String> added, List<String> changed) {
    var run = runs.history(fixture.site).getLast();
    assertEquals(MutationRuns.ReadChoice.AFTER_COMMAND, run.readChoice());
    var evidence = run.evidence().orElseThrow();
    assertEquals(MutationEvidence.Status.CONSISTENT, evidence.status(), evidence::toString);
    assertEquals(added, evidence.newReceipts());
    assertEquals(changed, evidence.changedReceipts());
    assertEquals(added, evidence.events().stream().map(MutationEvidence.Match::receiptId).toList());
    assertEquals(added.getLast(), evidence.index().receipt());
    return evidence;
  }

  private ReceiptInspection.Receipt assertReceipt(
      String id, String kind, String state, String original, long cells) {
    var inspection = ReceiptInspection.inspect(fixture.site, id);
    var receipt = inspection.receipt();
    assertNotNull(receipt, inspection::toString);
    assertEquals(plan.id(), receipt.planId());
    assertEquals(kind, receipt.kind());
    assertEquals(state, receipt.state());
    assertEquals(original, receipt.rollsBack());
    assertEquals(cells, receipt.cells());
    return receipt;
  }

  private void assertReceiptChoices(List<Stage> rolledBack) throws Exception {
    var eligible =
        ALL.stream()
            .filter(stage -> !rolledBack.contains(stage))
            .map(Stage::apply)
            .collect(Collectors.toSet());
    var choices = choices(CommandForm.CHECK, CommandForm.ROLLBACK);
    assertEquals(eligible, Set.copyOf(choices.receipts().rollbackIds()));
    var before = fixture.arguments();
    SwingUtilities.invokeAndWait(() -> {
      var panel = PlanTestHooks.checkEvidencePanel(fixture.site, () -> {});
      try {
        LocalCommandPanel.withOwner(panel, view.commandRuns());
        LocalCommandPanel.withEngine(panel, fixture.engines);
        LocalCommandPanel.withDefaults(panel, choices);
        assertCheckChoices(panel, eligible, rolledBack);
      } finally {
        panel.close();
      }
    });
    assertEquals(before, fixture.arguments());
    assertApplyChecks();
  }

  private static void assertCheckChoices(
      LocalCommandPanel panel, Set<String> eligible, List<Stage> rolledBack) {
    var picker = picker(panel, "checkEvidenceReceiptPicker");
    var run = button(panel, "checkEvidenceRun");
    var shown = new ArrayList<String>();
    for (var stage : ALL) {
      boolean canCheck = eligible.contains(stage.apply());
      assertCheckChoice(
          picker, run, stage.apply(), canCheck ? null : CommandTestHooks.CHECK_ROLLED_BACK);
      shown.add(stage.apply());
      if (rolledBack.contains(stage)) {
        assertCheckChoice(picker, run, stage.rollback(), CommandTestHooks.CHECK_ROLLBACK);
        shown.add(stage.rollback());
      }
    }
    assertEquals(Set.copyOf(shown), pickerItems(picker));
  }

  private static void assertCheckChoice(
      JComboBox<?> picker, JButton run, String receipt, String refusal) {
    picker.setSelectedItem(receipt);
    assertEquals(receipt, picker.getSelectedItem());
    assertEquals(refusal == null, Buttons.acts(run), run.getToolTipText());
    if (refusal != null) {
      assertEquals(refusal, run.getToolTipText());
      run.doClick(0);
    }
  }

  private static Set<?> pickerItems(JComboBox<?> picker) {
    return IntStream.range(0, picker.getItemCount())
        .mapToObj(picker::getItemAt)
        .collect(Collectors.toUnmodifiableSet());
  }

  private CommandDefaults choices(CommandForm... forms) throws Exception {
    var state = onEdt(() -> view.siteMemory().state());
    return CommandTestHooks.loadDefaults(
        fixture.site, preferences, site.lsp().context().orElse(null), state, Set.of(forms));
  }

  private void assertAdapterCommands(List<String> beforeFetch, List<List<String>> checks)
      throws Exception {
    var expected = new ArrayList<>(beforeFetch);
    fetchArguments().forEach(expected::addAll);
    checks.forEach(expected::addAll);
    assertEquals(expected, fixture.arguments());
    assertApplyChecks();
  }

  private void assertApplyChecks() {
    var checks = view.commandRuns().history(fixture.site, "checkEvidence");
    assertEquals(
        applyChecks,
        checks.stream().map(entry -> entry.invocations.getFirst().arguments()).toList());
    assertTrue(checks.stream().allMatch(LocalCommandRuns.Entry::succeeded));
  }

  private void assertFetchGroup(int count) {
    var fetches = view.commandRuns().history(fixture.site, "fetchWorld");
    assertEquals(count, fetches.size());
    var fetch = fetches.getLast();
    assertTrue(fetch.succeeded());
    assertEquals(fetchArguments(), fetch.invocations.stream().map(Invocation::arguments).toList());
    var children = fetch.batchReport().children();
    assertEquals(
        fetchArguments(), children.stream().map(child -> child.invocation().arguments()).toList());
    assertTrue(
        children.stream()
            .allMatch(child ->
                child.report().observation() instanceof CommandReport.Fetch stored
                    && stored.stored()));
  }

  private List<List<String>> fetchArguments() {
    return List.of(fixture.fetchArguments("snapshot"), fixture.fetchArguments("registry"));
  }

  private String preview(List<List<String>> arguments) {
    return CommandConfirmation.commands(arguments.stream().map(fixture::invocation).toList());
  }

  private void awaitStatus(String text) throws Exception {
    awaitState(
        () -> view.statusBar().message().contains(text) && !runs.awaitingHandoff(fixture.site),
        text);
  }

  private void assertRunModes(MutationReview.Mode... modes) {
    assertEquals(
        List.of(modes),
        runs.history(fixture.site).stream().map(run -> run.review().mode()).toList());
  }

  private static Map<String, Object> compared(int cells, int tick) {
    return Map.of(
        "outcome",
        "compared",
        "dimension",
        DIMENSION,
        "tick",
        tick,
        "compared",
        cells,
        "different",
        0,
        "left",
        0,
        "examples",
        List.of());
  }
}
