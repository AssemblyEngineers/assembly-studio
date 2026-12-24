package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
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
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.button;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.components;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.named;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.picker;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.review;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.stageRows;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.stagedRollback;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.text;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.whenSubmitEnabled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.ComboPopup;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.plan.ReceiptSummary;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StagedOperationTest {
  private static final String RECEIPT_GAP = "Roll back is unavailable. Receipt sequence has a gap.";
  private static final String SINGLE_HEADING = "Roll back applied change r-3 on sandbox?";
  private static final String AGGREGATE_HEADING = "Roll back 3 stages on sandbox?";
  @TempDir Path temporary;
  private StagedOperationFixture fixture;
  private final StandIns standIns = new StandIns();

  @BeforeEach
  void prepare() throws Exception {
    fixture = new StagedOperationFixture(temporary);
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void earlierDeferredApplyDoesNotOfferTheLatestApplyCheck() throws Exception {
    var first = fixture.savePlan(7, 7);
    var second = fixture.savePlan(8, 8);
    var runs = stagedApplyRuns(first, second);
    var view = workspace(runs);
    var panel = onEdt(() -> mutationPanel(MutationReview.Mode.APPLY, runs));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.mutationFormForTest(panel));
      deferApply(panel, first.id(), 2);
      awaitDeferredApply(panel, runs, FIRST, 1);
      var summary = onEdt(() -> text(panel, "mutationSummary"));
      var firstCheck = onEdt(() -> checkButton(panel));
      assertTrue(
          onEdt(() -> text(panel, "mutationRunCaption").getText())
              .contains(CommandDefaults.shortId(first.id())));
      SwingUtilities.invokeAndWait(() -> button(panel, "mutationEdit").doClick(0));
      deferApply(panel, second.id(), 0);
      awaitDeferredApply(panel, runs, SECOND, 2);
      SwingUtilities.invokeAndWait(() -> {
        named(panel, JToggleButton.class, toggle -> "mutationEarlierRuns".equals(toggle.getName()))
            .doClick(0);
        var history = picker(panel, "mutationHistory");
        history.setSelectedIndex(0);
        var historical = summary.getText();
        assertTrue(text(panel, "mutationArguments").getText().contains(FIRST));
        assertTrue(historical.contains("You chose to read the world later."), historical);
        assertFalse(historical.contains("Verify last operation"), historical);
        assertFalse(historical.contains("Verification is pending"), historical);
        assertNoCheckButton(panel);
        assertLatestApplyRead(view);
      });
      ReviewScreenshotTest.shootEveryTheme(
          "apply-earlier-deferred", panel, onEdt(panel::getPreferredSize));
      SwingUtilities.invokeAndWait(() -> {
        picker(panel, "mutationHistory").setSelectedIndex(1);
        assertTrue(text(panel, "mutationArguments").getText().contains(SECOND));
        assertTrue(text(panel, "mutationRunCaption").getText().contains(second.id()));
        assertTrue(checkButton(panel).isVisible());
      });
      ReviewScreenshotTest.shootEveryTheme(
          "apply-current-deferred", panel, onEdt(panel::getPreferredSize));
      screenshotNarrowHistory(panel);
      assertCheckStaysWithTheSelectedRun(view, panel, firstCheck);
      verifyLatestApply(view, panel, second);
      assertReopenedApply(view, runs);
      assertRecoveryReadChoice(runs);
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        view.dispose();
      });
    }
  }

  private static void screenshotNarrowHistory(MutationPanel panel) throws Exception {
    var popup =
        onEdt(() -> {
          var picker = picker(panel, "mutationHistory");
          return (JPopupMenu) picker.getUI().getAccessibleChild(picker, 0);
        });
    var rowSize = onEdt(() -> ((ComboPopup) popup).getList().getPreferredSize());
    assertTrue(rowSize.width <= 320, rowSize::toString);
    var border = onEdt(popup::getInsets);
    ReviewScreenshotTest.shootEveryTheme(
        "apply-history-choices-narrow",
        popup,
        new Dimension(320, rowSize.height + border.top + border.bottom));
    ReviewScreenshotTest.shootEveryTheme(
        "apply-current-deferred-narrow",
        panel,
        new Dimension(360, onEdt(panel::getPreferredSize).height + StudioTheme.px("space-32")));
  }

  private enum CheckRetirement {
    SETTLEMENT,
    CLOSED_REVIEW,
    REPLACED_REVIEW
  }

  @ParameterizedTest
  @EnumSource(CheckRetirement.class)
  void verificationConsentCannotOutliveTheOffer(CheckRetirement retirement) throws Exception {
    var plan = fixture.savePlan(7, 7);
    var runs = stagedApplyRuns(plan, plan);
    var view = workspace(runs);
    var panel = onEdt(() -> mutationPanel(MutationReview.Mode.APPLY, runs));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.mutationFormForTest(panel));
      deferApply(panel, plan.id(), 2);
      awaitDeferredApply(panel, runs, FIRST, 1);
      var run = runs.history(fixture.site).getLast();
      var confirmations = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        var offered = checkButton(panel);
        var operation = WorldChangeTestHooks.offeredState(view.operationCheck(), run).operation();
        standIns.followUpRead.set(command -> {
          confirmations.incrementAndGet();
          switch (retirement) {
            case SETTLEMENT -> view.operationCompleted(operation, false, run.settlementOrder() + 1);
            case CLOSED_REVIEW -> panel.close();
            case REPLACED_REVIEW ->
                view.mutationFormForTest(mutationPanel(MutationReview.Mode.APPLY, runs));
          }
          return true;
        });
        offered.doClick(0);
        assertEquals("Verify last operation", view.statusBar().actionLabel("operation.verify"));
        assertNoCheckButton(panel);
        deliverClick(offered);
        assertEquals(1, confirmations.get());
      });
      assertTrue(fixtureArgumentsEmpty());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        view.dispose();
      });
    }
  }

  private void assertCheckStaysWithTheSelectedRun(
      WorkspaceView view, MutationPanel panel, JButton firstCheck) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var prompts = new ArrayList<String>();
      var history = picker(panel, "mutationHistory");
      standIns.followUpRead.set(command -> {
        prompts.add(command);
        history.setSelectedIndex(0);
        assertNoCheckButton(panel);
        history.setSelectedIndex(1);
        return true;
      });
      deliverClick(firstCheck);
      assertTrue(prompts.isEmpty());
      var current = checkButton(panel);
      assertNull(panel.defaultButton());
      assertFalse(current.isDefaultCapable());
      assertTrue(current.isFocusable());
      for (var key : List.of("pressed SPACE", "released SPACE")) {
        var binding = current.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(key));
        assertNotNull(binding, key);
        var action = current.getActionMap().get(binding);
        assertNotNull(action, key);
        action.actionPerformed(new ActionEvent(current, ActionEvent.ACTION_PERFORMED, key));
      }
      assertEquals(1, prompts.size());
      assertReviewedLatestRead(prompts.getFirst());
      deliverClick(current);
      assertEquals(1, prompts.size());
    });
    assertTrue(fixtureArgumentsEmpty());
  }

  @Test
  void changingTheReviewedServersFileDuringConsentPreventsReads() throws Exception {
    var plan = fixture.savePlan(7, 7);
    var runs = stagedApplyRuns(plan, plan);
    var view = workspace(runs);
    var panel = onEdt(() -> mutationPanel(MutationReview.Mode.APPLY, runs));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.mutationFormForTest(panel));
      deferApply(panel, plan.id(), 2);
      awaitDeferredApply(panel, runs, FIRST, 1);
      var original = Files.readString(fixture.config);
      var retired = new AtomicReference<JButton>();
      SwingUtilities.invokeAndWait(() -> {
        standIns.followUpRead.set(command -> {
          try {
            Files.writeString(fixture.config, original + "\n");
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
          return true;
        });
        retired.set(checkButton(panel));
        retired.get().doClick(0);
      });
      awaitState(
          () -> view.statusBar().message().contains("The engine or servers file has changed."),
          "the reviewed servers file was replaced");
      SwingUtilities.invokeAndWait(() -> {
        assertNoCheckButton(panel);
        standIns.followUpRead.set(command -> fail("The retired check must stay unavailable"));
        deliverClick(retired.get());
      });
      assertTrue(fixtureArgumentsEmpty());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        view.dispose();
      });
    }
  }

  private static JButton checkButton(MutationPanel panel) {
    var button = button(panel, "mutationVerify");
    assertEquals("Verify last operation", button.getText());
    assertEquals("operation.verify", button.getClientProperty("studio.actionId"));
    return button;
  }

  private static void assertNoCheckButton(MutationPanel panel) {
    assertTrue(components(panel).stream().noneMatch(c -> "mutationVerify".equals(c.getName())));
  }

  private static void deliverClick(JButton button) {
    var event = new ActionEvent(button, ActionEvent.ACTION_PERFORMED, button.getActionCommand());
    for (var listener : button.getActionListeners()) listener.actionPerformed(event);
  }

  private void assertReopenedApply(WorkspaceView view, MutationRuns runs) throws Exception {
    var reopened = onEdt(() -> mutationPanel(MutationReview.Mode.APPLY, runs));
    try {
      SwingUtilities.invokeAndWait(() -> view.mutationFormForTest(reopened));
      awaitState(() -> picker(reopened, "mutationHistory").getItemCount() == 2, "reopened history");
      SwingUtilities.invokeAndWait(() -> {
        var history = picker(reopened, "mutationHistory");
        var summary = text(reopened, "mutationSummary");
        history.setSelectedIndex(0);
        assertEquals(
            "You chose to read the world later.",
            summary.getText().lines().findFirst().orElseThrow());
        history.setSelectedIndex(1);
        assertTrue(summary.getText().contains("the applied change matches it."), summary::getText);
        var latest = runs.history(fixture.site).getLast();
        var unrelated =
            WorldChangeTestHooks.operation(
                true, SERVER, List.of(), List.of(), latest.review().executable(), fixture.site);
        view.operationCompleted(unrelated, false, latest.settlementOrder() + 1);
        assertEquals(
            "Nothing more can be checked for this operation.",
            view.unavailableReason("operation.verify"));
        assertEquals(
            "You chose to read the world later.",
            summary.getText().lines().findFirst().orElseThrow());
      });
    } finally {
      SwingUtilities.invokeAndWait(reopened::close);
    }
  }

  private void assertRecoveryReadChoice(MutationRuns runs) throws Exception {
    var recovery =
        onEdt(() ->
            WorldChangeTestHooks.recoveryPanel(fixture.site, runs, RecoveryInspection::inspect));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var details = text(recovery, "recoveryRunDetails").getText();
        assertTrue(details.contains("You chose to read the world later."), details);
        assertFalse(details.contains("Verify last operation"), details);
      });
      ReviewScreenshotTest.shootEveryTheme(
          "recovery-apply-deferred", recovery, onEdt(recovery::getPreferredSize));
    } finally {
      SwingUtilities.invokeAndWait(recovery::close);
    }
  }

  private MutationRuns stagedApplyRuns(
      StagedOperationFixture.Plan first, StagedOperationFixture.Plan second) {
    var next = new AtomicInteger();
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                return switch (next.getAndIncrement()) {
                  case 0 -> reportApply(first, FIRST, 7);
                  case 1 -> reportApply(second, SECOND, 8);
                  default -> throw new AssertionError("Unexpected Apply command");
                };
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1));
  }

  private ProcessRunner.Completed reportApply(
      StagedOperationFixture.Plan plan, String receipt, int cells) {
    try {
      if (receipt.equals(FIRST)) fixture.saveApplied(plan, cells);
      else {
        var index = fixture.site.resolve("index/manifest.json");
        Files.writeString(index, Files.readString(index).replace(FIRST, SECOND));
        fixture.replaceMiddleWithAnotherPlansReceipt(plan);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    return new ProcessRunner.Completed(
        """
        {"event":"started","command":"apply","server":"sandbox","plan_id":"%1$s"}
        {"event":"stage_finished","stage":0,"receipt_id":"%2$s","path":"receipts/%2$s","plan_id":"%1$s","cells":%3$d}
        {"event":"finished","plan_id":"%1$s","cells":%3$d}
        """
            .formatted(plan.id(), receipt, cells),
        "",
        ProcessLifecycleFixtures.exited());
  }

  private void deferApply(MutationPanel panel, String plan, int chunkX) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshDefaults(
          new CommandFixture(fixture.site)
              .servers(fixture.config, List.of(SERVER), SERVER)
              .plans(List.of(plan), plan)
              .regions(new SiteState.Region(DIMENSION, chunkX, 0, 1, 1), Map.of())
              .build());
      picker(panel, "mutationArtifactPicker").setSelectedItem(plan);
    });
    review(panel);
    var follow =
        onEdt(() -> named(panel, JCheckBox.class, box -> "mutationFollowUp".equals(box.getName())));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(follow.isVisible() && follow.isSelected());
      follow.doClick(0);
      // The site watcher can report a change at any time, as it does soon after a workspace opens,
      // and Run waits while the form checks its files again. Report one so every run meets that.
      panel.siteFilesMayHaveChanged(List.of());
      assertFalse(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
      assertTrue(follow.isVisible());
      assertFalse(follow.isSelected());
    });
    whenSubmitEnabled(
        panel,
        submit -> {
          assertTrue(follow.isVisible());
          assertFalse(follow.isSelected());
          submit.doClick(0);
        });
  }

  private void awaitDeferredApply(MutationPanel panel, MutationRuns runs, String receipt, int count)
      throws Exception {
    awaitState(
        () ->
            picker(panel, "mutationHistory").getItemCount() == count
                && text(panel, "mutationArguments").getText().contains("record " + receipt)
                && !runs.awaitingHandoff(fixture.site),
        "deferred Apply " + receipt);
    var run = runs.history(fixture.site).getLast();
    var evidence = run.evidence().orElseThrow();
    assertEquals(MutationEvidence.Status.CONSISTENT, evidence.status(), evidence::toString);
    assertEquals(List.of(receipt), evidence.newReceipts());
  }

  private void assertLatestApplyRead(WorkspaceView view) {
    var confirmation = new AtomicReference<String>();
    standIns.followUpRead.set(command -> {
      confirmation.set(command);
      return false;
    });
    assertEquals("Verify last operation", view.statusBar().actionLabel("operation.verify"));
    view.statusBar().runAction("operation.verify");
    assertReviewedLatestRead(confirmation.get());
  }

  private static void assertReviewedLatestRead(String reviewed) {
    assertNotNull(reviewed);
    assertTrue(reviewed.contains("fetch snapshot"), reviewed);
    assertTrue(reviewed.contains("fetch registry"), reviewed);
    assertTrue(reviewed.contains("--region 0,0,1,1"), reviewed);
    assertFalse(reviewed.contains("--region 2,0,1,1"), reviewed);
  }

  private void verifyLatestApply(
      WorkspaceView view, MutationPanel panel, StagedOperationFixture.Plan plan) throws Exception {
    var refreshed = fixture.allowRefresh();
    fixture.reply(
        """
        {"event":"started","command":"check","receipt_id":"%1$s","snapshot":"%2$s"}
        {"event":"finished","receipt_id":"%1$s","plan_id":"%3$s","verdict":"landed","not_checked":[]}
        """
            .formatted(SECOND, refreshed.manifestDigest(), plan.id()));
    SwingUtilities.invokeAndWait(() -> {
      standIns.followUpRead.set(command -> true);
      checkButton(panel).doClick(0);
    });
    awaitState(
        () -> view.statusBar().message().contains("Applied and verified on sandbox."),
        "the site's verification result for the second Apply");
    awaitState(
        () -> text(panel, "mutationSummary").getText().contains("the applied change matches it."),
        "the selected review's verification result");
    assertTrue(fixture.arguments().contains(SECOND));
    assertFalse(fixture.arguments().contains(FIRST));
    SwingUtilities.invokeAndWait(() -> assertNoCheckButton(panel));
  }

  @Test
  void serverAndApplyDryRunNameThePendingStageAndKeepThePlanTotalSeparate() throws Exception {
    var thirtyOne = fixture.savePlan(31, 11, 12, 7);
    var twentySeven = fixture.savePlan(27, 10, 10, 7);
    var single = fixture.savePlan(7, 7);
    var metadata = MutationArtifactInspection.plan(fixture.site, single.id()).metadata();
    assertEquals(30, thirtyOne.units().size());
    assertEquals(7, metadata.writes());
    assertEquals(0, metadata.clears());
    var view = workspace(new MutationRuns());
    try {
      awaitLoaded(view);
      rehearse(view, thirtyOne, 31, "stage 1 of 3", List.of());
      rehearse(view, twentySeven, 27, "stage 1 of 3", List.of());
      fixture.saveApplied(thirtyOne, 11);
      rehearse(view, thirtyOne, 31, "stage 2 of 3", List.of(FIRST));
      fixture.saveApplied(twentySeven, 10, 10);
      rehearse(view, twentySeven, 27, "stage 3 of 3", List.of(FIRST, SECOND));
      rehearse(view, single, 7, "stage 1 of 1", List.of(FIRST, SECOND));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private void rehearse(
      WorkspaceView view,
      StagedOperationFixture.Plan plan,
      int total,
      String stage,
      List<String> receipts)
      throws Exception {
    String expected =
        "Dry run passed for the first pending stage, "
            + stage
            + ". The plan has "
            + total
            + " cells. Nothing changed. The result doesn’t say how many positions were compared"
            + " with the server.";
    String events =
        """
        {"event":"started","command":"apply","server":"sandbox","plan_id":"%s"}
        {"event":"finished","plan_id":"%s","cells":%d}
        """
            .formatted(plan.id(), plan.id(), total);
    var arguments =
        List.of(
            "--json",
            "apply",
            plan.id(),
            "--dry-run",
            "--server",
            SERVER,
            "--servers",
            fixture.config.toString());
    assertEquals(receipts, receiptIds());
    var versions = receiptVersions(receipts);
    fixture.reply(events);
    serverDryRun(view, plan.id(), expected, arguments);
    assertEquals(receipts, receiptIds());
    assertEquals(versions, receiptVersions(receipts));
    fixture.reply(events);
    var panel = applyPanel(plan.id());
    try {
      review(panel);
      var result = onEdt(() -> text(panel, "mutationDryResult"));
      awaitText(
          result,
          value -> value.endsWith(expected),
          () -> {
            assertPreview(panel, "mutationDryRunCommandPreview", arguments);
            assertTrue(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
            assertTrue(fixtureArgumentsEmpty());
            button(panel, "mutationDryRun").doClick(0);
            assertEquals("Dry run: asking the server…", result.getText());
            assertFalse(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
          },
          expected);
      assertTrue(onEdt(() -> WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled()));
      assertEquals(arguments, fixture.arguments());
      assertEquals(receipts, receiptIds());
      assertEquals(versions, receiptVersions(receipts));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private List<String> receiptIds() {
    return ReceiptInspection.discover(fixture.site).receiptIds().stream().sorted().toList();
  }

  private List<String> receiptVersions(List<String> ids) {
    return ids.stream().map(id -> ReceiptInspection.inspect(fixture.site, id).version()).toList();
  }

  private void serverDryRun(
      WorkspaceView view, String plan, String expected, List<String> arguments) throws Exception {
    var defaults = new LinkedBlockingQueue<CommandDefaults>();
    SwingUtilities.invokeAndWait(() -> {
      view.configureLocalCommand((form, choices) -> {
        assertEquals(CommandForm.DRY_RUN, form);
        defaults.add(choices);
      });
      view.selectStoredPlan(plan);
      view.run("server.apply-dry-run");
    });
    var choices = defaults.poll(5, TimeUnit.SECONDS);
    assertNotNull(choices);
    assertEquals(plan, choices.plans().preferred());
    var target =
        new CommandTarget(fixture.site, plan, PlanInspection.inspect(fixture.site, plan).version());
    var serverChoices =
        new CommandFixture(fixture.site)
            .plans(choices.plans().ids(), plan)
            .servers(fixture.config, List.of(SERVER), SERVER)
            .build();
    var panel =
        onEdt(() -> {
          var dry =
              WorldChangeTestHooks.dryRunPanel(fixture.site, (StudioPreferences) null, () -> {});
          LocalCommandPanel.withEngine(dry, fixture.engines);
          return CommandTestHooks.withSelection(
              dry, new CommandForm.Selection(serverChoices, null, target, null));
        });
    try {
      var result = onEdt(() -> text(panel, "applyDryRunSummary"));
      var release = fixture.holdCommands();
      awaitText(
          result,
          expected::equals,
          () -> {
            assertPreview(panel, "applyDryRunPreview", arguments);
            assertTrue(fixtureArgumentsEmpty());
            var run = button(panel, "applyDryRunRun");
            run.doClick(0);
            BlockedButtons.assertInert(run);
            release.run();
          },
          expected);
      assertEquals(arguments, fixture.arguments());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void rollbackScopeSwitchNeedsAnotherReviewAndMissingStageBlocksAggregate() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    var other = fixture.savePlan(7, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    var panel = rollbackPanel(THIRD, new MutationRuns(), false, null);
    try {
      review(panel);
      assertRollbackReview(panel, SINGLE_HEADING, 7, THIRD, false);
      changeScope(panel, true);
      assertRollbackReview(panel, AGGREGATE_HEADING, 27, THIRD, true);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            List.of("Stage 3: r-3 · 7 cells", "Stage 2: r-2 · 10 cells", "Stage 1: r-1 · 10 cells"),
            stageRows(panel));
      });
      changeScope(panel, false);
      assertRollbackReview(panel, SINGLE_HEADING, 7, THIRD, false);
      assertTrue(fixture.arguments().isEmpty());

      // Distinguish an invalid receipt sequence from a readable store missing one plan stage.
      var missing = fixture.site.resolve("receipts").resolve(SECOND);
      Files.move(missing, fixture.root.resolve("missing-stage"));
      assertEquals(
          "Receipt sequence has a gap", ReceiptStoreInspection.inspect(fixture.site).reason());
      assertNotNull(ReceiptInspection.inspect(fixture.site, THIRD).receipt());
      assertRollbackRefusal(
          panel,
          RECEIPT_GAP,
          () -> {
            panel.siteFilesMayHaveChanged(List.of(missing));
            var submit = WorldChangeTestHooks.button(panel, "mutationSubmit");
            assertFalse(submit.isEnabled());
            submit.doClick(0);
          });
      assertRollbackRefusal(
          panel,
          RECEIPT_GAP,
          () -> {
            stagedRollback(panel).doClick(0);
            assertTrue(stagedRollback(panel).isSelected());
            WorldChangeTestHooks.button(panel, "mutationReview").doClick(0);
          });
      assertReceiptAndStoreRefusals(panel);
      var state = SiteState.empty().withServers(fixture.config, SERVER, null);
      assertRollbackPickerRefusal(panel, state, RECEIPT_GAP);
      var unexpected = Files.createDirectory(fixture.site.resolve("receipts/unexpected"));
      try {
        assertRollbackPickerRefusal(
            panel, state, "Roll back is unavailable. Invalid receipt entry.");
      } finally {
        Files.delete(unexpected);
      }

      fixture.replaceMiddleWithAnotherPlansReceipt(other);
      var recorded = rollbackChoices(state);
      SwingUtilities.invokeAndWait(() -> panel.refreshDefaults(recorded));
      review(panel);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Roll back 2 stages on sandbox?", panel.headingText());
        var effect = text(panel, "mutationEffect").getText();
        assertTrue(effect.contains("do not account for every completed stage"), effect);
        assertFalse(acknowledge(panel).isVisible());
        assertEquals(
            "Studio can’t name every stage this would roll back. Roll back one applied change instead.",
            WorldChangeTestHooks.button(panel, "mutationSubmit").getToolTipText());
        assertFalse(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
        WorldChangeTestHooks.button(panel, "mutationSubmit").doClick(0);
      });
      assertTrue(fixture.arguments().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private CommandDefaults rollbackChoices(SiteState state) throws Exception {
    return CommandTestHooks.loadDefaults(
        fixture.site, null, null, state, Set.of(CommandForm.ROLLBACK));
  }

  private void assertRollbackPickerRefusal(MutationPanel panel, SiteState state, String reason)
      throws Exception {
    var choices = rollbackChoices(state);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshDefaults(choices);
      assertEquals(THIRD, picker(panel, "mutationArtifactPicker").getSelectedItem());
      assertTrue(stagedRollback(panel).isSelected());
      assertFalse(WorldChangeTestHooks.button(panel, "mutationReview").isEnabled());
      assertEquals(reason, WorldChangeTestHooks.button(panel, "mutationReview").getToolTipText());
    });
  }

  private void assertRollbackRefusal(MutationPanel panel, String reason, Runnable action)
      throws Exception {
    var summary = onEdt(() -> text(panel, "mutationSummary"));
    SwingUtilities.invokeAndWait(action);
    awaitState(() -> summary.isVisible() && reason.equals(summary.getText()), reason);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(THIRD, picker(panel, "mutationArtifactPicker").getSelectedItem());
      assertFalse(acknowledge(panel).isSelected());
      assertFalse(acknowledge(panel).isEnabled());
      var submit = WorldChangeTestHooks.button(panel, "mutationSubmit");
      assertFalse(submit.isEnabled());
      assertFalse(submit.isVisible());
      submit.doClick(0);
    });
    assertTrue(fixture.arguments().isEmpty());
  }

  private void assertReceiptAndStoreRefusals(MutationPanel panel) throws Exception {
    var view = workspace(new MutationRuns());
    try {
      awaitLoaded(view);
      assertReceiptEntryRefusal(view, RECEIPT_GAP, true);
      var summary = onEdt(() -> named(view.planPane(), ReceiptSummary.class, card -> true));
      ReviewScreenshotTest.shootEveryTheme("receipt-store-gap", summary, new Dimension(320, 330));
      var record = fixture.site.resolve("receipts").resolve(THIRD).resolve("receipt.json");
      var saved = Files.move(record, fixture.root.resolve("saved-receipt"));
      try {
        assertReceiptEntryRefusal(view, "The file recording this change is missing.", false);
        Files.createDirectory(record);
        assertEquals(
            ReceiptInspection.Status.UNREADABLE,
            ReceiptInspection.inspect(fixture.site, THIRD).status());
        assertReceiptEntryRefusal(
            view, "Studio couldn’t read the file recording this change.", false);
        assertRollbackRefusal(
            panel,
            "Studio couldn’t use the selected applied change. Receipt is not a regular file.",
            () -> WorldChangeTestHooks.button(panel, "mutationReview").doClick(0));
      } finally {
        Files.deleteIfExists(record);
        Files.move(saved, record);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertReceiptEntryRefusal(WorkspaceView view, String reason, boolean readable)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.openReceipt(THIRD));
    var rollback = onEdt(() -> button(view.planPane(), "receiptRollback"));
    awaitState(() -> reason.equals(rollback.getToolTipText()), "the receipt's Roll back refusal");
    SwingUtilities.invokeAndWait(() -> {
      BlockedButtons.assertInert(rollback);
      assertEquals(
          reason,
          text(view.planPane(), readable ? "receiptActionReason" : "receiptNote").getText());
      assertEquals(readable, Buttons.acts(button(view.planPane(), "receiptCheck")));
      if (readable)
        assertTrue(
            named(view.planPane(), JLabel.class, label -> "receiptCells".equals(label.getName()))
                .getText()
                .contains("7 writes"));
      MenuBars.dispatch(view, "server.rollback");
    });
    awaitState(() -> reason.equals(view.statusBar().message()), "the Roll back command refusal");
  }

  @Test
  void singleRollbackWithoutARegionRecordsItsReceiptWithoutComparison() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    fixture.prepareReversal(plan, false);
    fixture.reportLastStageReversed();
    var runs = new MutationRuns();
    var panel = rollbackPanel(THIRD, runs, false, null);
    try {
      review(panel);
      assertRollbackReview(panel, SINGLE_HEADING, 7, THIRD, false);
      assertTrue(fixture.arguments().isEmpty());
      var summary = onEdt(() -> text(panel, "mutationSummary"));
      awaitText(
          summary,
          value -> value.contains("Record: r-4"),
          () -> WorldChangeTestHooks.button(panel, "mutationSubmit").doClick(0),
          "recorded rollback r-4");
      assertEquals(fixture.rollbackArguments(THIRD, false), fixture.arguments());
      assertRecorded(runs, List.of(FOURTH), List.of(THIRD));
      assertTrue(onEdt(summary::getText).contains("This result has no block comparison."));
      assertTrue(fixture.comparisons().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void aggregateRollbackRetriesTheReviewedReadsWhenComparisonIsUnsupported() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    fixture.prepareReversal(plan, true);
    var original = fixture.saveOriginalSnapshot();
    var applied = fixture.saveAppliedSnapshot();
    var runs = new MutationRuns();
    fixture.comparisonReply(Map.of());
    var site = DemoSite.openLocal(fixture.site);
    var view = workspace(runs, site);
    try {
      connectComparison(site);
      awaitLoaded(view);
      checkBeforeRollback(view, plan.id(), applied.digest(), original.digest());
      reverseAllStages(view, runs);
      awaitState(
          () ->
              view.statusBar()
                  .message()
                  .startsWith("Rolled back on sandbox. Studio couldn’t refresh"),
          "the automatic snapshot read to fail after rollback");
      var attempted = new ArrayList<>(fixture.rollbackArguments(THIRD, true));
      attempted.addAll(fixture.fetchArguments("snapshot"));
      assertEquals(attempted, fixture.arguments());
      assertTrue(fixture.comparisons().isEmpty());
      var refreshed = retryRefresh(view);
      assertComparisonQuery(plan.id(), refreshed.manifestDigest());
      var originalBlocks = Json.object(Json.read(original.tile())).get("chunks");
      var appliedBlocks = Json.object(Json.read(applied.tile())).get("chunks");
      assertEquals(
          List.of(5L, 20L, 40L),
          List.of(
              SiteArtifacts.snapshotTick(fixture.site, original.digest()),
              SiteArtifacts.snapshotTick(fixture.site, applied.digest()),
              SiteArtifacts.snapshotTick(fixture.site, refreshed.storedSnapshot().digest())));
      assertNotEquals(originalBlocks, appliedBlocks);
      assertEquals(
          originalBlocks, Json.object(Json.read(refreshed.storedSnapshot().tile())).get("chunks"));
      checkAfterRollback(view, applied.digest());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private void assertComparisonQuery(String plan, String snapshot) throws Exception {
    assertEquals(
        List.of(
            Map.of(
                "plan_id", plan,
                "server", SERVER,
                "snapshot", snapshot,
                "receipts",
                    List.of(pair(FOURTH, THIRD), pair(FIFTH, SECOND), pair(REVERSAL, FIRST)))),
        fixture.comparisons());
  }

  private Map<String, Object> pair(String reversal, String original) {
    var saved = ReceiptInspection.inspect(fixture.site, reversal).receipt();
    return Map.of(
        "receipt_id", reversal, "rolls_back", original, "request", saved.requestFingerprint());
  }

  private void reverseAllStages(WorkspaceView view, MutationRuns runs) throws Exception {
    fixture.reportAllStagesReversed();
    var panel = rollbackPanel(THIRD, runs, true, new SiteState.Region(DIMENSION, 0, 0, 1, 1));
    var settled = new CompletableFuture<MutationRuns.Run>();
    var unsubscribe = runs.onCompletion(fixture.site, settled::complete);
    try {
      SwingUtilities.invokeAndWait(() -> panel.onCompleted(view::operationCompleted));
      review(panel);
      assertRollbackReview(panel, AGGREGATE_HEADING, 27, THIRD, true);
      var summary = onEdt(() -> text(panel, "mutationSummary"));
      awaitText(
          summary,
          value -> value.contains("You chose to read the world after the command finished."),
          () -> {
            var note = text(panel, "mutationComparisonNote").getText();
            assertTrue(note.contains("saved block samples"));
            assertTrue(note.contains("uses local files"));
            assertTrue(
                named(panel, JCheckBox.class, it -> "mutationFollowUp".equals(it.getName()))
                    .isSelected());
            WorldChangeTestHooks.button(panel, "mutationSubmit").doClick(0);
            assertCloseWaitsForVerifiedRollback(view, runs, settled);
          },
          "the default rollback completion guidance");
      assertRecorded(runs, List.of(FOURTH, FIFTH, REVERSAL), List.of(FIRST, SECOND, THIRD));
    } finally {
      unsubscribe.run();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private void assertCloseWaitsForVerifiedRollback(
      WorkspaceView view, MutationRuns runs, CompletableFuture<MutationRuns.Run> settled) {
    MutationRuns.Run run;
    try {
      // Keep this event turn open so the synthetic command can settle but the handoff cannot run.
      run = settled.get(5, TimeUnit.SECONDS);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    } catch (ExecutionException | TimeoutException failure) {
      throw new AssertionError("The synthetic rollback did not settle", failure);
    }
    assertEquals(MutationEvidence.Status.CONSISTENT, run.evidence().orElseThrow().status());
    assertFalse(runs.active(fixture.site));
    assertTrue(runs.awaitingHandoff(fixture.site));
    var blocked = new CompletableFuture<Boolean>();
    view.requestClose(
        () -> fail("Closed before the verified rollback arrived"), () -> blocked.complete(true));
    assertEquals(Boolean.TRUE, blocked.getNow(null));
    assertTrue(
        view.statusBar().message().contains("Wait for Studio to record the world command result."));
  }

  private StagedOperationFixture.Refresh retryRefresh(WorkspaceView view) throws Exception {
    var reviewed = new AtomicReference<String>();
    var before = fixture.arguments();
    var refreshed = fixture.allowRefresh();
    SwingUtilities.invokeAndWait(() -> {
      standIns.followUpRead.set(command -> {
        reviewed.set(command);
        return false;
      });
      assertEquals("Verify last operation", view.statusBar().actionLabel("operation.verify"));
      view.statusBar().runAction("operation.verify");
    });
    assertTrue(reviewed.get().contains("They change nothing in the world."));
    assertTrue(reviewed.get().contains("fetch snapshot"));
    assertTrue(reviewed.get().contains("fetch registry"));
    assertEquals(before, fixture.arguments());
    SwingUtilities.invokeAndWait(() -> {
      standIns.followUpRead.set(command -> command.equals(reviewed.get()));
      view.statusBar().runAction("operation.verify");
    });
    awaitState(
        () ->
            view.statusBar()
                .message()
                .contains("engine version doesn’t support rollback comparison"),
        "the older engine's comparison refusal");
    var expected = new ArrayList<>(before);
    expected.addAll(fixture.fetchArguments("snapshot"));
    expected.addAll(fixture.fetchArguments("registry"));
    assertEquals(expected, fixture.arguments());
    return refreshed;
  }

  private void assertRecorded(MutationRuns runs, List<String> added, List<String> changed) {
    var evidence = runs.history(fixture.site).getFirst().evidence().orElseThrow();
    assertEquals(
        MutationEvidence.Status.CONSISTENT,
        evidence.status(),
        () ->
            evidence.reason()
                + " "
                + evidence.store().reason()
                + " "
                + evidence.index()
                + " "
                + evidence.events());
    assertEquals(added, evidence.newReceipts());
    assertEquals(changed, evidence.changedReceipts());
  }

  private void checkBeforeRollback(WorkspaceView view, String plan, String applied, String original)
      throws Exception {
    assertEquals("done", ReceiptInspection.inspect(fixture.site, THIRD).receipt().state());
    fixture.reply(landed(plan, applied));
    var choices = openApplyReceipt(view, routeCheck(view));
    assertTrue(choices.snapshots().ids().containsAll(List.of(applied, original)));
    var panel = checkPanel(choices);
    try {
      checkSnapshot(panel, applied, "The world snapshot matches this applied change.");
      fixture.reply(
          notChecked(original, "early_snapshot", "Snapshot was fetched before Apply finished."));
      checkSnapshot(panel, original, "This applied change could not be checked.");
      assertTrue(
          onEdt(() -> text(panel, "checkEvidenceResult").getText())
              .contains("Snapshot was fetched before Apply finished."));
      fixture.reply(landed(plan, applied));
      checkSnapshot(panel, original, "The check failed.");
      assertTrue(
          onEdt(() -> text(panel, "checkEvidenceResult").getText())
              .contains("start does not match request"));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private void checkAfterRollback(WorkspaceView view, String applied) throws Exception {
    assertEquals("rolled_back", ReceiptInspection.inspect(fixture.site, THIRD).receipt().state());
    fixture.reply("");
    var opened = routeCheck(view);
    openReceiptDuringCatalogPublication(view, REVERSAL);
    assertCheckUnavailable(view, REVERSAL, CommandTestHooks.CHECK_ROLLBACK);
    SwingUtilities.invokeAndWait(() -> view.run("server.rollback"));
    awaitState(
        () -> "A roll back cannot itself be rolled back.".equals(view.statusBar().message()),
        "Roll back to refuse the rollback receipt");
    SwingUtilities.invokeAndWait(() -> view.openReceipt(THIRD));
    assertCheckUnavailable(view, THIRD, CommandTestHooks.CHECK_ROLLED_BACK);
    assertTrue(opened.isEmpty());

    var choices =
        CommandTestHooks.loadDefaults(fixture.site, null, null, null, Set.of(CommandForm.CHECK));
    var panel = checkPanel(choices);
    try {
      SwingUtilities.invokeAndWait(() -> {
        LocalCommandPanel.withOwner(panel, view.commandRuns());
        picker(panel, "checkEvidenceSnapshotPicker").setSelectedItem(applied);
        assertPickerRefusal(panel, REVERSAL, CommandTestHooks.CHECK_ROLLBACK);
        assertPickerRefusal(panel, THIRD, CommandTestHooks.CHECK_ROLLED_BACK);
      });
      assertTrue(view.commandRuns().history(fixture.site, "checkEvidence").isEmpty());
      assertTrue(fixtureArgumentsEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private void openReceiptDuringCatalogPublication(WorkspaceView view, String receipt)
      throws Exception {
    var catalogs = new LinkedBlockingQueue<Runnable>();
    var details = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      standIns.catalog.set(catalogs::add);
      standIns.detail.set(details::add);
      view.refreshArtifacts();
    });
    var catalog = completedRead(catalogs);
    SwingUtilities.invokeAndWait(() -> view.openReceipt(receipt));
    var menuRefusal = new AtomicReference<String>();
    var unsubscribe = new AtomicReference<Runnable>();
    var explicitRead = new AtomicReference<>(completedRead(details));
    SwingUtilities.invokeAndWait(() -> {
      unsubscribe.set(
          view.onAvailabilityChanged(
              () -> menuRefusal.set(view.unavailableReason("server.check"))));
      catalog.run();
      assertVisibleReceipt(view, receipt);
      standIns.catalog.set(Runnable::run);
      explicitRead.get().run();
    });
    // A read this opening replaced may still be delivered first. It changes nothing, so the
    // record's own read is the next one.
    while ("Reading the saved record"
        .equals(onEdt(() -> button(view.planPane(), "receiptCheck").getToolTipText()))) {
      explicitRead.set(completedRead(details));
      SwingUtilities.invokeAndWait(explicitRead.get());
    }
    SwingUtilities.invokeAndWait(() -> {
      standIns.detail.set(Runnable::run);
      assertEquals(
          CommandTestHooks.CHECK_ROLLBACK,
          button(view.planPane(), "receiptCheck").getToolTipText());
      assertEquals(CommandTestHooks.CHECK_ROLLBACK, menuRefusal.get());
      unsubscribe.get().run();
    });
  }

  private static Runnable completedRead(LinkedBlockingQueue<Runnable> deliveries)
      throws InterruptedException {
    var delivery = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(delivery, "a completed read awaiting publication");
    return delivery;
  }

  private static void assertVisibleReceipt(WorkspaceView view, String receipt) {
    assertEquals(receipt, view.selectedReceiptId());
    assertTrue(PlanTestHooks.isReceiptShowing(view.planPane()));
    assertEquals(
        receipt,
        named(view.planPane(), JLabel.class, c -> "receiptId".equals(c.getName()))
            .getToolTipText());
  }

  private static void assertCheckUnavailable(WorkspaceView view, String receipt, String reason)
      throws Exception {
    var check = onEdt(() -> button(view.planPane(), "receiptCheck"));
    awaitState(() -> reason.equals(check.getToolTipText()), "the Check refusal for " + receipt);
    SwingUtilities.invokeAndWait(() -> {
      assertVisibleReceipt(view, receipt);
      BlockedButtons.assertInert(check);
      assertEquals(reason, view.unavailableReason("server.check"));
      check.doClick(0);
      view.run("server.check");
      assertEquals(reason, view.statusBar().message());
    });
  }

  private static void assertPickerRefusal(LocalCommandPanel panel, String receipt, String reason) {
    var picker = picker(panel, "checkEvidenceReceiptPicker");
    picker.setSelectedItem(receipt);
    assertEquals(receipt, picker.getSelectedItem());
    var run = button(panel, "checkEvidenceRun");
    BlockedButtons.assertInert(run);
    assertEquals(reason, run.getToolTipText());
    run.doClick(0);
  }

  private LinkedBlockingQueue<CommandDefaults> routeCheck(WorkspaceView view) throws Exception {
    var opened = new LinkedBlockingQueue<CommandDefaults>();
    SwingUtilities.invokeAndWait(() ->
        view.configureLocalCommand((form, choices) -> {
          assertEquals(CommandForm.CHECK, form);
          opened.add(choices);
        }));
    return opened;
  }

  private static CommandDefaults openApplyReceipt(
      WorkspaceView view, LinkedBlockingQueue<CommandDefaults> opened) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.openReceipt(THIRD);
      view.run("server.check");
    });
    var choices = opened.poll(5, TimeUnit.SECONDS);
    assertNotNull(choices);
    assertEquals(THIRD, choices.receipts().all().preferred());
    return choices;
  }

  private LocalCommandPanel checkPanel(CommandDefaults choices) throws Exception {
    return onEdt(() -> {
      var check = PlanTestHooks.checkEvidencePanel(fixture.site, () -> {});
      LocalCommandPanel.withEngine(check, fixture.engines);
      return LocalCommandPanel.withDefaults(check, choices);
    });
  }

  private void checkSnapshot(LocalCommandPanel panel, String digest, String expected)
      throws Exception {
    var arguments = List.of("--json", "check", THIRD, "--snapshot", digest);
    var result = onEdt(() -> text(panel, "checkEvidenceSummary"));
    var release = fixture.holdCommands();
    awaitText(
        result,
        value -> value.startsWith(expected),
        () -> {
          var picker = picker(panel, "checkEvidenceSnapshotPicker");
          picker.setSelectedItem(digest);
          assertEquals(digest, picker.getSelectedItem());
          assertPreview(panel, "checkEvidencePreview", arguments);
          button(panel, "checkEvidenceRun").doClick(0);
          BlockedButtons.assertInert(button(panel, "checkEvidenceRun"));
          release.run();
        },
        expected);
    assertEquals(arguments, fixture.arguments());
  }

  private static String landed(String plan, String snapshot) {
    return """
    {"event":"started","command":"check","receipt_id":"r-000000000003","snapshot":"%s"}
    {"event":"finished","receipt_id":"r-000000000003","plan_id":"%s","verdict":"landed","not_checked":[]}
    """
        .formatted(snapshot, plan);
  }

  private static String notChecked(String snapshot, String cause, String reason) {
    return """
    {"event":"started","command":"check","receipt_id":"r-000000000003","snapshot":"%s"}
    {"event":"finished","receipt_id":"r-000000000003","verdict":"not_checked","findings":[{"code":"AE6010","cause":"%s","message":"%s"}]}
    """
        .formatted(snapshot, cause, reason);
  }

  private WorkspaceView workspace(MutationRuns mutations) throws Exception {
    return workspace(mutations, DemoSite.openLocal(fixture.site));
  }

  private WorkspaceView workspace(MutationRuns mutations, DemoSite site) throws Exception {
    return onEdt(() -> {
      return WorkspaceView.of(site)
          .changeTheme(theme -> {})
          .mutationRuns(mutations)
          .engine(fixture.engines)
          .prompts(standIns.prompts())
          .deliveries(standIns.deliveries())
          .build();
    });
  }

  private void connectComparison(DemoSite site) throws Exception {
    var session = (LanguageServerSession) site.lsp();
    var engine = fixture.engines.current().orElseThrow();
    session.connect(
        List.of(engine.executable().toString(), "serve"), fixture.site, engine.environment());
    awaitState(() -> EngineReadiness.accepts(session.state()), "the fixture engine's readiness");
  }

  private MutationPanel applyPanel(String plan) throws Exception {
    return onEdt(() -> {
      var panel = mutationPanel(MutationReview.Mode.APPLY, new MutationRuns());
      panel.refreshDefaults(
          new CommandFixture(fixture.site)
              .servers(fixture.config, List.of(SERVER), SERVER)
              .plans(List.of(plan), plan)
              .build());
      return panel;
    });
  }

  private MutationPanel rollbackPanel(
      String receipt, MutationRuns runs, boolean all, SiteState.Region region) throws Exception {
    var eligible =
        ReceiptStoreInspection.inspect(fixture.site).rollbackCandidates().stream()
            .sorted()
            .toList();
    var choices =
        new CommandFixture(fixture.site)
            .receipts(receiptIds(), FIRST)
            .rollback(eligible)
            .servers(fixture.config, List.of(SERVER), SERVER)
            .regions(region, Map.of())
            .build();
    return onEdt(() -> {
      var panel = mutationPanel(MutationReview.Mode.ROLLBACK, runs);
      panel.refreshDefaults(choices);
      picker(panel, "mutationArtifactPicker").setSelectedItem(receipt);
      if (all) stagedRollback(panel).doClick(0);
      return panel;
    });
  }

  private MutationPanel mutationPanel(MutationReview.Mode mode, MutationRuns runs) {
    return new MutationPanel(fixture.site, runs, mode, fixture.engines, MutationReview::capture);
  }

  private static void changeScope(MutationPanel panel, boolean all) throws Exception {
    changeScopeInput(panel, all);
    review(panel);
  }

  private static void changeScopeInput(MutationPanel panel, boolean all) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      WorldChangeTestHooks.button(panel, "mutationEdit").doClick(0);
      assertFalse(WorldChangeTestHooks.button(panel, "mutationSubmit").isEnabled());
      var scope = stagedRollback(panel);
      assertTrue(scope.isEnabled());
      scope.doClick(0);
      assertEquals(all, scope.isSelected());
    });
  }

  private void assertRollbackReview(
      MutationPanel panel, String heading, int cells, String receipt, boolean all)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(heading, panel.headingText());
      var effect = text(panel, "mutationEffect").getText();
      assertTrue(effect.contains("up to " + cells + " cells."), effect);
      assertPreview(panel, "mutationPreview", fixture.rollbackArguments(receipt, all));
      var submit = WorldChangeTestHooks.button(panel, "mutationSubmit");
      assertFalse(acknowledge(panel).isVisible());
      assertTrue(submit.isEnabled(), submit.getToolTipText());
    });
  }

  private void assertPreview(Container panel, String name, List<String> arguments) {
    assertEquals(
        CommandConfirmation.commands(List.of(fixture.invocation(arguments))),
        text(panel, name).getText());
  }

  private boolean fixtureArgumentsEmpty() {
    return !Files.exists(fixture.root.resolve("arguments"));
  }
}
