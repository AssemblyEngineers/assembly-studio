package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.DIMENSION;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.FIFTH;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.FIRST;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.FOURTH;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.REVERSAL;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.SECOND;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.SERVER;
import static org.assemblyengine.studio.workspace.StagedOperationFixture.THIRD;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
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
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.text.JTextComponent;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StagedOperationTest {
  private static final String ALL_STAGES =
      "Roll back all completed stages of the plan, last stage first";
  private static final String RECEIPT_GAP = "Roll back is unavailable. Receipt sequence has a gap.";
  @TempDir Path temporary;
  private StagedOperationFixture fixture;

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
      assertTrue(onEdt(panel::headingText).contains(first.id()));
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
        assertFalse(historical.contains("Check completed operation"), historical);
        assertFalse(historical.contains("Verification is pending"), historical);
        assertNoCheckButton(panel);
        assertLatestApplyRead(view);
      });
      ReviewScreenshotTest.shootEveryTheme(
          "apply-earlier-deferred", panel, onEdt(panel::getPreferredSize));
      SwingUtilities.invokeAndWait(() -> {
        picker(panel, "mutationHistory").setSelectedIndex(1);
        assertTrue(text(panel, "mutationArguments").getText().contains(SECOND));
        assertTrue(panel.headingText().contains(second.id()));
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
        var operation = view.operationCheck().offer(run).state().operation();
        view.confirmFollowReadsForTest(command -> {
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
        assertEquals("Check completed operation", view.statusBar().actionLabel("operation.verify"));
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
      view.confirmFollowReadsForTest(command -> {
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
        view.confirmFollowReadsForTest(command -> {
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
        view.confirmFollowReadsForTest(command -> fail("The retired check must stay unavailable"));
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
    assertEquals("Check completed operation", button.getText());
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
        assertTrue(
            summary.getText().contains("The last operation has been checked."), summary::getText);
        var latest = runs.history(fixture.site).getLast();
        var unrelated =
            new OperationFollowThrough.Operation(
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
    var recovery = onEdt(() -> new RecoveryPanel(fixture.site, runs, RecoveryInspection::inspect));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var details = text(recovery, "recoveryRunDetails").getText();
        assertTrue(details.contains("You chose to read the world later."), details);
        assertFalse(details.contains("Check completed operation"), details);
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
    SwingUtilities.invokeAndWait(() -> {
      var follow = named(panel, JCheckBox.class, box -> "mutationFollowUp".equals(box.getName()));
      assertTrue(follow.isVisible() && follow.isSelected());
      follow.doClick(0);
      acknowledge(panel).doClick(0);
      assertTrue(panel.button("mutationSubmit").isEnabled());
      panel.button("mutationSubmit").doClick(0);
    });
  }

  private void awaitDeferredApply(MutationPanel panel, MutationRuns runs, String receipt, int count)
      throws Exception {
    awaitState(
        () ->
            picker(panel, "mutationHistory").getItemCount() == count
                && text(panel, "mutationArguments").getText().contains("receipt " + receipt)
                && !runs.awaitingHandoff(fixture.site),
        "deferred Apply " + receipt);
    var run = runs.history(fixture.site).getLast();
    var evidence = run.evidence().orElseThrow();
    assertEquals(MutationEvidence.Status.CONSISTENT, evidence.status(), evidence::toString);
    assertEquals(List.of(receipt), evidence.newReceipts());
  }

  private static void assertLatestApplyRead(WorkspaceView view) {
    var confirmation = new AtomicReference<String>();
    view.confirmFollowReadsForTest(command -> {
      confirmation.set(command);
      return false;
    });
    assertEquals("Check completed operation", view.statusBar().actionLabel("operation.verify"));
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
      view.confirmFollowReadsForTest(command -> true);
      checkButton(panel).doClick(0);
    });
    awaitState(
        () -> view.statusBar().message().contains("Applied and verified on sandbox."),
        "the site's verification result for the second Apply");
    awaitState(
        () ->
            text(panel, "mutationSummary")
                .getText()
                .contains("The last operation has been checked."),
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
            + " cells. Nothing changed. The result doesn't say how many positions were compared"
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
            assertFalse(panel.button("mutationSubmit").isEnabled());
            assertTrue(fixtureArgumentsEmpty());
            button(panel, "mutationDryRun").doClick(0);
            assertEquals("Dry run: asking the server…", result.getText());
            assertFalse(panel.button("mutationSubmit").isEnabled());
          },
          expected);
      assertFalse(onEdt(() -> panel.button("mutationSubmit").isEnabled()));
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
          var dry = new ApplyDryRunPanel(fixture.site, (StudioPreferences) null, () -> {});
          LocalCommandPanel.withEngine(dry, fixture.engines);
          return LocalCommandPanel.withSelection(
              dry, new CommandForm.Selection(serverChoices, null, target, null));
        });
    try {
      var result = onEdt(() -> text(panel, "applyDryRunSummary"));
      awaitText(
          result,
          expected::equals,
          () -> {
            assertPreview(panel, "applyDryRunPreview", arguments);
            assertTrue(fixtureArgumentsEmpty());
            var run = button(panel, "applyDryRunRun");
            run.doClick(0);
            assertFalse(run.isEnabled());
          },
          expected);
      assertEquals(arguments, fixture.arguments());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void rollbackScopeSwitchRenewsAcknowledgementAndMissingStageBlocksAggregate() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    var other = fixture.savePlan(7, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    var panel = rollbackPanel(THIRD, new MutationRuns(), false, null);
    try {
      review(panel);
      assertRollbackReview(panel, "Roll back 7 cells on sandbox.", THIRD, false);
      changeScope(panel, true);
      assertRollbackReview(panel, "Roll back 27 cells across 3 stages on sandbox.", THIRD, true);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            List.of("Stage 3: r-3 · 7 cells", "Stage 2: r-2 · 10 cells", "Stage 1: r-1 · 10 cells"),
            stageRows(panel));
      });
      changeScope(panel, false);
      assertRollbackReview(panel, "Roll back 7 cells on sandbox.", THIRD, false);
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
            var submit = panel.button("mutationSubmit");
            assertFalse(submit.isEnabled());
            submit.doClick(0);
          });
      assertRollbackRefusal(
          panel,
          RECEIPT_GAP,
          () -> {
            stagedRollback(panel).doClick(0);
            assertTrue(stagedRollback(panel).isSelected());
            panel.button("mutationReview").doClick(0);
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
        assertEquals(
            "Roll back completed stages on sandbox. The total is unknown.", panel.headingText());
        acknowledge(panel).doClick(0);
        assertEquals(
            "Studio can't name every stage this would roll back. Roll back one receipt instead.",
            panel.button("mutationSubmit").getToolTipText());
        assertFalse(panel.button("mutationSubmit").isEnabled());
        panel.button("mutationSubmit").doClick(0);
      });
      assertTrue(fixture.arguments().isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private CommandDefaults rollbackChoices(SiteState state) throws Exception {
    return CommandDefaults.load(fixture.site, null, null, state, Set.of(CommandForm.ROLLBACK));
  }

  private void assertRollbackPickerRefusal(MutationPanel panel, SiteState state, String reason)
      throws Exception {
    var choices = rollbackChoices(state);
    SwingUtilities.invokeAndWait(() -> {
      panel.refreshDefaults(choices);
      assertEquals(THIRD, picker(panel, "mutationArtifactPicker").getSelectedItem());
      assertTrue(stagedRollback(panel).isSelected());
      assertFalse(panel.button("mutationReview").isEnabled());
      assertEquals(reason, panel.button("mutationReview").getToolTipText());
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
      var submit = panel.button("mutationSubmit");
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
        assertReceiptEntryRefusal(view, "The receipt file is missing.", false);
        Files.createDirectory(record);
        assertEquals(
            ReceiptInspection.Status.UNREADABLE,
            ReceiptInspection.inspect(fixture.site, THIRD).status());
        assertReceiptEntryRefusal(view, "Studio couldn’t read this receipt.", false);
        assertRollbackRefusal(
            panel,
            "Studio couldn’t use the selected receipt. Receipt is not a regular file.",
            () -> panel.button("mutationReview").doClick(0));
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
      assertFalse(rollback.isEnabled());
      assertEquals(
          reason,
          text(view.planPane(), readable ? "receiptActionReason" : "receiptNote").getText());
      assertEquals(readable, button(view.planPane(), "receiptCheck").isEnabled());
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
  void reversingOnlyTheLastStageLeavesTwenty() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    fixture.prepareReversal(plan, false);
    reverseLastStage();
    var remaining = rollbackPanel(SECOND, new MutationRuns(), true, null);
    try {
      assertEquals(2, onEdt(() -> picker(remaining, "mutationArtifactPicker").getItemCount()));
      review(remaining);
      assertRollbackReview(
          remaining, "Roll back 20 cells across 2 stages on sandbox.", SECOND, true);
      assertEquals(
          List.of("Stage 2: r-2 · 10 cells", "Stage 1: r-1 · 10 cells"),
          onEdt(() -> stageRows(remaining)));
    } finally {
      SwingUtilities.invokeAndWait(remaining::close);
    }
  }

  private void reverseLastStage() throws Exception {
    fixture.reply(
        """
        {"event":"started","command":"rollback","server":"sandbox","receipt_id":"r-000000000003"}
        {"event":"finished","receipt_id":"r-000000000004","rolls_back":"r-000000000003","path":"receipts/r-000000000004","cells":7}
        """);
    var runs = new MutationRuns();
    var panel = rollbackPanel(THIRD, runs, false, null);
    try {
      review(panel);
      assertRollbackReview(panel, "Roll back 7 cells on sandbox.", THIRD, false);
      assertTrue(fixture.arguments().isEmpty());
      var summary = onEdt(() -> text(panel, "mutationSummary"));
      awaitText(
          summary,
          value -> value.contains("Receipt: r-4"),
          () -> panel.button("mutationSubmit").doClick(0),
          "recorded rollback r-4");
      assertEquals(rollbackArguments(THIRD, false), fixture.arguments());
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
      var attempted = new ArrayList<>(rollbackArguments(THIRD, true));
      attempted.addAll(fetchArguments("snapshot"));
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

  @Test
  void defaultRollbackComparesTheSavedSamplesAfterBothReviewedReads() throws Exception {
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    fixture.prepareReversal(plan, true);
    var read = fixture.allowRefresh();
    fixture.comparisonReply(
        Map.of(
            "outcome", "compared",
            "dimension", DIMENSION,
            "tick", 40,
            "compared", 27,
            "different", 0,
            "left", 0,
            "examples", List.of()));
    var runs = new MutationRuns();
    var site = DemoSite.openLocal(fixture.site);
    var view = workspace(runs, site);
    try {
      connectComparison(site);
      awaitLoaded(view);
      reverseAllStages(view, runs);
      awaitState(
          () -> view.statusBar().message().contains("27 rollback positions match"),
          "the result for the saved block samples");
      var expected = new ArrayList<>(rollbackArguments(THIRD, true));
      expected.addAll(fetchArguments("snapshot"));
      expected.addAll(fetchArguments("registry"));
      assertEquals(expected, fixture.arguments());
      assertComparisonQuery(plan.id(), read.manifestDigest());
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
    fixture.reply(
        """
        {"event":"started","command":"rollback","receipt_id":"r-000000000003","server":"sandbox"}
        {"event":"stage_finished","stage":2,"receipt_id":"r-000000000004","rolls_back":"r-000000000003","path":"receipts/r-000000000004","cells":7}
        {"event":"stage_finished","stage":1,"receipt_id":"r-000000000005","rolls_back":"r-000000000002","path":"receipts/r-000000000005","cells":10}
        {"event":"stage_finished","stage":0,"receipt_id":"r-000000000006","rolls_back":"r-000000000001","path":"receipts/r-000000000006","cells":10}
        {"event":"finished","rolls_back":"r-000000000003","cells":27}
        """);
    var panel = rollbackPanel(THIRD, runs, true, new SiteState.Region(DIMENSION, 0, 0, 1, 1));
    var settled = new CompletableFuture<MutationRuns.Run>();
    var unsubscribe = runs.onCompletion(fixture.site, settled::complete);
    try {
      SwingUtilities.invokeAndWait(() -> panel.onCompleted(view::operationCompleted));
      review(panel);
      assertRollbackReview(panel, "Roll back 27 cells across 3 stages on sandbox.", THIRD, true);
      var summary = onEdt(() -> text(panel, "mutationSummary"));
      awaitText(
          summary,
          value -> value.contains("You chose to read the world after the command finished."),
          () -> {
            var note = text(panel, "mutationFollowNote").getText();
            assertTrue(note.contains("saved block samples"));
            assertTrue(note.contains("uses local files"));
            assertTrue(
                named(panel, JCheckBox.class, it -> "mutationFollowUp".equals(it.getName()))
                    .isSelected());
            panel.button("mutationSubmit").doClick(0);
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
      view.confirmFollowReadsForTest(command -> {
        reviewed.set(command);
        return false;
      });
      assertEquals("Check completed operation", view.statusBar().actionLabel("operation.verify"));
      view.statusBar().runAction("operation.verify");
    });
    assertTrue(reviewed.get().contains("They change nothing in the world."));
    assertTrue(reviewed.get().contains("fetch snapshot"));
    assertTrue(reviewed.get().contains("fetch registry"));
    assertEquals(before, fixture.arguments());
    SwingUtilities.invokeAndWait(() -> {
      view.confirmFollowReadsForTest(command -> command.equals(reviewed.get()));
      view.statusBar().runAction("operation.verify");
    });
    awaitState(
        () ->
            view.statusBar()
                .message()
                .contains("engine version doesn’t support rollback comparison"),
        "the older engine's comparison refusal");
    var expected = new ArrayList<>(before);
    expected.addAll(fetchArguments("snapshot"));
    expected.addAll(fetchArguments("registry"));
    assertEquals(expected, fixture.arguments());
    return refreshed;
  }

  private List<String> fetchArguments(String kind) {
    var args =
        new ArrayList<>(
            List.of(
                "--json",
                "fetch",
                kind,
                "--servers",
                fixture.config.toString(),
                "--server",
                SERVER));
    if (kind.equals("snapshot"))
      args.addAll(List.of("--dimension", DIMENSION, "--region", "0,0,1,1"));
    return args;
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
      checkSnapshot(panel, applied, "The world snapshot matches this receipt.");
      fixture.reply(
          notChecked(original, "early_snapshot", "Snapshot was fetched before Apply finished."));
      checkSnapshot(panel, original, "This receipt could not be checked.");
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
    assertCheckUnavailable(view, REVERSAL, ReceiptEligibility.CHECK_ROLLBACK);
    SwingUtilities.invokeAndWait(() -> view.run("server.rollback"));
    awaitState(
        () -> "A roll back cannot itself be rolled back.".equals(view.statusBar().message()),
        "Roll back to refuse the rollback receipt");
    SwingUtilities.invokeAndWait(() -> view.openReceipt(THIRD));
    assertCheckUnavailable(view, THIRD, ReceiptEligibility.CHECK_ROLLED_BACK);
    assertTrue(opened.isEmpty());

    var choices = CommandDefaults.load(fixture.site, null, null, null, Set.of(CommandForm.CHECK));
    var panel = checkPanel(choices);
    try {
      SwingUtilities.invokeAndWait(() -> {
        LocalCommandPanel.withOwner(panel, view.commandRuns());
        picker(panel, "checkEvidenceSnapshotPicker").setSelectedItem(applied);
        assertPickerRefusal(panel, REVERSAL, ReceiptEligibility.CHECK_ROLLBACK);
        assertPickerRefusal(panel, THIRD, ReceiptEligibility.CHECK_ROLLED_BACK);
      });
      assertTrue(view.commandRuns().history(fixture.site, "checkEvidence").isEmpty());
      assertTrue(fixtureArgumentsEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void openReceiptDuringCatalogPublication(WorkspaceView view, String receipt)
      throws Exception {
    var catalogs = new LinkedBlockingQueue<Runnable>();
    var details = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      view.catalogDeliveryForTest(catalogs::add);
      view.detailDeliveryForTest(details::add);
      view.refreshArtifacts();
    });
    var catalog = completedRead(catalogs);
    SwingUtilities.invokeAndWait(() -> view.openReceipt(receipt));
    var explicitRead = completedRead(details);
    SwingUtilities.invokeAndWait(() -> {
      var menuRefusal = new AtomicReference<String>();
      var unsubscribe =
          view.onAvailabilityChanged(() -> menuRefusal.set(view.unavailableReason("server.check")));
      catalog.run();
      assertVisibleReceipt(view, receipt);
      view.catalogDeliveryForTest(Runnable::run);
      view.detailDeliveryForTest(Runnable::run);
      explicitRead.run();
      // A later delivery cannot account for the refusal from the completed explicit read.
      assertEquals(
          ReceiptEligibility.CHECK_ROLLBACK,
          button(view.planPane(), "receiptCheck").getToolTipText());
      assertEquals(ReceiptEligibility.CHECK_ROLLBACK, menuRefusal.get());
      unsubscribe.run();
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
    assertTrue(view.planPane().isReceiptShowing());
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
      assertFalse(check.isEnabled());
      assertEquals(reason, view.unavailableReason("server.check"));
      check.doClick(0);
      view.run("server.check");
      assertEquals(reason, view.statusBar().message());
    });
  }

  private static void assertPickerRefusal(CheckEvidencePanel panel, String receipt, String reason) {
    var picker = picker(panel, "checkEvidenceReceiptPicker");
    picker.setSelectedItem(receipt);
    assertEquals(receipt, picker.getSelectedItem());
    var run = button(panel, "checkEvidenceRun");
    assertFalse(run.isEnabled());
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

  private CheckEvidencePanel checkPanel(CommandDefaults choices) throws Exception {
    return onEdt(() -> {
      var check = new CheckEvidencePanel(fixture.site, () -> {});
      LocalCommandPanel.withEngine(check, fixture.engines);
      return LocalCommandPanel.withDefaults(check, choices);
    });
  }

  private void checkSnapshot(CheckEvidencePanel panel, String digest, String expected)
      throws Exception {
    var arguments = List.of("--json", "check", THIRD, "--snapshot", digest);
    var result = onEdt(() -> text(panel, "checkEvidenceSummary"));
    awaitText(
        result,
        value -> value.startsWith(expected),
        () -> {
          var picker = picker(panel, "checkEvidenceSnapshotPicker");
          picker.setSelectedItem(digest);
          assertEquals(digest, picker.getSelectedItem());
          assertPreview(panel, "checkEvidencePreview", arguments);
          button(panel, "checkEvidenceRun").doClick(0);
          assertFalse(button(panel, "checkEvidenceRun").isEnabled());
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
      return new WorkspaceView(
          site,
          path -> {},
          theme -> {},
          null,
          null,
          mutations,
          new LocalCommandRuns(mutations.ownership()),
          new SessionOperations(),
          LanguageStartup::forWorkspace,
          fixture.engines);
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
    return new MutationPanel(
        fixture.site, null, runs, mode, fixture.engines, MutationReview::capture);
  }

  private static void review(MutationPanel panel) throws Exception {
    var ack = onEdt(() -> acknowledge(panel));
    var review = onEdt(() -> panel.button("mutationReview"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.isEnabled(), review.getToolTipText());
      review.doClick(0);
    });
    awaitState(() -> ack.isEnabled() || review.isEnabled(), "review preparation");
    if (!onEdt(ack::isEnabled))
      throw new AssertionError(onEdt(() -> text(panel, "mutationSummary").getText()));
  }

  private static void changeScope(MutationPanel panel, boolean all) throws Exception {
    changeScopeInput(panel, all);
    review(panel);
  }

  private static void changeScopeInput(MutationPanel panel, boolean all) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      panel.button("mutationEdit").doClick(0);
      var scope = stagedRollback(panel);
      assertTrue(scope.isEnabled());
      scope.doClick(0);
      assertEquals(all, scope.isSelected());
    });
  }

  private void assertRollbackReview(
      MutationPanel panel, String heading, String receipt, boolean all) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(heading, panel.headingText());
      assertPreview(panel, "mutationPreview", rollbackArguments(receipt, all));
      var submit = panel.button("mutationSubmit");
      assertFalse(acknowledge(panel).isSelected());
      assertFalse(submit.isEnabled());
      acknowledge(panel).doClick(0);
      assertTrue(submit.isEnabled(), submit.getToolTipText());
    });
  }

  private List<String> rollbackArguments(String receipt, boolean all) {
    var args = new ArrayList<>(List.of("--json", "rollback"));
    if (all) args.add("--stage");
    args.addAll(List.of(receipt, "--servers", fixture.config.toString(), "--server", SERVER));
    return List.copyOf(args);
  }

  private void assertPreview(Container panel, String name, List<String> arguments) {
    var invocation =
        new Invocation(
            fixture.engines.current().orElseThrow().executable(), fixture.site, arguments);
    assertEquals(CommandConfirmation.commands(List.of(invocation)), text(panel, name).getText());
  }

  private boolean fixtureArgumentsEmpty() {
    return !Files.exists(fixture.root.resolve("arguments"));
  }

  private static List<String> stageRows(Container panel) {
    return components(panel).stream()
        .filter(JLabel.class::isInstance)
        .map(JLabel.class::cast)
        .filter(label -> label.getText().matches("Stage [1-9][0-9]*"))
        .map(label -> label.getText() + ": " + ((JTextComponent) label.getLabelFor()).getText())
        .toList();
  }

  private static JButton button(Container root, String name) {
    return named(root, JButton.class, c -> name.equals(c.getName()));
  }

  private static JComboBox<?> picker(Container root, String name) {
    return named(root, JComboBox.class, c -> name.equals(c.getName()));
  }

  private static JCheckBox acknowledge(Container root) {
    return named(root, JCheckBox.class, c -> "mutationAcknowledgement".equals(c.getName()));
  }

  private static JCheckBox stagedRollback(Container root) {
    return named(root, JCheckBox.class, c -> ALL_STAGES.equals(c.getText()));
  }

  private static JTextComponent text(Container root, String name) {
    return named(root, JTextComponent.class, c -> name.equals(c.getName()));
  }

  private static <T extends Component> T named(Container root, Class<T> type, Predicate<T> match) {
    return components(root).stream()
        .filter(type::isInstance)
        .map(type::cast)
        .filter(match)
        .findFirst()
        .orElseThrow();
  }

  private static List<Component> components(Container root) {
    var pending = new ArrayDeque<Component>();
    var found = new ArrayList<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      found.add(next);
      if (next instanceof Container container) pending.addAll(List.of(container.getComponents()));
    }
    return found;
  }
}
