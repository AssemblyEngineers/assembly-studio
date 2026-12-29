package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The outcome of `ae check <receipt> --snapshot <hash> --json`.
///
/// The command writes an event stream: a `started` event, then one `finished` event that carries
/// the outcome. This record holds what the `finished` event says. The demo reads a recorded stream,
/// and Studio will read the live one the same way.
///
/// @param receipt the id of the receipt that was checked
/// @param plan the id of the plan the receipt applied
/// @param verdict the check's verdict word, as the engine reports it
/// @param cellsDiffering how many cells of the world differ from what the receipt placed, or 0 when
///   the event reports none
/// @param findings the findings the check raised
public record CheckRun(
    String receipt, String plan, String verdict, int cellsDiffering, List<Finding> findings) {
  public CheckRun {
    findings = List.copyOf(findings);
  }

  /// A finding in a check event.
  ///
  /// @param path the design file the finding is placed in, or null when it has no place
  /// @param name the element the finding is about, or null when it is not about one
  public record Finding(
      String code,
      @Nullable String cause,
      String message,
      @Nullable String path,
      @Nullable String name) {}

  /// Reads a recorded event stream, one canonical JSON object to a line.
  ///
  /// @return the outcome in the stream's `finished` event, or empty when the file does not exist or
  ///   the stream has no `finished` event
  /// @throws UncheckedIOException if the file exists but cannot be read
  public static Optional<CheckRun> read(Path stream) {
    if (!Files.isRegularFile(stream)) {
      return Optional.empty();
    }

    try {
      for (var line : Files.readAllLines(stream)) {
        var event = Json.object(Objects.requireNonNull(Json.parse(line)));
        if ("finished".equals(event.get("event"))) {
          return Optional.of(finished(event));
        }
      }
      return Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static CheckRun finished(Map<String, @Nullable Object> event) {
    var findings =
        event.get("findings") == null
            ? List.<Finding>of()
            : Json.array(Objects.requireNonNull(event.get("findings"))).stream()
                .map(CheckRun::finding)
                .toList();
    var differing = event.get("cells_differing");

    return new CheckRun(
        (String) Objects.requireNonNull(event.get("receipt_id")),
        (String) Objects.requireNonNull(event.get("plan_id")),
        (String) Objects.requireNonNull(event.get("verdict")),
        differing == null ? 0 : ((Long) differing).intValue(),
        findings);
  }

  private static Finding finding(@Nullable Object json) {
    var finding = Json.object(Objects.requireNonNull(json));
    return new Finding(
        (String) Objects.requireNonNull(finding.get("code")),
        (String) finding.get("cause"),
        (String) Objects.requireNonNull(finding.get("message")),
        (String) finding.get("path"),
        (String) finding.get("name"));
  }
}
