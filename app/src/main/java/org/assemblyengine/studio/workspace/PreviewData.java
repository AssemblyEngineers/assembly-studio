package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.schematic.SchematicView.RevealResult;

/// Bounded site and inspected-plan data shared by the preview modes.
final class PreviewData {
  @FunctionalInterface
  interface SiteListener {
    void site(Map<String, List<Run>> cells, Overlaps.Result overlaps);
  }

  private final LanguageServer lsp;
  private final boolean recordedDemo;
  private SchematicSnapshot snapshot;
  private Overlaps.Result overlaps = Overlaps.of(Map.of(), List.of());
  private SiteListener siteListener;
  private Consumer<List<PlanCells.Cell>> planListener = cells -> {};
  private Runnable changed = () -> {};
  private boolean planShowing;
  private boolean planAvailable;
  private String planReason = "";
  private String planProvenance = "";
  private String planId = "";

  PreviewData(LanguageServer lsp, boolean recordedDemo) {
    this.lsp = lsp;
    this.recordedDemo = recordedDemo;
    refresh();
  }

  void onSite(SiteListener listener) {
    siteListener = listener;
    if (snapshot != null) listener.site(snapshot.cells(), overlaps);
  }

  /// Null restores design cells; an empty list is an inspected empty or refused plan.
  void onPlanCells(Consumer<List<PlanCells.Cell>> listener) {
    planListener = listener;
  }

  void onChange(Runnable listener) {
    changed = listener;
    listener.run();
  }

  void refresh() {
    if (planShowing || (updating(lsp) && snapshot != null)) {
      changed.run();
      return;
    }
    boolean unavailable = lsp.state() == LanguageServer.State.UNAVAILABLE;
    snapshot = SchematicSnapshot.collect(lsp, unavailable ? List.of() : lsp.elements());
    overlaps =
        snapshot.status() == SchematicSnapshot.Status.LIMIT_EXCEEDED
                || (!unavailable
                    && Overlaps.selectionLimitExceeded(
                        snapshot.elements().size(), lsp.diagnostics().size()))
            ? Overlaps.limited()
            : Overlaps.of(
                snapshot.cells(),
                unavailable
                    ? List.of()
                    : lsp.diagnostics().stream()
                        .flatMap(diagnostic ->
                            snapshot.elements().stream()
                                .filter(element ->
                                    ElementInspector.isConflictOn(diagnostic, element.name())))
                        .map(LanguageServer.Element::name)
                        .distinct()
                        .toList());
    useSite(snapshot, overlaps);
  }

  /// Accepts a complete bounded reading, including explicit collection or overlap refusals.
  void useSite(SchematicSnapshot next, Overlaps.Result result) {
    snapshot = next;
    overlaps = result;
    if (siteListener != null) siteListener.site(snapshot.cells(), overlaps);
    changed.run();
  }

  void showPlan(Path site, String planId, PlanInspection.Result result) {
    planShowing = true;
    this.planId = planId;
    planProvenance =
        "Saved plan\nPlan: "
            + planId
            + "\nPlanned cells only. The world and design files may have changed since this plan was made.\nLocation: "
            + site;
    boolean identity = result.manifest() != null && result.manifest().planId().equals(planId);
    if (identity) {
      var source = result.manifest().provenance();
      planProvenance +=
          "\nDesign: "
              + source.model()
              + "\nWorld snapshot: "
              + source.snapshot()
              + "\nEngine build: "
              + source.engineBuild();
    }
    planAvailable =
        result.status() == PlanInspection.Status.UNVERIFIED
            && identity
            && result.cells().status() == PlanCells.Status.AVAILABLE
            && sliderRangesFit(result.cells().cells());
    planReason =
        planAvailable
            ? result.cells().cells().isEmpty() ? "This plan contains no cells." : ""
            : result.status() != PlanInspection.Status.UNVERIFIED
                ? result.reason()
                : !identity
                    ? "The saved files belong to a different plan."
                    : result.cells().status() != PlanCells.Status.AVAILABLE
                        ? result.cells().reason()
                        : "This plan spans more coordinates than Top and Side can show.";
    planListener.accept(planAvailable ? result.cells().cells() : List.of());
    changed.run();
  }

  private static boolean sliderRangesFit(List<PlanCells.Cell> cells) {
    long minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
    long minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
    for (var cell : cells) {
      minY = Math.min(minY, cell.y());
      maxY = Math.max(maxY, cell.y());
      minZ = Math.min(minZ, cell.z());
      maxZ = Math.max(maxZ, cell.z());
    }
    return cells.isEmpty()
        || (maxY - minY <= Integer.MAX_VALUE && maxZ - minZ <= Integer.MAX_VALUE);
  }

  void showLanguage() {
    planShowing = false;
    planAvailable = false;
    planId = "";
    planReason = "";
    planProvenance = "";
    planListener.accept(null);
    refresh();
  }

  RevealResult conflictResult(String element) {
    if (planShowing
        || lsp.state() == LanguageServer.State.UNAVAILABLE
        || lsp.state() == LanguageServer.State.STOPPED) return RevealResult.UNAVAILABLE;
    if (overlaps.status() == Overlaps.Status.LIMIT_EXCEEDED) return RevealResult.LIMIT_EXCEEDED;
    return overlaps.overlaps().stream().anyMatch(overlap -> overlap.element().equals(element))
        ? RevealResult.SHOWN
        : RevealResult.NOT_FOUND;
  }

  List<Run> conflictRuns(String element) {
    return overlaps.overlaps().stream()
        .filter(overlap -> overlap.element().equals(element))
        .map(Overlaps.Overlap::run)
        .toList();
  }

  boolean isPlanShowing() {
    return planShowing;
  }

  boolean isPlanAvailable() {
    return planShowing && planAvailable;
  }

  String planReason() {
    return planReason;
  }

  String planProvenance() {
    return planProvenance;
  }

  String sourceLabel() {
    return recordedDemo ? "Recorded demo cells" : "Engine cells";
  }

  static boolean updating(LanguageServer lsp) {
    return lsp.state() == LanguageServer.State.RELOADING || lsp.checkingDesign();
  }

  String displayedPlan() {
    return planShowing ? planId : null;
  }

  boolean isPlan(String id) {
    return planShowing && planId.equals(id);
  }

  String summary() {
    if (planShowing)
      return "Plan "
          + CommandDefaults.shortId(planId)
          + (!planAvailable ? " · Cells unavailable" : !planReason.isEmpty() ? " · No cells" : "");
    return switch (lsp.state()) {
      case UNAVAILABLE -> "No engine connected";
      case STOPPED -> "Engine stopped";
      case RELOADING -> "Checking design";
      case PAUSED, READY ->
          isStale()
              ? "Design changed"
              : reason().isBlank() ? sourceLabel() : "Design preview limited";
    };
  }

  String details() {
    String details = provenance();
    String reason = reason();
    return reason.isBlank() ? details : details.isBlank() ? reason : details + "\n" + reason;
  }

  boolean isStale() {
    return !planShowing && lsp.state() != LanguageServer.State.UNAVAILABLE && !lsp.designCurrent();
  }

  String provenance() {
    if (planShowing) return planProvenance;
    if (lsp.state() == LanguageServer.State.UNAVAILABLE) return "";
    if (lsp.designCurrent()) return sourceLabel();
    var drawn = lsp.elementVersions();
    return lsp.fileVersions().entrySet().stream()
        .filter(entry -> !entry.getValue().equals(drawn.get(entry.getKey())))
        .findFirst()
        .map(entry ->
            sourceLabel()
                + "\n"
                + Path.of(entry.getKey()).getFileName()
                + " has changed since this preview was made.")
        .orElse(sourceLabel());
  }

  String reason() {
    if (planShowing) return planReason;
    if (lsp.state() == LanguageServer.State.UNAVAILABLE)
      return "Connect the engine to preview cells.";
    if (lsp.state() == LanguageServer.State.STOPPED)
      return "The engine stopped. Showing the last available cells.";
    if (snapshot.status() == SchematicSnapshot.Status.LIMIT_EXCEEDED)
      return "Whole-site conflict inspection exceeded Studio limits. Open a smaller site to inspect conflicts.";
    if (overlaps.status() == Overlaps.Status.LIMIT_EXCEEDED)
      return "Conflict inspection exceeded Studio limits.";
    if (updating(lsp)) return "The engine is checking the design.";
    return !lsp.designCurrent()
        ? "Showing the last checked design. Fix the findings to update the preview."
        : "";
  }

  SchematicSnapshot snapshot() {
    return snapshot;
  }

  Overlaps.Result overlaps() {
    return overlaps;
  }
}
