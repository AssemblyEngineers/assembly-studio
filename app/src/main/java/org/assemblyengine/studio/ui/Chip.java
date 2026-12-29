package org.assemblyengine.studio.ui;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// A small status label on a tinted ground: a state always carries a word, not color alone.
///
/// The colors are looked up each time the chip paints, so it follows theme switches without being
/// recolored.
public final class Chip extends JLabel {
  /// What a chip says about its subject, which picks its ground and text colors.
  public enum Kind {
    OK("success-bg", "success-text"),
    WARN("warning-bg", "warning-text"),
    ERROR("danger-bg", "danger-text"),
    INFO("info-bg", "accent-text"),
    PLAIN("surface-selected", "text-secondary");

    private final String background;
    private final String foreground;

    Kind(String background, String foreground) {
      this.background = background;
      this.foreground = foreground;
    }
  }

  /// The state words shared by panes and popovers, independent of how each state is detected.
  public enum State {
    APPLIED("Applied", Kind.PLAIN),
    OUT_OF_DATE("Out of date", Kind.WARN, "warning"),
    FAILED("Failed", Kind.ERROR, "error"),
    UPDATING("Updating", Kind.INFO, "info"),
    WAITING("Waiting", Kind.PLAIN),
    READY_TO_APPLY("Ready to apply", Kind.INFO),
    WAITING_FOR_YOU("Waiting for you", Kind.WARN),
    UNAVAILABLE("Unavailable", Kind.WARN);

    private final String text;
    private final Kind kind;
    private final @Nullable String icon;

    State(String text, Kind kind) {
      this(text, kind, null);
    }

    State(String text, Kind kind, @Nullable String icon) {
      this.text = text;
      this.kind = kind;
      this.icon = icon;
    }
  }

  private final Kind kind;

  public Chip(State state) {
    this(state.text, state.kind);
    if (state.icon != null) {
      setIcon(Icons.get(state.icon, StudioTheme.px("icon-sm"), kind.foreground));
    }
  }

  public Chip(String text, Kind kind) {
    super(text);
    this.kind = kind;

    var edge = StudioTheme.px("space-6");
    var vertical = StudioTheme.px("space-2");
    setFont(StudioTheme.font("ui-small"));
    setBorder(BorderFactory.createEmptyBorder(vertical, edge, vertical, edge));
    setIconTextGap(StudioTheme.px("space-4"));
  }

  /// The preferred size, so box layouts do not stretch a chip.
  @Override
  public Dimension getMaximumSize() {
    return getPreferredSize();
  }

  @Override
  protected void paintComponent(Graphics g) {
    // The text color is set here, not in the constructor, so a theme switch needs no recolor.
    setForeground(StudioTheme.color(kind.foreground));

    var g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setColor(StudioTheme.color(kind.background));
    // fillRoundRect takes the diameter of the corner arc, which is twice the radius.
    int arc = StudioTheme.px("radius-sm") * 2;
    g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
    g2.dispose();

    super.paintComponent(g);
  }
}
