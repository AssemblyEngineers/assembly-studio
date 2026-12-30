package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import javax.swing.Timer;
import org.assemblyengine.studio.ui.Splitter;
import org.jspecify.annotations.Nullable;

/// Changes held for a preview that has come on screen without ever having had a size. Framing does
/// nothing at size zero, and a fit made while a divider glides is made for a size the pane does not
/// keep. The changes run in order once two looks a frame apart find the same size and no glide over
/// the pane. A pane hidden before then drops them.
///
/// The splitters are looked at rather than listened to: each has a single listener for the end of
/// its glide, which its owner already uses.
final class PreviewWait {
  private static final int LOOK_MILLIS = 1000 / 60;

  private final Component pane;
  private final Deque<Held> held = new ArrayDeque<>();
  private final Timer looks = new Timer(LOOK_MILLIS, event -> look());
  private @Nullable Dimension seen;
  private boolean running;

  private record Held(Runnable change, Runnable dropped) {}

  PreviewWait(Component pane) {
    this.pane = pane;
  }

  /// Whether the pane is on screen with no size to work at.
  boolean unsized() {
    return pane.isShowing() && (pane.getWidth() <= 0 || pane.getHeight() <= 0);
  }

  /// Whether a change made now has to queue behind others. A pane hidden since they were queued
  /// drops them first. A change made by one that is running is part of it and runs at once.
  boolean holding() {
    if (running) return false;
    if (!held.isEmpty() && !pane.isShowing()) drop();
    return !held.isEmpty();
  }

  /// `dropped` runs instead of `change` if the change is never made.
  void add(Runnable change, Runnable dropped) {
    held.add(new Held(change, dropped));
    if (looks.isRunning()) return;
    seen = null;
    looks.start();
  }

  void drop() {
    looks.stop();
    var dropping = List.copyOf(held);
    held.clear();
    dropping.forEach(change -> change.dropped().run());
  }

  private void look() {
    // A change that opens a dialog keeps the event queue turning under it.
    if (running) return;
    if (!pane.isShowing()) {
      drop();
      return;
    }
    var size = pane.getSize();
    if (unsized() || moving()) {
      seen = null;
      return;
    }
    if (!size.equals(seen)) {
      seen = size;
      return;
    }
    running = true;
    try {
      // A change that throws leaves the rest for the next look.
      while (!held.isEmpty()) held.poll().change().run();
    } finally {
      running = false;
    }
    looks.stop();
  }

  private boolean moving() {
    for (var at = pane.getParent(); at != null; at = at.getParent())
      if (at instanceof Splitter split && split.moving()) return true;
    return false;
  }
}
