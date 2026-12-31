package org.assemblyengine.studio.kits;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.ListCellRenderer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The palette of a `.aekit` kit: the roles and then the braces, each with its swatch, name, block
/// and legend letter, and last the empty cell. The headings are drawn by the first row of their
/// group, so the list keeps one row for each paint and the arrow keys pass over nothing. The dock
/// is low and a kit can have 26 paints, so a row is one line unless there are partial heights or
/// something to say of its letter.
final class PaintRows implements ListCellRenderer<String> {
  private static final List<String> SLOPES = List.of("Flat", "Gentle", "Diagonal", "Steep");
  private static final String SLOPED = "Changes with the slope";
  // Left out of the row, where it would push most blocks' own names out of sight.
  private static final String VANILLA = "minecraft:";

  private final List<Kit.Fill> fills;
  private final List<KitDetails.Paint> paints;
  private final KitLetters letters;
  private final boolean keys;

  /// @param keys whether the digit keys choose a paint, which they do not in a read-only kit
  PaintRows(List<Kit.Fill> fills, List<KitDetails.Paint> paints, KitLetters letters, boolean keys) {
    this.fills = fills;
    this.paints = paints;
    this.letters = letters;
    this.keys = keys;
  }

  @Override
  public Component getListCellRendererComponent(
      JList<? extends String> list, String value, int index, boolean selected, boolean focused) {
    var paint = index < paints.size() ? paints.get(index) : null;
    var row = new Row(selected, list.hasFocus());
    // Clear of the selection's rounded edge, which is inset from the list's own.
    int pad = StudioTheme.px("space-8");
    // Only enough below to keep neighboring swatches apart: more and the dock shows four paints.
    row.setBorder(Ui.pad(0, pad, StudioTheme.px("stroke-hairline"), pad));
    var swatch = new JLabel(swatch(paint, index));
    swatch.setVerticalAlignment(JLabel.TOP);
    row.add(swatch, BorderLayout.WEST);
    var text = new StudioPanel();
    text.setOpaque(false);
    text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
    // Empty is always 0; only the first nine paints have a digit.
    var key = !keys ? "" : paint == null ? "0" : index < 9 ? String.valueOf(index + 1) : "";
    boolean hasHeights = paint != null && !paint.variants().isEmpty();
    text.add(line(value, paint, key, hasHeights));
    if (paint != null) {
      if (hasHeights) text.add(heightRows(paint));
      say(text, paint.name());
    }
    row.add(text, BorderLayout.CENTER);
    var cell = new StudioPanel(new BorderLayout());
    cell.setOpaque(false);
    cell.add(row, BorderLayout.CENTER);
    heading(cell, index);
    speak(cell, value, paint, key);
    return cell;
  }

  /// The name, then the block in what room is left, then the digit at the right, on one baseline.
  private static Component line(
      String name, KitDetails.@Nullable Paint paint, String key, boolean hasHeights) {
    var line = new StudioPanel(new GridBagLayout());
    line.setOpaque(false);
    line.setAlignmentX(Component.LEFT_ALIGNMENT);
    var at = new GridBagConstraints();
    at.anchor = GridBagConstraints.BASELINE_LEADING;
    line.add(Ui.label(name, "text-primary"), at);
    at.weightx = 1;
    at.fill = GridBagConstraints.HORIZONTAL;
    at.insets = new Insets(0, StudioTheme.px("space-8"), 0, 0);
    line.add(
        hasHeights
            ? Box.createHorizontalGlue()
            : blockLabel(paint == null ? Optional.of("") : paint.block()),
        at);
    at.weightx = 0;
    if (!key.isEmpty()) line.add(Ui.small(key, "text-muted"), at);
    return line;
  }

  /// Keep the heights in their own column so a full height of 1 cannot be mistaken for a shortcut.
  private static Component heightRows(KitDetails.Paint paint) {
    var rows = new StudioPanel(new GridBagLayout());
    rows.setOpaque(false);
    rows.setAlignmentX(Component.LEFT_ALIGNMENT);
    heightRow(rows, "1 block", paint.blocks().getFirst());
    for (var variant : paint.variants()) heightRow(rows, variant.height(), variant.block());
    return rows;
  }

  private static void heightRow(StudioPanel rows, String height, String block) {
    var at = new GridBagConstraints();
    at.anchor = GridBagConstraints.BASELINE_LEADING;
    rows.add(Ui.small(height, "text-secondary"), at);
    at.weightx = 1;
    at.fill = GridBagConstraints.HORIZONTAL;
    at.insets = new Insets(0, StudioTheme.px("space-8"), 0, 0);
    at.gridwidth = GridBagConstraints.REMAINDER;
    rows.add(blockLabel(Optional.of(block)), at);
  }

  /// The block of a paint as its row shows it, cut off with an ellipsis when it does not fit.
  private static JLabel blockLabel(Optional<String> block) {
    var shown = block.map(id -> id.startsWith(VANILLA) ? id.substring(VANILLA.length()) : id);
    var label = Ui.small(shown.orElse(SLOPED), "text-muted");
    if (block.isPresent()) label.setFont(StudioTheme.font("code-small"));
    // With no least width of its own it is what gives way, never the name or the digit.
    label.setMinimumSize(new Dimension(0, label.getPreferredSize().height));
    return label;
  }

  private void say(StudioPanel text, String paint) {
    var status = status(paint);
    if (status.isEmpty()) return;
    boolean none = letters.standing(paint) == KitLetters.Standing.NONE_LEFT;
    var label = Ui.small(status, none ? "warning-text" : "text-muted");
    label.setAlignmentX(Component.LEFT_ALIGNMENT);
    text.add(label);
  }

  /// What a row says of a paint with no letter of its own, or nothing for one with a letter.
  private String status(String paint) {
    var letter = letters.letter(paint).map(given -> " " + given).orElse("");
    return switch (letters.standing(paint)) {
      case LEGEND -> "";
      case PAINTING -> "New letter" + letter;
      case IF_PAINTED -> "New letter" + letter + " if painted";
      case NONE_LEFT -> "No letter left";
      case ABSENT -> "No letter";
    };
  }

  private void heading(StudioPanel cell, int index) {
    if (index == paints.size()) {
      cell.setBorder(Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0));
      return;
    }
    boolean brace = paints.get(index).brace();
    if (index > 0 && paints.get(index - 1).brace() == brace) return;
    var heading = Ui.small(brace ? "Braces" : "Roles", "text-secondary");
    int pad = StudioTheme.px("space-8");
    heading.setBorder(
        Ui.pad(index == 0 ? 0 : StudioTheme.px("space-8"), pad, StudioTheme.px("space-2"), pad));
    cell.add(heading, BorderLayout.NORTH);
  }

  private void speak(StudioPanel cell, String value, KitDetails.@Nullable Paint paint, String key) {
    var name = new StringBuilder(value);
    var description = "";
    var tip = "";
    if (paint != null) {
      name.append(paint.brace() ? ", brace" : ", role").append(", ").append(spoken(paint.name()));
      var block = paint.block();
      if (!paint.variants().isEmpty()) {
        description = heights(paint, ", ");
        tip = "<html>" + heights(paint, "<br>") + "</html>";
      } else {
        description =
            block.isPresent() ? "Block " + block.get() : SLOPED + ". " + slopes(paint, ", ");
        tip = block.orElseGet(() -> "<html>" + slopes(paint, "<br>") + "</html>");
      }
    }
    if (!key.isEmpty()) name.append(", key ").append(key);
    cell.getAccessibleContext().setAccessibleName(name.toString());
    cell.getAccessibleContext().setAccessibleDescription(description);
    if (!tip.isEmpty()) cell.setToolTipText(tip);
  }

  /// The letter of a paint as assistive technology hears it.
  private String spoken(String paint) {
    var status = status(paint);
    if (status.isEmpty()) return "letter " + letters.letter(paint).orElse("");
    return status.substring(0, 1).toLowerCase(Locale.ROOT) + status.substring(1);
  }

  private static String heights(KitDetails.Paint paint, String between) {
    var each = new StringBuilder("Height 1, full block ").append(paint.blocks().getFirst());
    for (var variant : paint.variants())
      each.append(between)
          .append("Height ")
          .append(variant.height())
          .append(", ")
          .append(variant.block());
    return each.toString();
  }

  private static String slopes(KitDetails.Paint paint, String between) {
    var each = new StringBuilder();
    for (int i = 0; i < SLOPES.size(); i++) {
      if (i > 0) each.append(between);
      each.append(SLOPES.get(i)).append(": ").append(paint.blocks().get(i));
    }
    return each.toString();
  }

  /// A square for a role and a disc for a brace, as tall as a line and with the letter its cells
  /// show.
  private Icon swatch(KitDetails.@Nullable Paint paint, int index) {
    int size = StudioTheme.px("icon-md");
    var color =
        paint == null
            ? StudioTheme.color("surface-base")
            : StudioTheme.color(fills.get(index).colorToken());
    var letter = paint == null ? "" : letters.letter(paint.name()).orElse("");
    boolean disc = paint != null && paint.brace();
    return new Icon() {
      @Override
      public void paintIcon(Component c, Graphics graphics, int x, int y) {
        var g = (Graphics2D) graphics.create();
        try {
          g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
          g.setColor(color);
          if (disc) g.fillOval(x, y, size, size);
          else g.fillRect(x, y, size, size);
          g.setColor(StudioTheme.color("border-control"));
          if (disc) g.drawOval(x, y, size - 1, size - 1);
          else g.drawRect(x, y, size - 1, size - 1);
          if (!letter.isEmpty()) letter(g, letter, color, x, y, size);
        } finally {
          g.dispose();
        }
      }

      @Override
      public int getIconWidth() {
        return size;
      }

      @Override
      public int getIconHeight() {
        return size;
      }
    };
  }

  /// A row that paints its own selection, in the colors the lists use with the keys and without. A
  /// background set on it would not last: the theme refreshes whatever joins a displayed list and
  /// puts its own back.
  private static final class Row extends StudioPanel {
    private final boolean selected;
    private final boolean focused;

    Row(boolean selected, boolean focused) {
      super(new BorderLayout(StudioTheme.px("space-8"), 0));
      this.selected = selected;
      this.focused = focused;
      setOpaque(false);
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (selected) ListRows.paintSelection(g, getWidth(), getHeight(), focused);
    }
  }

  /// Draws a legend letter centered on a square of `fill`, as cells and swatches show it.
  static void letter(Graphics2D g, String letter, Color fill, int x, int y, int size) {
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setFont(StudioTheme.font("code-small"));
    g.setColor(KitColors.ink(fill));
    var metrics = g.getFontMetrics();
    g.drawString(
        letter,
        x + (size - metrics.stringWidth(letter)) / 2,
        y + (size - metrics.getHeight()) / 2 + metrics.getAscent());
  }
}
