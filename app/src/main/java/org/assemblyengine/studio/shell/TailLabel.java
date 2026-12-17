package org.assemblyengine.studio.shell;

import java.awt.FontMetrics;
import javax.swing.JLabel;

/// A label for a path that, when too wide, drops the start and keeps the end.
///
/// Two sites often share a folder name and differ only in the folders above it, so the end of the
/// path is what a person needs. The full text stays in the tooltip and the accessible name.
final class TailLabel extends JLabel {
  private static final String ELLIPSIS = "…";
  private final String full;

  TailLabel(String text) {
    super(text);
    full = text;
    putClientProperty("html.disable", true);
    setToolTipText(text);
    getAccessibleContext().setAccessibleName(text);
  }

  @Override
  public void setBounds(int x, int y, int width, int height) {
    super.setBounds(x, y, width, height);
    super.setText(
        fit(full, getFontMetrics(getFont()), width - getInsets().left - getInsets().right));
  }

  static String fit(String text, FontMetrics metrics, int width) {
    if (width <= 0 || metrics.stringWidth(text) <= width) return text;
    int start = 1;
    while (start < text.length() && metrics.stringWidth(ELLIPSIS + text.substring(start)) > width)
      start++;
    return ELLIPSIS + text.substring(start);
  }
}
