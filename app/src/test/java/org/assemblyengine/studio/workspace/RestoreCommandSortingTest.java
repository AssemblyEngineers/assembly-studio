package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.RestoreCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Holds the other half of [RestoreCommands]: the commands that wait for a restore on purpose. A
/// command in neither list waits too, and fails here so that somebody decides.
class RestoreCommandSortingTest {
  private static final Set<String> WAITING =
      Set.of(
          """
          agent.allow agent.allow-always agent.choose-mode
          agent.choose-model agent.choose-thinking agent.configure agent.dismiss-review-send
          agent.new-conversation agent.retry-review-send agent.send
          agent.start annotations.add-at annotations.add-box annotations.add-by-click
          annotations.edit annotations.mark-done annotations.relink annotations.remove
          annotations.reopen checkpoint.save demo.paused demo.ready demo.reloading demo.stopped
          edit.check-format edit.complete edit.cut edit.delete edit.format edit.format-document
          edit.paste edit.redo edit.redo-workspace-edit edit.rename-element edit.replace
          edit.toggle-comment edit.undo edit.undo-workspace-edit engine.change-block-list
          engine.change-snapshot engine.connection extensions.disable extensions.manage
          extensions.retry file.add-example-design file.keep-my-version file.new-design
          file.reload file.reload-from-disk file.remove-missing-site file.remove-missing-sites
          file.save file.save-all file.start-from-server finding.apply-reviewed-fix finding.fix
          finding.move-block handles.back handles.down handles.forward handles.left handles.right
          handles.up inspector.addPoint inspector.addReference inspector.addRow
          inspector.addSetting inspector.addShape inspector.addSiteSetting inspector.adoptSetting
          inspector.browseFile inspector.cancelRequiredSiteSettings inspector.changeHeight
          inspector.chooseFile inspector.editWithKeys inspector.pickLevel inspector.pickReference
          inspector.recover-setting inspector.redraw inspector.removeField
          inspector.removeReference inspector.removeRow inspector.removeSetting
          inspector.removeSiteSetting inspector.resetToSite inspector.retry-edit
          inspector.saveRequiredSiteSettings kit.add-role kit.delete-section
          kit.duplicate-section kit.new kit.new-section kit.rename-section kit.save
          language.choose-engine language.forget-trust language.refresh-saved-files
          language.restart language.retry-design-checks language.retry-preferences
          language.retry-saved-files language.retry-selection language.start language.trust
          language.use-default-engine operation.verify plan.again plan.compare-apply plan.compare-render plan.note plan.render
          plan.repeat plan.retry-materials plan.retry-renders plan.staging proposal.accept
          proposal.accept-file proposal.cancel-accept proposal.open-conflicting-file
          proposal.open-kit proposal.refresh proposal.reject proposal.reject-file proposal.review
          proposal.review-files proposal.send-back proposal.undo-accept
          render.lower-target render.move-closer render.move-farther render.orbit-left
          render.orbit-right render.pan-back render.pan-forward render.pan-left render.pan-right
          render.raise-target render.tilt-down render.tilt-up review.accept-change
          review.close-unchanged review.redo-keep review.reject-change review.return-to-chat
          review.reveal-change review.save-copies review.undo-keep scene.choose-assets
          scene.clear-assets scene.retry-edit server.apply server.apply-dry-run server.check
          server.fetch-world server.rollback server.servers server.settle
          servers.add-server servers.add-site servers.edit-server site.snapshots solve.for-plan
          solve.last-element solve.out-of-date tools.box tools.commit tools.coordinates
          tools.draw tools.draw-add tools.draw-height tools.draw-remove tools.insert
          tools.lower-box-bottom tools.lower-box-top tools.pick tools.pick-remove
          tools.pick-selected tools.raise-box-bottom tools.raise-box-top tools.range tools.remove
          tools.retry-drawing tools.retry-list tools.scratch tools.station-next
          tools.station-previous tools.station-set tools.stations
          """
              .strip()
              .split("\\s+"));

  @TempDir Path root;

  @Test
  void everyCommandOfAWorkspaceIsSortedAndEveryListedIdNamesOne() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site\n");
    var registered = new TreeSet<String>();
    Actions.all().stream().map(StudioAction::id).forEach(registered::add);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      try {
        view.siteActions().actions().stream().map(StudioAction::id).forEach(registered::add);
      } finally {
        view.dispose();
      }
    });
    // Registered only while a kit's pane is open, so a new window does not list it.
    registered.add(KitPanes.SAVE);
    // A window adds one of these for each pane, and they are allowed by their prefix.
    registered.removeIf(id -> id.startsWith("pane.focus."));

    var sorted = new TreeSet<>(WAITING);
    sorted.addAll(RestoreCommands.allowed());
    var unsorted = new TreeSet<>(registered);
    unsorted.removeAll(sorted);
    assertEquals(
        Set.of(),
        unsorted,
        "Decide whether each may run while a restore waits: add it to RestoreCommands.ALLOWED if"
            + " so, and otherwise to WAITING in RestoreCommandSortingTest.");

    var dead = new TreeSet<>(sorted);
    dead.removeAll(registered);
    assertEquals(Set.of(), dead, "These listed ids name no command. Remove or rename them.");

    var both = new TreeSet<>(WAITING);
    both.retainAll(RestoreCommands.allowed());
    assertEquals(Set.of(), both, "A command is in one of the two lists.");
  }
}
