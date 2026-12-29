package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JLayer;
import javax.swing.JLayeredPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.StudioLayers;
import org.jspecify.annotations.Nullable;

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
  private @Nullable DrawingPrompt prompt;
  private @Nullable JComponent inset;
  private @Nullable JComponent palette;
  // What the canvas holds for the palette: the palette under the edge that a short canvas needs.
  private @Nullable JLayer<JComponent> paletteLayer;
  private static final Integer DIVIDER_LAYER = JLayeredPane.PALETTE_LAYER - 1;
  private @Nullable PlanChangesBar planBar;
  private @Nullable SplitDivider divider;
  // Whether the view on the canvas is one the palette stands over.
  private boolean paletteShown = true;
  private @Nullable AnnotationBar annotationBar;
  private @Nullable AnnotationPopover annotationPopover;
  private @Nullable Supplier<Rectangle> annotationPopoverAnchor;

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
    var asking = shownPrompt();
    var annotating = shownAnnotationBar();
    int promptHeight =
        asking != null
            ? Math.min(asking.fit(available).height, Math.max(0, canvas.getHeight()))
            : 0;
    int barHeight =
        annotating != null
            ? Math.min(
                annotating.fit(available).height, Math.max(0, canvas.getHeight() - promptHeight))
            : 0;
    center.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
    int left = Math.max(layout.contentLeft(), layOutPalette(promptHeight + barHeight, gap));
    if (asking != null)
      asking.setBounds(0, canvas.getHeight() - promptHeight, available, promptHeight);
    if (annotating != null)
      annotating.setBounds(0, canvas.getHeight() - promptHeight - barHeight, available, barHeight);
    int top = layout.contentTop() + gap;
    if (planBar != null && planBar.isVisible()) {
      var size = planBar.fit(available - left - 2 * gap);
      planBar.setBounds(left + (available - left - size.width) / 2, top, size.width, size.height);
      top += size.height + gap;
      if (divider != null && divider.isVisible()) divider.place(available, canvas.getHeight(), top);
    }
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
    layOutInset(promptHeight + barHeight, gap);
    layOutAnnotationPopover(left, top, promptHeight + barHeight, gap);
    layout.laidOut();
  }

  private void layOutAnnotationPopover(int left, int top, int bottomReserve, int gap) {
    if (annotationPopover == null || !annotationPopover.isVisible()) return;
    int maxWidth = Math.max(0, canvas.getWidth() - left - 2 * gap);
    var size = annotationPopover.fit(maxWidth);
    var anchor = annotationPopoverAnchor == null ? null : annotationPopoverAnchor.get();
    Rectangle inCanvas =
        anchor == null ? null : SwingUtilities.convertRectangle(canvas.getParent(), anchor, canvas);
    int offset = StudioTheme.px("space-12");
    int x =
        inCanvas == null
            ? left + Math.max(0, (canvas.getWidth() - left - size.width) / 2)
            : inCanvas.x + inCanvas.width + offset;
    int y = inCanvas == null ? top + gap : inCanvas.y + (inCanvas.height - size.height) / 2;
    if (inCanvas != null && x + size.width + gap > canvas.getWidth()) {
      int leftSide = inCanvas.x - size.width - offset;
      if (leftSide >= left + gap) x = leftSide;
    }
    var area =
        new Rectangle(
            left,
            top,
            Math.max(0, canvas.getWidth() - left),
            Math.max(0, canvas.getHeight() - top - bottomReserve));
    annotationPopover.setBounds(
        AnnotationOverlay.clampPopover(new Rectangle(x, y, size.width, size.height), area, gap));
  }

  /// Places the tool palette at the canvas's leading edge, over the scene, and gives the edge past
  /// which notices and hints stay clear of it. The scene keeps the whole canvas under it, and only
  /// framing keeps its subject clear of it, through [#paletteClearEdge].
  private int layOutPalette(int bottomReserve, int gap) {
    if (palette == null || paletteLayer == null) return 0;
    var size = palette.getPreferredSize();
    if (!paletteShown || !palette.isVisible() || size.width <= 0 || size.height <= 0) {
      paletteLayer.setBounds(0, 0, 0, 0);
      return 0;
    }
    int top = layout.contentTop() + gap;
    int room = Math.min(size.height, Math.max(0, canvas.getHeight() - top - gap - bottomReserve));
    int height = PaletteEdge.rowHeight(palette, room);
    paletteLayer.setBounds(gap, top, size.width, height);
    // The layer gives the palette its whole area. Laid out now, the palette's own children know
    // their size before the canvas paints.
    paletteLayer.doLayout();
    return gap + size.width;
  }

  /// The x on the canvas from which the scene is clear of the floating palette, with a margin of
  /// `space-8` past its trailing edge, or 0 while the palette is hidden or has no size. It reads
  /// the palette's preferred width, which is where the next layout puts it, so the pane's own
  /// layout can frame the scene before the canvas has laid the palette out.
  ///
  /// [#paletteShown] does not count here: a camera set while the chart is showing is seen in the 3D
  /// view, which has the palette.
  int paletteClearEdge() {
    if (palette == null || !palette.isVisible()) return 0;
    var size = palette.getPreferredSize();
    if (size.width <= 0 || size.height <= 0) return 0;
    int gap = StudioTheme.px("space-8");
    return gap + size.width + gap;
  }

  /// The floating palette's bounds on the canvas, or null while it is hidden or has no size.
  @Nullable Rectangle paletteBounds() {
    if (palette == null || !palette.isVisible()) return null;
    if (paletteLayer == null || paletteLayer.getBounds().isEmpty()) return null;
    return paletteLayer.getBounds();
  }

  /// Takes the palette off the canvas, or puts it back. Off the canvas it takes no click and no
  /// stop in the focus traversal, and its commands stay in the menus and the command palette.
  void paletteShown(boolean shown) {
    if (paletteShown == shown) return;
    paletteShown = shown;
    if (paletteLayer != null) paletteLayer.setVisible(shown);
    canvas.revalidate();
  }

  /// Floats the drawing tools over the canvas, in place of an earlier palette.
  void palette(JComponent tools) {
    if (paletteLayer != null) canvas.remove(paletteLayer);
    palette = tools;
    paletteLayer = PaletteEdge.around(tools);
    paletteLayer.setVisible(paletteShown);
    canvas.add(paletteLayer, JLayeredPane.PALETTE_LAYER);
    canvas.revalidate();
  }

  /// Floats the bar for the open plan at the top of the canvas, and under everything else that
  /// floats, the divider of its split view.
  void planBar(PlanChangesBar bar, SplitDivider divider) {
    planBar = bar;
    this.divider = divider;
    canvas.add(divider, DIVIDER_LAYER);
    canvas.add(bar, JLayeredPane.PALETTE_LAYER);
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

  /// Puts the canvas annotation mode bar and inline note popover on the canvas.
  void annotationOverlays(
      AnnotationBar bar, AnnotationPopover popover, Supplier<Rectangle> popoverAnchor) {
    annotationBar = bar;
    annotationPopover = popover;
    annotationPopoverAnchor = popoverAnchor;
    canvas.add(bar, JLayeredPane.PALETTE_LAYER);
    canvas.add(popover, JLayeredPane.POPUP_LAYER);
  }

  @Nullable JComponent annotationBar() {
    return annotationBar;
  }

  @Nullable JComponent annotationPopover() {
    return annotationPopover;
  }

  void layoutAnnotations() {
    canvas.revalidate();
    canvas.doLayout();
    canvas.repaint();
  }

  boolean promptShowing() {
    return shownPrompt() != null;
  }

  private @Nullable DrawingPrompt shownPrompt() {
    return prompt != null && prompt.isVisible() ? prompt : null;
  }

  boolean annotationBarShowing() {
    return shownAnnotationBar() != null;
  }

  private @Nullable AnnotationBar shownAnnotationBar() {
    return annotationBar != null && annotationBar.isVisible() ? annotationBar : null;
  }

  /// The combined height of the bottom prompt or annotation bar while visible, or zero.
  int promptInset() {
    var asking = shownPrompt();
    var annotating = shownAnnotationBar();
    return (asking != null ? asking.getHeight() : 0)
        + (annotating != null ? annotating.getHeight() : 0);
  }

  /// The top of the highest bottom bar in the coordinates of the canvas's parent.
  int promptTop() {
    var annotating = shownAnnotationBar();
    if (annotating != null) return canvas.getY() + annotating.getY();
    // Asked for only while a bar or the prompt takes room, so without the bar it is the prompt.
    return canvas.getY() + Objects.requireNonNull(prompt).getY();
  }

  /// Tells the prompt where a pointer that targets a cell is, so the prompt can stay out of its
  /// way, or that it targets none.
  void promptPointer(MouseEvent event, boolean targetsCell) {
    if (prompt == null || !prompt.isVisible()) return;
    prompt.throughPointer(
        targetsCell
            ? SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), prompt)
            : null);
  }

  boolean promptContains(Component component, Point point) {
    return prompt != null
        && prompt.isVisible()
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
    if (inset == null || inset.isVisible() == show) return false;
    inset.setVisible(show);
    return true;
  }

  @Nullable JComponent inset() {
    return inset;
  }

  /// The bounds of `control`, a child of the canvas, in `surface`'s coordinates.
  Rectangle boundsIn(JComponent control, Component surface) {
    return SwingUtilities.convertRectangle(canvas, control.getBounds(), surface);
  }

  /// What floats over the drawing in `surface`'s coordinates: the plan's bar, the prompt, the
  /// inset, the annotation overlays and the hints.
  List<Rectangle> obstructions(Component surface) {
    var floating = new ArrayList<Rectangle>(6);
    if (planBar != null && planBar.isVisible()) floating.add(boundsIn(planBar, surface));
    var asking = shownPrompt();
    if (asking != null) floating.add(boundsIn(asking, surface));
    var annotating = shownAnnotationBar();
    if (annotating != null) floating.add(boundsIn(annotating, surface));
    if (annotationPopover != null && annotationPopover.isVisible())
      floating.add(boundsIn(annotationPopover, surface));
    if (inset != null && inset.isVisible()) floating.add(boundsIn(inset, surface));
    hints.addFloatingBounds(canvas, surface, floating);
    return floating;
  }
}
