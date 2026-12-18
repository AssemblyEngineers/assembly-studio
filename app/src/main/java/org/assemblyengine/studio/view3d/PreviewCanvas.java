package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.StudioLayers;

/// The layered canvas of the preview and what floats on it: the element pick banner, the new
/// elements notice, the canvas hints, and a drawing tool's prompt and inset.
///
/// The prompt sits along the bottom of the canvas and the inset above it at the right. The prompt
/// changes height without moving the world under the pointer: the scene's projection uses the whole
/// canvas, and only the part above the prompt takes edits. The banner, the notice and the hints
/// stack from the top of the drawing, centered over it.
final class PreviewCanvas {
  /// What the canvas reads from the view it floats over.
  interface Layout {
    /// The left edge of the drawing in canvas coordinates, which Top and Side inset.
    int contentLeft();

    /// The top of the drawing in canvas coordinates.
    int contentTop();

    /// The height a slice keeps clear at the floor of the canvas.
    int floorReserve();

    /// Runs after every layout, when the visible part of the scene may have changed.
    void laidOut();
  }

  private final JComponent center;
  private final CanvasHints hints;
  private final ElementPickBanner banner;
  private final NewElementsNotice notice;
  private final Layout layout;
  private final JLayeredPane canvas =
      new StudioLayers() {
        @Override
        public void doLayout() {
          layOut();
        }
      };
  private DrawingPrompt prompt;
  private JComponent inset;

  PreviewCanvas(
      JComponent center,
      CanvasHints hints,
      ElementPickBanner banner,
      NewElementsNotice notice,
      Layout layout) {
    this.center = center;
    this.hints = hints;
    this.banner = banner;
    this.notice = notice;
    this.layout = layout;
  }

  JLayeredPane component() {
    return canvas;
  }

  private void layOut() {
    int gap = StudioTheme.px("space-8");
    int available = Math.max(0, canvas.getWidth());
    int promptHeight =
        promptShowing()
            ? Math.min(prompt.fit(available).height, Math.max(0, canvas.getHeight()))
            : 0;
    center.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
    int left = layout.contentLeft();
    if (promptShowing())
      prompt.setBounds(0, canvas.getHeight() - promptHeight, available, promptHeight);
    int top = layout.contentTop() + gap;
    if (banner.bar().isVisible()) {
      var size = banner.bar().getPreferredSize();
      int width = Math.min(size.width, Math.max(0, available - left - 2 * gap));
      int height = Math.min(size.height, Math.max(0, canvas.getHeight() - top - gap));
      int x = left + (canvas.getWidth() - left - width) / 2;
      banner.bar().setBounds(x, top, width, height);
      top += height + gap;
    }
    if (notice.isVisible()) {
      notice.place(left, canvas.getWidth(), gap, top);
      top += notice.getHeight() + gap;
    }
    hints.layout(canvas, left, top, gap, layout.floorReserve());
    layOutInset(promptHeight, gap);
    layout.laidOut();
  }

  private void layOutInset(int promptHeight, int gap) {
    if (inset == null || !inset.isVisible()) return;
    var size = inset.getPreferredSize();
    int width = Math.min(size.width, canvas.getWidth() / 3);
    int lowerEdge = canvas.getHeight() - gap - promptHeight;
    int height = Math.min(size.height, Math.max(0, lowerEdge));
    inset.setBounds(canvas.getWidth() - gap - width, lowerEdge - height, width, height);
  }

  /// Puts a drawing tool's prompt and inset on the canvas.
  void prompt(DrawingPrompt prompt, JComponent inset) {
    this.prompt = prompt;
    canvas.add(prompt, JLayeredPane.PALETTE_LAYER);
    this.inset = inset;
    canvas.add(inset, JLayeredPane.PALETTE_LAYER);
  }

  boolean promptShowing() {
    return prompt != null && prompt.isVisible();
  }

  /// The prompt's height while it shows, or zero.
  int promptInset() {
    return promptShowing() ? prompt.getHeight() : 0;
  }

  /// The top of the prompt in the coordinates of the canvas's parent.
  int promptTop() {
    return canvas.getY() + prompt.getY();
  }

  /// Tells the prompt where a pointer that targets a cell is, so the prompt can stay out of its
  /// way, or that it targets none.
  void promptPointer(MouseEvent event, boolean targetsCell) {
    if (!prompt.isVisible()) return;
    prompt.throughPointer(
        targetsCell
            ? SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), prompt)
            : null);
  }

  boolean promptContains(Component component, Point point) {
    return promptShowing()
        && prompt.contains(SwingUtilities.convertPoint(component, point, prompt));
  }

  boolean insetContains(Component component, Point point) {
    return inset != null
        && inset.isVisible()
        && inset.contains(SwingUtilities.convertPoint(component, point, inset));
  }

  /// Lays the prompt out again where it shows.
  void positionPrompt() {
    if (!promptShowing()) return;
    canvas.doLayout();
    canvas.repaint();
  }

  /// Shows or hides the inset. Returns whether that changed.
  boolean insetVisible(boolean show) {
    if (inset.isVisible() == show) return false;
    inset.setVisible(show);
    return true;
  }

  JComponent inset() {
    return inset;
  }

  /// The bounds of `control`, a child of the canvas, in `surface`'s coordinates.
  Rectangle boundsIn(JComponent control, Component surface) {
    return SwingUtilities.convertRectangle(canvas, control.getBounds(), surface);
  }

  /// What floats over the drawing in `surface`'s coordinates: the prompt, the inset and the hints.
  List<Rectangle> obstructions(Component surface) {
    var floating = new ArrayList<Rectangle>(3);
    if (promptShowing()) floating.add(boundsIn(prompt, surface));
    if (inset != null && inset.isVisible()) floating.add(boundsIn(inset, surface));
    hints.addFloatingBounds(canvas, surface, floating);
    return floating;
  }
}
