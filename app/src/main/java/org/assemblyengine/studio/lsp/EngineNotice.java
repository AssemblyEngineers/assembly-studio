package org.assemblyengine.studio.lsp;

import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// One reported stop. The same report remains current until it is cleared or replaced. The retry
/// flag describes the report. Availability also depends on the running service.
///
/// `output` is read each time the details are, because the engine's stderr lines for a stop arrive
/// on another stream and may follow the notice. It yields nothing once a newer connection has
/// begun, so a stop never shows the output of a process that is not the one that stopped.
public record EngineNotice(
    String headline,
    @Nullable String report,
    boolean retry,
    @Nullable String reason,
    Supplier<List<String>> output) {
  /// The report, then the recent engine output when there is any.
  public @Nullable String details() {
    if (report == null) return null;
    var lines = output.get();
    if (lines.isEmpty()) return report;
    return report + "\n\nRecent engine output:\n" + String.join("\n", lines);
  }
}
