package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import org.assemblyengine.studio.theme.StudioTheme;

/// Focus, pointer activity and edit restrictions can overlap. A refusal can outlast the gesture and
/// still needs to be shown when the grip is unavailable.
record GripPaint(boolean focused, Pointer pointer, boolean unavailable, boolean refused) {
  enum Pointer {
    AWAY,
    HOVERING,
    DRAGGING,
    DRAGGING_AND_HOVERING;

    static Pointer at(int index, int hovered, int dragging) {
      if (index == dragging) return index == hovered ? DRAGGING_AND_HOVERING : DRAGGING;
      return index == hovered ? HOVERING : AWAY;
    }

    boolean hovering() {
      return this == HOVERING || this == DRAGGING_AND_HOVERING;
    }

    boolean dragging() {
      return this == DRAGGING || this == DRAGGING_AND_HOVERING;
    }
  }

  boolean showsReadout() {
    return focused || pointer != Pointer.AWAY || refused;
  }

  String fillToken() {
    if (unavailable) return "surface-canvas";
    if (focused || pointer.dragging()) return "cad-selection";
    return pointer.hovering() ? "cad-hover" : "surface-canvas";
  }

  String toolOutlineToken() {
    // The hover outline and keyboard ring are independent for worker grips.
    return outlineToken(pointer.hovering() ? "cad-hover" : "cad-selection");
  }

  String nativeOutlineToken(String restingToken) {
    if (focused) return outlineToken("cad-selection");
    return outlineToken(pointer.hovering() ? "cad-hover" : restingToken);
  }

  private String outlineToken(String availableToken) {
    if (refused) return "danger-text";
    return unavailable ? "cad-plan-adopt" : availableToken;
  }

  private String readoutOutlineToken() {
    if (refused) return "danger-text";
    if (focused) return "focus-ring";
    if (unavailable) return "cad-plan-adopt";
    if (pointer.dragging()) return "cad-selection";
    return pointer.hovering() ? "cad-hover" : "border-subtle";
  }

  /// The caller supplies its drawing bounds in the same coordinates as the anchor. Return the
  /// fitted box so native grips can include the readout in their painted extent.
  Rectangle paintReadout(Graphics2D g, String text, double x, double y, Rectangle clip) {
    if (clip.isEmpty()) return new Rectangle();
    g.setFont(StudioTheme.font("ui-caption"));
    var metrics = g.getFontMetrics();
    int pad = StudioTheme.px("space-4");
    var bounds = readoutBounds(text, x, y, clip, metrics, pad);
    int radius = StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, radius, radius);
    g.setColor(StudioTheme.color(readoutOutlineToken()));
    g.setStroke(new BasicStroke(StudioTheme.px(focused ? "stroke-focus" : "stroke-hairline")));
    g.drawRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, radius, radius);
    var oldClip = g.getClip();
    try {
      // Clip the text to the box while keeping the existing drawing clip and border weight.
      g.clip(bounds);
      g.setColor(StudioTheme.color(refused ? "danger-text" : "text-primary"));
      g.drawString(text, bounds.x + pad, bounds.y + pad + metrics.getAscent());
    } finally {
      g.setClip(oldClip);
    }
    return bounds;
  }

  private static Rectangle readoutBounds(
      String text, double x, double y, Rectangle clip, FontMetrics metrics, int pad) {
    // Flip the readout before clamping it. If it is wider than the view, keep its leading text.
    int gap = StudioTheme.px("space-4");
    int width = Math.min(clip.width, metrics.stringWidth(text) + 2 * pad);
    int height = Math.min(clip.height, metrics.getHeight() + 2 * pad);
    int left = (int) Math.round(x + gap);
    if (left + width > clip.x + clip.width) left = (int) Math.round(x - gap - width);
    return new Rectangle(
        Math.clamp(left, clip.x, clip.x + clip.width - width),
        Math.clamp((int) Math.round(y - height - gap), clip.y, clip.y + clip.height - height),
        width,
        height);
  }
}
