package org.assemblyengine.studio.diff;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.function.Supplier;
import javax.swing.JViewport;
import javax.swing.text.BadLocationException;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.ConfigurableCaret;
import org.jspecify.annotations.Nullable;

/// Keeps a diff's reading position across layout changes. All positions are in the unwrapped text
/// area's coordinates, which the row header shares.
final class DiffViewport extends JViewport {
  private final RSyntaxTextArea area;
  private final Supplier<Anchor> anchor;
  private final ReadingCaret caret = new ReadingCaret();
  // ScrollPaneLayout has already assigned the new extent when the viewport lays out its view.
  private @Nullable Layout laidOut;

  DiffViewport(RSyntaxTextArea area, Supplier<Anchor> anchor) {
    this.area = area;
    this.anchor = anchor;
    caret.setBlinkRate(area.getCaret().getBlinkRate());
    area.setCaret(caret);
    setView(area);
  }

  @Override
  public void doLayout() {
    var previous = laidOut;
    int y = getViewPosition().y;
    super.doLayout();
    if (getHeight() <= 0) {
      return;
    }
    laidOut = new Layout(LineMetrics.of(area), getHeight());
    if (laidOut.equals(previous)) {
      return;
    }

    var target = anchor.get();
    int origin = previous == null ? y : previous.rows().translate(y, laidOut.rows());
    // Visibility in the old layout is what distinguishes following the caret from reading
    // elsewhere. A scrollbar move needs no separate event or input-device tracking.
    if (target != null && (previous == null || previous.showsLine(target.caret(), y))) {
      origin = target.reveal(laidOut, origin);
    }
    setVerticalPosition(origin);
  }

  void revealCaret() {
    // A caret move is the user's new reading position. Scroll in the same event turn, before a
    // revision replacement or a later scroll can supersede it.
    if (getWidth() <= 0 || getHeight() <= 0) {
      return;
    }
    try {
      var bounds = area.getUI().modelToView2D(area, caret.getDot(), caret.getDotBias());
      if (bounds != null) {
        area.scrollRectToVisible(bounds.getBounds());
      }
    } catch (BadLocationException e) {
      throw new IllegalStateException("caret outside its text", e);
    }
  }

  void reset() {
    laidOut = null;
    setViewPosition(new Point());
  }

  /// The placeholder becomes the first expanded line. Only lines below it acquire new indices.
  void foldExpanded(int line, int hiddenLines) {
    if (laidOut == null) {
      return;
    }
    var rows = laidOut.rows();
    int y = getViewPosition().y;
    int addedHeight = rows.lineAt(y) > line ? (hiddenLines - 1) * rows.height() : 0;
    int origin = rows.translate(y + addedHeight, LineMetrics.of(area));
    doLayout();
    setVerticalPosition(origin);
  }

  private void setVerticalPosition(int y) {
    var position = getViewPosition();
    position.y = Math.clamp(y, 0, Math.max(0, getViewSize().height - getHeight()));
    setViewPosition(position);
  }

  /// Both ends of the preferred range are inclusive. The caret takes priority if it will not fit.
  record Anchor(int caret, int first, int last) {
    private int reveal(Layout layout, int origin) {
      var rows = layout.rows();
      int start = rows.yAt(first);
      int end = rows.yAt(last + 1);
      if (end - start > layout.height()) {
        start = rows.yAt(caret);
        end = rows.yAt(caret + 1);
      }
      return Math.clamp(origin, Math.min(start, end - layout.height()), start);
    }
  }

  private record Layout(LineMetrics rows, int height) {
    private boolean showsLine(int line, int origin) {
      int start = Math.max(rows.yAt(line), origin);
      int end = Math.min(rows.yAt(line + 1), origin + height);
      return end - start >= Math.min(rows.height(), height);
    }
  }

  record LineMetrics(int top, int height) {
    static LineMetrics of(RSyntaxTextArea area) {
      return new LineMetrics(area.getInsets().top, area.getLineHeight());
    }

    int lineAt(int y) {
      return Math.floorDiv(y - top, height);
    }

    int yAt(int line) {
      return top + line * height;
    }

    private int translate(int y, LineMetrics next) {
      if (y < top) {
        return Math.min(y, next.top());
      }
      int line = lineAt(y);
      int offset = y - yAt(line);
      return next.yAt(line) + (int) ((long) offset * next.height() / height);
    }
  }

  private static final class ReadingCaret extends ConfigurableCaret {
    @Override
    protected void adjustVisibility(Rectangle bounds) {
      // Swing repaints the latest dot in a queued callback. Scrolling there can undo a manual
      // scroll, or apply the old move after the document has been rebuilt.
    }
  }
}
