package org.assemblyengine.studio.theme;

import java.awt.BasicStroke;

/// A shape member has the same line pattern in the preview and in its Inspector swatch.
public final class ShapeStroke {
  private ShapeStroke() {}

  public static BasicStroke forRole(int role, boolean emphasized) {
    float s = StudioTheme.px("space-2");
    float[] pattern =
        switch (role) {
          case 2 -> new float[] {4 * s, 2 * s};
          case 3 -> new float[] {2 * s, s};
          case 4 -> new float[] {4 * s, s, s, s};
          case 5 -> new float[] {3 * s, s, 3 * s, 3 * s};
          case 6 -> new float[] {s, 2 * s};
          default -> null;
        };
    return new BasicStroke(
        StudioTheme.px(emphasized ? "stroke-selection" : "stroke-hairline"),
        BasicStroke.CAP_BUTT,
        BasicStroke.JOIN_ROUND,
        1,
        pattern,
        0);
  }
}
