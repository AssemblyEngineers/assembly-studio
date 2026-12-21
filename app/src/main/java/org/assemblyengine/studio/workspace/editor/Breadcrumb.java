package org.assemblyengine.studio.workspace.editor;

import com.formdev.flatlaf.ui.FlatUIUtils;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;

/// The breadcrumb above a file's source: the file's path, then the element under the caret and its
/// kind.
///
/// The text stays one plain string, which is what the tooltip, assistive technology and tests read.
/// Only the drawing differs: the part the caret is in, the element's name or else the file's name,
/// takes primary ink and the rest stays muted, so the eye lands on where the caret is rather than
/// on the folders above it. When the row is too narrow for the whole string, the label's own elided
/// drawing takes over in one color.
final class Breadcrumb extends JLabel {
  /// Separates the parts of the text. [CaretReport] builds the string with it.
  static final String SEPARATOR = "  ›  ";

  Breadcrumb() {
    setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(this, "text-muted");
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var text = getText();
    var metrics = getFontMetrics(getFont());
    var insets = getInsets();
    int room = getWidth() - insets.left - insets.right;
    if (text == null || text.isEmpty() || metrics.stringWidth(text) > room) {
      super.paintComponent(graphics);
      return;
    }
    var g = (Graphics2D) graphics.create();
    try {
      FlatUIUtils.setRenderingHints(g);
      g.setFont(getFont());
      int baseline =
          insets.top
              + (getHeight() - insets.top - insets.bottom - metrics.getHeight()) / 2
              + metrics.getAscent();
      int x = insets.left;
      for (var run : runs(text)) {
        g.setColor(StudioTheme.color(run.primary() ? "text-primary" : "text-muted"));
        FlatUIUtils.drawString(this, g, run.text(), x, baseline);
        x += metrics.stringWidth(run.text());
      }
    } finally {
      g.dispose();
    }
  }

  /// One stretch of text in one ink.
  record Run(String text, boolean primary) {}

  /// Splits the breadcrumb into the stretches it is drawn in. With an element, its name is the
  /// primary stretch; with only a file, the file's name after its folders is.
  static List<Run> runs(String text) {
    var parts = text.split(SEPARATOR, -1);
    var runs = new ArrayList<Run>();
    if (parts.length == 1) {
      int slash = text.lastIndexOf('/') + 1;
      if (slash > 0) runs.add(new Run(text.substring(0, slash), false));
      runs.add(new Run(text.substring(slash), true));
      return runs;
    }
    for (int index = 0; index < parts.length; index++) {
      if (index > 0) runs.add(new Run(SEPARATOR, false));
      runs.add(new Run(parts[index], index == 1));
    }
    return runs;
  }
}
