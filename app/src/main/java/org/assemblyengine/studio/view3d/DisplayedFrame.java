package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.jspecify.annotations.Nullable;

/// Which frame is on screen, and which scene it was drawn from.
///
/// A click, a hover or a pick resolves against the geometry that was drawn, so it may only be
/// answered while the frame on screen was drawn at the camera, size, cut and see-through setting
/// now in force and from the scene revision now current. A newer frame that is still being drawn,
/// or waits in the [FrameMailbox], is not on screen and never authorizes input. Every matching
/// method is false when nothing, or only an empty frame, is shown.
///
/// The pane installs frames and retires the revision on the event thread. The matching methods
/// allocate nothing, as the pointer asks them on every move.
final class DisplayedFrame {
  // Advanced when the scene source changes. A frame drawn under an earlier revision never matches.
  private final AtomicLong sceneRevision = new AtomicLong();
  private volatile @Nullable Frame shown;

  /// The revision the next frame must be drawn under to match.
  long revision() {
    return sceneRevision.get();
  }

  /// Declares every frame drawn so far to be of a replaced scene, and returns the new revision.
  long retire() {
    return sceneRevision.incrementAndGet();
  }

  /// The frame on screen, or null before the first and after [#clear].
  @Nullable Frame current() {
    return shown;
  }

  /// Puts `fresh` on screen and returns the frame it replaces, which the caller recycles.
  @Nullable Frame show(@Nullable Frame fresh) {
    var previous = shown;
    shown = fresh;
    return previous;
  }

  /// Takes the frame off screen and returns it, or null when there was none.
  @Nullable Frame clear() {
    return show(null);
  }

  /// Whether a frame with geometry is on screen.
  boolean hasMesh() {
    var frame = shown;
    return frame != null && !frame.isEmpty();
  }

  /// Whether the frame on screen was drawn with exactly `params`, for a capture of the current
  /// view.
  boolean wasDrawnWith(RenderThread.Params params) {
    var frame = shown;
    return frame != null && !frame.isEmpty() && frame.params().equals(params);
  }

  /// Whether a query against the current scene may be answered from the frame on screen.
  ///
  /// The retained pixels can outlive their projection or source, and a frame from midway through an
  /// upload cannot authorize queries against the complete live scene either.
  ///
  /// The frame must also dim what a pick made now would look past. Another element's cells, or the
  /// sphere in place of an element's, dim other ground, and the frame on screen still shows the
  /// old.
  ///
  /// @param seeThrough the radius of the sphere the next frame dims, or zero
  /// @param element the cells of the element the next frame sees through to, or none
  boolean answersInput(
      Camera camera,
      float seeThrough,
      List<LanguageServer.Box> element,
      int pixelsWide,
      int pixelsHigh,
      float pixelScale,
      @Nullable CutRegion cut) {
    var frame = shown;
    if (frame == null || frame.isEmpty()) return false;
    var drawn = frame.params();
    return drawn.camera().equals(camera)
        && drawn.seeThrough() == seeThrough
        && drawn.element().equals(element)
        && drawn.matchesViewport(pixelsWide, pixelsHigh, pixelScale, cut)
        && drawn.sceneRevision() == sceneRevision.get();
  }
}
