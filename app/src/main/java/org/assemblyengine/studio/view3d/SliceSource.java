package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Optional;

/// Where the plan and elevation modes get their cells: one slice at a time, so a site with more
/// cells than a screen can hold is never copied whole into the view.
///
/// A source answers on the event thread and must not block. It may change from any thread, and says
/// so through [#onChange].
public interface SliceSource {
  /// Which slice is asked for.
  enum Plane {
    /// The cells at one Y, which a plan looks down on.
    LAYER,

    /// The cells at one Z, which an elevation looks at from the south.
    SECTION
  }

  /// The runs found in one slice.
  ///
  /// @param truncated whether the slice holds more runs than were asked for
  record Slice(List<CellRun> runs, boolean truncated) {
    public Slice {
      runs = List.copyOf(runs);
    }
  }

  /// The box of cells the source holds, each side inclusive.
  record Extent(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  /// The runs in one slice, at most `limit` of them. The ones left out are not chosen by anything
  /// the user could name, so a truncated slice says only that it is incomplete.
  Slice slice(Plane plane, int at, int limit);

  /// The box that holds every cell the source has, or empty when it has none.
  Optional<Extent> extent();

  /// The occupied coordinate nearest the midpoint, with the lower one winning ties.
  int nearest(Plane plane, int midpoint);

  /// True while a replacement reading of the design is outstanding.
  default boolean loading() {
    return false;
  }

  /// True when the source still shows the previous design while waiting for its replacement.
  default boolean holdsOlderCells() {
    return false;
  }

  /// Calls the listener, on no particular thread, when the cells change.
  void onChange(Runnable listener);
}
