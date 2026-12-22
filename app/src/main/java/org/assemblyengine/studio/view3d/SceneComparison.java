package org.assemblyengine.studio.view3d;

import java.util.List;

/// The world before a change and after it, both ready to draw, so moving from one to the other
/// draws at once and moves nothing else.
///
/// @param worldIsBefore whether the world as drawn is what was there before, so that Before shows
///   it whole and has no blocks of its own
/// @param beforeBlocks the blocks of the changed cells before the change
/// @param beforeMarks the outlines and tints over them
/// @param afterBlocks the blocks of the changed cells after the change, with the faces of their
///   neighbours that the change uncovers
/// @param afterMarks the outlines and tints over them, with the removed cells as ghosts
/// @param hidden the changed cells, which the world leaves out where they are drawn from here
public record SceneComparison(
    boolean worldIsBefore,
    List<TileMesh> beforeBlocks,
    List<TileMesh> beforeMarks,
    List<TileMesh> afterBlocks,
    List<TileMesh> afterMarks,
    HiddenCells hidden) {
  public static final SceneComparison NONE =
      new SceneComparison(true, List.of(), List.of(), List.of(), List.of(), HiddenCells.NONE);
}
