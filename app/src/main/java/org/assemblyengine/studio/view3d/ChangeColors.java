package org.assemblyengine.studio.view3d;

import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;

/// The color each kind of change is outlined in, for a legend beside the view.
public final class ChangeColors {
  private ChangeColors() {}

  /// The design token of the outline around cells that change in this way.
  public static String token(Kind kind) {
    int swatch =
        switch (kind) {
          case ADDED -> MarkStyle.ADDED;
          case REPLACED -> MarkStyle.CHANGED;
          case REMOVED -> MarkStyle.REMOVED;
        };
    return MarkStyle.TOKENS.get(swatch - 1);
  }
}
