package org.assemblyengine.studio.actions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.ui.CellRoleWords;
import org.jspecify.annotations.Nullable;

/// Every command Studio offers, by action id.
///
/// Menus, the command palette and the keymap all read this registry, so a command that is not here
/// cannot be run. Nothing that changes a world has a key, and registering one with a key fails.
public final class Actions {
  private static final String SERVER_PREFIX = "server.";
  private static final Map<String, StudioAction> ALL = new LinkedHashMap<>();
  private static final String HEIGHT_SEARCH = "height level Y elevation top bottom";
  private static final String UNDO_SEARCH = "undo revert";
  private static final String PALETTE = "app.palette";
  private static final String MAC_PALETTE_ALTERNATE = "shift meta P";
  private static final String OTHER_PALETTE_ALTERNATE = "shift ctrl P";

  static {
    addKeyedLocal("app.settings", "Settings…", "meta COMMA", "ctrl COMMA");
    addLocal("app.reopen-sites", "Reopen sites at startup");
    addLocal(ReduceMotion.ID, "Reduce motion", "animation transitions accessibility");
    addLocal(
        "view.show-commands",
        "Show exact commands in confirmations",
        "ae command terminal copy confirm");
    addLocal(
        "app.skip-solve-preview",
        "Start solves without a preview",
        "ae command solve out of date skip confirm");
    addKeyedLocal(PALETTE, "Find action…", "shift meta A", "shift ctrl A", "command palette");
    addKeyedLocal("app.quit", "Quit Assembly Studio", "meta Q", null);

    addKeyedLocal("file.open-site", "Open site…", "meta O", "ctrl O");
    addLocal("file.open-recent-site", "Open recent site");
    addLocal("file.choose-recent-site", "Choose a recent site…");
    addLocal("file.locate-recent-site", "Locate recent site…");
    addLocal("file.retry-recent-site", "Retry recent site");
    addLocal("file.toggle-missing-sites", "Show or hide missing sites");
    addLocal("file.remove-missing-site", "Remove missing site");
    addLocal("file.remove-missing-sites", "Remove all missing sites");
    addLocal("file.open-plan", "Open plan folder…");
    // Opens the guided way from a server to a site. Each command it runs that reaches a server is
    // shown first and runs in the Run pane; the fetch is read-only, so this has a key and the fetch
    // has none beyond the dialog's own buttons.
    addKeyedLocal(
        "file.start-from-server", "New world from a server…", "shift meta O", "ctrl shift O");
    // Creates an empty file in the site folder, which is a local document, and runs no command.
    addKeyedLocal("file.new-design", "New design file…", "meta N", "ctrl N", "create add");
    addLocal("file.refresh-site", "Refresh site files");
    addLocal("file.open-design", "Open file");
    addLocal("file.open-kit", "Open kit…", "aekit paint grid");
    // Writes a new kit file under data, which is a local document, and runs no command.
    addLocal("kit.new", "New kit…", "aekit create add");
    addLocal("file.copy-relative-path", "Copy relative path");
    // A context menu reaches these for its own row, after the click has selected it, and the
    // palette reaches them for the row already selected.
    addLocal("element.open-in-editor", "Open in editor", "go to source element");
    addLocal("element.copy-name", "Copy element name");
    addLocal("file.show-in-site-tree", "Show in site tree", "reveal locate tree");
    addLocal("file.cancel-refresh", "Cancel site file refresh");
    addLocal("site.snapshots", "Choose a world snapshot…");
    addLocal("site.snapshot-details", "World snapshot details");
    addKeyedLocal("file.save", "Save", "meta S", "ctrl S");
    addKeyedLocal("file.save-all", "Save all", "alt meta S", "ctrl alt S");
    addKeyedLocal("file.reload", "Reload file", "alt meta R", "ctrl alt R");
    // Disk conflicts can be inspected before either version is chosen.
    addLocal("file.compare-with-disk", "Compare with disk", "conflict diff");
    addLocal("file.reload-from-disk", "Reload from disk");
    addLocal("file.keep-my-version", "Keep my version");
    addLocal("file.dismiss-move-notice", "Dismiss block move message");
    addKeyedLocal("file.close-tab", "Close tab", "meta W", "ctrl W");
    addLocal("file.close-other-tabs", "Close other tabs");
    addLocal("file.close-tabs-right", "Close tabs to the right");
    addKeyedLocal("file.next-tab", "Next tab", "ctrl TAB", "ctrl TAB");
    addKeyedLocal("file.previous-tab", "Previous tab", "ctrl shift TAB", "ctrl shift TAB");
    addKeyedLocal(
        "file.move-tab-left", "Move tab left", "ctrl shift PAGE_UP", "ctrl shift PAGE_UP");
    addKeyedLocal(
        "file.move-tab-right", "Move tab right", "ctrl shift PAGE_DOWN", "ctrl shift PAGE_DOWN");

    addKeyedLocal("edit.undo", "Undo", "meta Z", "ctrl Z", UNDO_SEARCH);
    addKeyedLocal("edit.redo", "Redo", "shift meta Z", "shift ctrl Z");
    addLocal("edit.undo-workspace-edit", "Undo design edit", UNDO_SEARCH);
    addLocal("edit.redo-workspace-edit", "Redo design edit");
    addKeyedLocal("edit.cut", "Cut", "meta X", "ctrl X");
    addKeyedLocal("edit.copy", "Copy", "meta C", "ctrl C");
    addKeyedLocal("edit.paste", "Paste", "meta V", "ctrl V");
    addLocal("edit.delete", "Remove selected text");
    addKeyedLocal("edit.select-all", "Select all", "meta A", "ctrl A");
    addKeyedLocal("edit.find", "Find…", "meta F", "ctrl F");
    addKeyedLocal("edit.replace", "Replace…", "alt meta F", "ctrl H");
    addKeyedLocal("edit.rename-element", "Rename element…", "shift F6", "shift F6");
    addKeyedLocal("edit.complete", "Complete", "ctrl SPACE", "ctrl SPACE");
    addKeyedLocal("edit.format-document", "Format document", "alt meta L", "ctrl alt L");
    addKeyedNonWorldCommand(
        "edit.format", "Format site…", "alt shift F", "alt shift F", "ae --json fmt");
    addNonWorldCommand("edit.check-format", "Check formatting…", "ae --json fmt --check");
    addKeyedLocal("edit.toggle-comment", "Toggle comment", "meta SLASH", "ctrl SLASH");
    addLocal("inspector.addSetting", "Add setting");
    addLocal("inspector.adoptSetting", "Adopt matching blocks");
    addLocal("inspector.removeSetting", "Remove");
    addLocal("inspector.removeField", "Remove");
    addLocal("inspector.removeRow", "Remove row");
    addLocal("inspector.addRow", "Add row");
    addLocal("inspector.addReference", "Add element…");
    addLocal("inspector.removeReference", "Remove reference");
    addLocal("inspector.pickReference", "Pick from view");
    addLocal("inspector.cancelPick", "Cancel picking");
    addLocal("inspector.resetToSite", "Reset to site value");
    addLocal("inspector.chooseFile", "Choose data file…", "kit list");
    addLocal("inspector.openFile", "Open data file", "kit");
    addLocal("inspector.browseFile", "Browse for data file…", "kit");
    addKeyedLocal("inspector.redraw", "Redraw", "R", "R");
    addKeyedLocal("inspector.changeHeight", "Change height", "H", "H", HEIGHT_SEARCH);
    addKeyedLocal("inspector.pickLevel", "Pick level", "L", "L", HEIGHT_SEARCH);
    addKeyedLocal("inspector.editWithKeys", "Edit with keys", "alt G", "alt G", "move resize grip");
    addKeyedLocal("inspector.addPoint", "Add point", "P", "P");
    addLocal("finding.move-block", "Move block to a design file…", "site.ae repair");
    addLocal("finding.go-to-setting", "Go to setting");
    addLocal("finding.go-to-source", "Go to source");
    addLocal("inspector.retry-settings", "Retry loading element settings");
    addLocal("inspector.retry-edit", "Retry edit");
    addLocal("design.cancel-save", "Cancel saving design edit");
    addLocal("inspector.cancelSettingDraft", "Cancel setting draft");
    addLocal("inspector.open-blocking-finding", "Open finding");
    addLocal("inspector.recover-setting", "Go to setting");
    addLocal("inspector.open-settings-file", "Open settings.ae");
    addLocal("status.details", "Details");
    addLocal("status.retry", "Retry");
    addLocal("status.dismiss", "Dismiss");
    addLocal("solve.show-in-view", "Show in view");
    addLocal("solve.options", "Solve options");
    addLocal("solve.cancel", "Cancel solve");
    addLocal("solve.last-element", "Solve last selected element");
    addLocal("solve.for-plan", "Solve for plan");
    // Runs `ae solve --stale`, which writes only under .ae/jobs; its proposals open in Review and
    // nothing is saved until they are accepted together.
    addNonWorldCommand(
        "solve.out-of-date", "Solve everything out of date", "ae --json solve --stale");
    addLocal("design.message-details", "Details");
    addLocal("inspector.addSiteSetting", "Add site setting…");
    addLocal("inspector.removeSiteSetting", "Remove site setting");
    addLocal("inspector.saveRequiredSiteSettings", "Save site settings");
    addLocal("inspector.cancelRequiredSiteSettings", "Cancel site settings setup");
    addLocal("inspector.addShape", "Add shape");
    addKeyedLocal("scene.next-shape", "Next shape", "alt meta PERIOD", "ctrl alt PERIOD");
    addKeyedLocal("scene.previous-shape", "Previous shape", "alt meta COMMA", "ctrl alt COMMA");

    addKeyedLocal("go.file", "Go to file…", "meta P", "ctrl P");
    addLocal("go.source-change", "Show source change");
    addKeyedLocal("go.element", "Go to element…", "meta T", "ctrl T");
    addKeyedLocal("go.line", "Go to line…", "ctrl G", "ctrl G");
    addKeyedLocal("go.definition", "Go to definition", "F12", "F12");
    addKeyedLocal("go.references", "Find references…", "shift F12", "shift F12");
    addKeyedLocal("go.hover", "Show details at caret", "ctrl shift SPACE", "ctrl shift SPACE");
    addLocal("go.select-element-in-preview", "Select element in preview");
    // Chooses the engine every command runs with and remembers it. It runs nothing itself; a
    // trusted
    // site then starts `ae serve` with it, as it does when the site opens.
    addLocal("language.choose-engine", "Choose engine…");
    addLocal("language.use-default-engine", "Use default engine");
    addLocal("engine.settings", "Engine settings");
    addLocal("engine.connection", "Engine connection…");
    addLocal("engine.details", "Engine details");
    addLocal("engine.change-snapshot", "Change world snapshot…");
    addLocal("engine.change-block-list", "Change block list…");
    addLocal("engine.output", "Show engine output");
    addNonWorldCommand("language.restart", "Restart engine", "ae serve");
    addLocal("language.disconnect", "Stop engine");
    addLocal("engine.keep-waiting", "Keep waiting");
    addLocal("language.start", "Start engine");
    addLocal("language.retry-selection", "Retry choosing saved world files");
    addLocal("language.refresh-saved-files", "Refresh saved world files");
    addLocal("language.retry-saved-files", "Retry reading saved world files");
    addLocal("language.retry-design-checks", "Retry design checks");
    addLocal("language.retry-preferences", "Retry saving engine settings");
    addLocal("language.problem-details", "Engine problem details");
    // Trust only lets Studio start `ae serve` for a site, which it shows the command of in the
    // language service dialog. It runs no command itself and changes no world.
    addLocal("language.trust", "Trust this site…");
    addLocal("language.forget-trust", "Remove trust for this site");
    addKeyedLocal("go.next-finding", "Next finding", "F8", "F8");
    addKeyedLocal("go.prev-finding", "Previous finding", "shift F8", "shift F8");
    addLocal("finding.open-line", "Open finding on current line");
    addLocal("finding.fix", "Apply finding fix");
    addKeyedLocal("finding.review-fixes", "Review fixes", "alt shift F8", "alt shift F8");
    addLocal("finding.apply-reviewed-fix", "Apply reviewed fix to working file");
    addLocal("finding.open-reviewed-source", "Open reviewed finding source");
    addLocal("finding.close-fix-review", "Close fix review");
    addLocal("finding.close", "Close finding");
    addLocal("finding.open-element", "Open finding for selected element");
    addLocal("finding.open-selected", "Open finding", "go to source");
    addLocal("finding.copy", "Copy finding", "code message location");
    // Move through the changes of a text diff. The diff binds these keys itself while it has focus.
    addKeyedLocal("diff.next-change", "Next change", "F7", "F7");
    addKeyedLocal("diff.prev-change", "Previous change", "shift F7", "shift F7");
    addKeyedLocal("go.back", "Back", "ctrl MINUS", "alt LEFT");
    addKeyedLocal("go.forward", "Forward", "ctrl shift MINUS", "alt RIGHT");

    addKeyedLocal("view.site", "Site", "meta 1", "alt 1");
    addLocal("go.newest-plan", "Show current plan");
    addLocal("go.newest-receipt", "Open newest applied change");
    addKeyedLocal("view.plan", "Plan", "meta 4", "alt 4");
    addLocal("view.material", "Material");
    // Local planning only: it saves design files and runs `ae plan`, never a server step, so it
    // may have a chord like the Create plan form's.
    addKeyedLocal(
        "plan.repeat", "Save and plan with last settings", "shift meta ENTER", "ctrl shift ENTER");
    // Run and Findings use Option with a digit on macOS. Elsewhere Alt with a digit already opens
    // task panes, so the drawer uses function key shortcuts.
    addKeyedLocal(
        "view.findings", "All findings", "alt 2", "ctrl shift F10", "all findings drawer");
    addKeyedLocal("view.inspector", "Inspector", "meta 2", "alt 2");
    // A per-site layout choice, from the View menu and the palette.
    addLocal("view.pin-inspector", "Pin Inspector on the right");
    // Selected while the Inspector follows the selection. Turning it off holds the element shown,
    // so caret moves leave it in place until a deliberate pick or this command again.
    addKeyedLocal(
        "view.inspector-follow",
        "Inspector follows selection",
        "shift meta 2",
        "ctrl alt shift 2",
        "hold keep pin element");
    addKeyedLocal("view.agent", "Agent", "meta 5", "alt 5");
    addKeyedLocal("view.3d", "Preview", "meta 7", "alt 7");
    addKeyedLocal("view.runs", "Run", "alt 1", "ctrl shift F9", "drawer output jobs");
    addLocal("view.tasks", "Background tasks");
    // No key of its own: the palette, the View menu and the rail reach it.
    addLocal("view.profile-panel", "Profile panel");
    addKeyedLocal("view.editor", "Editor", "meta 8", "alt 8");
    addKeyedLocal("view.soft-wrap-source", "Soft wrap", "alt meta W", "ctrl alt W");
    addKeyedLocal("view.review", "Review", "meta 3", "alt 3");
    // Stopping a command ends a process Studio started; it changes no world, so it may have a key.
    addKeyedLocal("run.cancel", "Stop selected run", "meta PERIOD", "alt PERIOD");
    addKeyedLocal("run.clear-finished", "Remove finished runs", "alt meta K", "ctrl alt K");
    addLocal("run.open-result", "Open run result");
    addLocal("run.show-stop", "Show where the survey stopped", "3d view place box");
    addLocal("run.copy-command", "Copy command", "ae command line");
    addKeyedLocal(
        "view.copy-position",
        "Copy position",
        "meta alt C",
        "ctrl alt C",
        "coordinates cell pointer xyz block location");
    addKeyedLocal("view.zoom-in", "Zoom in", "meta EQUALS", "ctrl EQUALS");
    addKeyedLocal("view.zoom-out", "Zoom out", "meta MINUS", "ctrl MINUS");
    addKeyedLocal("view.zoom-reset", "Fit to site", "meta 0", "ctrl 0");
    addLocal("view.nearest-design-layer", "Show nearest design layer");
    addLocal("view.nearest-changed-layer", "Show nearest changed layer");
    addLocal("view.overlay-layers", "Show or hide overlay layers…");
    addLocal("view.pick-overlay-item", "Pick an overlay item…");
    addLocal("view.pick-profile-marker", "Pick a profile marker…");
    // Frame selection had no keyboard path, so a builder who selected from the tree had to reach
    // for the pointer to bring the element into view. Shift is added to Find's keystroke because
    // plain letters type in the editor. Elsewhere Control+Shift+F floats the focused pane, so
    // Alt joins it there.
    addKeyedLocal(
        "view.show-selection",
        "Frame selection",
        "shift meta F",
        "ctrl alt shift F",
        "show in view zoom to element");
    // Show in view names a cutaway or hidden layer that keeps the selection out of sight; these
    // two lift it and put it back, with the camera, without the builder hunting for each setting.
    addLocal("view.reveal-selection", "Reveal selection");
    addLocal("view.restore-reveal", "Restore view");
    // The notice over the 3D view that names new elements offers these as its buttons.
    addLocal("view.show-new-elements", "Show the new elements");
    addLocal("view.dismiss-new-elements", "Dismiss the new elements notice");

    // The 3D view's camera. Plain letters would type in the editor, so these use Option or Alt.
    // The arrows take Control with Shift to orbit. To pan, macOS takes Option with Shift, because
    // Control with Option and an arrow belongs to its window tiling; elsewhere Alt with Shift moves
    // a pane, so pan keeps Control with Alt. Each works while the 3D view is on screen, from any
    // focus, and a text field that has the same key itself keeps it.
    addKeyedLocal("camera.orbit-left", "Orbit left", "ctrl shift LEFT", "ctrl shift LEFT");
    addKeyedLocal("camera.orbit-right", "Orbit right", "ctrl shift RIGHT", "ctrl shift RIGHT");
    addKeyedLocal("camera.orbit-up", "Orbit up", "ctrl shift UP", "ctrl shift UP");
    addKeyedLocal("camera.orbit-down", "Orbit down", "ctrl shift DOWN", "ctrl shift DOWN");
    addKeyedLocal("camera.pan-left", "Pan left", "alt shift LEFT", "ctrl alt LEFT");
    addKeyedLocal("camera.pan-right", "Pan right", "alt shift RIGHT", "ctrl alt RIGHT");
    addKeyedLocal("camera.pan-up", "Pan up", "alt shift UP", "ctrl alt UP");
    addKeyedLocal("camera.pan-down", "Pan down", "alt shift DOWN", "ctrl alt DOWN");
    addKeyedLocal("camera.zoom-in", "Move camera closer", "alt EQUALS", "alt EQUALS");
    addKeyedLocal("camera.zoom-out", "Move camera away", "alt MINUS", "alt MINUS");
    addKeyedLocal("camera.fly-forward", "Fly forward", "alt W", "alt W");
    addKeyedLocal("camera.fly-back", "Fly back", "alt S", "alt S");
    addKeyedLocal("camera.fly-left", "Fly left", "alt A", "alt A");
    addKeyedLocal("camera.fly-right", "Fly right", "alt D", "alt D");
    addKeyedLocal("camera.fly-up", "Fly up", "alt E", "alt E");
    addKeyedLocal("camera.fly-down", "Fly down", "alt Q", "alt Q");
    // Walking turns the camera about its eye. Escape also leaves it, from the 3D view itself.
    addKeyedLocal("camera.toggle-walk", "Walk in 3D", "alt Z", "alt Z", "walk first person eye");
    addKeyedLocal(
        "camera.walk-from-here",
        "Walk from here",
        "alt shift Z",
        "alt shift Z",
        "walk first person stand eye cell");
    addKeyedLocal(
        "camera.walk-inside-selection",
        "Walk inside selection",
        "alt meta V",
        "ctrl alt V",
        "walk first person interior room inside element");
    addKeyedLocal("camera.go-to", "Go to coordinates…", "alt meta G", "ctrl alt G");
    addKeyedLocal("camera.reset", "Reset camera", "alt HOME", "alt HOME");
    addKeyedLocal("camera.cut-above", "3D cutaway height…", "alt meta Y", "ctrl alt Y");
    addKeyedLocal("camera.cut-raise", "Raise 3D cutaway", "alt PAGE_UP", "alt PAGE_UP");
    addKeyedLocal("camera.cut-lower", "Lower 3D cutaway", "alt PAGE_DOWN", "alt PAGE_DOWN");
    addKeyedLocal("camera.cut-clear", "Clear 3D cutaway", "alt END", "alt END");
    addKeyedLocal(
        "camera.cut-selection",
        "Cut 3D cutaway to selection",
        "alt meta U",
        "ctrl alt U",
        "cutaway region open section selection footprint");
    addKeyedLocal(
        "camera.cut-section",
        "Cut 3D cutaway from this side",
        "alt meta B",
        "ctrl alt B",
        "cutaway region section side wall slice");
    // The camera of a saved render. Each move runs `ae render` into the render's own camera slot,
    // so
    // none of them touches a default image, the plan or a world. The keys are plain, and are bound
    // only to the focused render image, so they never reach the editor. The arrow keys belong to
    // the
    // grip nudges, so the moves take the letters that sit where the arrows would.
    addKeyedLocal("render.orbit-left", "Orbit left", "A", "A", "render camera rotate");
    addKeyedLocal("render.orbit-right", "Orbit right", "D", "D", "render camera rotate");
    addKeyedLocal("render.tilt-up", "Tilt up", "W", "W", "render camera");
    addKeyedLocal("render.tilt-down", "Tilt down", "S", "S", "render camera");
    addKeyedLocal("render.move-closer", "Move closer", "EQUALS", "EQUALS", "render camera zoom");
    addKeyedLocal("render.move-farther", "Move farther", "MINUS", "MINUS", "render camera zoom");
    addKeyedLocal("render.pan-left", "Pan left", "shift A", "shift A", "render camera shift");
    addKeyedLocal("render.pan-right", "Pan right", "shift D", "shift D", "render camera shift");
    addKeyedLocal("render.pan-forward", "Pan forward", "shift W", "shift W", "render camera shift");
    addKeyedLocal("render.pan-back", "Pan back", "shift S", "shift S", "render camera shift");
    addKeyedLocal("render.raise-target", "Raise target", "PAGE_UP", "PAGE_UP", "render camera");
    addKeyedLocal("render.lower-target", "Lower target", "PAGE_DOWN", "PAGE_DOWN", "render camera");
    addKeyedLocal("render.reset-camera", "Reset camera", "HOME", "HOME", "render camera default");
    // A kit's bay preview, whose keys are bound only while it has focus. The arrows nudge grips
    // and W, A, S and D move the Render camera, so this takes Shift with I, J, K and L.
    addKeyedLocal(
        "kit.switch-view",
        "Switch between grid and text",
        "shift meta G",
        "shift ctrl G",
        "kit aekit paint");
    // Each edits the text of the open kit and runs no command. The palette and the section list's
    // menu reach them from the keyboard.
    addLocal("kit.new-section", "New section…", "kit aekit add grid");
    addLocal("kit.duplicate-section", "Duplicate section…", "kit aekit copy wider");
    addLocal("kit.rename-section", "Rename section…", "kit aekit");
    addLocal("kit.delete-section", "Delete section…", "kit aekit remove");
    addLocal("kit.add-role", "Add role…", "kit aekit block paint");
    addKeyedLocal("kit.orbit-left", "Orbit kit preview left", "shift J", "shift J", "kit camera");
    addKeyedLocal("kit.orbit-right", "Orbit kit preview right", "shift L", "shift L", "kit camera");
    addKeyedLocal("kit.orbit-up", "Orbit kit preview up", "shift I", "shift I", "kit camera");
    addKeyedLocal("kit.orbit-down", "Orbit kit preview down", "shift K", "shift K", "kit camera");
    // Reads and writes only Studio's own per-site setting, so it has no `ae` command and no key of
    // its own; the command palette reaches it from the keyboard.
    addLocal("scene.choose-assets", "Choose asset archive…");
    addLocal("scene.dismiss-asset-hint", "Dismiss asset archive hint");
    addLocal("scene.clear-assets", "Remove asset archive selection");
    addLocal("scene.retry-preview", "Retry preview");
    addLocal("scene.retry-overlay", "Retry extension overlay");
    addLocal("scene.retry-edit", "Retry preview edit");
    addLocal("scene.finding-source", "Go to source");
    addLocal("scene.plan-cell-details", "Show planned cell details");
    addLocal("scene.open-blocking-finding", "Open finding blocking preview");
    addLocal("scene.go-to-solving-element", "Go to element that has the solve");
    addLocal("scene.cancel-loading", "Cancel loading");
    addLocal("scene.retry-loading", "Retry preview loading");
    addLocal("scene.loading-details", "Preview loading details");
    addLocal("scene.retry-renders", "Retry saved renders");
    addLocal("scene.render-details", "Show render load details");
    // The 3D view's two layers and its keyboard way to pick. They read Studio's own scene and
    // change nothing in a world, so they may have keys.
    addKeyedLocal(
        "scene.toggle-world",
        "Show or hide world",
        "alt meta 1",
        "ctrl alt 1",
        "world cells world layer");
    addKeyedLocal(
        "scene.toggle-design",
        "Show or hide design",
        "alt meta 2",
        "ctrl alt 2",
        "design cells design layer");
    addKeyedLocal(
        "scene.toggle-outlines",
        "Show or hide outlines",
        "alt meta O",
        "ctrl alt O",
        "element outlines outline layer outlines layer");
    // Preview modes only change the pane's state. The handler brings the pane forward first.
    addKeyedLocal("scene.mode-3d", "3D", "alt meta 6", "ctrl alt 6");
    addKeyedLocal("scene.mode-plan", "Top", "alt meta 7", "ctrl alt 7");
    addKeyedLocal("scene.mode-elevation", "Side", "alt meta 8", "ctrl alt 8");
    addKeyedLocal("scene.mode-profile", "Profile", "alt meta 9", "ctrl alt 9");
    addKeyedLocal("scene.toggle-see-through", "Show buried cells", "alt meta 0", "ctrl alt 0");
    addKeyedLocal(
        "scene.see-through-selection",
        "See through to selection",
        "shift alt meta B",
        "ctrl alt shift B");
    addKeyedLocal("scene.toggle-plan", "Show or hide plan changes", "alt meta 3", "ctrl alt 3");
    addKeyedLocal(
        "scene.show-before",
        "Show the world before the plan",
        "alt shift 1",
        "alt shift 1",
        "compare diff");
    addKeyedLocal(
        "scene.show-after",
        "Show the world after the plan",
        "alt shift 2",
        "alt shift 2",
        "compare diff");
    addKeyedLocal(
        "scene.show-split",
        "Split the view between before and after",
        "alt shift 3",
        "alt shift 3",
        "compare diff divider");
    // Tapped, this key changes sides. Held, it shows the other side for as long as it is down.
    addKeyedLocal("scene.flip-plan", "Flip between before and after", "F9", "F9", "compare diff");
    addKeyedLocal("scene.next-change", "Next change in 3D", "alt F7", "alt F7", "plan diff");
    addKeyedLocal(
        "scene.previous-change",
        "Previous change in 3D",
        "alt shift F7",
        "alt shift F7",
        "plan diff");
    addKeyedLocal(
        "scene.toggle-highlight",
        "Highlight changes in 3D",
        "alt shift 4",
        "alt shift 4",
        "diff marks fade dim world");
    addLocal("scene.close-comparison", "Close comparison", "plan diff before after");
    addKeyedLocal(
        "scene.toggle-findings", "Show or hide finding markers", "alt meta 4", "ctrl alt 4");
    addKeyedLocal("scene.show-finding", "Go to finding in 3D", "alt meta 5", "ctrl alt 5");
    addLocal("slice.toggle-world", "Show or hide world in Top and Side");
    addLocal("slice.toggle-write", showCells(CellRoleWords.WRITE), "writes");
    addLocal("slice.toggle-clear", showCells(CellRoleWords.CLEAR), "clears");
    addLocal("slice.toggle-adopt", showCells(CellRoleWords.ADOPT), "adopted");
    addLocal("slice.toggle-held", showCells(CellRoleWords.HELD), "held");
    addKeyedLocal(
        "slice.toggle-taken", showCells(CellRoleWords.TAKEN), "alt meta A", "ctrl alt A", "taken");
    addLocal("slice.toggle-conflict", showCells(CellRoleWords.CONFLICT), "conflicts");
    addLocal("slice.toggle-below", "Show or hide layer below in Top");
    addLocal("slice.reset-filters", "Reset Top and Side filters");
    addKeyedLocal("scene.mode-render", "Render", "alt meta I", "ctrl alt I");
    addKeyedLocal(
        "scene.select-at-target", "Select element at camera target", "alt ENTER", "alt ENTER");
    // These keys edit only the local design and are available only while a handle has focus.
    addKeyedLocal("handles.next", "Next grip", "TAB", "TAB");
    addKeyedLocal("handles.previous", "Previous grip", "shift TAB", "shift TAB");
    addKeyedLocal("handles.left", "Nudge grip toward negative X", "LEFT", "LEFT");
    addKeyedLocal("handles.right", "Nudge grip toward positive X", "RIGHT", "RIGHT");
    addKeyedLocal("handles.forward", "Nudge grip toward the top of the view", "UP", "UP");
    addKeyedLocal("handles.back", "Nudge grip toward the bottom of the view", "DOWN", "DOWN");
    addKeyedLocal("handles.up", "Nudge grip on the third axis", "shift UP", "shift UP");
    addKeyedLocal("handles.down", "Nudge grip back on the third axis", "shift DOWN", "shift DOWN");
    addKeyedLocal("handles.cancel", "Cancel grip drag", "ESCAPE", "ESCAPE");
    addLocal("handles.open-design-file", "Open design file for grips");
    addLocal("tools.select", "Select");
    addLocal("tools.draw", "Enter drawing coordinates…");
    addLocal("tools.draw-add", "Place point", HEIGHT_SEARCH);
    addLocal("tools.draw-height", "Set height", HEIGHT_SEARCH);
    addLocal("tools.draw-remove", "Back");
    addLocal("tools.raise-box-top", "Raise box top", HEIGHT_SEARCH);
    addLocal("tools.lower-box-top", "Lower box top", HEIGHT_SEARCH);
    addLocal("tools.raise-box-bottom", "Raise box bottom", HEIGHT_SEARCH);
    addLocal("tools.lower-box-bottom", "Lower box bottom", HEIGHT_SEARCH);
    addLocal("tools.scratch", "Create element…");
    addLocal("tools.coordinates", "Move point with coordinates…");
    addLocal("tools.insert", "Add point by coordinates…");
    addLocal("tools.remove", "Remove selected point");
    addLocal("tools.box", "Set tool corners…");
    addKeyedLocal("tools.pick", "Pick elements…", "alt shift P", "alt shift P");
    addLocal("tools.pick-selected", "Add selected element");
    addLocal("tools.pick-remove", "Remove selected elements");
    addKeyedLocal("tools.range", "Edit range…", "alt shift R", "alt shift R");
    addLocal("tools.stations", "Pick stations in view");
    addLocal("tools.station-next", "Next station");
    addLocal("tools.station-previous", "Previous station");
    addLocal("tools.station-set", "Set station");
    addKeyedLocal("tools.commit", "Finish drawing", "ENTER", "ENTER");
    addLocal("tools.cancel", "Cancel drawing");
    addLocal("tools.cancel-job", "Cancel tool job");
    addKeyedLocal("view.annotations", "Annotations", "meta 6", "alt 6");
    addLocal("scene.toggle-annotations", "Show or hide annotation pins");
    addLocal("annotations.toggle-through-terrain", "Show or hide pins behind terrain");
    addLocal("annotations.add-at", "Add annotation at coordinates…");
    addLocal("annotations.add-by-click", "Annotate on canvas");
    addLocal("annotations.add-box", "Annotate box on canvas");
    addLocal("annotations.copy", "Copy annotation with coordinates");
    addKeyedLocal(
        "annotations.frame",
        "Frame annotation in preview",
        "shift meta 6",
        "ctrl alt shift 6",
        "note show camera");
    addLocal("annotations.edit", "Edit annotation…");
    addLocal("annotations.relink", "Link to selected element");
    addLocal("file.add-example-design", "Add example design…");
    addLocal("annotations.remove", "Remove annotation");
    addLocal("annotations.mark-done", "Mark annotation done");
    addLocal("annotations.reopen", "Reopen annotation");
    addLocal("annotations.refresh", "Reload annotations");
    addLocal("view.theme-dark", "Dark");
    addLocal("view.theme-light", "Light");
    addLocal("view.theme-hc", "High contrast");
    addLocal("extensions.disable", "Disable extension…");
    addLocal("extensions.manage", "Manage extensions…");
    addLocal("extensions.retry", "Retry checking extensions");

    addKeyedNonWorldCommand(
        "plan.again",
        "Create plan…",
        "meta ENTER",
        "ctrl ENTER",
        "ae --json plan --snapshot {snapshot} --registry {registry}");
    addKeyedLocal(
        "plan.staging",
        "Change stage limit…",
        "alt shift ENTER",
        "alt shift ENTER",
        "plan staging create plan maximum cells per stage single stage");
    addKeyedNonWorldCommand(
        "plan.render",
        "Render…",
        "meta R",
        "ctrl R",
        "ae --json render {plan} --assets {assets} --view {view} --image {image}");
    addNonWorldCommand(
        "plan.note",
        "Record inspected renders…",
        "ae --json receipt note {plan} --by {who} --render {file}");
    addLocal("plan.compare", "Compare with another plan…", "compare plans");
    addLocal("plan.show-history", "Show applied changes", "plan history receipts rollback earlier");
    addLocal("plan.show-in-preview", "Show plan in preview", "before after compare cells");
    addLocal("plan.copy-id", "Copy plan id");
    addLocal("plan.retry-renders", "Retry saved renders");
    addLocal("plan.stop-render", "Stop render");
    addLocal("plan.retry-read", "Retry reading plan");
    addLocal("plan.cancel-materials", "Cancel counting materials");
    addLocal("plan.retry-materials", "Retry counting materials");
    addLocal("receipt.retry-read", "Retry reading applied change");

    addNonWorldCommand(
        "server.fetch-world", "Fetch world…", "ae --json fetch snapshot; ae --json fetch registry");
    addNonWorldCommand(
        "server.apply-dry-run",
        "Apply dry run…",
        "ae --json apply {plan} --dry-run --server {server} --servers {servers}");
    addWorldMutationCommand(
        "server.settle", "Settle world…", "ae --json world settle --servers {servers}");
    addWorldMutationCommand(
        "server.apply",
        "Apply plan…",
        "ae --json apply {plan} --servers {servers} --server {server}");
    addWorldMutationCommand(
        "server.rollback",
        "Roll back an applied change…",
        "ae rollback {receipt} --servers {servers} --server {server}");
    addNonWorldCommand(
        "server.check",
        "Check applied change against world…",
        "ae check {receipt} --snapshot {snapshot}");
    // Runs only the reads shown with the Apply or Roll back that finished, or the local checks
    // that followed them, so it has no chord of its own and never starts a write.
    addLocal("operation.verify", "Verify last operation");
    addLocal("server.recovery", "Inspect saved command results");
    addLocal("server.servers", "Servers…");
    addLocal("servers.add-server", "Add server…");
    addLocal("servers.edit-server", "Edit server…");
    addLocal("servers.add-site", "Add site to server…");

    // A proposal is the design file changes since a checkpoint, reviewed as one unit. None of these
    // runs an `ae` command or touches a world. Accept moves the checkpoint forward and may have a
    // key; reject puts the checkpoint's files back, discarding work, so it has none.
    addLocal("proposal.review", "Review changes");
    addLocal("proposal.review-files", "Review changed files");
    addLocal("proposal.open-kit", "Open proposed kits");
    addLocal("proposal.open-conflicting-file", "Open your edits");
    addLocal("proposal.togglePreview", "Switch between Before and Proposed");
    addLocal("proposal.refresh", "Refresh review");
    addLocal("checkpoint.save", "Save checkpoint");
    // Writes local files only after a dialog lists them, so it has no chord; the palette and the
    // Agent menu reach it.
    addLocal("checkpoint.recover", "Recover checkpoint…");
    // A single file or change is decided only in a review of the agent's changes, which are
    // already in the files. Their commands use the verbs of that review: Keep, as its buttons say,
    // and Undo, as the dialog the undo commands open says. "accept" stays a search word.
    addLocal("proposal.accept-file", "Keep selected file", "accept");
    addLocal("proposal.reject-file", "Undo selected file…");
    addKeyedLocal("proposal.accept", "Accept changes", "alt meta ENTER", "ctrl alt ENTER");
    addLocal("proposal.cancel-accept", "Cancel accept");
    addLocal("proposal.send-back", "Send back with comments");
    addLocal("proposal.reject", "Reject changes…");
    addLocal("proposal.undo-accept", "Undo last accepted edit", UNDO_SEARCH);
    // A change's own commands. No chord: Keep and Undo change files on disk, and the
    // comparison's buttons and the palette reach all four from the keyboard.
    addLocal("review.reveal-change", "Show change in preview");
    addLocal("review.accept-change", "Keep change", "accept");
    addLocal("review.reject-change", "Undo change…");
    addLocal("review.return-to-chat", "Return to conversation");
    addKeyedLocal("review.undo-keep", "Undo keep", "alt meta Z", "ctrl alt Z");
    addKeyedLocal("review.redo-keep", "Redo keep", "shift alt meta Z", "ctrl alt shift Z");
    addLocal("review.close-unchanged", "Close unchanged review", "finish review");
    // Writes only new copies, in a folder the review names, so it asks nothing first. It has no
    // chord, since it ends a review for good.
    addLocal("review.save-copies", "Save copies and close", "held kits");
    // A solver job's result goes through the same review. Previewing asks `ae serve` for the result
    // and applies its edit to the site's files under a checkpoint, and an accept then sends
    // `ae/job/discard`. It runs no `ae` command and touches no world, so it may have a key.
    addKeyedLocal("job.preview-result", "Preview job result…", "alt meta J", "ctrl alt J");

    addLocal("agent.start", "Connect agent");
    addLocal("agent.configure", "Set up agent…");
    addLocal("agent.stop", "Disconnect agent");
    // A new conversation only starts the agent over, which changes no file and no world.
    addKeyedLocal("agent.new-conversation", "New agent conversation", "alt meta N", "ctrl alt N");
    // Moving between messages only moves focus. Reject has a chord because it keeps files as they
    // are. Allow has none, so nothing the agent may do to the files is one stroke away.
    addKeyedLocal("agent.previous-message", "Previous message", "alt meta UP", "alt shift PAGE_UP");
    addKeyedLocal("agent.next-message", "Next message", "alt meta DOWN", "alt shift PAGE_DOWN");
    // The transcript row's menu offers these, and the palette reaches them for the row last
    // chosen. They only fill the clipboard. The command is named as the agent's, since the Run
    // pane's Copy command copies another one.
    addLocal("agent.copy-message", "Copy message", "agent transcript reply words clipboard");
    addLocal("agent.copy-command", "Copy agent command", "agent transcript tool call shell");
    // Choosing a model, thinking level or mode only changes how the agent answers the next
    // message. It changes no file and no world, so each may have a chord.
    addKeyedLocal("agent.choose-model", "Choose agent model…", "alt meta P", "ctrl alt P");
    addKeyedLocal(
        "agent.choose-thinking", "Choose agent thinking level…", "alt meta T", "ctrl alt T");
    addKeyedLocal("agent.choose-mode", "Choose agent mode…", "alt meta E", "ctrl alt E");
    // These two only show words in a dialog, so they need no chord: the Agent menu, the palette and
    // the options menu of the pane reach them by keyboard.
    addLocal("agent.about-turns", "About agent turns");
    addLocal("agent.show-sent", "What Studio sends");
    addLocal("agent.send", "Send agent message");
    addLocal("agent.retry-review-send", "Retry sending review comments");
    addLocal("agent.dismiss-review-send", "Dismiss unsent review comments");
    addLocal("agent.attach-annotation", "Attach annotation");
    addLocal("agent.remove-annotation", "Remove attached annotation");
    addLocal("agent.cancel", "Stop agent turn");
    addLocal("agent.check-receipts", "Retry checking what the agent applied");
    register(
        new StudioAction(
            "agent.allow",
            "Allow agent command once",
            null,
            null,
            null,
            StudioAction.WorldEffect.MUTATES_WORLD));
    // Always allow adds a rule that lets later requests like this one run unasked, so it has no
    // chord for the same reason, and it counts as a world change for the same one.
    register(
        new StudioAction(
            "agent.allow-always",
            "Always allow agent request for this session",
            null,
            null,
            null,
            StudioAction.WorldEffect.MUTATES_WORLD));
    addKeyedLocal("agent.reject", "Reject agent command once", "alt meta X", "ctrl alt X");

    addLocal("demo.ready", "Engine ready");
    addLocal("demo.paused", "Design checks paused");
    addLocal("demo.reloading", "Components loading");
    addLocal("demo.stopped", "Engine stopped");

    addKeyedLocal("window.close", "Close window", "shift meta W", "alt F4");
    addKeyedLocal("window.minimize", "Minimize", "meta M", null);
    addLocal("window.zoom", "Zoom");
    addKeyedLocal("window.full-screen", "Enter full screen", "ctrl meta F", null);
    addLocal("window.next", "Next window");
    addKeyedLocal(
        "window.welcome", "Welcome to Assembly Studio", "shift meta 1", "ctrl alt shift 1");
    addLocal("window.bring-all-to-front", "Bring all to front");
    addKeyedLocal("window.reset-layout", "Reset layout", "ctrl alt shift 0", "ctrl alt shift 0");
    // Open resize mode from the palette or Window menu. Once active, it handles Tab, the arrows,
    // Return and Escape directly.
    addLocal("window.resize-panes", "Resize panes…");
    addKeyedLocal(
        "help.keymap", "Keyboard shortcuts…", "shift meta K", "ctrl shift K", "keymap keys");
    addLocal(
        "help.view-controls",
        "Mouse and trackpad controls…",
        "camera orbit pan zoom rotate turn pinch scroll drag pointer");
    addLocal("help.findings", "Finding documentation");
    addLocal("help.engine", "Engine documentation");
    addLocal("help.about", "About Assembly Studio");
  }

  private Actions() {}

  public static String designUndoHint() {
    return StudioAction.MAC ? "Undo with Command Z." : "Undo with Ctrl Z.";
  }

  private static String showCells(String role) {
    return "Show or hide " + CellRoleWords.inSentence(role) + " in Top and Side";
  }

  /// Registers an action with no keystroke that runs no `ae` command.
  private static void addLocal(String id, String name) {
    register(new StudioAction(id, name, null, null, null, StudioAction.WorldEffect.NONE));
  }

  private static void addLocal(String id, String name, String keywords) {
    addKeyedLocal(id, name, null, null, keywords);
  }

  /// Registers an action with keystrokes that runs no `ae` command. Either keystroke may be null
  /// when the platform has none.
  private static void addKeyedLocal(
      String id, String name, @Nullable String mac, @Nullable String other) {
    register(new StudioAction(id, name, mac, other, null, StudioAction.WorldEffect.NONE));
  }

  private static void addKeyedLocal(
      String id, String name, @Nullable String mac, @Nullable String other, String keywords) {
    register(new StudioAction(id, name, mac, other, null, StudioAction.WorldEffect.NONE, keywords));
  }

  /// Registers an action with no keystroke that runs an `ae` command.
  private static void addNonWorldCommand(String id, String name, String command) {
    register(new StudioAction(id, name, null, null, command, StudioAction.WorldEffect.NONE));
  }

  /// Registers an action with keystrokes that runs an `ae` command.
  private static void addKeyedNonWorldCommand(
      String id, String name, String mac, String other, String command) {
    register(new StudioAction(id, name, mac, other, command, StudioAction.WorldEffect.NONE));
  }

  private static void addWorldMutationCommand(String id, String name, String command) {
    register(
        new StudioAction(id, name, null, null, command, StudioAction.WorldEffect.MUTATES_WORLD));
  }

  static void register(Map<String, StudioAction> actions, StudioAction action) {
    validateShortcutPolicy(action);
    if (actions.containsKey(action.id())) {
      throw new IllegalStateException("duplicate action id: " + action.id());
    }
    var mac = parseKeyStroke(action.mac(), action.id());
    var other = parseKeyStroke(action.other(), action.id());
    for (var registered : actions.values()) {
      if (usesKeystroke(mac, registered.id(), registered.mac(), MAC_PALETTE_ALTERNATE)) {
        throw new IllegalStateException(
            "duplicate macOS keystroke for " + action.id() + " and " + registered.id());
      }
      if (usesKeystroke(other, registered.id(), registered.other(), OTHER_PALETTE_ALTERNATE)) {
        throw new IllegalStateException(
            "duplicate non-macOS keystroke for " + action.id() + " and " + registered.id());
      }
    }
    actions.put(action.id(), action);
  }

  private static void validateShortcutPolicy(StudioAction action) {
    if (action.mac() == null && action.other() == null) return;
    if (action.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD) {
      throw new IllegalStateException("a world-mutating action has no key: " + action.id());
    }
    if (action.id().startsWith(SERVER_PREFIX) || action.id().startsWith("servers.")) {
      throw new IllegalStateException("a command that reaches a server has no key: " + action.id());
    }
  }

  private static boolean usesKeystroke(
      @Nullable KeyStroke key,
      String registeredId,
      @Nullable String primary,
      String paletteAlternate) {
    return key != null
        && (key.equals(parseKeyStroke(primary, registeredId))
            || registeredId.equals(PALETTE)
                && key.equals(parseKeyStroke(paletteAlternate, PALETTE)));
  }

  static List<KeyStroke> shortcuts(StudioAction action) {
    var primary = action.keyStroke();
    if (action.id().equals(PALETTE)) {
      return List.of(
          primary,
          parseKeyStroke(
              StudioAction.MAC ? MAC_PALETTE_ALTERNATE : OTHER_PALETTE_ALTERNATE, PALETTE));
    }
    return primary == null ? List.of() : List.of(primary);
  }

  /// A copy of the built-in registry, for [SiteActions] to run the registration rules over both
  /// layers at once.
  static Map<String, StudioAction> registered() {
    return new LinkedHashMap<>(ALL);
  }

  private static @Nullable KeyStroke parseKeyStroke(@Nullable String spec, String id) {
    if (spec == null) {
      return null;
    }
    var keyStroke = KeyStroke.getKeyStroke(spec);
    if (keyStroke == null) {
      throw new IllegalStateException("bad keystroke " + spec + " for " + id);
    }
    return keyStroke;
  }

  /// The action with this id.
  ///
  /// @throws IllegalArgumentException if no action has the id
  public static StudioAction get(String id) {
    var action = ALL.get(id);
    if (action == null) {
      throw new IllegalArgumentException("no action " + id);
    }
    return action;
  }

  /// Whether this id belongs to the fixed registry, independent of a window's layer.
  public static boolean has(String id) {
    return ALL.containsKey(id);
  }

  /// Every action, in the order the registry lists them. The list is a copy.
  public static List<StudioAction> all() {
    return List.copyOf(ALL.values());
  }

  /// A mode-specific command has no useful destination in the other kind of site.
  static boolean visible(String id, boolean demo) {
    if (id.startsWith("demo.")) return demo;
    if (!demo) return true;
    if (id.startsWith("agent.")
        || id.startsWith("proposal.")
        || id.startsWith("review.")
        // A demo has no kit file of its own to make or change.
        || id.startsWith("kit.")
        || id.equals("job.preview-result")) return false;
    return switch (id) {
      case "file.open-plan",
          "file.open-kit",
          "file.new-design",
          "finding.move-block",
          "file.dismiss-move-notice",
          "finding.review-fixes",
          "finding.apply-reviewed-fix",
          "finding.open-reviewed-source",
          "finding.close-fix-review",
          "file.refresh-site",
          "edit.check-format",
          "edit.format",
          "edit.complete",
          "edit.format-document",
          "go.definition",
          "go.references",
          "go.hover",
          "scene.retry-preview",
          "scene.choose-assets",
          "scene.dismiss-asset-hint",
          "scene.clear-assets",
          "scene.toggle-world",
          "scene.toggle-design",
          "scene.select-at-target",
          "plan.again",
          "plan.staging",
          "plan.render",
          "plan.note",
          "plan.compare",
          "plan.retry-renders",
          "plan.stop-render",
          "plan.retry-read",
          "plan.cancel-materials",
          "plan.retry-materials",
          "receipt.retry-read",
          "language.choose-engine",
          "language.use-default-engine",
          "engine.connection",
          "language.restart",
          "language.disconnect",
          "language.trust",
          "language.forget-trust",
          "server.fetch-world",
          "server.settle",
          "server.apply-dry-run",
          "server.apply",
          "server.rollback",
          "server.check",
          "server.recovery",
          "servers.add-server",
          "servers.edit-server",
          "servers.add-site",
          "extensions.disable",
          "extensions.manage",
          "extensions.retry",
          "annotations.add-at",
          "annotations.add-by-click",
          "annotations.add-box",
          "annotations.copy",
          "annotations.edit",
          "annotations.relink",
          "annotations.remove",
          "annotations.mark-done",
          "annotations.reopen" ->
          false;
      default -> true;
    };
  }

  private static void register(StudioAction action) {
    register(ALL, action);
  }
}
