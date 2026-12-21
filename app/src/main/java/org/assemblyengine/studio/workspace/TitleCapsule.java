package org.assemblyengine.studio.workspace;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A rounded capsule beside the site's name in the top bar, holding one piece of the site's state
/// such as its world snapshot or the selected element's solve.
///
/// The name and its capsules read as one title, the way a document's name and its status sit
/// together in a native editor's title bar. The capsule is a quiet surface with a hairline edge, so
/// the controls inside keep their own hover and focus marks.
final class TitleCapsule extends StudioPanel {
  TitleCapsule(LayoutManager layout) {
    super(layout);
    setOpaque(false);
    int stroke = StudioTheme.px("stroke-hairline");
    setBorder(Ui.pad(stroke, StudioTheme.px("space-4"), stroke, StudioTheme.px("space-4")));
  }

  @Override
  public Dimension getMaximumSize() {
    return getPreferredSize();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int arc = getHeight();
      g.setColor(StudioTheme.color("surface-panel"));
      g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
      boolean contrast = StudioTheme.current() == Theme.HIGH_CONTRAST;
      g.setColor(StudioTheme.color(contrast ? "border-control" : "border-subtle"));
      g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
    } finally {
      g.dispose();
    }
  }
}
