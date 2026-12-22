package org.assemblyengine.studio.view3d;

/// A side of a cell, with the step to the cell beside it and the corners of a box's face there.
enum BlockSide {
  DOWN(0, -1, 0, "001", "000", "100", "101"),
  UP(0, 1, 0, "010", "011", "111", "110"),
  NORTH(0, 0, -1, "110", "100", "000", "010"),
  SOUTH(0, 0, 1, "011", "001", "101", "111"),
  WEST(-1, 0, 0, "010", "000", "001", "011"),
  EAST(1, 0, 0, "111", "101", "100", "110");

  final int dx;
  final int dy;
  final int dz;
  // Each corner says for x, y and z whether it is at the box's `from` (0) or its `to` (1). The
  // order is counterclockwise from outside, starting where the game starts a face's texture.
  private final String[] corners;

  BlockSide(int dx, int dy, int dz, String... corners) {
    this.dx = dx;
    this.dy = dy;
    this.dz = dz;
    this.corners = corners;
  }

  /// Whether corner `index` of the face is at the box's far end of `axis`.
  boolean far(int index, int axis) {
    return corners[index].charAt(axis) == '1';
  }

  int bit() {
    return 1 << ordinal();
  }

  BlockSide opposite() {
    return switch (this) {
      case DOWN -> UP;
      case UP -> DOWN;
      case NORTH -> SOUTH;
      case SOUTH -> NORTH;
      case WEST -> EAST;
      case EAST -> WEST;
    };
  }

  /// The side a block state's quarter turns about x and then about y take this one to.
  BlockSide turned(int quartersX, int quartersY) {
    var side = this;
    for (int i = 0; i < quartersX; i++)
      side =
          switch (side) {
            case UP -> NORTH;
            case NORTH -> DOWN;
            case DOWN -> SOUTH;
            case SOUTH -> UP;
            case WEST, EAST -> side;
          };
    for (int i = 0; i < quartersY; i++)
      side =
          switch (side) {
            case NORTH -> EAST;
            case EAST -> SOUTH;
            case SOUTH -> WEST;
            case WEST -> NORTH;
            case UP, DOWN -> side;
          };
    return side;
  }
}
