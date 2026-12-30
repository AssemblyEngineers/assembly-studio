package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.jspecify.annotations.Nullable;

/// The extensions of a window that hosts none: the demo, and a window opened without preferences.
/// Every question has the answer a window with no loaded module gives.
final class NoExtensions implements WorkspaceExtensions {
  @Override
  public Optional<Function<String, Optional<Contributions.Picture>>> pictures(
      String component, String kind, String member) {
    return Optional.empty();
  }

  @Override
  public void onPicturesChanged(Runnable listener) {}

  @Override
  public Map<Viewport.CellRole, String> cellRoleNames(String component) {
    return Map.of();
  }

  @Override
  public ToolSession.@Nullable LevelReach levelReach(String component, Jobs.Subject address) {
    return null;
  }

  @Override
  public List<ReportedStop> stopsFor(String element) {
    return List.of();
  }

  @Override
  public boolean busy() {
    return false;
  }

  @Override
  public @Nullable String activeJob() {
    return null;
  }

  @Override
  public void cancelRunning() {}

  @Override
  public boolean memberWritten(ElementInspector.MemberChange change) {
    return false;
  }

  @Override
  public Optional<Jobs.StopAge> anyStop() {
    return Optional.empty();
  }

  @Override
  public void solveAnswered() {}

  @Override
  public void trustGranted() {}

  @Override
  public void checkpointsOpened() {}

  @Override
  public void mount(ExtensionHost host, ExtensionPlaces places) {}

  @Override
  public @Nullable ExtensionWorkspace solving() {
    return null;
  }

  @Override
  public @Nullable ExtensionSession session() {
    return null;
  }

  @Override
  public @Nullable ExtensionPresentation presentation() {
    return null;
  }

  @Override
  public void close() {}
}
