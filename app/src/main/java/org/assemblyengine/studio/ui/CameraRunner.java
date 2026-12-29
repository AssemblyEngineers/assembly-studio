package org.assemblyengine.studio.ui;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.jspecify.annotations.Nullable;

/// What the render panel needs from the workspace to draw a moved camera: the engine, the site's
/// asset archive and a way to run one `ae render`. The panel never builds a command itself.
public interface CameraRunner {
  /// How one moved-camera run ended.
  ///
  /// @param rendered whether the engine drew the camera image
  /// @param summary what happened, in plain words, for the failure banner
  /// @param command the exact command that ran, for the details area
  /// @param output the engine's own output, for the details dialog
  record Result(boolean rendered, String summary, String command, String output) {
    public Result {
      Objects.requireNonNull(summary);
      Objects.requireNonNull(command);
      Objects.requireNonNull(output);
    }
  }

  /// Why no moved camera can run now, such as there being no engine, or null when one can.
  @Nullable String unavailable();

  /// The asset archive the site renders with, or null when it has none. The panel compares it with
  /// the archive a render was made with before the first move.
  @Nullable Path archive();

  /// Runs one render of the plan's view and image with the moved camera, and waits for it. Called
  /// off the event thread, never twice at once.
  Result run(
      @Nullable String plan, String view, String image, @Nullable Path archive, Camera camera);

  /// Stops the run in progress, if any.
  void cancel();
}
