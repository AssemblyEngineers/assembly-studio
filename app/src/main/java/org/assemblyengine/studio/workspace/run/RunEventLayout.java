package org.assemblyengine.studio.workspace.run;

import java.awt.FontMetrics;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.stream.IntStream;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The wrap offsets for the displayed Run events at one width and set of font metrics. RunLog keeps
/// the same line objects when appending or dropping events, so a row can move without losing its
/// layout. Only the current model's lines can occupy the cache.
final class RunEventLayout {
  private static final int EVENT_NAME_CHARS = 10;

  private final IdentityHashMap<RunLog.Line, @Nullable Row> rows = new IdentityHashMap<>();
  private @Nullable Geometry geometry;

  /// A live update keeps an old suffix in order, after any new dropped-events notice. A different
  /// run has no shared line identities. Prune before registering new rows to keep the map bounded.
  void updateHistory(List<RunLog.Line> before, List<RunLog.Line> after) {
    int firstRetained = 0;
    while (firstRetained < after.size() && !rows.containsKey(after.get(firstRetained))) {
      firstRetained++;
    }
    if (firstRetained == after.size()) {
      rows.clear();
      add(after, 0, after.size());
      return;
    }

    var first = after.get(firstRetained);
    int removed = 0;
    while (before.get(removed) != first) {
      rows.remove(before.get(removed));
      removed++;
    }
    int afterRetained = firstRetained + (before.size() - removed);
    add(after, 0, firstRetained);
    add(after, afterRetained, after.size());
  }

  private void add(List<RunLog.Line> lines, int from, int to) {
    for (int index = from; index < to; index++) rows.put(lines.get(index), null);
  }

  void invalidate() {
    geometry = null;
  }

  Row row(RunLog.Line line, int width, FontMetrics metrics) {
    if (geometry == null || geometry.width() != width || geometry.metrics() != metrics) {
      geometry =
          new Geometry(
              width, metrics, StudioTheme.px("space-8"), StudioTheme.px("row-height-compact"));
      rows.replaceAll((event, previous) -> null);
    }
    var row = rows.get(line);
    if (row == null) {
      row = wrap(line, geometry);
      // Swing can also measure a prototype value outside the model.
      rows.replace(line, row);
    }
    return row;
  }

  private static Row wrap(RunLog.Line line, Geometry geometry) {
    int textX = geometry.textX(line);
    int available = geometry.availableWidth(textX);
    var ends = IntStream.builder();
    String text = line.text();
    for (int start = 0; start < text.length(); ) {
      start = lineEnd(text, start, available, geometry.metrics());
      ends.add(start);
    }
    return new Row(geometry, ends.build().toArray(), textX);
  }

  private static int lineEnd(String text, int start, int width, FontMetrics metrics) {
    int at = start;
    int space = start;
    while (at < text.length()) {
      int point = text.codePointAt(at);
      int advance = metrics.charWidth(point);
      if (advance > width && at > start) return space > start ? space : at;
      width -= advance;
      at += Character.charCount(point);
      if (Character.isWhitespace(point)) space = at;
    }
    return at;
  }

  private record Geometry(int width, FontMetrics metrics, int inset, int rowHeight) {
    int textX(RunLog.Line line) {
      return line.name() == null ? inset : 2 * inset + EVENT_NAME_CHARS * metrics.charWidth('0');
    }

    int availableWidth(int textX) {
      // Swing can ask for preferred size before the viewport has a width.
      return width == 0 ? Integer.MAX_VALUE : Math.max(1, width - textX - inset);
    }
  }

  static final class Row {
    private final Geometry geometry;
    private final int[] ends;
    private final int textX;

    private Row(Geometry geometry, int[] ends, int textX) {
      this.geometry = geometry;
      this.ends = ends;
      this.textX = textX;
    }

    int height() {
      return geometry.rowHeight() + Math.max(0, ends.length - 1) * geometry.metrics().getHeight();
    }

    int baseline(int index) {
      var metrics = geometry.metrics();
      int lineHeight = metrics.getHeight();
      return (geometry.rowHeight() - lineHeight) / 2 + metrics.getAscent() + index * lineHeight;
    }

    int nameX() {
      return geometry.inset();
    }

    int textX() {
      return textX;
    }

    int lineCount() {
      return ends.length;
    }

    int lineEnd(int index) {
      return ends[index];
    }
  }
}
