package org.assemblyengine.studio.ui.kit;

import java.awt.FontMetrics;
import java.util.List;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;

/// Sizes popups to their anchor and wraps text when the column cannot contain a whole line.
public final class PopupText {
  private PopupText() {}

  static int width(JComponent anchor, List<String> lines) {
    FontMetrics metrics = anchor.getFontMetrics(StudioTheme.font("ui-body"));
    int widest = 0;
    for (var line : lines) widest = Math.max(widest, metrics.stringWidth(line));
    int inset = StudioTheme.px("space-24") + StudioTheme.px("space-12");
    return Math.max(
        anchor.getWidth(), Math.min(StudioTheme.px("dialog-width-compact"), widest + inset));
  }

  /// `text` as HTML lines no wider than `width`, broken between words where it can be.
  public static String wrap(String text, FontMetrics metrics, int width) {
    var output = new StringBuilder();
    var line = new StringBuilder();
    int lineWidth = 0;
    int lastSpace = -1;
    for (int offset = 0; offset < text.length(); ) {
      int point = text.codePointAt(offset);
      int count = Character.charCount(point);
      int characterWidth = metrics.charWidth(point);
      if (point == '\n' || (lineWidth > 0 && lineWidth + characterWidth > width)) {
        if (!output.isEmpty()) output.append("<br>");
        if (point != '\n' && lastSpace >= 0) {
          output.append(Html.escape(line.substring(0, lastSpace)));
          line.delete(0, lastSpace + 1);
          lineWidth = metrics.stringWidth(line.toString());
        } else {
          output.append(Html.escape(line.toString()));
          line.setLength(0);
          lineWidth = 0;
        }
        lastSpace = -1;
      }
      if (line.isEmpty() && Character.isWhitespace(point)) {
        offset += count;
        continue;
      }
      if (point != '\n') {
        if (Character.isWhitespace(point)) lastSpace = line.length();
        line.appendCodePoint(point);
        lineWidth += characterWidth;
      }
      offset += count;
    }
    if (!output.isEmpty()) output.append("<br>");
    output.append(Html.escape(line.toString()));
    return output.toString();
  }
}
