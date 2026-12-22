package org.assemblyengine.studio.schematic;

import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;

/// The color of each kind of change to the world, the same in the 3D view, in Top and Side and in a
/// legend beside them.
public final class ChangeColors {
  private ChangeColors() {}

  /// The design token of cells that change in this way.
  public static String token(Kind kind) {
    return switch (kind) {
      case ADDED -> "cad-plan-write";
      case REPLACED -> "warning-text";
      case REMOVED -> "danger-text";
    };
  }

  public static String label(Kind kind) {
    return switch (kind) {
      case ADDED -> "Added";
      case REPLACED -> "Replaced";
      case REMOVED -> "Removed";
    };
  }
}
