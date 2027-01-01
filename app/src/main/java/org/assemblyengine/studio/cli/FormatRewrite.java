package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;

/** Runs the site-wide formatter through the bounded process adapter. */
public final class FormatRewrite {
  private static final List<String> ARGUMENTS = List.of("--json", "fmt");
  private static final String CAUTION =
      " Site files, including unopened files, may have changed; failures or cancellation can leave partial writes.";
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

  public static Invocation invocation(Engine engine, Path site) {
    Objects.requireNonNull(engine);
    return new Invocation(engine.executable(), site, ARGUMENTS, engine);
  }

  public static String preview(Invocation invocation) {
    return Objects.requireNonNull(invocation).preview();
  }

  public void cancel() {
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    String invalid =
        ARGUMENTS.equals(invocation.arguments())
            ? CommandSupport.validatePaths(invocation)
            : "arguments must be exactly --json fmt.";
    if (invalid != null) {
      CommandLog.refused(invocation, invalid);
      return invalid(invalid);
    }
    return report(runner.run(invocation));
  }

  static CommandReport report(ProcessRunner.Result result) {
    return CommandSupport.uncertainWrites(
        CommandSupport.report(result, FormatRewrite::fromEvents), CAUTION);
  }

  private static CommandReport fromEvents(String stdout, int exitCode) {
    var parsed = FmtEvents.parse(stdout, exitCode, FmtEvents.Mode.REWRITE);
    String summary;
    if (parsed instanceof FmtEvents.Finished f)
      // The files it rewrote are named, as Check formatting names the files it found: a count said
      // which of the builder's files had changed only under Details.
      summary =
          "Formatting finished: "
              + f.files()
              + (f.files() == 1 ? " file; " : " files; ")
              + (f.rewritten().isEmpty()
                  ? "none needed rewriting."
                  : "rewrote "
                      + FormatCheck.names(f.rewritten().stream().distinct().toList())
                      + ".");
    else if (parsed instanceof FmtEvents.Refused r) {
      var text =
          new StringBuilder("Formatting refused: ")
              .append(r.findings().size())
              .append(" findings.");
      CommandSupport.appendFindings(text, r.findings());
      summary = text.toString();
    } else if (parsed instanceof FmtEvents.EngineFailure f)
      summary = "Engine error (" + f.invariant() + "): " + f.message();
    else if (parsed instanceof FmtEvents.IoFailure f)
      summary = "File error at " + f.path() + ": " + f.message();
    else if (parsed instanceof FmtEvents.Invalid i)
      summary = "The engine returned an unreadable result: " + i.reason();
    else summary = "Invalid: unsupported formatting event result.";
    return new CommandReport(
        summary + CommandSupport.exitSuffix(OptionalInt.of(exitCode)),
        stdout,
        "",
        ProcessRunner.Lifecycle.notLaunched(),
        null,
        switch (parsed) {
          case FmtEvents.Finished ignored -> summary;
          case FmtEvents.Refused ignored -> "The engine refused to format the saved files.";
          case FmtEvents.IoFailure ignored ->
              "Formatting stopped at a design or kit file. Some files may have changed.";
          case FmtEvents.EngineFailure ignored -> "Formatting failed. Some files may have changed.";
          default -> "Studio couldn’t read the formatting result. Some files may have changed.";
        });
  }

  private static CommandReport invalid(String reason) {
    return new CommandReport("Invalid: " + reason, "", "");
  }
}
