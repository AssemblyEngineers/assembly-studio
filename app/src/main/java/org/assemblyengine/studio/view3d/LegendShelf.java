package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.Objects;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// The room an extension's legend takes in the status row, and the note that explains a legend the
/// canvas had to shorten.
///
/// The legend paints over the canvas, so the shelf only reserves the width the status row must
/// leave free. The note is a tooltip with no paint of its own: it sits over the painted legend when
/// that is on the canvas, and otherwise rides on the shelf.
final class LegendShelf {
  private final JPanel shelf = new StudioPanel();
  private final JLabel tooltip = new JLabel();

  LegendShelf() {
    shelf.setOpaque(false);
    shelf.setName("previewLegendShelf");
    // The key's switches are placed over the painted key.
    shelf.setLayout(null);
    shelf.setVisible(false);
    tooltip.setVisible(false);
  }

  JPanel shelf() {
    return shelf;
  }

  void mountTooltipOn(JLayeredPane canvas) {
    canvas.add(tooltip, JLayeredPane.PALETTE_LAYER);
  }

  /// Places the note's tooltip over the painted legend, or moves the note to the shelf when the
  /// legend is not on the canvas.
  void syncNote(
      ExtensionOverlayLayer.@Nullable LegendNote note, Component pane, JLayeredPane canvas) {
    if (note == null) {
      tooltip.setVisible(false);
      shelfTooltip(null);
      return;
    }
    var hit = SwingUtilities.convertRectangle(pane, note.bounds(), canvas);
    boolean floating = hit.intersects(new Rectangle(canvas.getSize()));
    if (floating) {
      tooltip.setBounds(hit);
      if (!Objects.equals(tooltip.getToolTipText(), note.text()))
        tooltip.setToolTipText(note.text());
    }
    tooltip.setVisible(floating);
    shelfTooltip(floating ? null : note.text());
  }

  /// Sizes the shelf to `desired`, and returns whether that changed anything, which asks the status
  /// row to lay out again.
  boolean fit(Dimension desired) {
    boolean show = desired.width > 0;
    if (shelf.isVisible() == show && !(show && !desired.equals(shelf.getPreferredSize())))
      return false;
    shelf.setPreferredSize(desired);
    shelf.setVisible(show);
    return true;
  }

  private void shelfTooltip(@Nullable String text) {
    if (!Objects.equals(shelf.getToolTipText(), text)) shelf.setToolTipText(text);
  }
}
