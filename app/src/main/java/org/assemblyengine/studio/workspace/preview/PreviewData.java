package org.assemblyengine.studio.workspace.preview;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.jspecify.annotations.Nullable;

/// Bounded site and inspected-plan data shared by the preview modes.
public final class PreviewData {
  enum ConflictResult {
    SHOWN,
    NOT_FOUND,
    NO_OVERLAP,
    LIMIT_EXCEEDED,
    PENDING,
    READ_FAILED,
    UNAVAILABLE
  }

  @FunctionalInterface
  public interface SiteListener {
    void site(Map<String, List<Run>> cells, Overlaps.Result overlaps);
  }

  private final LanguageServer lsp;
  private final boolean recordedDemo;
  private final TakenCells takenCells = new TakenCells();
  private SchematicSnapshot snapshot = SchematicSnapshot.withoutCells(List.of());
  private SchematicSnapshot.@Nullable Read cellRead;
  private List<String> conflictNames = List.of();
  private Overlaps.Result overlaps = Overlaps.of(Map.of(), List.of());
  private @Nullable SiteListener siteListener;
  private Consumer<@Nullable List<PlanCells.Cell>> planListener = cells -> {};
  private Runnable changed = () -> {};
  private boolean planAvailable;
  // The plan has more cells than are listed for Top and Side.
  private boolean planUnlisted;
  private boolean planChangesBlocks;
  private String planReason = "";
  private String planProvenance = "";
  // This inspection changes with the published slice cells, independently of the plan selection.
  private @Nullable PlanProvenance displayedPlan;

  public PreviewData(LanguageServer lsp, boolean recordedDemo) {
    this.lsp = lsp;
    this.recordedDemo = recordedDemo;
    refresh();
  }

  public void onSite(SiteListener listener) {
    siteListener = listener;
    listener.site(snapshot.cells(), overlaps);
  }

  /// Null restores design cells; an empty list is an inspected empty or refused plan.
  public void onPlanCells(Consumer<@Nullable List<PlanCells.Cell>> listener) {
    planListener = listener;
  }

  public void onChange(Runnable listener) {
    changed = listener;
    listener.run();
  }

  public void refresh() {
    if (isPlanShowing() || updating(lsp) || lsp.state() == LanguageServer.State.STOPPED) {
      if (cellRead != null && !cellRead.result().isDone()) cancelCellRead();
      changed.run();
      return;
    }
    if (lsp.state() == LanguageServer.State.UNAVAILABLE) {
      takenCells.clear();
      conflictNames = List.of();
      cancelCellRead();
      useSite(SchematicSnapshot.withoutCells(List.of()), Overlaps.of(Map.of(), List.of()));
      return;
    }
    lsp.boundElementCells().ifPresentOrElse(this::refreshLive, this::refreshRecorded);
  }

  private void refreshRecorded() {
    takenCells.clear();
    conflictNames = List.of();
    var reading = SchematicSnapshot.collect(lsp, lsp.elements());
    var diagnostics = lsp.diagnostics();
    useSite(
        reading,
        selectionLimited(reading, diagnostics)
            ? Overlaps.limited()
            : Overlaps.of(reading.cells(), conflicts(reading.elements(), diagnostics)));
  }

  private void refreshLive(BoundElementCells source) {
    takenCells.update(source);
    // Live views use region reads for drawing. Only whole-site conflict inspection needs this
    // sweep, so a compile without a conflict never asks for every element's runs.
    var empty = SchematicSnapshot.withoutCells(source.elements());
    var diagnostics = lsp.diagnostics();
    if (selectionLimited(empty, diagnostics)) {
      conflictNames = List.of();
      cancelCellRead();
      useSite(empty, Overlaps.limited());
      return;
    }
    conflictNames = conflicts(empty.elements(), diagnostics);
    if (conflictNames.isEmpty() || !source.current()) {
      cancelCellRead();
      useSite(empty, Overlaps.of(Map.of(), List.of()));
      return;
    }
    var read = cellRead == null || !cellRead.current() ? readCells(source) : cellRead;
    var result = read.result();
    var reading =
        result.isCompletedExceptionally()
            ? new SchematicSnapshot(
                SchematicSnapshot.Status.READ_FAILED, empty.elements(), Map.of())
            : result.getNow(
                new SchematicSnapshot(
                    SchematicSnapshot.Status.PENDING, empty.elements(), Map.of()));
    useSite(
        reading,
        reading.status() == SchematicSnapshot.Status.LIMIT_EXCEEDED
            ? Overlaps.limited()
            : Overlaps.of(reading.cells(), conflictNames));
  }

  private SchematicSnapshot.Read readCells(BoundElementCells source) {
    cancelCellRead();
    var read = new SchematicSnapshot.Read(source);
    cellRead = read;
    read.result()
        .whenComplete((result, failure) -> {
          if (cellRead == read && read.current() && !updating(lsp)) refresh();
        });
    return read;
  }

  private static boolean selectionLimited(SchematicSnapshot reading, List<Diagnostic> diagnostics) {
    return reading.status() == SchematicSnapshot.Status.LIMIT_EXCEEDED
        || Overlaps.selectionLimitExceeded(reading.elements().size(), diagnostics.size());
  }

  private static List<String> conflicts(List<Element> elements, List<Diagnostic> diagnostics) {
    return diagnostics.stream()
        .filter(PreviewData::isConflict)
        .flatMap(diagnostic ->
            elements.stream().filter(element -> isConflictOn(diagnostic, element.name())))
        .map(Element::name)
        .distinct()
        .toList();
  }

  public static boolean isConflict(@Nullable Diagnostic finding) {
    return finding != null && SchematicView.CONFLICT_CODE.equals(finding.code());
  }

  /// Whether a diagnostic is the conflict finding that names an element.
  ///
  /// The server gives the element only inside the message, so this matches on the text `element
  /// <name> `, with the trailing space keeping `deck` from matching `deck_2`.
  public static boolean isConflictOn(Diagnostic diagnostic, String element) {
    return diagnostic.code().equals(SchematicView.CONFLICT_CODE)
        && diagnostic.message().contains("element " + element + " ");
  }

  public void close() {
    cancelCellRead();
    takenCells.close();
  }

  /// The cells elements lost to later elements in the live design, for Top and Side to draw.
  public void onTaken(Consumer<TakenCells.Reading> listener) {
    takenCells.onChange(listener);
  }

  private void cancelCellRead() {
    var retired = cellRead;
    cellRead = null;
    if (retired != null) retired.cancel();
  }

  /// Accepts a complete bounded reading, including explicit collection or overlap refusals.
  void useSite(SchematicSnapshot next, Overlaps.Result result) {
    snapshot = next;
    overlaps = result;
    if (siteListener != null) siteListener.site(snapshot.cells(), overlaps);
    changed.run();
  }

  public void showPlan(Path site, PlanProvenance inspected, PlanInspection.Result result) {
    if (cellRead != null && !cellRead.result().isDone()) cancelCellRead();
    var planId = inspected.id();
    planProvenance =
        "Saved plan\nPlan: "
            + planId
            + "\nPlanned cells only. The world and design files may have changed since this plan was made.\nLocation: "
            + site;
    var manifest = result.manifest();
    boolean identity = manifest != null && manifest.planId().equals(planId);
    if (manifest != null && identity) {
      var source = manifest.provenance();
      planProvenance +=
          "\nDesign: "
              + source.model()
              + "\nWorld snapshot: "
              + source.snapshot()
              + "\nEngine build: "
              + source.engineBuild();
    }
    boolean read = result.status() == PlanInspection.Status.UNVERIFIED && identity;
    planAvailable =
        read
            && result.cells().status() == PlanCells.Status.AVAILABLE
            && sliderRangesFit(result.cells().cells());
    planUnlisted = read && result.cells().status() == PlanCells.Status.LIMIT_EXCEEDED;
    var tally = result.cells().tally();
    planChangesBlocks = tally != null && tally.writes() + tally.clears() > 0;
    planReason = reason(result, identity, planAvailable);
    displayedPlan = inspected;
    planListener.accept(planAvailable ? result.cells().cells() : List.of());
    changed.run();
  }

  /// Why Top and Side show no cells of the plan, or what they say of one with none.
  private static String reason(PlanInspection.Result result, boolean identity, boolean available) {
    if (available) return result.cells().cells().isEmpty() ? "This plan contains no cells." : "";
    if (result.status() != PlanInspection.Status.UNVERIFIED) return result.reason();
    if (!identity) return "The saved files belong to a different plan.";
    return result.cells().status() != PlanCells.Status.AVAILABLE
        ? result.cells().reason()
        : "This plan spans more coordinates than Top and Side can show.";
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

  public void showLanguage() {
    displayedPlan = null;
    planAvailable = false;
    planUnlisted = false;
    planReason = "";
    planProvenance = "";
    planListener.accept(null);
    refresh();
  }

  ConflictResult conflictResult(String element) {
    if (isPlanShowing()
        || lsp.state() == LanguageServer.State.UNAVAILABLE
        || lsp.state() == LanguageServer.State.STOPPED) return ConflictResult.UNAVAILABLE;
    if (!recordedDemo && updating(lsp)) return ConflictResult.PENDING;
    boolean inspected = conflictNames.contains(element);
    if (inspected) {
      if (cellRead == null) return ConflictResult.NOT_FOUND;
      if (!cellRead.current() || snapshot.status() == SchematicSnapshot.Status.PENDING)
        return ConflictResult.PENDING;
      if (snapshot.status() == SchematicSnapshot.Status.READ_FAILED)
        return ConflictResult.READ_FAILED;
    }
    if (overlaps.status() == Overlaps.Status.LIMIT_EXCEEDED) return ConflictResult.LIMIT_EXCEEDED;
    if (overlaps.overlaps().stream().anyMatch(overlap -> overlap.element().equals(element)))
      return ConflictResult.SHOWN;
    return inspected ? ConflictResult.NO_OVERLAP : ConflictResult.NOT_FOUND;
  }

  boolean conflictReadFailed() {
    return !isPlanShowing()
        && snapshot.status() == SchematicSnapshot.Status.READ_FAILED
        && cellRead != null
        && cellRead.current();
  }

  /// A retry belongs to the refused scan. It can prepare new evidence but cannot reveal anything.
  BooleanSupplier conflictRetry() {
    var failed = cellRead;
    return () -> {
      if (cellRead != failed || !conflictReadFailed()) return false;
      cancelCellRead();
      refresh();
      return true;
    };
  }

  List<Run> conflictRuns(String element) {
    if (conflictResult(element) != ConflictResult.SHOWN) return List.of();
    return overlaps.overlaps().stream()
        .filter(overlap -> overlap.element().equals(element))
        .map(Overlaps.Overlap::run)
        .toList();
  }

  public boolean isPlanShowing() {
    return displayedPlan != null;
  }

  public boolean isPlanAvailable() {
    return isPlanShowing() && planAvailable;
  }

  /// Whether the plan shown has too many cells for Top and Side, which only the 3D view then draws.
  public boolean isPlanUnlisted() {
    return isPlanShowing() && planUnlisted;
  }

  /// Whether the plan last shown writes or clears any cell.
  public boolean changesBlocks() {
    return planChangesBlocks;
  }

  public String planReason() {
    return planReason;
  }

  String planProvenance() {
    return planProvenance;
  }

  String sourceLabel() {
    return recordedDemo ? "Recorded demo cells" : "Engine cells";
  }

  public static boolean updating(LanguageServer lsp) {
    return lsp.state() == LanguageServer.State.RELOADING || lsp.checkingDesign();
  }

  public @Nullable PlanProvenance displayedPlan() {
    return displayedPlan;
  }

  public boolean isPlan(@Nullable String id) {
    return displayedPlan != null && displayedPlan.id().equals(id);
  }

  public String summary() {
    var plan = displayedPlan;
    if (plan != null) return "Plan " + CommandDefaults.shortId(plan.id()) + planState();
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

  private String planState() {
    if (planUnlisted) return " · Too many cells";
    if (!planAvailable) return " · Cells unavailable";
    return planReason.isEmpty() ? "" : " · No cells";
  }

  public String details() {
    String details = provenance();
    String reason = reason();
    return reason.isBlank() ? details : details.isBlank() ? reason : details + "\n" + reason;
  }

  boolean isStale() {
    return !isPlanShowing()
        && lsp.state() != LanguageServer.State.UNAVAILABLE
        && !lsp.designCurrent();
  }

  String provenance() {
    if (isPlanShowing()) return planProvenance;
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
    if (isPlanShowing()) return planReason;
    if (lsp.state() == LanguageServer.State.UNAVAILABLE)
      return "Connect the engine to preview cells.";
    if (lsp.state() == LanguageServer.State.STOPPED)
      return "The engine stopped. Showing the last available cells.";
    if (snapshot.status() == SchematicSnapshot.Status.LIMIT_EXCEEDED)
      return "Whole-site conflict inspection exceeded Studio limits. Open a smaller site to inspect conflicts.";
    if (overlaps.status() == Overlaps.Status.LIMIT_EXCEEDED)
      return "Conflict inspection exceeded Studio limits.";
    if (snapshot.status() == SchematicSnapshot.Status.READ_FAILED)
      return "Studio couldn’t read the design cells for conflict inspection.";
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
