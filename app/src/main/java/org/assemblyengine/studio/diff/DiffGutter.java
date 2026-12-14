package org.assemblyengine.studio.diff;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

/// The strip left of a diff's text: the line number in each version, a + or - sign for a changed
/// line, and a bar beside the change the reader is on.
///
/// It paints the same background as the text beside it, so a changed line reads as one band across
/// both. The sign carries the meaning that the colors only back up.
final class DiffGutter extends JComponent {
  /// What a gutter line stands for.
  enum Type {
    /// A line of the diff.
    ROW,
    /// A placeholder for hidden unchanged lines.
    FOLD,
    /// A note that is not part of either text.
    NOTE
  }

  /// What the gutter shows for one line of the text area.
  ///
  /// @param type what the line is
  /// @param kind whether a row is shared, added or removed; null for a fold or a note
  /// @param beforeNumber the row's line number in the old text, or 0
  /// @param afterNumber the row's line number in the new text, or 0
  record Entry(Type type, TextDiff.Kind kind, int beforeNumber, int afterNumber) {}

  private static final int BAR_WIDTH = 3;

  private final RSyntaxTextArea area;
  private final IntFunction<Entry> entries;
  private final IntPredicate onCurrentChange;
  private int digits = 2;

  DiffGutter(RSyntaxTextArea area, IntFunction<Entry> entries, IntPredicate onCurrentChange) {
    this.area = area;
    this.entries = entries;
    this.onCurrentChange = onCurrentChange;
    setOpaque(true);
  }

  /// Makes room for line numbers of up to this many digits.
  void setDigits(int digits) {
    this.digits = Math.max(2, digits);
    revalidate();
    repaint();
  }

  @Override
  public Dimension getPreferredSize() {
    var metrics = getFontMetrics(font());
    int cell = metrics.charWidth('0');
    int pad = StudioTheme.px("space-8");
    // The bar, the old numbers, the new numbers, the sign, and the line at the right edge, each
    // after a gap.
    int width = BAR_WIDTH + pad + digits * cell + pad + digits * cell + pad + cell + pad + 1;
    return new Dimension(width, 1);
  }

  private static Font font() {
    return StudioTheme.font("code");
  }

  @Override
  protected void paintComponent(Graphics g) {
    var g2 = (Graphics2D) g.create();
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    var clip = g2.getClipBounds();
    int top = area.getInsets().top;
    int height = area.getLineHeight();
    var font = font();
    g2.setFont(font);
    var metrics = g2.getFontMetrics();
    int cell = metrics.charWidth('0');
    int pad = StudioTheme.px("space-8");
    int oldRight = BAR_WIDTH + pad + digits * cell;
    int newRight = oldRight + pad + digits * cell;
    int signX = newRight + pad;

    g2.setColor(StudioTheme.color("surface-editor"));
    g2.fillRect(clip.x, clip.y, clip.width, clip.height);

    int first = Math.max(0, (clip.y - top) / height);
    int last = Math.min(area.getLineCount() - 1, (clip.y + clip.height - top) / height);
    for (int line = first; line <= last; line++) {
      int y = top + line * height;
      var entry = entries.apply(line);
      var ground = ground(entry);
      if (ground != null) {
        g2.setColor(ground);
        g2.fillRect(0, y, getWidth(), height);
      }
      if (entry.type() != Type.ROW) {
        continue;
      }

      int baseline = y + area.getMaxAscent();
      g2.setColor(StudioTheme.color("text-muted"));
      number(g2, entry.beforeNumber(), oldRight, baseline);
      number(g2, entry.afterNumber(), newRight, baseline);

      if (entry.kind() == TextDiff.Kind.ADDED) {
        g2.setFont(font.deriveFont(Font.BOLD));
        g2.setColor(StudioTheme.color("success-text"));
        g2.drawString("+", signX, baseline);
        g2.setFont(font);
      } else if (entry.kind() == TextDiff.Kind.REMOVED) {
        g2.setFont(font.deriveFont(Font.BOLD));
        g2.setColor(StudioTheme.color("danger-text"));
        g2.drawString("-", signX, baseline);
        g2.setFont(font);
      }
    }

    // The bar goes over the line tints, so it is drawn last.
    g2.setColor(StudioTheme.color("accent"));
    for (int line = first; line <= last; line++) {
      if (onCurrentChange.test(line)) {
        g2.fillRect(0, top + line * height, BAR_WIDTH, height);
      }
    }

    g2.setColor(StudioTheme.color("border-subtle"));
    g2.fillRect(getWidth() - 1, clip.y, 1, clip.height);
    g2.dispose();
  }

  private static Color ground(Entry entry) {
    return switch (entry.type()) {
      case FOLD -> StudioTheme.color("surface-header");
      case NOTE -> null;
      case ROW ->
          switch (entry.kind()) {
            case ADDED -> StudioTheme.color("diff-added-bg");
            case REMOVED -> StudioTheme.color("diff-removed-bg");
            case CONTEXT -> null;
          };
    };
  }

  /// Draws a line number right-aligned to `right`; a 0 is a line the version does not have.
  private static void number(Graphics2D g2, int number, int right, int baseline) {
    if (number == 0) {
      return;
    }
    var text = Integer.toString(number);
    g2.drawString(text, right - g2.getFontMetrics().stringWidth(text), baseline);
  }
}
