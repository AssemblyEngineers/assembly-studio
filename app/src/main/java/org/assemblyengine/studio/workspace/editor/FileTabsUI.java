package org.assemblyengine.studio.workspace.editor;

import com.formdev.flatlaf.ui.FlatTabbedPaneUI;
import com.formdev.flatlaf.util.UIScale;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;

/// Draws the open file as a filled capsule and leaves the other tabs on the bare row.
///
/// A thin underline under one name among several was easy to lose, and the row read as a list of
/// links. The capsule is the same shape a toolbar button takes when pressed, so the active file is
/// found at a glance while the rest of the row stays quiet. Colors are read at paint time, so a
/// theme switch needs no restyle.
final class FileTabsUI extends FlatTabbedPaneUI {
  @Override
  protected void paintTabBackground(
      Graphics g, int placement, int index, int x, int y, int width, int height, boolean selected) {
    boolean hovered = !selected && index == getRolloverTab() && tabPane.isEnabledAt(index);
    if (!selected && !hovered) return;
    var g2 = (Graphics2D) g.create();
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int capsule = Math.min(height, UIScale.scale(StudioTheme.px("control-height-compact")));
      int top = y + (height - capsule) / 2;
      int arc = UIScale.scale(StudioTheme.px("radius-md")) * 2;
      g2.setColor(StudioTheme.color(selected ? "surface-selected" : "surface-hover"));
      g2.fillRoundRect(x, top, width, capsule, arc, arc);
      // In high contrast the fills sit close to black, so the open file also gets an outline.
      if (selected && StudioTheme.current() == Theme.HIGH_CONTRAST) {
        g2.setColor(StudioTheme.color("border-strong"));
        g2.drawRoundRect(x, top, width - 1, capsule - 1, arc, arc);
      }
    } finally {
      g2.dispose();
    }
  }

  /// The capsule carries the selection. An underline under it would be a second mark for one state.
  @Override
  protected void paintTabSelection(
      Graphics g, int placement, int index, int x, int y, int width, int height) {}
}
