package org.assemblyengine.studio.workspace.run;

import java.text.BreakIterator;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Span;

/// What the review pane says of a job: the solver's own report, and when the result has no edit to
/// preview, why.
///
/// @param job the job's id
/// @param received when Studio first received the completed result, or null if not recorded
/// @param outcome how the job ended, as a word
/// @param summary the report's summary, which may be empty
/// @param stops one line for each place the solver stopped on: its reason and the cells it concerns
/// @param reason why there is nothing to preview, or the empty string when the result has an edit
public record JobReport(
    String job,
    Instant received,
    String outcome,
    String summary,
    List<String> stops,
    String reason) {
  private static final String CELLS = " (cells ";

  public JobReport {
    stops = List.copyOf(stops);
  }

  /// The first characters of the id, which is enough to tell jobs apart on screen.
  String shortId() {
    return job.substring(0, Math.min(job.length(), 12));
  }

  /// Whether the result has an edit to preview.
  boolean previewable() {
    return reason.isEmpty();
  }

  /// Text for the place that started the solve. The Engine's report comes before Studio's status.
  String message(String status) {
    var report = String.join(" ", lines());
    if (report.isEmpty()) return status;
    return status.isEmpty() ? report : report + " " + status;
  }

  /// The summary and the stops as lines for a message, each said once. A solver that stops at one
  /// place often gives that stop's reason as its summary too, and the stop line already says it
  /// with its cells, so such a summary is left out.
  public List<String> lines() {
    var lines = new LinkedHashSet<String>();
    if (!summary.isEmpty() && stops.stream().noneMatch(stop -> stop.startsWith(summary + CELLS)))
      lines.add(summary);
    lines.addAll(stops);
    return List.copyOf(lines);
  }

  public static JobReport of(JobClient.Result result, Instant received) {
    return of(result, received, "solve", "solve again");
  }

  /// What a survey's result is said to be, where a solve's would say solve.
  public static JobReport ofSurvey(JobClient.Result result, Instant received) {
    return of(result, received, "survey", "run the survey again");
  }

  private static JobReport of(
      JobClient.Result result, Instant received, String noun, String again) {
    var stops = result.report().stops().stream().map(JobReport::stopDetail).toList();
    return new JobReport(
        result.job(),
        received,
        result.outcome().name().toLowerCase(Locale.ROOT),
        result.report().summary(),
        stops,
        reason(result, noun, again));
  }

  public static String stopDetail(JobClient.Stop stop) {
    return stop.reason() + CELLS + box(stop.box()) + ")";
  }

  /// What tells one place a job stopped at from another: its reason, or its cells when it gives
  /// none.
  public static String placeName(JobClient.Stop stop) {
    var reason = stop.reason().strip();
    return reason.isEmpty() ? "Cells " + box(stop.box()) : reason;
  }

  public static String stopSummary(String element, JobClient.Stop stop, boolean builderReason) {
    if (!builderReason || stop.reason().isBlank())
      return element.isEmpty()
          ? "The solve could not finish here."
          : element + " could not be solved here.";
    var reason = stop.reason().strip();
    var sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH);
    sentences.setText(reason);
    int end = sentences.next();
    return reason.substring(0, end).stripTrailing();
  }

  private static String box(Span span) {
    return span.min().x()
        + ", "
        + span.min().y()
        + ", "
        + span.min().z()
        + " to "
        + span.max().x()
        + ", "
        + span.max().y()
        + ", "
        + span.max().z();
  }

  private static String capitalized(String sentence) {
    return Character.toUpperCase(sentence.charAt(0)) + sentence.substring(1);
  }

  /// Why a result cannot be previewed, in words for the reviewer, using the engine's reply. Returns
  /// an empty string when the result can be previewed.
  private static String reason(JobClient.Result result, String noun, String again) {
    if (result.edit().isPresent()) return "";
    return switch (result.outcome()) {
      case STOPPED -> "The " + noun + " stopped before producing a result.";
      case FAILED -> "The " + noun + " failed before producing a result.";
      case CANCELLED -> "The job was cancelled. There is nothing to review.";
      case DONE ->
          result
              .refused()
              .map(refusal ->
                  switch (refusal) {
                    case SYNTAX ->
                        "Fix the syntax finding in the element’s file and " + again + ".";
                    case LOCKED_LIBRARY ->
                        "The element is in a locked library and cannot be changed here.";
                    case UNKNOWN_ELEMENT ->
                        "The design no longer has this element. Select an element and "
                            + again
                            + ".";
                    case CONTENT_MODIFIED ->
                        "The element’s file has changed since the job started. "
                            + capitalized(again)
                            + ".";
                    case STORE_MODIFIED ->
                        "The solver’s saved files changed. " + capitalized(again) + ".";
                  })
              .orElse("The job is done, but the engine offered no result to save.");
    };
  }
}
