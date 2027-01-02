package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceAvailabilityTest {
  @TempDir Path root;

  @Test
  void inspectedPlanDataAndMaterialsClearIndependentlyOfPreviewZoom() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      var id = "p-0000000000000001";
      var result =
          new PlanInspection.Result(
              PlanInspection.Status.UNVERIFIED,
              "Observed",
              new PlanInspection.Manifest(
                  id, false, 0, new PlanInspection.Provenance("m", "s", "e"), List.of()),
              new PlanCells.Result(PlanCells.Status.AVAILABLE, "Observed", List.of()));
      assertNull(view.unavailableReason("view.zoom-in"));
      assertNotNull(view.unavailableReason("view.material"));
      view.showInspectedPlan(id, result);
      assertNull(view.unavailableReason("view.material"));
      assertTrue(view.previewData().isPlanShowing());
      assertTrue(view.previewData().isPlanAvailable());
      view.run("scene.mode-plan");
      assertNull(view.unavailableReason("view.zoom-in"));
      view.run("scene.mode-3d");
      assertNull(view.unavailableReason("view.zoom-in"));
      view.run("scene.mode-plan");
      view.clearInspectedPlan();
      assertNotNull(view.unavailableReason("view.material"));
      assertFalse(view.previewData().isPlanShowing());
      assertFalse(view.previewData().isPlanAvailable());
      assertNull(view.unavailableReason("view.zoom-in"));
      view.dispose();
      view.showInspectedPlan(id, result);
      assertNotNull(view.unavailableReason("view.zoom-in"));
    });
  }

  @Test
  void paletteCanChangeAndResetSliceFiltersWithoutOpeningShow() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      try {
        view.run("scene.mode-3d");
        assertNull(view.unavailableReason("slice.toggle-below"));
        view.run("slice.toggle-below");
        var slice = view.previewSlice();
        assertEquals(SchematicView.Mode.PLAN, slice.mode());
        assertFalse(slice.layerBelow());
        view.run("slice.reset-filters");
        assertTrue(slice.layerBelow());
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void mutationActionsOpenFreshReviewWithoutSubmitting() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    var modes = new ArrayList<MutationReview.Mode>();
    var closes = new AtomicInteger();
    var owner = new MutationRuns();
    var prefs = new StudioPreferences(root.resolve("preferences.json"));
    var site = DemoSite.openLocal(root);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var engines = WorkspaceEngine.none();
      var view =
          WorkspaceView.of(site)
              .changeTheme(theme -> {})
              .preferences(prefs)
              .mutationRuns(owner)
              .engine(engines)
              .build();
      view.configureMutationReview((openedSite, openedPrefs, openedOwner, mode, plan) -> {
        fail("A missing engine must not open review");
        return () -> {};
      });
      assertNotNull(view.unavailableReason("server.apply"));
      assertTrue(view.unavailableReason("server.apply").contains("Choose an engine"));
      assertNotNull(view.unavailableReason("server.rollback"));
      view.run("server.apply");
      view.run("server.rollback");
      assertFalse(owner.active());
      engines.use(new Engine(root.resolve("ae")));
      assertNull(view.unavailableReason("server.apply"));
      assertNull(view.unavailableReason("server.rollback"));
      view.configureMutationReview((openedSite, openedPrefs, openedOwner, mode, plan) -> {
        assertEquals(site.root(), openedSite);
        assertSame(prefs, openedPrefs);
        assertSame(owner, openedOwner);
        assertFalse(owner.active());
        modes.add(mode);
        return closes::incrementAndGet;
      });
      view.run("server.apply");
      view.run("server.rollback");
      assertEquals(List.of(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK), modes);
      assertEquals(1, closes.get());
      assertFalse(owner.active());
      view.dispose();
      assertEquals(2, closes.get());
      assertFalse(owner.active());
    });
  }

  private static final Set<String> LOCAL_ENABLED =
      ids(
          """
          app.settings app.palette app.quit
          engine.settings engine.connection engine.details language.choose-engine
          file.open-site file.open-plan file.refresh-site file.save file.save-all file.reload file.close-tab
          file.new-design file.add-example-design file.open-design file.copy-relative-path file.choose-recent-site
          file.open-kit
          edit.find edit.replace edit.toggle-comment edit.check-format edit.format
          go.file go.line
          edit.select-all
          view.site view.plan view.findings view.runs view.inspector view.3d view.agent
          tools.select
          view.editor view.review view.soft-wrap-source
          view.zoom-in view.zoom-out view.zoom-reset
          camera.orbit-left camera.orbit-right camera.orbit-up camera.orbit-down camera.pan-left camera.pan-right camera.pan-up camera.pan-down
          camera.zoom-in camera.zoom-out camera.fly-forward camera.fly-back camera.fly-left camera.fly-right camera.fly-up camera.fly-down
          camera.toggle-walk camera.walk-from-here
          camera.go-to camera.reset camera.cut-above camera.cut-raise camera.cut-lower camera.cut-clear camera.cut-selection camera.cut-section
          scene.retry-preview scene.choose-assets scene.clear-assets scene.toggle-outlines scene.toggle-plan scene.toggle-findings scene.show-finding
          slice.toggle-world slice.toggle-write slice.toggle-clear slice.toggle-adopt slice.toggle-held slice.toggle-taken slice.toggle-conflict slice.toggle-below slice.reset-filters
          view.annotations scene.toggle-annotations annotations.toggle-through-terrain annotations.add-at annotations.add-by-click annotations.add-box annotations.refresh
          scene.mode-3d scene.mode-plan scene.mode-elevation scene.mode-render scene.toggle-see-through
          view.theme-dark view.theme-light view.theme-hc
          plan.again
          server.fetch-world server.apply-dry-run server.check server.recovery server.servers
          servers.add-server servers.edit-server servers.add-site
          window.reset-layout window.resize-panes help.keymap help.view-controls help.findings help.engine help.about
          plan.repeat view.pin-inspector agent.about-turns agent.show-sent
          file.show-in-site-tree
          """);

  private static final Set<String> LOCAL_DISABLED =
      ids(
          """
          kit.new kit.new-section kit.duplicate-section kit.rename-section kit.delete-section kit.add-role
          file.next-tab file.previous-tab file.move-tab-left file.move-tab-right file.start-from-server file.locate-recent-site file.compare-with-disk file.reload-from-disk file.keep-my-version
          file.open-recent-site file.retry-recent-site file.remove-missing-sites
          file.toggle-missing-sites file.remove-missing-site view.overlay-layers view.pick-profile-marker view.pick-overlay-item
          app.reopen-sites app.reduce-motion view.show-commands app.skip-solve-preview go.source-change
          site.snapshots site.snapshot-details plan.compare plan.show-history plan.staging plan.render plan.note
          extensions.disable extensions.manage extensions.retry
          language.use-default-engine language.restart language.disconnect engine.keep-waiting language.trust language.forget-trust edit.format-document go.hover
          engine.change-snapshot engine.change-block-list engine.output view.profile-panel view.tasks
          edit.undo edit.redo edit.complete
          edit.rename-element
          edit.undo-workspace-edit edit.redo-workspace-edit inspector.addSetting inspector.adoptSetting inspector.removeSetting inspector.removeRow
          inspector.addRow inspector.redraw inspector.changeHeight inspector.pickLevel inspector.editWithKeys inspector.addPoint inspector.removeField
          inspector.addReference inspector.removeReference inspector.pickReference inspector.cancelPick inspector.chooseFile inspector.openFile inspector.browseFile
          finding.move-block finding.go-to-setting solve.show-in-view solve.options design.message-details
          scene.cancel-loading scene.retry-loading scene.loading-details
          inspector.addSiteSetting inspector.removeSiteSetting inspector.resetToSite
          inspector.saveRequiredSiteSettings inspector.cancelRequiredSiteSettings
          scene.show-before scene.show-after scene.show-split scene.flip-plan scene.next-change scene.previous-change scene.toggle-highlight scene.close-comparison
          inspector.addShape scene.next-shape scene.previous-shape view.nearest-design-layer view.nearest-changed-layer view.show-selection plan.show-in-preview view.show-new-elements view.dismiss-new-elements view.copy-position proposal.togglePreview
          go.element go.definition go.references go.next-finding go.prev-finding go.back go.forward go.newest-plan go.newest-receipt
          window.close window.minimize window.zoom window.full-screen window.next window.welcome window.bring-all-to-front edit.delete
          edit.cut edit.copy edit.paste finding.open-line go.select-element-in-preview
          finding.fix finding.close finding.open-element
          finding.review-fixes finding.apply-reviewed-fix finding.open-reviewed-source finding.close-fix-review
          diff.next-change diff.prev-change
          view.material
          run.cancel run.clear-finished
          scene.toggle-world scene.toggle-design scene.select-at-target camera.walk-inside-selection
          scene.dismiss-asset-hint
          scene.mode-profile
          handles.next handles.previous handles.left handles.right handles.forward handles.back handles.up handles.down handles.cancel
          tools.scratch tools.coordinates tools.insert tools.remove tools.box tools.commit tools.cancel tools.cancel-job
          tools.pick tools.pick-selected tools.pick-remove tools.range
          tools.stations tools.station-next tools.station-previous tools.station-set
          tools.draw tools.draw-add tools.draw-height tools.draw-remove
          tools.raise-box-top tools.lower-box-top tools.raise-box-bottom tools.lower-box-bottom
          annotations.copy annotations.edit annotations.relink annotations.remove annotations.mark-done annotations.reopen
          server.settle server.apply server.rollback
          agent.start agent.configure agent.stop agent.new-conversation agent.choose-model agent.choose-thinking agent.choose-mode agent.send agent.cancel agent.allow agent.allow-always agent.reject agent.previous-message agent.next-message
          agent.retry-review-send agent.dismiss-review-send
          agent.copy-message agent.copy-command
          agent.attach-annotation agent.remove-annotation checkpoint.save proposal.accept-file proposal.reject-file proposal.open-conflicting-file proposal.open-kit
          job.preview-result proposal.review proposal.review-files proposal.refresh proposal.accept proposal.send-back proposal.reject proposal.undo-accept
          proposal.cancel-accept solve.cancel solve.last-element solve.for-plan solve.out-of-date
          demo.ready demo.paused demo.reloading demo.stopped
          file.cancel-refresh status.details status.retry status.dismiss agent.check-receipts finding.go-to-source
          handles.open-design-file inspector.cancelSettingDraft inspector.open-blocking-finding inspector.open-settings-file
          inspector.recover-setting inspector.retry-edit inspector.retry-settings scene.render-details scene.retry-overlay scene.retry-renders
          render.orbit-left render.orbit-right render.tilt-up render.tilt-down render.move-closer render.move-farther
          render.pan-left render.pan-right render.pan-forward render.pan-back render.raise-target render.lower-target render.reset-camera
          kit.orbit-left kit.orbit-right kit.orbit-up kit.orbit-down kit.switch-view
          scene.retry-edit
          scene.finding-source scene.plan-cell-details scene.open-blocking-finding scene.go-to-solving-element
          design.cancel-save
          language.refresh-saved-files language.retry-design-checks language.retry-preferences language.retry-saved-files language.retry-selection language.start
          language.problem-details
          plan.retry-renders plan.stop-render
          plan.retry-read receipt.retry-read plan.cancel-materials plan.retry-materials
          review.reveal-change review.accept-change review.reject-change review.undo-keep review.redo-keep review.return-to-chat
          review.close-unchanged
          review.save-copies
          checkpoint.recover operation.verify view.reveal-selection view.restore-reveal
          view.inspector-follow annotations.frame file.dismiss-move-notice
          element.open-in-editor element.copy-name file.close-other-tabs file.close-tabs-right
          finding.open-selected finding.copy run.open-result run.copy-command run.show-stop plan.copy-id
          scene.see-through-selection
          """);

  private static final Set<String> DEMO_ENABLED =
      ids(
          """
          plan.show-in-preview
          app.settings app.palette app.quit engine.settings engine.details
          file.open-site file.open-plan file.refresh-site file.save file.save-all file.reload file.close-tab file.next-tab file.previous-tab file.move-tab-left
          file.open-design file.copy-relative-path file.choose-recent-site
          edit.find edit.replace edit.toggle-comment
          go.file go.line go.element go.next-finding go.prev-finding
          go.select-element-in-preview edit.select-all
          view.site view.plan view.findings view.runs view.inspector view.3d view.agent
          tools.select
          go.newest-plan go.newest-receipt
          view.editor view.review view.material view.soft-wrap-source
          view.zoom-in view.zoom-out view.zoom-reset
          camera.orbit-left camera.orbit-right camera.orbit-up camera.orbit-down camera.pan-left camera.pan-right camera.pan-up camera.pan-down
          camera.zoom-in camera.zoom-out camera.fly-forward camera.fly-back camera.fly-left camera.fly-right camera.fly-up camera.fly-down
          camera.toggle-walk camera.walk-from-here camera.walk-inside-selection
          camera.go-to camera.reset camera.cut-above camera.cut-raise camera.cut-lower camera.cut-clear camera.cut-selection camera.cut-section
          scene.toggle-outlines scene.toggle-plan scene.toggle-findings scene.show-finding
          slice.toggle-world slice.toggle-write slice.toggle-clear slice.toggle-adopt slice.toggle-held slice.toggle-taken slice.toggle-conflict slice.toggle-below slice.reset-filters
          tools.scratch
          view.annotations scene.toggle-annotations annotations.toggle-through-terrain annotations.refresh
          scene.mode-3d scene.mode-plan scene.mode-elevation view.profile-panel scene.mode-profile scene.mode-render scene.toggle-see-through
          view.theme-dark view.theme-light view.theme-hc
          plan.compare
          plan.show-history
          server.servers
          run.clear-finished
          demo.ready demo.paused demo.reloading demo.stopped
          window.reset-layout window.resize-panes help.keymap help.view-controls help.findings help.engine help.about
          view.pin-inspector agent.about-turns agent.show-sent
          element.open-in-editor element.copy-name file.show-in-site-tree file.close-other-tabs
          finding.open-selected finding.copy run.copy-command plan.copy-id
          scene.see-through-selection
          """);

  private static final Set<String> DEMO_DISABLED =
      ids(
          """
          kit.new kit.new-section kit.duplicate-section kit.rename-section kit.delete-section kit.add-role
          edit.undo edit.redo edit.complete edit.format edit.check-format file.start-from-server
          edit.rename-element file.new-design file.add-example-design file.move-tab-right file.open-kit
          file.open-recent-site file.retry-recent-site file.remove-missing-sites file.compare-with-disk file.reload-from-disk file.keep-my-version
          file.toggle-missing-sites file.remove-missing-site view.overlay-layers view.pick-profile-marker view.pick-overlay-item
          site.snapshots site.snapshot-details
          app.reopen-sites app.reduce-motion view.show-commands app.skip-solve-preview go.source-change
          file.locate-recent-site engine.change-snapshot engine.change-block-list engine.output view.tasks
          extensions.disable extensions.manage extensions.retry
          edit.undo-workspace-edit edit.redo-workspace-edit inspector.addSetting inspector.adoptSetting inspector.removeSetting inspector.removeRow
          inspector.addRow inspector.redraw inspector.changeHeight inspector.pickLevel inspector.editWithKeys inspector.addPoint inspector.removeField
          inspector.addReference inspector.removeReference inspector.pickReference inspector.cancelPick inspector.chooseFile inspector.openFile inspector.browseFile
          finding.open-element finding.go-to-source design.message-details solve.show-in-view solve.options
          finding.move-block finding.go-to-setting
          scene.cancel-loading scene.retry-loading scene.loading-details
          inspector.addSiteSetting inspector.removeSiteSetting inspector.resetToSite
          inspector.saveRequiredSiteSettings inspector.cancelRequiredSiteSettings
          scene.show-before scene.show-after scene.show-split scene.flip-plan scene.next-change scene.previous-change scene.toggle-highlight scene.close-comparison
          inspector.addShape scene.next-shape scene.previous-shape view.nearest-design-layer view.nearest-changed-layer view.show-selection view.show-new-elements view.dismiss-new-elements view.copy-position proposal.togglePreview
          language.choose-engine engine.connection language.use-default-engine language.restart language.disconnect engine.keep-waiting language.trust language.forget-trust edit.format-document go.hover
          go.definition go.references go.back go.forward
          window.close window.minimize window.zoom window.full-screen window.next window.welcome window.bring-all-to-front edit.delete
          edit.cut edit.copy edit.paste finding.open-line
          finding.close finding.fix
          finding.review-fixes finding.apply-reviewed-fix finding.open-reviewed-source finding.close-fix-review
          diff.next-change diff.prev-change
          run.cancel
          scene.retry-preview scene.choose-assets scene.clear-assets scene.toggle-world scene.toggle-design scene.select-at-target
          scene.dismiss-asset-hint
          handles.next handles.previous handles.left handles.right handles.forward handles.back handles.up handles.down handles.cancel
          tools.coordinates tools.insert tools.remove tools.box tools.commit tools.cancel tools.cancel-job
          tools.pick tools.pick-selected tools.pick-remove tools.range
          tools.stations tools.station-next tools.station-previous tools.station-set
          tools.draw tools.draw-add tools.draw-height tools.draw-remove
          tools.raise-box-top tools.lower-box-top tools.raise-box-bottom tools.lower-box-bottom
          annotations.add-at annotations.add-by-click annotations.add-box annotations.copy annotations.edit annotations.relink annotations.remove annotations.mark-done annotations.reopen
          plan.again plan.staging plan.render plan.note
          server.fetch-world server.apply-dry-run server.settle server.apply server.rollback server.check operation.verify view.reveal-selection view.restore-reveal server.recovery
          servers.add-server servers.edit-server servers.add-site
          agent.start agent.configure agent.stop agent.new-conversation agent.choose-model agent.choose-thinking agent.choose-mode agent.send agent.cancel agent.allow agent.allow-always agent.reject agent.previous-message agent.next-message
          agent.retry-review-send agent.dismiss-review-send
          agent.copy-message agent.copy-command
          agent.attach-annotation agent.remove-annotation checkpoint.save proposal.accept-file proposal.reject-file proposal.open-conflicting-file proposal.open-kit
          job.preview-result proposal.review proposal.review-files proposal.refresh proposal.accept proposal.send-back proposal.reject proposal.undo-accept
          proposal.cancel-accept solve.cancel solve.last-element solve.for-plan solve.out-of-date
          file.cancel-refresh status.details status.retry status.dismiss agent.check-receipts
          handles.open-design-file inspector.cancelSettingDraft inspector.open-blocking-finding inspector.open-settings-file
          inspector.recover-setting inspector.retry-edit inspector.retry-settings scene.render-details scene.retry-overlay scene.retry-renders
          render.orbit-left render.orbit-right render.tilt-up render.tilt-down render.move-closer render.move-farther
          render.pan-left render.pan-right render.pan-forward render.pan-back render.raise-target render.lower-target render.reset-camera
          kit.orbit-left kit.orbit-right kit.orbit-up kit.orbit-down kit.switch-view
          scene.retry-edit
          scene.finding-source scene.plan-cell-details scene.open-blocking-finding scene.go-to-solving-element
          design.cancel-save
          language.refresh-saved-files language.retry-design-checks language.retry-preferences language.retry-saved-files language.retry-selection language.start
          language.problem-details
          plan.retry-renders plan.stop-render
          plan.retry-read receipt.retry-read plan.cancel-materials plan.retry-materials
          review.reveal-change review.accept-change review.reject-change review.undo-keep review.redo-keep review.return-to-chat plan.repeat
          review.close-unchanged
          review.save-copies
          checkpoint.recover
            annotations.frame file.dismiss-move-notice view.inspector-follow
          file.close-tabs-right run.open-result run.show-stop
          """);

  @Test
  void localEditingDoesNotEnableRecordedOrUnconnectedEngineActions() throws Exception {
    assertLocalActionRegistry();
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(root);
    var view = openWithoutEngine(site);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        assertLocalActions(view);
        assertZoomTargetsActivePreview(view);
        assertCommandReviewAndGuards(view);
        assertEquals(LanguageServer.State.UNAVAILABLE, site.lsp().state());
      });
      assertEquals("site = {}\n", Files.readString(root.resolve("site.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(view.unavailableReason("file.save"));
      assertNotNull(view.unavailableReason("file.open-plan"));
      assertNotNull(view.unavailableReason("plan.again"));
      assertNotNull(view.unavailableReason("server.check"));
      assertNotNull(view.unavailableReason("server.fetch-world"));
      assertNotNull(view.unavailableReason("server.apply-dry-run"));
      assertNotNull(view.unavailableReason("server.servers"));
    });
  }

  private static void assertLocalActionRegistry() {
    assertEquals("Format site…", Actions.get("edit.format").name());
    assertEquals("ae --json fmt", Actions.get("edit.format").command());
    var rename = Actions.get("edit.rename-element");
    assertEquals("Rename element…", rename.name());
    assertEquals("shift F6", rename.mac());
    assertEquals("shift F6", rename.other());
    assertNull(rename.command());
    assertEquals(
        "ae --json render {plan} --assets {assets} --view {view} --image {image}",
        Actions.get("plan.render").command());
    assertEquals(
        "ae --json receipt note {plan} --by {who} --render {file}",
        Actions.get("plan.note").command());
  }

  private static WorkspaceView openWithoutEngine(DemoSite site) throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> views[0] = openWithoutEngineNow(site));
    return views[0];
  }

  private static WorkspaceView openWithoutEngine(DemoSite site, StandIns standIns)
      throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> views[0] = openWithoutEngineNow(site, standIns));
    return views[0];
  }

  private static WorkspaceView openWithoutEngineNow(DemoSite site) {
    return openWithoutEngineNow(site, WorkspacePrompts.DIALOGS, WorkspaceDeliveries.IMMEDIATE);
  }

  private static WorkspaceView openWithoutEngineNow(DemoSite site, StandIns standIns) {
    return openWithoutEngineNow(site, standIns.prompts(), standIns.deliveries());
  }

  private static WorkspaceView openWithoutEngineNow(
      DemoSite site, WorkspacePrompts prompts, WorkspaceDeliveries deliveries) {
    StudioTheme.install(Theme.DARK);
    var runs = new MutationRuns();
    return WorkspaceView.of(site)
        .changeTheme(theme -> {})
        .mutationRuns(runs)
        .engine(WorkspaceEngine.none())
        .prompts(prompts)
        .deliveries(deliveries)
        .build();
  }

  private static void assertLocalActions(WorkspaceView view) {
    var enabled = new HashSet<>(LOCAL_ENABLED);
    var disabled = new HashSet<>(LOCAL_DISABLED);
    if (view.unavailableReason("agent.start") == null) {
      enabled.add("agent.start");
      disabled.remove("agent.start");
    }
    if (view.unavailableReason("agent.configure") == null) {
      enabled.add("agent.configure");
      disabled.remove("agent.configure");
    }
    assertAvailabilityMatrix(view, enabled, disabled);
    assertFixReviewRequiresContext(view, "Enter a filter to narrow the live findings.");
    assertNull(view.unavailableReason("file.save"));
    assertNull(view.unavailableReason("file.open-plan"));
    assertEquals("Select an element in the design.", view.unavailableReason("edit.rename-element"));
    assertNotNull(view.unavailableReason("go.newest-receipt"));
    assertNull(view.unavailableReason("app.palette"));
    assertNull(view.unavailableReason("app.settings"));
    assertNull(view.unavailableReason("edit.check-format"));
    assertNull(view.unavailableReason("server.check"));
    assertNull(view.unavailableReason("server.fetch-world"));
    assertNull(view.unavailableReason("server.apply-dry-run"));
    assertEquals(
        "Choose a plan and server to see the exact dry-run command.",
        view.commandLine("server.apply-dry-run"));
    assertEquals(
        "Review the world snapshot and block list commands before fetching.",
        view.commandLine("server.fetch-world"));
    assertNull(view.unavailableReason("server.servers"));
    assertEquals(
        "Choose an applied change and a world snapshot, then review the check command.",
        view.commandLine("server.check"));
    assertFalse(view.commandLine("edit.check-format").startsWith("ae "));
    assertNull(view.unavailableReason("edit.format"));
    assertFalse(view.commandLine("edit.format").startsWith("ae "));
    assertNull(view.unavailableReason("help.keymap"));
    assertNull(view.unavailableReason("help.about"));
    assertNull(view.unavailableReason("help.engine"));
    assertNull(view.unavailableReason("help.findings"));
    assertNotNull(view.unavailableReason("go.element"));
    assertNotNull(view.unavailableReason("go.back"));
    assertNotNull(view.unavailableReason("go.forward"));
    assertNull(view.unavailableReason("view.zoom-in"));
    assertNull(view.unavailableReason("view.zoom-out"));
    assertNull(view.unavailableReason("view.zoom-reset"));
  }

  private static void assertZoomTargetsActivePreview(WorkspaceView view) {
    var camera = view.view3dPane().camera();
    var sliceZoom = view.previewSlice().zoom();
    view.run("view.zoom-in");
    assertNotEquals(camera, view.view3dPane().camera());
    assertEquals(sliceZoom, view.previewSlice().zoom());
    view.run("scene.mode-plan");
    camera = view.view3dPane().camera();
    sliceZoom = view.previewSlice().zoom();
    view.run("view.zoom-in");
    assertEquals(camera, view.view3dPane().camera());
    assertTrue(view.previewSlice().zoom() > sliceZoom);
    view.run("scene.mode-3d");
  }

  private static void assertCommandReviewAndGuards(WorkspaceView view) {
    assertNull(view.unavailableReason("plan.again"));
    assertTrue(view.commandLine("plan.again").contains("exact plan command"));
    // The site has no saved plan yet, so neither has anything to work on.
    assertEquals(
        "No saved plans to render yet. Create a plan first.",
        view.unavailableReason("plan.render"));
    assertEquals(
        "No saved plans to record renders for yet. Create a plan first.",
        view.unavailableReason("plan.note"));
    assertEquals(
        "Choose the views and see the exact render commands.", view.commandLine("plan.render"));
    assertEquals(
        "Choose the plan and the renders you checked, then verify the exact command.",
        view.commandLine("plan.note"));
    assertTrue(view.unavailableReason("server.apply").contains("Choose an engine"));
    assertNotNull(view.unavailableReason("demo.ready"));
    view.run("server.apply");
    view.run("demo.ready");
  }

  /// Until the first read of the site's plans arrives, Studio knows nothing about how many there
  /// are. Compare says it is reading them, not that there are none, and the count it gives once the
  /// read arrives is the one the read listed.
  @Test
  void compareBeforeTheFirstCatalogReadSaysItIsReadingThePlans() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var held = new LinkedBlockingQueue<Runnable>();
    var views = new WorkspaceView[1];
    var standIns = new StandIns();
    SwingUtilities.invokeAndWait(() -> {
      views[0] = openWithoutEngineNow(DemoSite.openLocal(root), standIns);
      standIns.catalog.set(held::add);
      // Supersede any read the window started before it could be held.
      views[0].refreshArtifacts();
    });
    var view = views[0];
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(PlanTestHooks.READING, view.unavailableReason("plan.compare"));
        assertNull(view.unavailableReason("plan.render"));
      });
      var first = held.poll(30, TimeUnit.SECONDS);
      assertNotNull(first, "the first catalog read");
      SwingUtilities.invokeAndWait(() -> {
        first.run();
        assertTrue(
            view.unavailableReason("plan.compare").startsWith("No saved plans yet."),
            view.unavailableReason("plan.compare"));
        // A plan created and selected before the next read lists it is still a plan.
        view.selectStoredPlan("just-created");
        assertTrue(
            view.unavailableReason("plan.compare").startsWith("One saved plan."),
            view.unavailableReason("plan.compare"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A new plan is selected before the background read lists it. Render then has a plan to work on,
  /// so it must not say the site has none. Opening the form still checks the plan's own files.
  @Test
  void renderIsOfferedForASelectedPlanTheListDoesNotShowYet() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var standIns = new StandIns();
    var view = openWithoutEngine(DemoSite.openLocal(root), standIns);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(view.unavailableReason("plan.render"));
        standIns.catalog.set(held -> {});

        view.selectStoredPlan("just-created");

        assertNull(view.unavailableReason("plan.render"));
        assertNull(view.unavailableReason("plan.note"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void previewActionsZoomTheActiveSliceAndRefuseAfterClose() throws Exception {
    var studioRoot = Path.of(System.getProperty("studio.root", "."));
    var site = DemoSite.open(studioRoot.resolve("demo/sites/neotrains-east"));
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      views[0] = new WorkspaceView(site);
    });
    var view = views[0];
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitPreviewLoads(view);
      SwingUtilities.invokeAndWait(() -> {
        // The demo opens on platform_deck, which has no finding, so finding.open-element is
        // disabled in the matrix and enabled once east_approach (the AE3004 element) is shown.
        assertAvailabilityMatrix(view, DEMO_ENABLED, DEMO_DISABLED);
        assertFixReviewRequiresContext(view, "Recorded findings have no live fixes.");
        view.reveal("old_shed");
        assertNotNull(view.unavailableReason("finding.open-element"));
        view.reveal("east_approach");
        assertNull(view.unavailableReason("finding.open-element"));
        assertNull(view.unavailableReason("finding.go-to-source"));
        assertNull(view.unavailableReason("design.message-details"));
        assertNull(view.unavailableReason("go.element"));
        assertNull(view.unavailableReason("help.engine"));
        assertNull(view.unavailableReason("help.findings"));
        assertNotNull(view.unavailableReason("plan.render"));
        assertNotNull(view.unavailableReason("plan.note"));
        assertTrue(view.unavailableReason("plan.render").contains("demo"));
        assertTrue(view.unavailableReason("plan.note").contains("local site"));
        assertEquals(
            "Choose the views and see the exact render commands.", view.commandLine("plan.render"));
        assertEquals(
            "Choose the plan and the renders you checked, then verify the exact command.",
            view.commandLine("plan.note"));
        assertNotNull(view.unavailableReason("edit.check-format"));
        assertTrue(view.unavailableReason("server.check").contains("site folder"));
        assertTrue(view.unavailableReason("server.fetch-world").contains("local site"));
        assertTrue(view.unavailableReason("server.apply-dry-run").contains("local site"));
        assertNull(view.unavailableReason("server.servers"));
        assertTrue(view.unavailableReason("edit.format").contains("local site"));
        assertNull(view.commandLine("edit.format"));
        assertNotNull(view.unavailableReason("plan.again"));
        assertTrue(view.commandLine("server.apply").contains("{plan}"));
        view.run("scene.mode-plan");
        view.previewSlice().setSize(600, 400);
        assertNull(view.unavailableReason("view.zoom-in"));
        view.run("view.zoom-in");
        var enlarged = view.previewSlice().zoom();
        assertTrue(enlarged > 1);
        view.run("view.zoom-out");
        assertTrue(view.previewSlice().zoom() < enlarged);
        view.run("view.zoom-reset");
        assertEquals(1.0, view.previewSlice().zoom());
        view.dispose();
        assertNotNull(view.unavailableReason("view.zoom-in"));
        view.run("view.zoom-in");
        assertEquals(1.0, view.previewSlice().zoom());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertFixReviewRequiresContext(WorkspaceView view, String startReason) {
    assertEquals(startReason, view.unavailableReason("finding.review-fixes"));
    assertEquals("Open a fix review first.", view.unavailableReason("finding.apply-reviewed-fix"));
    assertEquals(
        "Open a fix comparison first.", view.unavailableReason("finding.open-reviewed-source"));
    assertEquals("Open a fix review first.", view.unavailableReason("finding.close-fix-review"));
  }

  private static void awaitPreviewLoads(WorkspaceView view) throws Exception {
    var settled = new CountDownLatch(1);
    var timer =
        new Timer(
            20,
            unused -> {
              if (view.unavailableReason("scene.cancel-loading") != null
                  && view.unavailableReason("plan.cancel-materials") != null) settled.countDown();
            });
    try {
      SwingUtilities.invokeAndWait(timer::start);
      assertTrue(settled.await(5, TimeUnit.SECONDS), "recorded preview did not settle");
    } finally {
      SwingUtilities.invokeAndWait(timer::stop);
    }
  }

  private static void assertAvailabilityMatrix(
      WorkspaceView view, Set<String> enabled, Set<String> disabled) {
    var registryIds = Actions.all().stream().map(action -> action.id()).collect(Collectors.toSet());
    var classifiedIds = new HashSet<>(enabled);
    assertTrue(Collections.disjoint(enabled, disabled), "availability groups overlap");
    classifiedIds.addAll(disabled);
    assertEquals(registryIds, classifiedIds, "each registry action needs an availability decision");
    for (var id : enabled) {
      assertNull(view.unavailableReason(id), () -> id + " should be enabled in this fixture");
    }
    for (var id : disabled) {
      var reason = view.unavailableReason(id);
      assertNotNull(reason, () -> id + " should be disabled in this fixture");
      assertFalse(reason.isBlank(), () -> id + " needs an actionable unavailable reason");
    }
    assertDockActions(view);
  }

  /// Without a display the split-pane host is in use: panes can be focused and cycled, and nothing
  /// that moves, floats, closes or saves them is available, for a stated reason. The focus actions
  /// are one per pane, so they are checked against the registry's panes instead of a fixed list.
  private static final Set<String> DOCK_DISABLED_HEADLESS =
      ids(
          """
          pane.move-left pane.move-center pane.move-bottom pane.move-right
          pane.float pane.dock pane.close pane.reopen pane.maximize pane.restore
          window.save-layout window.restore-layout
          """);

  private static void assertDockActions(WorkspaceView view) {
    var layerIds =
        view.siteActions().actions().stream()
            .map(action -> action.id())
            .collect(Collectors.toSet());
    var focusIds =
        layerIds.stream().filter(id -> id.startsWith("pane.focus.")).collect(Collectors.toSet());
    for (var pane : List.of("site", "editor", "run", "view3d", "agent")) {
      assertTrue(focusIds.contains("pane.focus." + pane), pane);
    }
    var classified = new HashSet<>(DOCK_DISABLED_HEADLESS);
    classified.addAll(focusIds);
    var declaredTools =
        layerIds.stream()
            .filter(id -> id.startsWith("tools.start.") || id.startsWith("tools.solve."))
            .collect(Collectors.toSet());
    classified.addAll(declaredTools);
    for (String id : declaredTools)
      assertNotNull(
          view.unavailableReason(id),
          "the default selection is not a kind supported by the recorded tool or solver");
    classified.addAll(Set.of("pane.focus-next", "pane.focus-previous"));
    var toolRecoveries =
        Set.of(
            "tools.dismiss-notice",
            "tools.notice-details",
            "tools.retry-list",
            "tools.open-design-file",
            "tools.retry-drawing");
    classified.addAll(toolRecoveries);
    var comparisonCommands =
        Set.of(
            PlanTestHooks.COMPARE_APPLY, PlanTestHooks.COMPARE_RENDER, PlanTestHooks.COMPARE_SWAP);
    classified.addAll(comparisonCommands);
    for (String id : comparisonCommands) {
      assertEquals("Open a comparison of two saved plans first.", view.unavailableReason(id), id);
    }
    for (String id : toolRecoveries)
      assertNotNull(view.unavailableReason(id), "No current tool notice offers " + id);
    assertEquals(layerIds, classified, "each layer action needs an availability decision");
    if (!GraphicsEnvironment.isHeadless()) return;
    for (var id : focusIds) assertNull(view.unavailableReason(id), id);
    assertNull(view.unavailableReason("pane.focus-next"));
    assertNull(view.unavailableReason("pane.focus-previous"));
    for (var id : DOCK_DISABLED_HEADLESS) {
      var reason = view.unavailableReason(id);
      assertNotNull(reason, id);
      assertFalse(reason.isBlank(), id);
    }
  }

  private static boolean hasText(Component component, String text) {
    if (component instanceof JLabel label
        && label.getText() != null
        && label.getText().contains(text)) return true;
    if (component instanceof JTextComponent area && area.getText().contains(text)) return true;
    if (component instanceof Container container)
      for (var child : container.getComponents()) if (hasText(child, text)) return true;
    return false;
  }

  /// Every file command that must not start beside a save, reload, format or open gives the same
  /// reason while one runs, and its own reason again once it has finished.
  @Test
  void aFileOperationInFlightHoldsBackTheFileCommandsWithOneReason() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(DemoSite.openLocal(root));
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      var busy = "Wait for the current file operation.";
      var ids =
          List.of(
              "file.save-all",
              "file.reload",
              "file.close-tab",
              EditorPanel.COMPARE_WITH_DISK,
              EditorPanel.RELOAD_FROM_DISK,
              EditorPanel.KEEP_MY_VERSION,
              "finding.open-line",
              NewDesignFileDialog.ACTION,
              "file.add-example-design");
      SwingUtilities.invokeAndWait(() -> {
        var editor = view[0].editorPanel();
        editor.setFileOperationBusy(true);
        for (var id : ids) assertEquals(busy, view[0].unavailableReason(id), id);
        editor.setFileOperationBusy(false);
        for (var id : ids) assertNotEquals(busy, view[0].unavailableReason(id), id);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> view[0].dispose());
    }
  }

  private static Set<String> ids(String values) {
    return Set.of(values.strip().split("\\s+"));
  }
}
