package org.assemblyengine.studio.workspace.editor;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioLayers;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.jspecify.annotations.Nullable;

/// Marks changes that came from the preview or Inspector without following them automatically.
///
/// The marker brings a change outside the editor into view on request, a margin in from the left
/// edge, and goes to it: the caret at its start and focus in the editor. A change wider than the
/// editor shows its start, and the marker then offers soft wrap, the one way to see all of it.
public final class SourceChangeMarks extends StudioLayers {
  private static final int HIGHLIGHT_MILLIS = 2500;
  private static final DefaultHighlighter.DefaultHighlightPainter PAINTER =
      new DefaultHighlighter.DefaultHighlightPainter(null) {
        @Override
        public Color getColor() {
          return StudioTheme.color("diff-added-word-bg");
        }
      };

  private record Span(int start, int end) {}

  private enum Kind {
    REVEAL,
    WRAP
  }

  /// @param position the view position that shows the change, or the current one for WRAP
  /// @param line the part of the change the marker sits beside
  /// @param span the change itself
  private record Offscreen(
      Kind kind, Point position, Rectangle line, String direction, Span span) {}

  private final RTextScrollPane scroll;
  private final JButton marker = Buttons.secondary("Changed", Buttons.Height.COMPACT);
  private final List<Object> highlights = new ArrayList<>();
  private final Timer timer = new Timer(HIGHLIGHT_MILLIS, event -> clearHighlights());
  private List<Span> spans = List.of();
  private @Nullable Offscreen offscreen;
  private boolean revealAfterWrap;
  private java.util.function.Consumer<java.awt.Component> focus =
      java.awt.Component::requestFocusInWindow;

  /// @param reveal runs the Show source change action
  /// @param softWrap runs the Soft wrap action, which turns soft wrap on while it is off
  SourceChangeMarks(RTextScrollPane scroll, Runnable reveal, Runnable softWrap) {
    this.scroll = scroll;
    marker.setName("sourceChangeMarker");
    marker.setRequestFocusEnabled(false);
    marker.setVisible(false);
    marker.addActionListener(event -> {
      if (offscreen != null && offscreen.kind() == Kind.WRAP) {
        revealAfterWrap = true;
        softWrap.run();
      } else reveal.run();
    });
    add(scroll, DEFAULT_LAYER);
    add(marker, PALETTE_LAYER);
    timer.setRepeats(false);
    scroll.getViewport().addChangeListener(event -> placeMarker());
    scroll
        .getTextArea()
        .addPropertyChangeListener(
            "lineWrap",
            event -> {
              placeMarker();
              if (!revealAfterWrap || !scroll.getTextArea().getLineWrap()) return;
              revealAfterWrap = false;
              // The wrapped rows exist once the viewport has fitted the editor to its width.
              SwingUtilities.invokeLater(() -> {
                scroll.doLayout();
                scroll.getViewport().doLayout();
                placeMarker();
                reveal();
              });
            });
    scroll
        .getTextArea()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                clear();
              }

              public void removeUpdate(DocumentEvent event) {
                clear();
              }

              public void changedUpdate(DocumentEvent event) {
                clear();
              }
            });
  }

  void mark(List<TextPatch.Change> patch) {
    clear();
    var result = new ArrayList<Span>(patch.size());
    int delta = 0;
    int length = scroll.getTextArea().getDocument().getLength();
    for (var change : patch) {
      int start = change.start() + delta;
      int end = start + change.text().length();
      // A deletion leaves no characters to paint; mark the join it made instead.
      result.add(
          end > start
              ? new Span(start, end)
              : new Span(Math.min(start, Math.max(0, length - 1)), Math.min(length, start + 1)));
      delta += change.text().length() - (change.end() - change.start());
    }
    spans = List.copyOf(result);
    flash();
    placeMarker();
  }

  private void flash() {
    clearHighlights();
    var highlighter = scroll.getTextArea().getHighlighter();
    for (var span : spans) {
      try {
        highlights.add(highlighter.addHighlight(span.start(), span.end(), PAINTER));
      } catch (BadLocationException stale) {
        // A subsequent source edit retires these marks.
      }
    }
    if (!highlights.isEmpty()) timer.restart();
  }

  private void clearHighlights() {
    timer.stop();
    var highlighter = scroll.getTextArea().getHighlighter();
    highlights.forEach(highlighter::removeHighlight);
    highlights.clear();
  }

  private void clear() {
    spans = List.of();
    clearHighlights();
    placeMarker();
  }

  boolean canReveal() {
    return offscreen != null && offscreen.kind() == Kind.REVEAL;
  }

  /// Why Show source change has nothing to do, or null when it can bring a change into view.
  @Nullable String revealUnavailableReason() {
    if (canReveal()) return null;
    return offscreen != null
        ? "The change is wider than the editor. Turn on soft wrap to see all of it."
        : "No source change is outside the editor view.";
  }

  /// Shows the change and goes to it, as Go to does: the caret at its start and focus in the
  /// editor, wherever the builder clicked the marker or ran the command from.
  void reveal() {
    var shown = offscreen;
    var target = shown != null ? shown.span() : spans.isEmpty() ? null : spans.getFirst();
    var area = scroll.getTextArea();
    // The caret first: moving it scrolls only as far as the caret, and the view then moves to
    // where the whole change shows.
    if (target != null)
      area.setCaretPosition(Math.min(target.start(), area.getDocument().getLength()));
    if (shown != null && shown.kind() == Kind.REVEAL)
      scroll.getViewport().setViewPosition(shown.position());
    flash();
    placeMarker();
    focus.accept(area);
  }

  /// Lets a test with no window see where Show source change puts focus.
  public void focusRequest(java.util.function.Consumer<java.awt.Component> request) {
    focus = request;
  }

  @Override
  public Dimension getPreferredSize() {
    return scroll.getPreferredSize();
  }

  @Override
  public Dimension getMinimumSize() {
    return scroll.getMinimumSize();
  }

  @Override
  public void doLayout() {
    scroll.setBounds(0, 0, getWidth(), getHeight());
    scroll.doLayout();
    placeMarker();
  }

  private void placeMarker() {
    var viewport = scroll.getViewport();
    var visible = viewport.getViewRect();
    offscreen = null;
    if (visible.width > 0 && visible.height > 0) {
      for (var span : spans) {
        offscreen = outside(visible, span);
        if (offscreen != null) break;
      }
    }
    marker.setVisible(offscreen != null);
    if (offscreen == null) return;
    var direction = offscreen.direction();
    boolean wrap = offscreen.kind() == Kind.WRAP;
    String label = wrap ? "Turn on soft wrap" : "Show source change";
    marker.setText(wrap ? label : "Changed " + direction);
    marker.putClientProperty(
        "studio.actionId", wrap ? "view.soft-wrap-source" : "go.source-change");
    marker.getAccessibleContext().setAccessibleName(label);
    marker.setToolTipText(
        wrap ? "The change is wider than the editor. Turn on soft wrap to see all of it." : label);
    var size = marker.getPreferredSize();
    int inset = StudioTheme.px("space-4");
    int left = viewport.getX();
    int right = left + visible.width - size.width - inset;
    int top = viewport.getY();
    int bottom = top + visible.height - size.height;
    int lineY = top + offscreen.line().y - visible.y;
    int x = direction.equals("→") ? right : inset;
    int y =
        switch (direction) {
          case "↑" -> top;
          case "↓" -> bottom;
          default -> Math.clamp(lineY, top, Math.max(top, bottom));
        };
    marker.setBounds(Math.max(inset, x), y, size.width, size.height);
  }

  /// Where the view must move to show the span, or null when it already shows all it can.
  ///
  /// A span that fits is shown whole, a margin in from the left edge when it has to move sideways;
  /// one wider or taller than the editor is shown from its start.
  private @Nullable Offscreen outside(Rectangle visible, Span span) {
    try {
      var area = scroll.getTextArea();
      var start = area.modelToView2D(span.start());
      var end = area.modelToView2D(span.end());
      if (start == null || end == null) return null;
      var first = start.getBounds();
      var whole = first.union(end.getBounds());
      int margin = StudioTheme.px("space-16");
      // Wrapped rows are never wider than the editor: a change across several of them is as tall
      // as its rows and as wide as the editor, and is shown whole when its rows fit.
      boolean wrapped = area.getLineWrap();
      boolean wide = !wrapped && whole.width + margin > visible.width;
      var shown = wide || whole.height > visible.height ? first : whole;
      int x = visible.x;
      if (!wrapped && (wide || shown.x < visible.x || shown.getMaxX() > visible.getMaxX()))
        x = shown.x - margin;
      int y = visible.y;
      if (shown.y < visible.y) y = shown.y;
      else if (shown.getMaxY() > visible.getMaxY()) y = (int) shown.getMaxY() - visible.height;
      var position =
          new Point(
              Math.clamp(x, 0, Math.max(0, area.getWidth() - visible.width)),
              Math.clamp(y, 0, Math.max(0, area.getHeight() - visible.height)));
      if (!position.equals(visible.getLocation()))
        return new Offscreen(Kind.REVEAL, position, shown, direction(visible, position), span);
      return wide ? new Offscreen(Kind.WRAP, position, first, "→", span) : null;
    } catch (BadLocationException stale) {
      return null;
    }
  }

  private static String direction(Rectangle visible, Point position) {
    if (position.y < visible.y) return "↑";
    if (position.y > visible.y) return "↓";
    return position.x < visible.x ? "←" : "→";
  }
}
