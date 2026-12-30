package org.assemblyengine.studio.workspace.preview;

import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.jspecify.annotations.Nullable;

/// The recorded demo's scene in the preview: loading it, stopping a load, trying again, and closing
/// it with the window.
///
/// One scene is open at a time, and its meshes are direct memory, so a new load closes the one
/// before. A load's answer reaches the preview only while its scene is still the one open and the
/// window has not closed. Runs on the event thread.
public final class RecordedPreview {
  private final Supplier<RecordedScene> open;
  private final SwitchingScene source;
  private final Consumer<@Nullable PreviewProgress> progress;
  private @Nullable RecordedScene scene;
  private boolean closed;

  /// @param open opens the recording's scene, which starts loading at once
  /// @param source the preview's world scene, which shows the open scene
  /// @param progress where the preview says how loading goes; null clears it
  public RecordedPreview(
      Supplier<RecordedScene> open,
      SwitchingScene source,
      Consumer<@Nullable PreviewProgress> progress) {
    this.open = open;
    this.source = source;
    this.progress = progress;
  }

  /// Closes the scene on show, if any, and loads the recording's scene again.
  public void load() {
    if (closed) return;
    if (scene != null) scene.close();
    try {
      var loading = open.get();
      scene = loading;
      source.use(loading);
      progress.accept(
          new PreviewProgress(
              "Loading the recorded preview…", 0, 0, null, () -> stop(loading), null));
      loading
          .loaded()
          .whenComplete((ignored, failure) ->
              SwingUtilities.invokeLater(() -> {
                if (closed || scene != loading) return;
                if (failure == null) progress.accept(null);
                else failed(failure);
              }));
    } catch (RuntimeException failure) {
      scene = null;
      source.use(null);
      failed(failure);
    }
  }

  private void stop(RecordedScene loading) {
    if (scene != loading) return;
    scene = null;
    loading.close();
    source.use(null);
    progress.accept(
        new PreviewProgress("Recorded preview loading cancelled.", 0, 0, null, null, this::load));
  }

  private void failed(Throwable failure) {
    progress.accept(
        new PreviewProgress(
            "Studio couldn’t load the recorded preview.",
            0,
            0,
            failure.toString(),
            null,
            this::load));
  }

  /// Releases the scene's meshes. A load still running, or asked for later, changes nothing.
  public void close() {
    closed = true;
    if (scene != null) scene.close();
    scene = null;
  }
}
