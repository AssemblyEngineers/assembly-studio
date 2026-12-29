package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractAction;
import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Motion;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A short, mutually exclusive set of choices and their effects.
public final class SegmentedChoice<T> extends StudioPanel {
  public record Option<T>(T value, String label, String description) {}

  private final List<Option<T>> options;
  private final List<JToggleButton> buttons = new ArrayList<>();
  private final ButtonGroup group = new ButtonGroup();
  private boolean mixed;
  private boolean pending;
  private @Nullable String disabledReason;
  private final Prose description = Prose.small("", "text-muted");
  private final JLabel status = StudioTheme.fg(new JLabel(), "text-secondary");
  private final PendingStrip strip = new PendingStrip();
  private final SegmentTrack track;
  private int selected;
  private Consumer<T> commit = value -> {};

  public SegmentedChoice(String name, List<Option<T>> options, T value) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    if (options.isEmpty()) throw new IllegalArgumentException("Choices are empty");
    this.options = List.copyOf(options);
    setOpaque(false);
    getAccessibleContext().setAccessibleName(name);
    track = new SegmentTrack(options.size());
    for (int i = 0; i < options.size(); i++) {
      int index = i;
      var option = options.get(i);
      var button = new RadioSegment(option.label());
      button.setFont(StudioTheme.font("ui-body"));
      button.setOpaque(false);
      button.setContentAreaFilled(false);
      button.setBorderPainted(false);
      button.setRolloverEnabled(true);
      button.getAccessibleContext().setAccessibleDescription(option.description());
      button.addActionListener(e -> choose(index, true));
      button.addMouseListener(
          new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
              setDescription(option.description());
            }

            @Override
            public void mouseExited(MouseEvent e) {
              showDescription();
            }
          });
      bind(button, "LEFT", () -> choose((selected + options.size() - 1) % options.size(), true));
      bind(button, "RIGHT", () -> choose((selected + 1) % options.size(), true));
      group.add(button);
      buttons.add(button);
      track.add(button);
    }
    description.setFont(StudioTheme.font("ui-small"));
    description.setFocusable(false);
    add(track, BorderLayout.NORTH);
    status.setFont(StudioTheme.font("ui-small"));
    status.setVisible(false);
    var notes = new StudioPanel();
    notes.setOpaque(false);
    notes.setLayout(new javax.swing.BoxLayout(notes, javax.swing.BoxLayout.Y_AXIS));
    notes.add(strip);
    notes.add(description);
    notes.add(status);
    add(notes, BorderLayout.CENTER);
    setValue(value);
  }

  @Override
  public java.awt.Dimension getMaximumSize() {
    return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  public java.awt.Dimension getMinimumSize() {
    var minimum = super.getMinimumSize();
    minimum.height = getPreferredSize().height;
    return minimum;
  }

  public void onCommit(Consumer<T> listener) {
    commit = listener;
  }

  public JToggleButton focusTarget() {
    return buttons.get(selected);
  }

  public @Nullable T value() {
    return mixed ? null : options.get(selected).value();
  }

  public void setValue(T value) {
    for (int i = 0; i < options.size(); i++)
      if (java.util.Objects.equals(options.get(i).value(), value)) {
        choose(i, false);
        return;
      }
    throw new IllegalArgumentException("Unknown choice");
  }

  public void setDisabledReason(@Nullable String reason) {
    disabledReason = reason;
    updateEnabled();
  }

  public void setPending(boolean pending) {
    if (this.pending == pending) return;
    this.pending = pending;
    // A focused segment can receive repeated Space key-down events after the save completes.
    for (var button : buttons) Buttons.cancelPress(button);
    strip.setRunning(pending);
    updateEnabled();
  }

  public void setMixed(boolean mixed) {
    this.mixed = mixed;
    if (mixed) group.clearSelection();
    else buttons.get(selected).setSelected(true);
    track.select(mixed ? null : buttons.get(selected));
    showDescription();
  }

  public void setUnset() {
    setMixed(true);
    setDescription("Not set.");
  }

  public void setInherited(boolean inherited) {
    for (var button : buttons) {
      button.putClientProperty("kit.inherited", inherited);
      button.repaint();
    }
  }

  private void updateEnabled() {
    for (var button : buttons) {
      button.setEnabled(disabledReason == null);
      button.setToolTipText(disabledReason);
    }
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    status.setVisible(disabledReason != null || pending);
    revalidate();
  }

  private void choose(int index, boolean notify) {
    if (notify && (pending || disabledReason != null)) {
      if (mixed) group.clearSelection();
      else buttons.get(selected).setSelected(true);
      return;
    }
    mixed = false;
    selected = index;
    for (int i = 0; i < buttons.size(); i++) {
      buttons.get(i).setSelected(i == index);
      buttons.get(i).setFocusable(i == index);
    }
    track.select(buttons.get(index));
    showDescription();
    if (notify) {
      firePropertyChange("kit.edit", false, true);
      buttons.get(index).requestFocusInWindow();
      commit.accept(value());
    }
  }

  private void showDescription() {
    setDescription(
        mixed ? "Mixed values. Choosing sets all." : options.get(selected).description());
  }

  private void setDescription(String text) {
    description.setText(text);
    description.getAccessibleContext().setAccessibleName(text);
  }

  private static void bind(JToggleButton button, String key, Runnable action) {
    button.getInputMap().put(KeyStroke.getKeyStroke(key), key);
    button
        .getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                action.run();
              }
            });
  }

  /// The track draws the selected segment's raised face, so a new choice slides the face across
  /// from the segment it left.
  private static final class SegmentTrack extends StudioPanel {
    private final Motion.Value slide = new Motion.Value(this, Motion.STANDARD, 1f);
    private java.awt.@Nullable Rectangle from;
    private @Nullable JToggleButton chosen;

    SegmentTrack(int count) {
      super(new GridLayout(1, count, StudioTheme.px("stroke-hairline"), 0));
      setOpaque(false);
      int inset = StudioTheme.px("stroke-hairline") * 2;
      setBorder(javax.swing.BorderFactory.createEmptyBorder(inset, inset, inset, inset));
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      size.height = Math.max(size.height, StudioTheme.px("control-height"));
      return size;
    }

    @Override
    protected void paintComponent(java.awt.Graphics graphics) {
      var g = (java.awt.Graphics2D) graphics.create();
      try {
        g.setRenderingHint(
            java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        int stroke = StudioTheme.px("stroke-hairline");
        int radius = StudioTheme.px("radius-md") * 2;
        g.setColor(StudioTheme.color("surface-base"));
        g.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius);
        g.setColor(StudioTheme.color("border-subtle"));
        g.setStroke(new java.awt.BasicStroke(stroke));
        g.drawRoundRect(0, 0, getWidth() - stroke, getHeight() - stroke, radius, radius);
        paintThumb(g, stroke);
      } finally {
        g.dispose();
      }
    }

    void select(@Nullable JToggleButton button) {
      if (button == chosen) return;
      from = chosen == null || button == null ? null : thumb(chosen);
      chosen = button;
      slide.jump(0f);
      slide.animateTo(1f);
      repaint();
    }

    /// The face's bounds now, between the segment it left and the one it is moving to.
    private java.awt.Rectangle thumb(JToggleButton target) {
      var to = target.getBounds();
      float progress = slide.get();
      if (from == null || progress >= 1f) return to;
      return new java.awt.Rectangle(
          Math.round(from.x + (to.x - from.x) * progress),
          to.y,
          Math.round(from.width + (to.width - from.width) * progress),
          to.height);
    }

    private void paintThumb(java.awt.Graphics2D g, int stroke) {
      if (chosen == null) return;
      var face = thumb(chosen);
      int radius = StudioTheme.px("radius-sm") * 2;
      if (chosen.isEnabled()) {
        g.setColor(StudioTheme.color("surface-raised"));
        g.fillRoundRect(face.x, face.y, face.width, face.height, radius, radius);
      }
      g.setColor(StudioTheme.color(chosen.isEnabled() ? "border-control" : "border-subtle"));
      g.drawRoundRect(face.x, face.y, face.width - stroke, face.height - stroke, radius, radius);
    }
  }

  private static final class RadioSegment extends Buttons.RadioButton {
    private final Motion.Value pointer = Motion.pointer(this);

    RadioSegment(String title) {
      super(title);
    }

    @Override
    public void updateUI() {
      setUI(Buttons.quietToggle("", Buttons.Height.COMPACT).getUI());
    }

    @Override
    protected void paintComponent(java.awt.Graphics graphics) {
      var g = (java.awt.Graphics2D) graphics.create();
      try {
        g.setRenderingHint(
            java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        int stroke = StudioTheme.px("stroke-hairline");
        int radius = StudioTheme.px("radius-sm") * 2;
        // The track draws the selected face, so a segment adds only hover and press over it.
        if (isEnabled()) {
          var shape =
              new java.awt.geom.RoundRectangle2D.Float(
                  0, 0, getWidth(), getHeight(), radius, radius);
          Motion.fill(g, pointer.get(), shape, isSelected());
        }
        if (isSelected() && pointer.get() > 1f) {
          g.setColor(StudioTheme.color(isEnabled() ? "border-control" : "border-subtle"));
          g.setStroke(new java.awt.BasicStroke(stroke));
          g.drawRoundRect(0, 0, getWidth() - stroke, getHeight() - stroke, radius, radius);
        }
        g.setFont(getFont());
        g.setColor(
            StudioTheme.color(
                !isEnabled()
                    ? "text-disabled"
                    : getModel().isRollover()
                        ? "text-primary"
                        : isSelected() && !Boolean.TRUE.equals(getClientProperty("kit.inherited"))
                            ? "text-primary"
                            : "text-secondary"));
        var metrics = g.getFontMetrics();
        g.drawString(
            getText(),
            Math.max(StudioTheme.px("space-4"), (getWidth() - metrics.stringWidth(getText())) / 2),
            (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
        if (hasFocus()) {
          int focus = StudioTheme.px("stroke-focus");
          g.setColor(StudioTheme.color("focus-ring"));
          g.setStroke(new java.awt.BasicStroke(focus));
          g.drawRoundRect(
              focus / 2, focus / 2, getWidth() - focus, getHeight() - focus, radius, radius);
        }
      } finally {
        g.dispose();
      }
    }
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null)
      accessibleContext =
          new QuietPanel() {
            @Override
            public AccessibleRole getAccessibleRole() {
              return AccessibleRole.GROUP_BOX;
            }
          };
    return accessibleContext;
  }
}
