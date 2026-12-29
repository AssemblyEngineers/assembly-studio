package org.assemblyengine.studio.shapes;

import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// Inspector requests to draw a replacement shape or a new list entry in the preview.
public interface ShapeDrawing {
  void redraw(ShapeId id);

  void add(String member);

  @Nullable String pickReason(ShapeId id);

  @Nullable String addReason(String member);

  void pickLevel(LevelId id);

  @Nullable String pickLevelReason(LevelId id);

  /// A registered provider can decline to answer when it lacks a survey for this level; `reach` is
  /// then null. A provider that checked answers with a range or with no level.
  record LevelCheck(boolean hasProvider, @Nullable ReachableLevels reach) {}

  default LevelCheck reachableLevels(LevelId id) {
    return new LevelCheck(false, null);
  }

  void changeHeight(ShapeId id);

  @Nullable String changeHeightReason(ShapeId id);

  void addPoint(ShapeId id);

  @Nullable String addPointReason(ShapeId id);
}
