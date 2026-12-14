package org.assemblyengine.studio.shapes;

import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;

/// Inspector requests to draw a replacement shape or a new list entry in the preview.
public interface ShapeDrawing {
  void redraw(ShapeId id);

  void add(String member);

  String pickReason(ShapeId id);

  String addReason(String member);

  void pickLevel(LevelId id);

  String pickLevelReason(LevelId id);

  /// A registered provider can decline to answer when it lacks a survey for this level; `reach` is
  /// then null. A provider that checked answers with a range or with no level.
  record LevelCheck(boolean hasProvider, ReachableLevels reach) {}

  default LevelCheck reachableLevels(LevelId id) {
    return new LevelCheck(false, null);
  }

  void changeHeight(ShapeId id);

  String changeHeightReason(ShapeId id);

  void addPoint(ShapeId id);

  String addPointReason(ShapeId id);
}
