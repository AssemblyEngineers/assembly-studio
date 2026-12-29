package org.assemblyengine.studio.ui.kit;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Picks one element name from tiles that each show the element's picture. Arrow keys move between
/// tiles and Space or Return picks the focused one, so a picture never has to be clicked.
public final class PicturePicker extends StudioPanel {
  /// One tile: the element's name, how it is labelled and its picture, if the extension has one.
  /// `missing` marks a written name the site has no element for, shown so a value is never hidden.
  public record Choice(
      String name, String label, Optional<Contributions.Picture> picture, boolean missing) {
    public Choice {
      Objects.requireNonNull(name);
      Objects.requireNonNull(label);
      Objects.requireNonNull(picture);
    }

    public Choice(String name, String label, Optional<Contributions.Picture> picture) {
      this(name, label, picture, false);
    }
  }

  private static final int COLUMNS = 3;

  private final List<Choice> choices;
  private final List<JToggleButton> tiles = new ArrayList<>();
  private final List<TileFace> faces = new ArrayList<>();
  private final JLabel status = StudioTheme.fg(new JLabel(), "text-secondary");
  private final JLabel message = StudioTheme.fg(new JLabel(), "danger-text");
  private final PendingStrip strip = new PendingStrip();
  private @Nullable String disabledReason;
  private boolean pending;
  private int selected = -1;
  private int focused;
  private int columns = COLUMNS;
  private final GridLayout layout;
  private Consumer<String> commit = name -> {};

  public PicturePicker(String name, List<Choice> choices, @Nullable String value) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    if (choices.isEmpty()) throw new IllegalArgumentException("Choices are empty");
    this.choices = new ArrayList<>(choices);
    setOpaque(false);
    getAccessibleContext().setAccessibleName(name);
    int gap = StudioTheme.px("space-4");
    layout = new GridLayout(0, COLUMNS, gap, gap);
    var grid = new StudioPanel(layout);
    // The tiles start a step below the heading, as a list's first row does.
    setBorder(org.assemblyengine.studio.ui.Ui.pad(gap, 0, 0, 0));
    grid.setOpaque(false);
    for (int i = 0; i < this.choices.size(); i++) {
      int index = i;
      var face = new TileFace(this.choices.get(i));
      var tile = tile(face);
      faces.add(face);
      tile.addActionListener(event -> choose(index));
      bind(tile, "LEFT", () -> move(-1));
      bind(tile, "RIGHT", () -> move(1));
      bind(tile, "UP", () -> move(-columns));
      bind(tile, "DOWN", () -> move(columns));
      bind(tile, "HOME", () -> focus(0));
      bind(tile, "END", () -> focus(tiles.size() - 1));
      bind(tile, "ENTER", () -> choose(index));
      tiles.add(tile);
      grid.add(tile);
    }
    add(grid, BorderLayout.CENTER);
    var notes = new StudioPanel();
    notes.setOpaque(false);
    notes.setLayout(new javax.swing.BoxLayout(notes, javax.swing.BoxLayout.Y_AXIS));
    status.setFont(StudioTheme.font("ui-small"));
    status.setVisible(false);
    message.setFont(StudioTheme.font("ui-small"));
    message.setName("pictureMissing");
    notes.add(strip);
    notes.add(message);
    notes.add(status);
    add(notes, BorderLayout.SOUTH);
    setValue(value);
    restOnlyWhenAsked();
  }

  // The picker holds focus only when [#landing] gives it, so tabbing in by hand lands on a tile.
  private void restOnlyWhenAsked() {
    setFocusable(false);
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            if (!event.isTemporary()) setFocusable(false);
            repaint();
          }
        });
    for (var key : List.of("LEFT", "RIGHT", "UP", "DOWN")) bind(this, key, () -> focus(0));
    // Held here so neither key reaches a button or command further out.
    for (var key : List.of("ENTER", "SPACE")) bind(this, key, () -> {});
  }

  @Override
  public void doLayout() {
    // The parents were asked for the height of the old columns. Ask again once this pass ends.
    if (fitColumns(getWidth())) SwingUtilities.invokeLater(this::revalidate);
    super.doLayout();
  }

  /// Takes the columns that fit a picker `width` wide, fewer in a narrow Inspector so each tile is
  /// wide enough for its whole name. A host that knows the width before the first layout calls
  /// this, so the height first asked for is the one the picker keeps. Returns whether the columns
  /// changed.
  public boolean fitColumns(int width) {
    var insets = getInsets();
    // Studio validates what joins a shown window before it has a size, which says nothing of the
    // columns that will fit.
    int inner = width - insets.left - insets.right;
    if (inner <= 0) return false;
    int gap = layout.getHgap();
    int widest = 0;
    for (var tile : tiles) widest = Math.max(widest, tile.getPreferredSize().width);
    int fit = Math.clamp((inner + gap) / (widest + gap), 1, COLUMNS);
    if (fit == columns) return false;
    columns = fit;
    layout.setColumns(fit);
    tiles.getFirst().getParent().invalidate();
    return true;
  }

  // The ring of the picker itself, which shows where focus is while no tile has it.
  @Override
  protected void paintChildren(Graphics g) {
    super.paintChildren(g);
    if (!isFocusOwner()) return;
    int stroke = StudioTheme.px("stroke-focus");
    var ring = tiles.getFirst().getParent().getBounds();
    ring.grow(stroke, stroke);
    ring = ring.intersection(new Rectangle(getSize()));
    var g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setColor(StudioTheme.color("focus-ring"));
    g2.setStroke(new BasicStroke(stroke));
    int radius = StudioTheme.px("radius-md") * 2;
    g2.drawRoundRect(
        ring.x + stroke / 2,
        ring.y + stroke / 2,
        ring.width - stroke,
        ring.height - stroke,
        radius,
        radius);
    g2.dispose();
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  public void onCommit(Consumer<String> listener) {
    commit = listener;
  }

  /// Lets Delete or Backspace on a tile clear an optional setting, as Delete removes a reference
  /// from a list. `clear` is the host's own removal, so the picker never writes it itself.
  public void onClear(Runnable clear) {
    for (var tile : tiles) {
      bind(tile, "DELETE", clear);
      bind(tile, "BACK_SPACE", clear);
    }
  }

  /// The tile that takes focus when the builder tabs into the picker: the picked one, or the first.
  public JComponent focusTarget() {
    return tiles.get(focused);
  }

  /// Where focus goes when Studio moves it into the picker: the picked tile, or the picker itself
  /// when nothing is picked. From the picker Return and Space pick nothing, so a key meant for the
  /// control that stood here writes no element. Tab and the arrow keys go on to the first tile.
  public JComponent landing() {
    if (selected >= 0) return focusTarget();
    focused = 0;
    roveFocus();
    setFocusable(true);
    return this;
  }

  /// The picked name, or null when nothing listed is picked.
  public @Nullable String value() {
    return selected < 0 ? null : choices.get(selected).name();
  }

  /// Shows `value` as picked. A name that is not listed leaves no tile picked.
  public void setValue(@Nullable String value) {
    selected = -1;
    for (int i = 0; i < choices.size(); i++) if (choices.get(i).name().equals(value)) selected = i;
    for (int i = 0; i < tiles.size(); i++) tiles.get(i).setSelected(i == selected);
    focused = Math.max(0, selected);
    roveFocus();
    var missing = selected >= 0 && choices.get(selected).missing() ? value : null;
    String text =
        missing == null ? null : "No element named " + missing + " in this site. Choose another.";
    message.setText(text == null ? "" : org.assemblyengine.studio.ui.Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null);
  }

  /// What the picker says about a picked name the site has no element for, or null.
  public @Nullable String missingMessage() {
    return message.isVisible() ? message.getAccessibleContext().getAccessibleName() : null;
  }

  public List<Choice> choices() {
    return List.copyOf(choices);
  }

  /// Takes each choice's picture from `pictures` in place, so the tiles, the picked one and focus
  /// stay as they are. A picture equal to the one a tile shows leaves that tile alone. A missing
  /// name has no picture to ask for.
  public void setPictures(Function<String, Optional<Contributions.Picture>> pictures) {
    for (int i = 0; i < choices.size(); i++) {
      var shown = choices.get(i);
      if (shown.missing()) continue;
      var picture = pictures.apply(shown.name());
      if (picture.equals(shown.picture())) continue;
      var next = new Choice(shown.name(), shown.label(), picture);
      choices.set(i, next);
      faces.get(i).choice = next;
      describe(tiles.get(i), next);
      tiles.get(i).repaint();
    }
  }

  public void setDisabledReason(@Nullable String reason) {
    disabledReason = reason;
    updateEnabled();
  }

  public void setPending(boolean pending) {
    if (this.pending == pending) return;
    this.pending = pending;
    // The tiles retain focus during a save. Release must still belong to a fresh press.
    for (var tile : tiles) Buttons.cancelPress(tile);
    strip.setRunning(pending);
    updateEnabled();
  }

  private void updateEnabled() {
    for (var tile : tiles) {
      tile.setEnabled(disabledReason == null);
      tile.setToolTipText(disabledReason);
    }
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    status.setVisible(disabledReason != null || pending);
    revalidate();
  }

  private void move(int step) {
    int next = focused + step;
    if (next >= 0 && next < tiles.size()) focus(next);
  }

  private void focus(int index) {
    focused = index;
    roveFocus();
    tiles.get(index).requestFocusInWindow();
  }

  // Only one tile takes Tab focus, so the picker is one stop in the Inspector's tab order.
  private void roveFocus() {
    for (int i = 0; i < tiles.size(); i++) tiles.get(i).setFocusable(i == focused);
  }

  private void choose(int index) {
    if (pending || disabledReason != null) {
      setValue(value());
      return;
    }
    boolean changed = index != selected;
    setValue(choices.get(index).name());
    tiles.get(index).requestFocusInWindow();
    if (changed) {
      firePropertyChange("kit.edit", false, true);
      commit.accept(value());
    }
  }

  private static void bind(JComponent component, String key, Runnable action) {
    component.getInputMap().put(KeyStroke.getKeyStroke(key), key);
    component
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

  /// The tile for one choice, for tests.
  public JToggleButton tile(int index) {
    return tiles.get(index);
  }

  private static JToggleButton tile(TileFace face) {
    var choice = face.choice;
    var tile = Buttons.drawnToggle(choice.label(), AccessibleRole.RADIO_BUTTON, face);
    tile.setFont(StudioTheme.font("ui-small"));
    tile.getAccessibleContext().setAccessibleName(choice.label());
    describe(tile, choice);
    return tile;
  }

  private static void describe(JToggleButton tile, Choice choice) {
    tile.getAccessibleContext()
        .setAccessibleDescription(
            choice.missing()
                ? "Not found"
                : choice.picture().isPresent() ? "With a picture" : "No picture supplied");
  }

  /// A tile is the choice's picture above its name, outlined in the accent once picked.
  private static final class TileFace implements Buttons.Face {
    private Choice choice;

    private TileFace(Choice choice) {
      this.choice = choice;
    }

    @Override
    public Dimension preferredSize(JToggleButton tile) {
      var metrics = tile.getFontMetrics(tile.getFont());
      int inset = StudioTheme.px("space-6");
      return new Dimension(
          metrics.stringWidth(choice.label()) + 2 * inset,
          StudioTheme.px("control-height") * 2 + metrics.getHeight() + 3 * inset);
    }

    @Override
    public void paint(JToggleButton tile, Graphics2D g) {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      int width = tile.getWidth();
      int height = tile.getHeight();
      int stroke = StudioTheme.px("stroke-hairline");
      int radius = StudioTheme.px("radius-md") * 2;
      int inset = StudioTheme.px("space-6");
      boolean picked = tile.isSelected();
      var model = tile.getModel();
      g.setColor(
          StudioTheme.color(
              model.isPressed()
                  ? "surface-pressed"
                  : picked
                      ? "surface-selected"
                      : model.isRollover() ? "surface-hover" : "surface-base"));
      g.fillRoundRect(0, 0, width - stroke, height - stroke, radius, radius);
      g.setStroke(new BasicStroke(stroke));
      g.setColor(StudioTheme.color(picked ? "accent" : "border-subtle"));
      g.drawRoundRect(0, 0, width - stroke, height - stroke, radius, radius);
      var metrics = g.getFontMetrics(tile.getFont());
      int textTop = height - inset - metrics.getHeight();
      var box = new Rectangle(inset, inset, width - 2 * inset, textTop - 2 * inset);
      String ink = tile.isEnabled() ? "text-primary" : "text-disabled";
      if (choice.missing()) {
        g.setFont(tile.getFont());
        g.setColor(StudioTheme.color(tile.isEnabled() ? "danger-text" : "text-disabled"));
        String note = "Not found";
        g.drawString(
            note,
            box.x + Math.max(0, (box.width - metrics.stringWidth(note)) / 2),
            box.y + (box.height + metrics.getAscent()) / 2);
      } else if (choice.picture().isPresent()) {
        PicturePainter.paint(g, choice.picture().get(), box, ink);
      } else {
        g.setColor(StudioTheme.color("border-subtle"));
        g.drawLine(box.x, box.y + box.height / 2, box.x + box.width, box.y + box.height / 2);
      }
      g.setFont(tile.getFont());
      g.setColor(
          StudioTheme.color(tile.isEnabled() ? picked ? "text-primary" : "text-secondary" : ink));
      String text = choice.label();
      int available = width - 2 * inset;
      while (metrics.stringWidth(text) > available && text.length() > 1)
        text = text.substring(0, text.length() - 2) + "…";
      g.drawString(
          text,
          Math.max(inset, (width - metrics.stringWidth(text)) / 2),
          textTop + metrics.getAscent());
      if (tile.hasFocus()) {
        int focus = StudioTheme.px("stroke-focus");
        g.setColor(StudioTheme.color("focus-ring"));
        g.setStroke(new BasicStroke(focus));
        g.drawRoundRect(focus / 2, focus / 2, width - focus, height - focus, radius, radius);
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
