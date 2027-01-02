package org.assemblyengine.studio.workspace.preview;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCellFiles;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.FindingLayer;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.PlanLayer;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.jspecify.annotations.Nullable;

/// The plan and finding layers of the 3D view, joined to the rest of the workspace: the plan chosen
/// in Plans, the findings the list shows, a click on a finding's marker and the camera.
///
/// The layers draw over any scene, so a demo site's built-in scene and a local site's tiles share
/// this. Everything here runs on the event thread. The plan's cell files are read, and the boxes
/// built, on the plan layer's own thread; a plan chosen after another supersedes it, and the answer
/// for the first is dropped.
///
/// Findings are marked by their position in the list the panel last showed, so the ids a click
/// returns mean that list and no other, and a click on a marker of a list that has since changed
/// selects nothing.
public final class SceneMarks {
  // The camera looks at a plan from this many times its longer side, and never from nearer than
  // this many blocks.
  private static final double FRAMING_SPAN = 1.2;
  private static final double MIN_FRAMING_BLOCKS = 32;

  // How near the camera gets to a finding, in blocks.
  private static final double FINDING_DISTANCE = 24;
  private static final String PLAN_PROBLEM = "plan-cells";
  private static final String FINDING_PROBLEM = "scene-finding";
  private static final String FINDING_SOURCE = "scene.finding-source";
  private static final String SHOW_PLAN = "view.plan";

  private final View3dPane pane;
  private final PlanLayer plan;
  private final FindingLayer markers;
  private Predicate<Finding> select = finding -> false;
  private @Nullable Runnable showFindings;
  private @Nullable Consumer<Finding> goToSource;
  private @Nullable Finding sourceFinding;
  private List<Finding> shown = List.of();
  private List<Finding> listed = List.of();
  private @Nullable Finding unlisted;
  // Whether a selection in the list came from a click on a marker, which does not move the camera.
  private boolean clicking;
  private PlanLayer.@Nullable State framed;
  private PlanLayer.@Nullable State failedPlan;
  private @Nullable PlanLoad planLoad;
  // The digest of the world snapshot the scene draws, or null when it is not known.
  private @Nullable String drawnFrom;
  private @Nullable Runnable showPlan;
  // The last plan put on show, kept while none is.
  private @Nullable String lastPlan;
  // What a review of a proposal says about the cells it draws, or null.
  private @Nullable String reviewText;
  // A verified build whose world the scene has yet to draw.
  private @Nullable Built awaited;
  // The last verified build whose comparison was left, so that a second check of it leaves a
  // comparison opened since alone.
  private @Nullable Built left;
  // The plan whose comparison a verified build switched off, until the layer is switched again.
  private @Nullable String putAway;
  private Consumer<@Nullable String> putAwayChanged = id -> {};
  private Consumer<String> openPlan = id -> {};
  private boolean closed;

  private record Built(String plan, String world) {}

  private static final class PlanLoad {
    final SiteScope scope;
    final String id;
    // The digest of the world snapshot the plan was made from, or null when it is not known.
    final @Nullable String madeFrom;
    final boolean worldIsBefore;
    volatile boolean retryable;

    PlanLoad(SiteScope scope, String id, @Nullable String madeFrom, boolean worldIsBefore) {
      this.scope = scope;
      this.id = id;
      this.madeFrom = madeFrom;
      this.worldIsBefore = worldIsBefore;
    }
  }

  public SceneMarks(View3dPane pane, LayeredScene scene) {
    this.pane = pane;
    this.plan = scene.plan();
    this.markers = scene.findings();
    scene.onChange(() -> SwingUtilities.invokeLater(this::note));
    pane.onPickClaim(this::claim, markers::isBuilding);
  }

  /// Chooses how a click on a finding's marker selects that finding in the list. The answer says
  /// whether the finding was found there.
  public void onSelect(Predicate<Finding> selector) {
    select = selector;
  }

  public void onFindingActions(Runnable showFindings, Consumer<Finding> goToSource) {
    this.showFindings = showFindings;
    this.goToSource = goToSource;
  }

  public void onShowPlan(Runnable action) {
    showPlan = action;
  }

  /// Takes the plan whose comparison is switched on again after the layer has let the plan go.
  public void onPlanWanted(Consumer<String> open) {
    openPlan = open;
  }

  /// Tells `listener` which plan's comparison a verified build has switched off, or null once the
  /// layer has been switched again.
  public void onPutAway(Consumer<@Nullable String> listener) {
    putAwayChanged = listener;
  }

  public @Nullable String findingSourceUnavailable() {
    return sourceFinding == null ? "No preview finding has a source to go to." : null;
  }

  public void goToFindingSource() {
    var finding = sourceFinding;
    // A source finding is only remembered while there is an action to go to it.
    if (finding != null) Objects.requireNonNull(goToSource).accept(finding);
  }

  public void sourceOpened(Finding finding) {
    // Keep the link and its focus while the source is being read, including if the read fails.
    if (finding.equals(sourceFinding)) clearFindingProblem();
  }

  /// A conflict can have a source while its preview cells are still being read. The workspace
  /// presents the conflict outcome, and the palette can use this target as soon as it is known.
  public void rememberConflictSource(Finding finding) {
    clearFindingProblem();
    rememberSource(finding);
  }

  private boolean rememberSource(Finding finding) {
    if (goToSource == null || DiagnosticLocation.fromFinding(finding).isEmpty()) return false;
    sourceFinding = finding;
    return true;
  }

  private void showSourceAction(Finding finding, String message, String details) {
    if (rememberSource(finding)) {
      pane.noticeAction(message, "Go to source", FINDING_SOURCE, this::goToFindingSource, details);
    } else if (details != null) {
      pane.showPreviewProblem(
          FINDING_PROBLEM, new TileStreamer.PreviewProgress(message, 0, 0, details, null, null));
    } else pane.notice(message);
  }

  private void clearFindingProblem() {
    pane.showPreviewProblem(FINDING_PROBLEM, null);
    pane.clearNoticeAction(FINDING_SOURCE);
    sourceFinding = null;
  }

  // ---- plan ----

  /// Draws the world before and after the plan `id` of the site at `site`, replacing the last plan.
  ///
  /// @param madeFrom the digest of the world snapshot the plan was made from, or null when it is
  ///   not known
  public void showPlan(Path site, String id, @Nullable String madeFrom) {
    showPlan(SiteScope.legacy(site), id, madeFrom);
  }

  public void showPlan(SiteScope scope, String id, @Nullable String madeFrom) {
    if (closed) return;
    // A report about the last plan's cells says nothing about this one's.
    if (lastPlan != null && !lastPlan.equals(id)) forgetUnlisted();
    lastPlan = id;
    // A build switched the layer off for its own plan. Another plan has not been built.
    if (putAway != null && !putAway.equals(id)) {
      plan.setVisible(true);
      putAway(null);
    }
    var load = new PlanLoad(scope, id, madeFrom, isDrawn(madeFrom));
    planLoad = load;
    plan.load(label(id), () -> read(load));
    note();
  }

  /// The scene now draws the world snapshot with the digest `snapshot`, or one Studio does not know
  /// for null. An open plan is drawn again when that changes what its Before can show.
  public void worldSnapshot(@Nullable String snapshot) {
    // A report's cells are what an earlier read of the world held.
    if (!Objects.equals(snapshot, drawnFrom)) forgetUnlisted();
    drawnFrom = snapshot;
    var open = planLoad;
    if (open != null && open.worldIsBefore != isDrawn(open.madeFrom))
      showPlan(open.scope, open.id, open.madeFrom);
  }

  /// Whether the scene's world is the one a plan was made from. It is taken to be unless Studio
  /// knows both snapshots and they differ, as the Plan pane judges it.
  private boolean isDrawn(@Nullable String madeFrom) {
    return madeFrom == null || drawnFrom == null || madeFrom.equals(drawnFrom);
  }

  /// Why the 3D view has no way to what the plan `id` changes of `element`, or null when it has one
  /// or the layer holds another plan's cells.
  public @Nullable String elementUnavailable(@Nullable String id, @Nullable String element) {
    return planLoad != null && planLoad.id.equals(id)
        ? pane.planChanges().elementUnavailable(element)
        : null;
  }

  /// The plan `id`, or something other than a plan for null, was chosen. Another plan still being
  /// read for the layer is left, which stops the read. One already drawn stays until it is
  /// replaced, and so does the read while something that is not a plan is chosen, since the preview
  /// goes on showing the plan.
  public void chosen(@Nullable String id) {
    var open = planLoad;
    if (id != null && open != null && !open.id.equals(id) && plan.state() == null) clearPlan();
  }

  /// Draws no plan, as when none is selected.
  public void clearPlan() {
    if (closed) return;
    plan.clear();
    framed = null;
    planLoad = null;
    note();
  }

  private static String label(String id) {
    return id.length() > 10 ? id.substring(0, 10) : id;
  }

  private static PlanLayer.Loaded read(PlanLoad load) {
    var world = load.scope.world();
    var read =
        world == null
            ? PlanCellFiles.read(load.scope.root().resolve(".ae/plans").resolve(load.id))
            : PlanCellFiles.read(world, load.id);
    load.retryable = read.status() == PlanCellFiles.Status.UNREADABLE;
    if (read.status() != PlanCellFiles.Status.AVAILABLE)
      return PlanLayer.Loaded.failed(read.reason());
    return new PlanLayer.Loaded(read.cells(), read.truncated(), load.worldIsBefore, null);
  }

  /// Shows or hides the plan's cells and the finding markers, as a remembered view has them.
  void restoreLayers(boolean planShown, boolean findingsShown) {
    if (closed) return;
    awaited = null;
    putAway(null);
    plan.setVisible(planShown);
    markers.setVisible(findingsShown);
    note();
  }

  /// Whether the plan's cells are shown.
  public boolean planVisible() {
    return plan.isVisible();
  }

  /// Whether the view to remember has the plan's cells shown. A verified build switching them off
  /// is not a choice to keep for next time.
  boolean planRemembered() {
    return plan.isVisible() || putAway != null;
  }

  /// Whether the finding markers are shown.
  public boolean findingsVisible() {
    return markers.isVisible();
  }

  /// Shows or hides the plan's cells.
  public void togglePlan() {
    var wanted = putAway;
    awaited = null;
    putAway(null);
    plan.setVisible(!plan.isVisible());
    note();
    // What a build switched off can outlast the plan the layer held, and an empty layer compares
    // nothing, so that plan is opened again.
    if (wanted != null && (planLoad == null || !planLoad.id.equals(wanted)))
      openPlan.accept(wanted);
  }

  /// Takes where the check of an Apply or Roll back stands. An Apply that checked out ends the
  /// comparison once the scene draws the world that was checked. A Roll back brings it back.
  public void buildChecked(OperationFollowThrough.State state) {
    var operation = state.operation();
    var id = operation.plan();
    var world = SiteArtifacts.digest(state.snapshot());
    awaited = null;
    if (!operation.apply()) {
      rolledBack(id);
      return;
    }
    if (state.phase() != OperationFollowThrough.Phase.MATCH) return;
    if (id == null || world == null) return;
    var built = new Built(id, world);
    if (!built.equals(left)) awaited = built;
  }

  /// A rolled back plan can be built again, so what its build switched off comes back. A layer a
  /// person switched off themselves is not in that state and stays off.
  private void rolledBack(@Nullable String id) {
    // The same build made again reaches the same world, and is to be left again.
    if (left != null && left.plan().equals(id)) left = null;
    if (putAway == null || !putAway.equals(id)) return;
    plan.setVisible(true);
    putAway(null);
    note();
  }

  /// The scene has drawn the world snapshot with the digest `world`.
  public void worldDrawn(String world) {
    var built = awaited;
    if (closed || built == null || !built.world().equals(world)) return;
    awaited = null;
    var open = planLoad;
    if (!plan.isVisible() || open == null || !open.id.equals(built.plan())) return;
    left = built;
    closeComparison();
  }

  /// Takes the comparison of the plan the view holds off it, and no other: the next plan opened is
  /// drawn, and this one can be shown again.
  public void closeComparison() {
    var open = planLoad;
    if (!plan.isVisible() || open == null) return;
    plan.setVisible(false);
    putAway(open.id);
    note();
  }

  /// Why there is no comparison to close, or null.
  public @Nullable String closeComparisonUnavailable() {
    return plan.isVisible() && planLoad != null ? null : "No comparison is open.";
  }

  private void putAway(@Nullable String id) {
    if (Objects.equals(id, putAway)) return;
    putAway = id;
    putAwayChanged.accept(id);
  }

  // ---- review ----

  /// Adds a review's words to the readout, or takes them away for null.
  public void reviewNote(@Nullable String text) {
    reviewText = text;
    note();
  }

  // ---- findings ----

  /// Marks the cells of the findings the list shows, replacing the last list's markers.
  public void findingsShown(List<Finding> next) {
    if (closed) return;
    if (sourceFinding != null && !next.contains(sourceFinding)) clearFindingProblem();
    listed = List.copyOf(next);
    mark();
  }

  /// A command's report can show a finding that the list doesn't hold. It is marked beside the
  /// listed ones until another finding is shown or selected, the selection is cleared, or
  /// [#forgetUnlisted] says it is out of date.
  private void markAlso(@Nullable Finding finding) {
    unlisted = finding;
    mark();
  }

  /// Takes away the marker a report added. Call it when what the report said may no longer hold.
  public void forgetUnlisted() {
    if (!closed && unlisted != null) markAlso(null);
  }

  private void mark() {
    var all = new ArrayList<>(listed);
    if (unlisted != null && !all.contains(unlisted)) all.add(unlisted);
    shown = List.copyOf(all);
    var list = new ArrayList<FindingLayer.Marker>();
    for (int i = 0; i < shown.size(); i++) {
      if (!isMarked(shown.get(i))) continue;
      var cells = shown.get(i).cells().cells();
      list.add(
          new FindingLayer.Marker(
              i,
              shown.get(i).severity(),
              cells.stream().map(c -> new FindingLayer.Cell(c.x(), c.y(), c.z())).toList()));
    }
    markers.show(list);
    note();
  }

  // A pending solve is not a finding, so it leaves no finding marker.
  private static boolean isMarked(Finding finding) {
    return !finding.cells().isEmpty() && !Findings.NEEDS_SOLVE.equals(finding.severity());
  }

  /// Shows or hides the markers.
  public void toggleFindings() {
    markers.setVisible(!markers.isVisible());
    note();
  }

  /// Takes a click that lands on a marker, selecting its finding in the list. A click elsewhere is
  /// left to the design layer.
  private boolean claim(Ray ray) {
    if (closed) return false;
    var id = markers.pick(ray, pane.cutRegion());
    if (id.isEmpty() || id.get() >= shown.size()) return false;
    clearFindingProblem();
    var finding = shown.get(id.get());
    clicking = true;
    try {
      if (finding.equals(unlisted) || select.test(finding)) pane.pickNote(describe(finding));
      else
        showSourceAction(
            finding, "This finding is no longer in the list.", findingDetails(finding));
    } finally {
      clicking = false;
    }
    return true;
  }

  static String describe(Finding finding) {
    var cell = finding.cells().cells().getFirst();
    var at = "Finding at X " + cell.x() + ", Y " + cell.y() + ", Z " + cell.z() + ".";
    var unlisted = finding.cells().unlisted();
    return unlisted.isEmpty() ? at : at + " " + unlisted;
  }

  private static String findingDetails(Finding finding) {
    return finding.code() + ": " + finding.message();
  }

  /// A finding was selected in the list. When the markers are shown and it has cells, the camera
  /// moves to it, unless the selection came from a click on its marker.
  public void findingSelected(@Nullable Finding finding) {
    if (closed || clicking) return;
    clearFindingProblem();
    if (!Objects.equals(finding, unlisted)) forgetUnlisted();
    if (finding == null) return;
    if (!markers.isVisible() || finding.cells().isEmpty()) return;
    lookAt(finding);
  }

  /// Frames all the cells the engine listed and makes the finding layer visible.
  ///
  /// @return whether the camera moved
  public boolean showFinding(@Nullable Finding finding, Consumer<String> status) {
    clearFindingProblem();
    if (finding == null) {
      String message = "Select a finding before showing it in 3D.";
      var findingsAction = showFindings;
      if (findingsAction == null) status.accept(message);
      else
        pane.noticeAction(
            message,
            "All findings",
            "view.findings",
            () -> {
              pane.clearNoticeAction("view.findings");
              findingsAction.run();
            });
      return false;
    }
    if (finding.cells().isEmpty()) {
      showSourceAction(finding, "This finding doesn’t name a world cell.", findingDetails(finding));
      return false;
    }
    pane.setMode(ViewMode.SCENE);
    markers.setVisible(true);
    var extra = listed.contains(finding) ? null : finding;
    if (!Objects.equals(extra, unlisted)) markAlso(extra);
    var cells = finding.cells().cells();
    int[] low = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
    int[] high = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
    for (var cell : cells) {
      low[0] = Math.min(low[0], cell.x());
      low[1] = Math.min(low[1], cell.y());
      low[2] = Math.min(low[2], cell.z());
      high[0] = Math.max(high[0], cell.x());
      high[1] = Math.max(high[1], cell.y());
      high[2] = Math.max(high[2], cell.z());
    }
    pane.frameFinding(new SliceSource.Extent(low[0], low[1], low[2], high[0], high[1], high[2]));
    // What is framed and marked is only what the engine listed.
    var unlisted = finding.cells().unlisted();
    if (!unlisted.isEmpty())
      status.accept(
          "Showing " + cells.size() + (cells.size() == 1 ? " cell. " : " cells. ") + unlisted);
    note();
    return true;
  }

  private void lookAt(Finding finding) {
    var cell = finding.cells().cells().getFirst();
    // The cell's middle, from near enough that a single cell is not a speck.
    var base = pane.framingCamera();
    pane.goToPlace(
        new Camera(
            cell.x() + 0.5,
            cell.y() + 0.5,
            cell.z() + 0.5,
            base.yaw(),
            base.pitch(),
            Math.min(base.distance(), FINDING_DISTANCE)));
  }

  // ---- readout and framing ----

  /// Says what the layers show on the readout and, once, frames a plan that has just been read when
  /// the user has not moved the camera.
  private void note() {
    if (closed) return;
    var parts = new ArrayList<String>();
    var state = plan.state();
    var failed = state != null && state.failure() != null && plan.isVisible() ? state : null;
    updatePlanFailure(failed);
    pane.planChanges().show(state, plan.isVisible());
    if (state != null) {
      if (state.failure() == null) parts.add(planCaption(state));
      if (!plan.isVisible()) parts.add("Hiding the plan.");
      frameNewPlan(state);
    }
    var findings = findingCaption();
    if (findings != null) parts.add(findings);
    if (reviewText != null) parts.add(reviewText);
    pane.layerNote(parts.isEmpty() ? null : String.join(" ", parts));
  }

  private static String planCaption(PlanLayer.State state) {
    boolean nothing = state.extent() == null && !state.truncated();
    if (nothing) return "This plan changes no cells.";
    var text = "Plan " + state.plan() + ": ";
    // Counts of the cells that were read are not the plan's, so they are said to be of those.
    if (state.truncated())
      text +=
          String.format(
              Locale.ROOT,
              "only the first %,d changed cells are drawn, and the plan has more. Of those drawn: ",
              state.added() + state.replaced() + state.removed());
    text += counts(state);
    if (!state.worldIsBefore())
      text += " It was made from another world snapshot, so Before shows the blocks it recorded.";
    return state.drawnInFull() ? text : text + " Some changed cells are not drawn.";
  }

  /// How many cells the plan changes in each way, leaving out the ways it changes none.
  private static String counts(PlanLayer.State state) {
    var counts = new ArrayList<String>();
    if (state.added() > 0) counts.add(String.format(Locale.ROOT, "%,d added", state.added()));
    if (state.replaced() > 0)
      counts.add(String.format(Locale.ROOT, "%,d replaced", state.replaced()));
    if (state.removed() > 0) counts.add(String.format(Locale.ROOT, "%,d removed", state.removed()));
    return String.join(", ", counts) + ".";
  }

  private @Nullable String findingCaption() {
    if (!markers.isVisible()) return "Finding markers are hidden.";
    int count = markers.count();
    if (count == 0) return null;
    var text = count + (count == 1 ? " finding" : " findings") + " marked.";
    // Cells the layer had no room for, and cells the engine counted and did not list.
    long unmarked =
        markers.omitted()
            + shown.stream()
                .filter(SceneMarks::isMarked)
                .mapToLong(finding -> finding.cells().omitted())
                .sum();
    if (unmarked == 0) return text;
    return text
        + (unmarked == 1
            ? " 1 cell has no marker."
            : String.format(Locale.ROOT, " %,d cells have no marker.", unmarked));
  }

  private void frameNewPlan(PlanLayer.State state) {
    if (state == framed || state.extent() == null) return;
    // Record the frame before moving the camera, since listeners may refresh the readout.
    framed = state;
    frame(state.extent());
  }

  private void updatePlanFailure(PlanLayer.@Nullable State failed) {
    if (failed == failedPlan) return;
    failedPlan = failed;
    pane.clearNoticeAction(SHOW_PLAN);
    pane.showPreviewProblem(PLAN_PROBLEM, null);
    if (failed == null) return;
    String message = "Studio couldn’t show cells for plan " + failed.plan() + ".";
    var load = planLoad;
    if (load != null && load.retryable) {
      pane.showPreviewProblem(
          PLAN_PROBLEM,
          new TileStreamer.PreviewProgress(
              message,
              0,
              0,
              failed.failure(),
              null,
              () -> showPlan(load.scope, load.id, load.madeFrom)));
    } else if (showPlan != null)
      pane.noticeAction(message, "Show Plan", SHOW_PLAN, showPlan, failed.failure());
    else
      pane.showPreviewProblem(
          PLAN_PROBLEM,
          new TileStreamer.PreviewProgress(message, 0, 0, failed.failure(), null, null));
  }

  private void frame(SliceSource.Extent extent) {
    double spanX = extent.maxX() - extent.minX() + 1;
    double spanZ = extent.maxZ() - extent.minZ() + 1;
    var base = pane.framingCamera();
    pane.frameCamera(
        new Camera(
            (extent.minX() + extent.maxX() + 1) / 2.0,
            (extent.minY() + extent.maxY() + 1) / 2.0,
            (extent.minZ() + extent.maxZ() + 1) / 2.0,
            base.yaw(),
            base.pitch(),
            Math.max(MIN_FRAMING_BLOCKS, FRAMING_SPAN * Math.max(spanX, spanZ))));
  }

  /// Ends the layers' work with the workspace.
  public void close() {
    closed = true;
  }
}
