package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/** Runs the requested local formatting check through the bounded process adapter. */
public final class FormatCheck {
  private static final List<String> ARGUMENTS = List.of("--json", "fmt", "--check");
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

  public static Invocation invocation(Path executable, Path site) {
    return new Invocation(executable, site, ARGUMENTS);
  }

  /** Displays each argv item as data, never as a shell command. */
  public static String preview(Invocation invocation) {
    return Objects.requireNonNull(invocation).preview();
  }

  public void cancel() {
    runner.cancel();
  }

  /** Must be called off the UI thread. Invalid inputs are reported without starting a process. */
  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread()) {
      return new CommandReport(
          "Invalid: run must not execute on the event dispatch thread.", "", "");
    }
    String invalid = validate(invocation);
    if (invalid != null) {
      // Every reason validation gives is in Studio's own words.
      if (invocation != null) CommandLog.refused(invocation, invalid);
      return new CommandReport("Invalid: " + invalid, "", "");
    }
    var result = runner.run(invocation);
    return report(result);
  }

  static CommandReport report(ProcessRunner.Result result) {
    return CommandSupport.report(result, FormatCheck::fromEvents);
  }

  private static CommandReport fromEvents(String stdout, int exitCode) {
    FmtEvents.Result parsed = FmtEvents.parse(stdout, exitCode);
    String summary;
    // A check that finishes found nothing to change: the engine refuses when a file would change.
    // Saying only that files were checked left the builder to guess which answer it was.
    if (parsed instanceof FmtEvents.Finished finished)
      summary =
          "No formatting problems in "
              + finished.files()
              + " saved files. Unsaved edits were not checked.";
    else if (parsed instanceof FmtEvents.Refused refused) {
      var text =
          new StringBuilder(
                  notCanonical(refused)
                      ? "Formatting problems in " + files(refused) + ": "
                      : "Formatting check refused: ")
              .append(refused.findings().size())
              .append(" findings.");
      CommandSupport.appendFindings(text, refused.findings());
      summary = text.toString();
    } else if (parsed instanceof FmtEvents.EngineFailure failure)
      summary = "Engine error (" + failure.invariant() + "): " + failure.message();
    else if (parsed instanceof FmtEvents.IoFailure failure)
      summary = "File error at " + failure.path() + ": " + failure.message();
    else if (parsed instanceof FmtEvents.Invalid invalid)
      summary = "The engine returned an unreadable result: " + invalid.reason();
    else summary = "Invalid: unsupported formatting event result.";
    return new CommandReport(
        summary + CommandSupport.exitSuffix(OptionalInt.of(exitCode)),
        stdout,
        "",
        ProcessRunner.Lifecycle.notLaunched(),
        null,
        switch (parsed) {
          case FmtEvents.Finished ignored -> summary;
          case FmtEvents.Refused refused ->
              notCanonical(refused)
                  ? needFormatting(refused)
                  : "The engine could not check formatting.";
          case FmtEvents.IoFailure ignored ->
              "The formatting check could not read a design or kit file.";
          case FmtEvents.EngineFailure ignored -> "The formatting check failed.";
          default -> "Studio couldn’t read the formatting check result.";
        });
  }

  /// Whether every finding is a file the formatter would change (`AE1002`), which is the answer the
  /// check exists to give, and not a refusal to check.
  private static boolean notCanonical(FmtEvents.Refused refused) {
    return !refused.findings().isEmpty()
        && refused.findings().stream().allMatch(finding -> "AE1002".equals(finding.code()));
  }

  // The most files the headline names before it counts the rest.
  private static final int NAMED = 3;

  /// The headline of a check that found files to format, naming them: the summary said only "Some
  /// saved files", and which ones was under Details.
  static String needFormatting(FmtEvents.Refused refused) {
    var paths =
        refused.findings().stream()
            .map(finding -> finding.path())
            .filter(path -> path != null && !path.isBlank())
            .distinct()
            .toList();
    if (paths.isEmpty()) return "Some saved files need formatting. Format site… rewrites them.";
    boolean one = paths.size() == 1;
    return new StringBuilder(names(paths))
        .append(one ? " needs" : " need")
        .append(" formatting. Format site… rewrites ")
        .append(one ? "it." : "them.")
        .toString();
  }

  /// Files named in a sentence: up to three by path, or two and a count of the rest, so Check
  /// formatting and Format site name them the same way.
  static String names(List<String> paths) {
    var named = paths.subList(0, Math.min(paths.size(), paths.size() > NAMED ? NAMED - 1 : NAMED));
    int more = paths.size() - named.size();
    var text = new StringBuilder();
    for (int i = 0; i < named.size(); i++) {
      if (i > 0) text.append(i == named.size() - 1 && more == 0 ? " and " : ", ");
      text.append(named.get(i));
    }
    if (more > 0) text.append(" and ").append(more).append(" more files");
    return text.toString();
  }

  private static String files(FmtEvents.Refused refused) {
    long count = refused.findings().stream().map(finding -> finding.path()).distinct().count();
    return count == 1 ? "1 saved file" : count + " saved files";
  }

  private static @Nullable String validate(Invocation invocation) {
    if (invocation == null) return "Choose a command before running.";
    if (!ARGUMENTS.equals(invocation.arguments()))
      return "arguments must be exactly --json fmt --check.";
    return CommandSupport.validatePaths(invocation);
  }
}
