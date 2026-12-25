package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.BoxPlan;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.RecordFixtures;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.PlanLayer;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.plan.PlanComparisonBrowser;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArtifactDispatchTest {
  private static final String BOX = "p-49bcd844612d72ac";
  private static final String STAGED = "p-e97e74ba688be2ce";
  private static final String APPLY = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";
  private static final String REPLACEMENT_SNAPSHOT = "sha256:" + "f".repeat(64);
  private static final String DIFFERENT_SNAPSHOT =
      "This plan was made from a different world snapshot than the site uses now.";
  @TempDir Path directory;
  private final StandIns standIns = new StandIns();

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void compareFromTheShownPlanPromptsForTheMissingSource(boolean chooseNewest) throws Exception {
    var site = createSite();
    var older = savePlans(site);
    var selected = chooseNewest ? BOX : older;
    var other = chooseNewest ? older : BOX;
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(selected));
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), selected),
          "the chosen plan in the Plan pane");
      var comparison =
          onEdt(() -> {
            view.run("plan.compare");
            return view.activeComparison();
          });
      assertNotNull(comparison);
      var left = onEdt(() -> named(comparison, "planComparisonA", JComboBox.class));
      var right = onEdt(() -> named(comparison, "planComparisonB", JComboBox.class));
      awaitState(left::isEnabled, "the comparison pickers");
      SwingUtilities.invokeAndWait(() -> {
        assertNull(left.getSelectedItem());
        assertEquals(selected, right.getSelectedItem());
        assertTrue(right.getToolTipText().contains("File modified"));
        assertEquals("Choose plan A…", comparison.defaultButton().getText());
        assertEquals(
            "Choose Plan A to compare with the selected destination.",
            named(comparison, "planComparisonDetails", JTextArea.class).getText());
        left.setSelectedItem(other);
      });
      awaitState(
          () ->
              named(comparison, "planComparisonDetails", JTextArea.class)
                  .getText()
                  .contains("Cells by kind"),
          "the comparison of both selected plans");
      assertEquals(selected, onEdt(view::selectedPlanId));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void compareRefusesApplyAndRenderForAnUnopenedEmptyDestination() throws Exception {
    var site = createSite();
    var empty = savePlans(site);
    storePlanningInputs(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), BOX), "the newest plan in the Plan pane");
      var comparison =
          onEdt(() -> {
            assertFalse(PlanTestHooks.readWhole(view.planPane(), empty));
            view.run("plan.compare");
            return view.activeComparison();
          });
      selectComparison(comparison, BOX, empty);
      SwingUtilities.invokeAndWait(() -> {
        assertNotEquals(empty, view.selectedPlanId());
        assertFalse(PlanTestHooks.readWhole(view.planPane(), empty));
        assertAll(
            () ->
                assertEquals(
                    CommandTestHooks.NO_CELLS, view.unavailableReason(PlanTestHooks.COMPARE_APPLY)),
            () ->
                assertEquals(
                    "This plan has no cells to render.",
                    view.unavailableReason(PlanTestHooks.COMPARE_RENDER)));
        view.run(PlanTestHooks.COMPARE_APPLY);
        assertEquals(CommandTestHooks.NO_CELLS, view.statusBar().message());
        view.run(PlanTestHooks.COMPARE_RENDER);
        assertEquals("This plan has no cells to render.", view.statusBar().message());
      });
      var reviews = new ArrayList<String>();
      SwingUtilities.invokeAndWait(() -> selectWhileKeepingToolbarTarget(view, empty, reviews));
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), empty), "the empty plan in the Plan pane");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            CommandTestHooks.NO_CELLS,
            named(view.planPane(), "applyPlan", JButton.class).getToolTipText());
        assertEquals(
            "This plan has no cells to render.",
            named(view.planPane(), "renderPlan", JButton.class).getToolTipText());
        view.run(CommandFlow.APPLY);
        assertEquals(CommandTestHooks.NO_CELLS, view.statusBar().message());
        assertEquals(
            CommandTestHooks.NO_CELLS, view.unavailableReason(PlanTestHooks.COMPARE_APPLY));
        assertNull(view.toolbarWaitReason(CommandFlow.APPLY));
        assertEquals(List.of(BOX), reviews);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void storePlanningInputs(Path site) throws Exception {
    var digest = "a".repeat(64);
    for (var name : List.of("snapshots", "registry")) {
      var store = Files.createDirectories(site.resolve(".ae").resolve(name));
      Files.writeString(store.resolve(digest + ".json"), "{}");
    }
  }

  private static void selectWhileKeepingToolbarTarget(
      WorkspaceView view, String empty, List<String> reviews) {
    view.configureMutationReview((site, preferences, runs, mode, target) -> {
      reviews.add(target);
      return () -> {};
    });
    view.selectStoredPlan(empty);
    // A new request changes the menu target before its inspection reaches the pane.
    assertEquals(empty, view.selectedPlanId());
    assertEquals(BOX, view.planPane().selectedPlanId());
    assertTrue(view.toolbarCommands().contains(CommandFlow.APPLY));
    assertNull(view.toolbarWaitReason(CommandFlow.APPLY));
    view.runToolbarCommand(CommandFlow.APPLY);
    assertEquals(List.of(BOX), reviews);
  }

  @Test
  void compareDispatchKeepsTheDestinationAndRefusesASameIdReplacement() throws Exception {
    var site = createSite();
    savePlans(site);
    var staged = site.resolve(".ae/plans").resolve(STAGED);
    copyTree(planFixture("staged", STAGED), staged);
    var manifest = staged.resolve("manifest.json");
    Files.setLastModifiedTime(manifest, FileTime.fromMillis(2));
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), BOX), "the newest plan in the Plan pane");
      var opens = new LinkedBlockingQueue<CommandDefaults>();
      var comparison =
          onEdt(() -> {
            view.configureLocalCommand((form, choices) -> {
              assertEquals(CommandForm.RENDER, form);
              opens.add(choices);
            });
            view.run("plan.compare");
            return view.activeComparison();
          });
      selectComparison(comparison, BOX, STAGED);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(BOX, view.selectedPlanId());
        assertFalse(PlanTestHooks.readWhole(view.planPane(), STAGED));
        assertEquals(
            "255 added, 1 replaced",
            named(view.planPane(), "selectedPlanFigures", JComponent.class)
                .getAccessibleContext()
                .getAccessibleName());
        assertNull(view.unavailableReason(PlanTestHooks.COMPARE_APPLY));
        assertNull(view.unavailableReason(PlanTestHooks.COMPARE_RENDER));
        view.run(PlanTestHooks.COMPARE_RENDER);
      });
      var opened = opens.poll(5, TimeUnit.SECONDS);
      assertNotNull(opened);
      assertEquals(site, opened.site());
      assertEquals(STAGED, opened.plans().preferred());

      replaceSnapshot(manifest);
      SwingUtilities.invokeAndWait(() -> view.run(PlanTestHooks.COMPARE_RENDER));
      awaitState(
          () -> view.statusBar().message().startsWith("This plan changed."),
          "a recompiled destination refusal");
      assertTrue(opens.isEmpty());

      Files.writeString(staged.resolve("stages.json"), "{\"max_cells\":0,\"stages\":[]}");
      SwingUtilities.invokeAndWait(() -> view.run(PlanTestHooks.COMPARE_RENDER));
      awaitState(
          () -> "The saved plan is not valid.".equals(view.statusBar().message()),
          "an invalid stage companion refusal");
      assertTrue(opens.isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void sliceKeepsItsInspectedInputsUntilTheSameIdReplacementArrives() throws Exception {
    var site = createSite();
    savePlans(site);
    var original = PlanInspection.inspect(site, BOX);
    var snapshot = original.manifest().provenance().snapshot();
    var view = workspace(stoppedWithSnapshot(site, REPLACEMENT_SNAPSHOT), null);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the default plan");
      SwingUtilities.invokeAndWait(() -> {
        view.run("scene.mode-plan");
        view.run("plan.show-in-preview");
      });
      awaitState(
          () ->
              "The plan is already in the preview."
                  .equals(view.unavailableReason("plan.show-in-preview")),
          "the plan cells in Top");

      var catalogs = new LinkedBlockingQueue<Runnable>();
      var details = new LinkedBlockingQueue<Runnable>();
      var selected =
          onEdt(() -> {
            view.stopWatchingSiteForTest();
            standIns.catalog.set(catalogs::add);
            standIns.detail.set(details::add);
            view.previewSlice().getActionMap().get("RIGHT").actionPerformed(null);
            var cell = view.previewSlice().selectedPlanCell();
            assertNotNull(cell);
            assertTrue(original.cells().cells().contains(cell));
            var notice = sliceDetails(view);
            assertTrue(notice.contains("World snapshot: " + snapshot), notice);
            assertTrue(notice.contains(DIFFERENT_SNAPSHOT), notice);
            return cell;
          });

      // The plan ID covers the cell files but excludes the recorded snapshot.
      replaceSnapshot(site.resolve(".ae/plans").resolve(BOX).resolve("manifest.json"));
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      var catalog = completedRead(catalogs);
      SwingUtilities.invokeAndWait(catalog);
      var replacement = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(BOX, view.selectedPlanId());
        assertNotEquals(original.version(), view.planFreshness().planVersion(BOX));
        assertEquals(selected, view.previewSlice().selectedPlanCell());
        var notice = sliceDetails(view);
        assertTrue(notice.contains("World snapshot: " + snapshot), notice);
        assertTrue(notice.contains(DIFFERENT_SNAPSHOT), notice);
        assertTrue(notice.contains(PlanDesignMatch.UNKNOWN.note()), notice);

        replacement.run();
        assertNull(view.previewSlice().selectedPlanCell());
        view.previewSlice().getActionMap().get("RIGHT").actionPerformed(null);
        assertEquals(selected, view.previewSlice().selectedPlanCell());
        notice = sliceDetails(view);
        assertTrue(notice.contains("World snapshot: " + REPLACEMENT_SNAPSHOT), notice);
        assertFalse(notice.contains(DIFFERENT_SNAPSHOT), notice);
        assertFalse(notice.contains(PlanDesignMatch.UNKNOWN.note()), notice);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String sliceDetails(WorkspaceView view) {
    return named(view.view3dPane(), "previewSourceState", JLabel.class)
        .getAccessibleContext()
        .getAccessibleDescription();
  }

  private static DemoSite stoppedWithSnapshot(Path site, String snapshot) {
    var context = new LanguageContext(1, new LanguageContext.Input(snapshot, "client"), null);
    var unavailable = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.STOPPED;
                      case "chosenContext" -> Optional.of(context);
                      default -> method.invoke(unavailable, args);
                    });
    return DemoSiteFixture.localWithFakeLanguage(site, language, List.of(Path.of("site.ae")));
  }

  @Test
  void checkRefusesAReadableRollbackBesideAMalformedReceipt() throws Exception {
    var site = createSite();
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/rolled-back/receipts"),
        site.resolve("receipts"));
    var bad = Files.createDirectory(site.resolve("receipts/r-000000000003"));
    Files.writeString(bad.resolve("receipt.json"), "invalid");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(site).status());
    assertEquals("rollback", ReceiptInspection.inspect(site, ROLLBACK).receipt().kind());
    var view = workspace(site);
    try {
      awaitLoaded(view);
      var opened = new CompletableFuture<String>();
      SwingUtilities.invokeAndWait(() -> {
        view.configureLocalCommand((form, choices) -> {
          opened.complete(form + " " + choices.receipts().all().preferred());
        });
        view.openReceipt(ROLLBACK);
      });
      var check = onEdt(() -> named(view.planPane(), "receiptCheck", JButton.class));
      awaitState(
          () -> CommandTestHooks.CHECK_ROLLBACK.equals(check.getToolTipText()),
          "the receipt summary's Check refusal");
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert(check);
        assertEquals(check.getToolTipText(), view.unavailableReason("server.check"));
        view.run("server.check");
      });
      awaitState(
          () ->
              opened.isDone() || CommandTestHooks.CHECK_ROLLBACK.equals(view.statusBar().message()),
          "the workspace's Check decision");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(opened.isDone(), () -> "Opened " + opened.getNow(""));
        assertEquals(check.getToolTipText(), view.statusBar().message());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aCatalogReadForThePreviousServerCannotPublishItsApplyReceipt() throws Exception {
    var site = createSite();
    savePlans(site);
    var preferences = new StudioPreferences(directory.resolve("settings/preferences.properties"));
    var view = workspace(site, preferences);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the default plan");
      var catalogs = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.catalog.set(catalogs::add);
        view.siteMemory().update(state -> state.withServer("sandbox"));
      });
      copyTree(
          Path.of("src/test/resources/contracts/receipt-store/applied/receipts"),
          site.resolve("receipts"));
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      var sandbox = completedRead(catalogs);
      SwingUtilities.invokeAndWait(() -> {
        view.siteMemory().update(state -> state.withServer("other"));
        sandbox.run();
        assertFalse(view.planFreshness().facts().applied());
      });
      var other = completedRead(catalogs);
      SwingUtilities.invokeAndWait(() -> {
        other.run();
        var catalog = view.planFreshness().catalog();
        assertEquals("other", catalog.server());
        assertEquals(APPLY, catalog.receipts().getFirst().id());
        assertFalse(view.planFreshness().facts().applied());
        assertEquals(BOX, view.selectedPlanId());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aLateDefaultPlanAndReceiptRefreshCannotTakeOverTheSelectedDetail() throws Exception {
    var site = createSite();
    var empty = savePlans(site);
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/rolled-back/receipts"),
        site.resolve("receipts"));
    var applied = site.resolve("receipts").resolve(APPLY).resolve("receipt.json");
    Files.setLastModifiedTime(applied, FileTime.fromMillis(1));
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first default plan");
      var details = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
      });
      var plans = site.resolve(".ae/plans");
      var manifest = plans.resolve(empty).resolve("manifest.json");
      var box = plans.resolve(BOX).resolve("manifest.json");
      Files.setLastModifiedTime(
          manifest, FileTime.from(Files.getLastModifiedTime(box).toInstant().plusSeconds(1)));
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      switchToReceiptWithPlanReadsQueued(view, details, empty);
      var receipt = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        receipt.run();
        assertEquals(CommandTestHooks.CHECK_ROLLBACK, view.unavailableReason("server.check"));
        named(view.planPane(), "receiptDetailsDisclosure", JToggleButton.class).doClick(0);
        view.refreshArtifacts();
      });
      var refresh = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        refresh.run();
        assertTrue(
            named(view.planPane(), "receiptDetailsDisclosure", JToggleButton.class).isSelected());
        view.refreshArtifacts();
      });
      var oldReceipt = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        view.run("go.newest-plan");
        assertNull(view.selectedReceiptId());
        assertNull(view.unavailableReason("server.check"));
        assertNull(view.commandTarget(CommandForm.CHECK, ROLLBACK).version());
      });
      var inspectedPlan = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        inspectedPlan.run();
        oldReceipt.run();
        assertFalse(PlanTestHooks.isReceiptShowing(view.planPane()));
        assertEquals(empty, view.planPane().selectedPlanId());
        assertEquals(empty, view.previewData().displayedPlan().id());
        view.run("go.newest-receipt");
        view.clearInspectedPlan();
      });
      var reopened = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        reopened.run();
        assertTrue(PlanTestHooks.isReceiptShowing(view.planPane()));
        assertEquals(ROLLBACK, named(view.planPane(), "receiptId", JLabel.class).getToolTipText());
        assertEquals(CommandTestHooks.CHECK_ROLLBACK, view.unavailableReason("server.check"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void switchToReceiptWithPlanReadsQueued(
      WorkspaceView view, LinkedBlockingQueue<Runnable> details, String selected) throws Exception {
    var defaultPlan = completedRead(details);
    var previewMode = onEdt(() -> view.view3dPane().mode());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(selected, view.selectedPlanId());
      assertEquals(BOX, view.planPane().selectedPlanId());
      view.run("plan.show-in-preview");
    });
    var queuedPreview = completedRead(details);
    SwingUtilities.invokeAndWait(() -> {
      view.run("go.newest-receipt");
      defaultPlan.run();
      queuedPreview.run();
      assertEquals(ROLLBACK, view.selectedReceiptId());
      assertTrue(PlanTestHooks.isReceiptShowing(view.planPane()));
      assertEquals(previewMode, view.view3dPane().mode());
    });
  }

  @Test
  void closingThePlanPaneStopsAReadThatOpeningItAgainStarts() throws Exception {
    var site = createSite();
    savePlans(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(BOX));
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first plan");
      var details = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        view.selectStoredPlan(STAGED);
      });
      var stale = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        view.paneClosed("view3d");
        view.paneClosed("plan");
        stale.run();
        assertEquals(STAGED, view.selectedPlanId(), "the choice is kept");
        assertEquals(BOX, view.planPane().selectedPlanId(), "the plan on show stays");
        assertFalse(PlanTestHooks.readWhole(view.planPane(), STAGED));
        view.paneOpened("view3d");
      });
      assertTrue(details.isEmpty(), "only the Plan pane starts the read again");
      SwingUtilities.invokeAndWait(() -> view.paneOpened("plan"));
      var again = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        again.run();
        assertEquals(STAGED, view.planPane().selectedPlanId());
        view.paneClosed("plan");
        view.paneOpened("plan");
      });
      assertTrue(details.isEmpty(), "nothing was stopped");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aReadStoppedForAClosedPlanPaneWaitsForItThroughLaterCatalogs() throws Exception {
    var door = "p-0c2e89b7f47c0231";
    var site = createSite();
    savePlans(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the plan Studio chose");
      var details = new LinkedBlockingQueue<Runnable>();
      var catalogs = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        standIns.catalog.set(catalogs::add);
      });
      // A newer plan, which Studio chooses itself.
      copyTree(planFixture("staged", STAGED), site.resolve(".ae/plans").resolve(STAGED));
      publish(view, catalogs);
      var stale = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        view.paneClosed("plan");
        stale.run();
      });

      publish(view, catalogs);
      assertNull(details.poll(1, TimeUnit.SECONDS), "the read waits for the pane");
      var newest = site.resolve(".ae/plans").resolve(door);
      copyTree(planFixture("door-in-air", door), newest);
      Files.setLastModifiedTime(
          newest.resolve("manifest.json"),
          FileTime.fromMillis(System.currentTimeMillis() + 60_000));
      publish(view, catalogs);
      assertEquals(door, onEdt(view::selectedPlanId));
      assertNull(details.poll(1, TimeUnit.SECONDS), "so does a newer choice");

      SwingUtilities.invokeAndWait(() -> view.paneOpened("plan"));
      SwingUtilities.invokeAndWait(completedRead(details));
      assertEquals(door, onEdt(() -> view.planPane().selectedPlanId()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void publish(WorkspaceView view, LinkedBlockingQueue<Runnable> catalogs)
      throws Exception {
    SwingUtilities.invokeAndWait(view::refreshArtifacts);
    SwingUtilities.invokeAndWait(completedRead(catalogs));
  }

  @Test
  void anElementWhoseCellsAreNotDrawnHasNoWayToThemInThreeD() throws Exception {
    var site = createSite();
    savePlans(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(BOX));
      awaitState(() -> view.sceneLayers().plan().state() != null, "the cells in 3D");
      var row = onEdt(() -> named(view.planPane(), "planElementChange", JButton.class));
      assertFalse(Buttons.isBlocked(row));
      // A reading that stopped before the element's cells.
      SwingUtilities.invokeAndWait(() ->
          view.sceneLayers()
              .plan()
              .load("p-cut", () -> new PlanLayer.Loaded(List.of(), true, true, null)));
      awaitState(() -> Buttons.isBlocked(row), "the row of an element that isn't drawn");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPlanWithTooManyCellsForTopAndSideOpensAndStillShowsInThreeD() throws Exception {
    var site = createSite();
    String id = BoxPlan.of(320, 1, 320).write(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(id));
      awaitState(
          () -> PlanTestHooks.readWhole(view.planPane(), id), "the large plan, counted whole");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "102,400 added",
            named(view.planPane(), "selectedPlanFigures", JComponent.class)
                .getAccessibleContext()
                .getAccessibleName());
        assertTrue(
            named(view.planPane(), "selectedPlanDetails", JComponent.class).isVisible(),
            "the counts' note");
        view.run("plan.show-in-preview");
      });
      // The command reads the plan into the preview, which its summary alone does not.
      awaitState(
          () -> shows(view.view3dPane(), "· Too many cells"), "the large plan in the preview");
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().setMode(ViewMode.PLAN);
        assertTrue(
            shows(view.view3dPane(), "too many cells for Top and Side. Show it in 3D."),
            "Top says why it is empty");
        assertNull(view.unavailableReason("plan.show-in-preview"), "with no cells for Top");
        view.run("plan.show-in-preview");
        assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The 3D view draws only what a plan writes or clears, so it is offered only where that is
  /// something.
  @Test
  void aPlanTooLargeForTopThatChangesNothingDoesNotPointToThreeD() throws Exception {
    var site = createSite();
    String id = BoxPlan.of(320, 1, 320).inPlace().write(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(id));
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), id), "the plan, counted whole");
      SwingUtilities.invokeAndWait(() -> view.run("plan.show-in-preview"));
      awaitState(
          () -> shows(view.view3dPane(), "· Too many cells"), "the large plan in the preview");
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().setMode(ViewMode.PLAN);
        assertTrue(
            shows(view.view3dPane(), "too many cells for Top and Side, and changes no blocks."));
        assertFalse(shows(view.view3dPane(), "Show it in 3D."));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPlanTooLargeForTopThatOnlyClearsStillPointsToThreeD() throws Exception {
    var site = createSite();
    String id = BoxPlan.of(320, 1, 320).cleared().write(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.selectStoredPlan(id));
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), id), "the plan, counted whole");
      SwingUtilities.invokeAndWait(() -> view.run("plan.show-in-preview"));
      awaitState(
          () -> shows(view.view3dPane(), "· Too many cells"), "the large plan in the preview");
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().setMode(ViewMode.PLAN);
        assertTrue(shows(view.view3dPane(), "too many cells for Top and Side. Show it in 3D."));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static boolean shows(Component part, String text) {
    if (part instanceof JLabel label && label.getText() != null && label.getText().contains(text))
      return true;
    if (part instanceof Container container)
      for (var child : container.getComponents()) if (shows(child, text)) return true;
    return false;
  }

  private static Runnable completedRead(LinkedBlockingQueue<Runnable> deliveries)
      throws InterruptedException {
    var delivery = deliveries.poll(5, TimeUnit.SECONDS);
    assertNotNull(delivery, "a completed detail awaiting publication");
    return delivery;
  }

  @Test
  void aChangeTooLargeToOpenShowsTheCommandThatRollsItBack() throws Exception {
    var site = createSite();
    savePlans(site);
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/applied/receipts"),
        site.resolve("receipts"));
    RecordFixtures.sparse(
        site.resolve("receipts").resolve(APPLY).resolve("request.json"), 2L << 30);
    var view =
        workspace(
            site, new StudioPreferences(directory.resolve("settings/preferences.properties")));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.openReceipt(APPLY));
      awaitState(
          () ->
              named(view.planPane(), "receiptCliPreview", JTextArea.class)
                  .getText()
                  .contains("rollback " + APPLY),
          "the command that rolls the change back");
      // The server is the one the record names, not one Studio remembers.
      var command = onEdt(() -> named(view.planPane(), "receiptCliPreview", JTextArea.class));
      String shown = onEdt(command::getText);
      assertTrue(shown.endsWith("--server sandbox"), shown);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anEarlierStageTooLargeToOpenIsRolledBackWithTheStagesAfterIt() throws Exception {
    var site = createSite();
    savePlans(site);
    copyTree(
        Path.of("src/test/resources/mutation-evidence/receipt/applied-staged/receipts"),
        site.resolve("receipts"));
    var first = "r-000000000001";
    RecordFixtures.sparse(
        site.resolve("receipts").resolve(first).resolve("request.json"), 2L << 30);
    var view =
        workspace(
            site, new StudioPreferences(directory.resolve("settings/preferences.properties")));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.openReceipt(first));
      awaitState(
          () ->
              named(view.planPane(), "receiptCliPreview", JTextArea.class)
                  .getText()
                  .contains("rollback --stage " + first),
          "the command that takes back every applied stage");
      var note = onEdt(() -> named(view.planPane(), "receiptNote", JTextArea.class));
      assertTrue(onEdt(note::getText).contains("Later stages of its plan are applied"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A later record that can't be read may be of a later stage, so neither command is certain.
  @Test
  void aStageWhoseLaterStagesAreUnknownGetsNoRollbackCommand() throws Exception {
    var site = createSite();
    savePlans(site);
    copyTree(
        Path.of("src/test/resources/mutation-evidence/receipt/applied-staged/receipts"),
        site.resolve("receipts"));
    var first = "r-000000000001";
    RecordFixtures.sparse(
        site.resolve("receipts").resolve(first).resolve("request.json"), 2L << 30);
    Files.writeString(site.resolve("receipts/r-000000000002/receipt.json"), "invalid");
    var view =
        workspace(
            site, new StudioPreferences(directory.resolve("settings/preferences.properties")));
    try {
      awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.openReceipt(first));
      awaitState(
          () ->
              named(view.planPane(), "receiptNote", JTextArea.class)
                  .getText()
                  .contains("too large"),
          "the record that is too large to open");
      SwingUtilities.invokeAndWait(() -> {
        var note = named(view.planPane(), "receiptNote", JTextArea.class).getText();
        assertFalse(note.contains("command line"), note);
        assertEquals("", named(view.planPane(), "receiptCliPreview", JTextArea.class).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aReadableApplyCanBeCheckedWhenItsStoreCannotSupportRollback() throws Exception {
    var site = createSite();
    savePlans(site);
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/applied/receipts"),
        site.resolve("receipts"));
    var malformed = Files.createDirectory(site.resolve("receipts/r-000000000002"));
    Files.writeString(malformed.resolve("receipt.json"), "invalid");
    var view = workspace(site);
    try {
      awaitLoaded(view);
      var check = new CompletableFuture<CommandDefaults>();
      SwingUtilities.invokeAndWait(() -> {
        view.configureLocalCommand((form, choices) -> {
          assertEquals(CommandForm.CHECK, form);
          check.complete(choices);
        });
        view.openReceipt(APPLY);
        view.run("server.check");
      });
      var choices = check.get(5, TimeUnit.SECONDS);
      assertEquals(APPLY, choices.receipts().all().preferred());
      assertFalse(choices.plans().ids().isEmpty());
      assertTrue(CommandTestHooks.planViews(choices).isEmpty());
      assertTrue(CommandTestHooks.planRenders(choices).isEmpty());
      SwingUtilities.invokeAndWait(() -> view.run("server.rollback"));
      awaitState(
          () ->
              "Roll back is unavailable. Malformed receipts folder."
                  .equals(view.statusBar().message()),
          "the receipt store's rollback refusal");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aNewerPlanChosenWhileAnOlderOneLoadsIsTheOneShown() throws Exception {
    var site = createSite();
    var empty = savePlans(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first default plan");
      var details = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        view.selectStoredPlan(BOX);
        view.selectStoredPlan(empty);
      });
      SwingUtilities.invokeAndWait(completedRead(details));
      SwingUtilities.invokeAndWait(drained(details));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(empty, view.selectedPlanId());
        assertEquals(empty, view.planPane().selectedPlanId());
        assertEquals(empty, view.previewData().displayedPlan().id());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aPlanReadThatACatalogReplacedIsReadAgainBeforeItShows() throws Exception {
    var site = createSite();
    var empty = savePlans(site);
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first default plan");
      var details = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        view.selectStoredPlan(empty);
      });
      var replaced = completedRead(details);
      var before = onEdt(() -> view.planFreshness().planVersion(empty));
      replaceSnapshot(site.resolve(".ae/plans").resolve(empty).resolve("manifest.json"));
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      awaitState(
          () -> !before.equals(view.planFreshness().planVersion(empty)), "the replaced plan");
      var after = onEdt(() -> view.planFreshness().planVersion(empty));
      SwingUtilities.invokeAndWait(() -> {
        replaced.run();
        assertEquals(BOX, view.planPane().selectedPlanId());
      });
      var reread = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        reread.run();
        assertEquals(empty, view.planPane().selectedPlanId());
        assertEquals(after, view.commandTarget(CommandForm.APPLY, empty).version());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aReceiptRefreshedWhileItLoadsIsReadOnceMore() throws Exception {
    var site = createSite();
    savePlans(site);
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/rolled-back/receipts"),
        site.resolve("receipts"));
    var view = workspace(site);
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first default plan");
      var details = new LinkedBlockingQueue<Runnable>();
      var catalogs = new LinkedBlockingQueue<Runnable>();
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        standIns.catalog.set(catalogs::add);
        view.openReceipt(ROLLBACK);
        view.refreshArtifacts();
      });
      var first = completedRead(details);
      SwingUtilities.invokeAndWait(completedRead(catalogs));
      SwingUtilities.invokeAndWait(first);
      var again = completedRead(details);
      SwingUtilities.invokeAndWait(() -> {
        again.run();
        assertEquals(ROLLBACK, view.selectedReceiptId());
        assertTrue(PlanTestHooks.isReceiptShowing(view.planPane()));
      });
      SwingUtilities.invokeAndWait(drained(details));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void readsThatFinishAfterCloseChangeNothing() throws Exception {
    var site = createSite();
    var empty = savePlans(site);
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/rolled-back/receipts"),
        site.resolve("receipts"));
    var view = workspace(site);
    var details = new LinkedBlockingQueue<Runnable>();
    var catalogs = new LinkedBlockingQueue<Runnable>();
    try {
      awaitLoaded(view);
      awaitState(() -> PlanTestHooks.readWhole(view.planPane(), BOX), "the first default plan");
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        standIns.detail.set(details::add);
        standIns.catalog.set(catalogs::add);
        view.selectStoredPlan(empty);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    var plan = drained(details);
    SwingUtilities.invokeAndWait(() -> {
      plan.run();
      view.refreshArtifacts();
      view.openReceipt(ROLLBACK);
      view.selectStoredPlan(empty);
      assertEquals(BOX, view.planPane().selectedPlanId());
      assertNull(view.selectedReceiptId());
    });
    SwingUtilities.invokeAndWait(drained(details));
    SwingUtilities.invokeAndWait(drained(catalogs));
    assertEquals(BOX, onEdt(() -> view.planPane().selectedPlanId()));
  }

  /// Every read that is still waiting to publish, run in turn once the reads have had time to end.
  private static Runnable drained(LinkedBlockingQueue<Runnable> deliveries)
      throws InterruptedException {
    var late = new ArrayList<Runnable>();
    for (var next = deliveries.poll(300, TimeUnit.MILLISECONDS);
        next != null;
        next = deliveries.poll(300, TimeUnit.MILLISECONDS)) late.add(next);
    return () -> late.forEach(Runnable::run);
  }

  private Path createSite() throws Exception {
    var site = Files.createDirectory(directory.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return site.toRealPath();
  }

  private WorkspaceView workspace(Path root) throws Exception {
    return workspace(root, null);
  }

  private WorkspaceView workspace(Path root, StudioPreferences preferences) throws Exception {
    return workspace(DemoSite.openLocal(root), preferences);
  }

  private WorkspaceView workspace(DemoSite site, StudioPreferences preferences) throws Exception {
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      return WorkspaceView.of(site)
          .changeTheme(theme -> {})
          .preferences(preferences)
          .mutationRuns(runs)
          .engine(WorkspaceEngine.fixed(new Engine(directory.resolve("ae"))))
          .prompts(standIns.prompts())
          .deliveries(standIns.deliveries())
          .build();
    });
  }

  private static void selectComparison(PlanComparisonBrowser browser, String from, String to)
      throws Exception {
    assertNotNull(browser);
    var left = onEdt(() -> named(browser, "planComparisonA", JComboBox.class));
    var right = onEdt(() -> named(browser, "planComparisonB", JComboBox.class));
    var details = onEdt(() -> named(browser, "planComparisonDetails", JTextArea.class));
    awaitState(left::isEnabled, "the saved plans");
    SwingUtilities.invokeAndWait(() -> {
      left.setSelectedItem(from);
      right.setSelectedItem(to);
    });
    awaitState(() -> details.getText().contains("Cells by kind"), "the compared plan cells");
  }

  private static String savePlans(Path site) throws Exception {
    var fixture = planFixture("one-box", BOX);
    var plans = Files.createDirectories(site.resolve(".ae/plans"));
    var box = plans.resolve(BOX);
    copyTree(fixture, box);
    var manifest = new TreeMap<>(Json.object(Json.read(box.resolve("manifest.json"))));
    var info = manifest.remove("info");
    manifest.remove("plan_id");
    var order = "{\"units\":[]}";
    manifest.put("roles", Map.of());
    manifest.put(
        "files",
        new TreeMap<>(
            Map.of(
                "order.json",
                "sha256:" + sha256(order),
                "registry.json",
                Json.object(manifest.get("files")).get("registry.json"))));
    var empty = "p-" + sha256(Json.encode(manifest)).substring(0, 16);
    manifest.put("plan_id", empty);
    manifest.put("info", info);
    var path = Files.createDirectory(plans.resolve(empty));
    Files.copy(box.resolve("registry.json"), path.resolve("registry.json"));
    Files.writeString(path.resolve("order.json"), order);
    var saved = Files.writeString(path.resolve("manifest.json"), Json.encode(manifest));
    Files.setLastModifiedTime(saved, FileTime.fromMillis(1));
    var inspected = PlanInspection.inspect(site, empty);
    assertEquals(PlanInspection.Status.UNVERIFIED, inspected.status(), inspected.reason());
    assertTrue(inspected.cells().cells().isEmpty());
    return empty;
  }

  private static Path planFixture(String name, String id) {
    return Path.of("src/test/resources/contracts/plan-directory", name, ".ae/plans", id);
  }

  private static void replaceSnapshot(Path manifest) throws Exception {
    var changed = new TreeMap<>(Json.object(Json.read(manifest)));
    var info = Json.object(changed.get("info"));
    info.put("snapshot", REPLACEMENT_SNAPSHOT);
    Files.writeString(manifest, Json.encode(changed));
  }

  private static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void copyTree(Path source, Path target) throws Exception {
    try (var paths = Files.walk(source)) {
      for (var file : paths.toList()) {
        var destination = target.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
  }

  private static <T extends Component> T named(Container root, String name, Class<T> type) {
    var pending = new ArrayDeque<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      if (name.equals(next.getName())) return type.cast(next);
      if (next instanceof Container container) {
        for (var child : container.getComponents()) pending.addLast(child);
      }
    }
    throw new AssertionError("Missing component " + name);
  }
}
