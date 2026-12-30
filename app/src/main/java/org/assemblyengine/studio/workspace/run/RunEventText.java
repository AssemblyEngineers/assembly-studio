package org.assemblyengine.studio.workspace.run;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.jspecify.annotations.Nullable;

/// How one event line reads in the Run pane: the event's name, then the fields that matter.
///
/// A line that is not an event, a JSON object with an `event` member, shows as the raw line. The
/// Engine's events carry their meaning in a few scalar fields, so those are written out and
/// anything nested is counted, since the result of the command shows the detail.
final class RunEventText {
  /// The most characters of the field summary of one event.
  private static final int MAX_SUMMARY = 200;

  private RunEventText() {}

  static RunLog.Line describe(StreamingRunner.Event event) {
    String name = event.name();
    if (name == null) return new RunLog.Line(null, raw(event.line()));
    // An event has a name only when it has fields.
    return new RunLog.Line(name, summary(name, Objects.requireNonNull(event.fields())));
  }

  private static String raw(String line) {
    if (line.isEmpty()) return "(empty line)";
    if (line.length() <= RunLog.MAX_LINE) return line;
    return line.substring(0, RunLog.MAX_LINE)
        + "… ("
        + (line.length() - RunLog.MAX_LINE)
        + " more characters)";
  }

  private static String summary(String name, Map<String, @Nullable Object> fields) {
    if (name.equals("progress") && fields.get("done") instanceof Long done) {
      return fields.get("total") instanceof Long total
          ? "done " + done + " of " + total
          : "done " + done;
    }
    var text = new StringBuilder();
    for (var field : fields.entrySet()) {
      if (field.getKey().equals("event")) continue;
      if (!text.isEmpty()) text.append("  ");
      text.append(field.getKey()).append(' ').append(value(field.getValue()));
    }
    if (text.length() > MAX_SUMMARY) return text.substring(0, MAX_SUMMARY) + "…";
    return text.toString();
  }

  private static String value(@Nullable Object value) {
    if (value instanceof List<?> list) return list.size() + (list.size() == 1 ? " item" : " items");
    if (value instanceof Map<?, ?> map) {
      return map.size() + (map.size() == 1 ? " member" : " members");
    }
    return String.valueOf(value);
  }
}
