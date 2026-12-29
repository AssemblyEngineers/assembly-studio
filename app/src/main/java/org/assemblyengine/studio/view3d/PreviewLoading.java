package org.assemblyengine.studio.view3d;

import java.util.LinkedHashMap;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.jspecify.annotations.Nullable;

/// Loading can affect a particular view or the world shared by several views. Standing reports
/// describe an already drawn preview and yield to any work or failure for the current view.
final class PreviewLoading {
  static final String CANCEL = "scene.cancel-loading";
  static final String RETRY = "scene.retry-loading";
  static final String DETAILS = "scene.loading-details";

  record Display(PreviewProgress progress, boolean standing) {}

  private final LinkedHashMap<String, PreviewProgress> standingProblems = new LinkedHashMap<>();
  private @Nullable PreviewProgress world;
  private @Nullable PreviewProgress slices;
  private @Nullable PreviewProgress graphics;

  void world(@Nullable PreviewProgress progress) {
    world = progress;
  }

  boolean hasWorldProgress() {
    return world != null;
  }

  boolean standingProblem(String owner, @Nullable PreviewProgress problem) {
    if (problem == null) return standingProblems.remove(owner) != null;
    standingProblems.putLast(owner, problem);
    return true;
  }

  void graphicsFailed(String diagnostic) {
    graphics =
        new PreviewProgress("Studio couldn’t start 3D graphics.", 0, 0, diagnostic, null, null);
  }

  void sliceFailed(ViewMode mode, Throwable cause, Runnable retry) {
    String view = mode == ViewMode.PLAN ? "Top" : "Side";
    slices =
        new PreviewProgress(
            "Studio couldn’t show the world snapshot in " + view + ".",
            0,
            0,
            cause.toString(),
            null,
            retry);
  }

  void retryingSlice() {
    slices = new PreviewProgress("Loading the world", 0, 0, null, null, null);
  }

  boolean slicePainted() {
    if (slices == null) return false;
    slices = null;
    return true;
  }

  @Nullable Display display(ViewMode mode) {
    var active =
        switch (mode) {
          case SCENE -> graphics != null ? graphics : world;
          case PLAN, ELEVATION -> slices != null ? slices : world;
          case RENDER -> world;
          case PROFILE -> null;
        };
    if (active != null) return new Display(active, false);
    if (mode == ViewMode.RENDER || mode == ViewMode.PROFILE) return null;
    var problem = standingProblems.lastEntry();
    return problem == null ? null : new Display(problem.getValue(), true);
  }

  /// A banner's diagnostic is a fallback only while that banner is mounted.
  @Nullable PreviewProgress forAction(
      ViewMode mode, String id, @Nullable PreviewProgress mountedDiagnostic) {
    var shown = display(mode);
    if (shown != null) return shown.progress();
    return DETAILS.equals(id) ? mountedDiagnostic : null;
  }

  static @Nullable String unavailable(String id, @Nullable PreviewProgress progress) {
    if (progress == null) return "No preview loading task.";
    return switch (id) {
      case CANCEL -> progress.stop() == null ? "Preview loading cannot be cancelled now." : null;
      case RETRY -> progress.retry() == null ? "There is no failed preview load to retry." : null;
      case DETAILS ->
          progress.details() == null ? "No details were recorded for this preview notice." : null;
      default -> "This action does not apply to the preview.";
    };
  }
}
