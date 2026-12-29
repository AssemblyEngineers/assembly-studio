package org.assemblyengine.studio.editor;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.util.Objects;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.event.CaretListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Caret;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Document;
import javax.swing.text.Position;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.jspecify.annotations.Nullable;

/// Keeps a visible caret row in view when the editor loses space.
final class EditorScrollPane extends RTextScrollPane {
  private final SourceViewport sourceViewport = (SourceViewport) getViewport();

  EditorScrollPane(InlineSourceArea area) {
    super(area);
    sourceViewport.watch(area);
  }

  @Override
  protected JViewport createViewport() {
    return new SourceViewport();
  }

  void dispose() {
    sourceViewport.stopWatching();
  }

  private static final class SourceViewport extends JViewport {
    private final CaretListener caretMoved = event -> caretBeforeResize = null;
    private final HierarchyListener showingChanged = this::showingChanged;
    private @Nullable InlineSourceArea area;
    private @Nullable Dimension laidOutExtent;
    private @Nullable CaretAnchor caretBeforeResize;

    void watch(InlineSourceArea source) {
      area = source;
      area.addCaretListener(caretMoved);
      area.addHierarchyListener(showingChanged);
    }

    void stopWatching() {
      if (area == null) return;
      area.removeCaretListener(caretMoved);
      area.removeHierarchyListener(showingChanged);
      area = null;
      forgetLayout();
    }

    private void showingChanged(HierarchyEvent event) {
      var source = area;
      long flags = event.getChangeFlags();
      if (source == null || (flags & HierarchyEvent.SHOWING_CHANGED) == 0 || source.isShowing())
        return;
      if ((flags & HierarchyEvent.DISPLAYABILITY_CHANGED) == 0) {
        forgetLayout();
      } else {
        // Docking can remove and reattach a visible editor while rebuilding a split. Only a
        // detach that outlasts the event turn ends the visible layout.
        SwingUtilities.invokeLater(() -> {
          if (area == source && !source.isShowing()) forgetLayout();
        });
      }
    }

    private void forgetLayout() {
      laidOutExtent = null;
      caretBeforeResize = null;
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
      // ScrollPaneLayout can assign the extent twice while fitting scrollbars. Capture the caret
      // against the last laid-out extent, before any intermediate bounds replace it.
      if (laidOutExtent != null
          && laidOutExtent.width == getWidth()
          && laidOutExtent.height == getHeight()
          && (width != getWidth() || height != getHeight())) {
        caretBeforeResize = visibleCaret();
      }
      var anchor = caretBeforeResize;
      if (anchor != null && !anchor.origin().equals(getViewPosition())) caretBeforeResize = null;
      super.setBounds(x, y, width, height);
      // Scrollbar synchronization can clamp the origin as the extent is assigned. It belongs to
      // this layout, including when one axis grows while the other shrinks.
      if (anchor != null && caretBeforeResize == anchor) {
        var origin = getViewPosition();
        if (!origin.equals(anchor.origin()))
          caretBeforeResize = new CaretAnchor(origin, anchor.document(), anchor.caret());
      }
    }

    private @Nullable CaretAnchor visibleCaret() {
      if (!showingSource()) return null;
      var visible = getViewRect();
      var area = shown();
      var caret = area.getCaret();
      var row = caretRow(caret);
      return row != null && visible.contains(row)
          ? new CaretAnchor(visible.getLocation(), area.getDocument(), caret)
          : null;
    }

    @Override
    public void doLayout() {
      var previous = laidOutExtent;
      var anchor = caretBeforeResize;
      // A scroll before this layout takes precedence. The standard layout may itself clamp the
      // origin, so distinguish that adjustment from a scroll made before it starts.
      boolean sameOrigin = anchor != null && anchor.origin().equals(getViewPosition());
      super.doLayout();
      var extent = showingSource() ? getExtentSize() : null;
      laidOutExtent = extent;
      if (anchor != null
          && sameOrigin
          && previous != null
          && extent != null
          && shrank(previous, extent)
          && current(anchor)) {
        // The inline card can change the positions of rows below it when its text wraps.
        if (previous.width != extent.width && shown().hasCard()) shown().doLayout();
        if (current(anchor)) reveal(anchor);
      }
      caretBeforeResize = null;
    }

    private boolean showingSource() {
      return area != null && getView() == area && area.isShowing();
    }

    private boolean current(CaretAnchor anchor) {
      return caretBeforeResize == anchor
          && showingSource()
          && anchor.document() == shown().getDocument()
          && anchor.caret() == shown().getCaret();
    }

    private static boolean shrank(Dimension before, Dimension after) {
      return after.width > 0
          && after.height > 0
          && (after.width < before.width || after.height < before.height);
    }

    // For use once showingSource() has said that the source is there.
    private InlineSourceArea shown() {
      return Objects.requireNonNull(area);
    }

    private @Nullable Rectangle caretRow(Caret caret) {
      var area = shown();
      if (caret == null || area.getWidth() <= 0 || area.getHeight() <= 0) return null;
      var bias = caret instanceof DefaultCaret swing ? swing.getDotBias() : Position.Bias.Forward;
      try {
        var shape = area.getUI().modelToView2D(area, caret.getDot(), bias);
        if (shape == null) return null;
        var row = shape.getBounds();
        // The model rectangle can include the next glyph. Only the insertion edge must fit.
        row.width = 1;
        return row;
      } catch (BadLocationException impossible) {
        throw new IllegalStateException("Caret outside its document", impossible);
      }
    }

    private void reveal(CaretAnchor anchor) {
      var row = caretRow(anchor.caret());
      var visible = getViewRect();
      if (row == null || visible.contains(row)) return;
      var area = shown();
      if (row.y + row.height > area.getHeight()) {
        // ViewportLayout measures the preferred height before assigning the width. If reflow put
        // the caret past that height, measure at the new width before clamping the scroll.
        int height = Math.max(visible.height, area.getPreferredSize().height);
        setViewSize(new Dimension(area.getWidth(), height));
        if (!current(anchor) || !visible.getLocation().equals(getViewPosition())) return;
      }
      int x = fit(visible.x, row.x, row.width, visible.width, area.getWidth());
      int y = fit(visible.y, row.y, row.height, visible.height, area.getHeight());
      if (x != visible.x || y != visible.y) setViewPosition(new Point(x, y));
    }

    private static int fit(int origin, int start, int span, int extent, int viewSize) {
      int nearest = Math.clamp(origin, Math.min(start, start + span - extent), start);
      return Math.clamp(nearest, 0, Math.max(0, viewSize - extent));
    }

    private record CaretAnchor(Point origin, Document document, Caret caret) {}
  }
}
