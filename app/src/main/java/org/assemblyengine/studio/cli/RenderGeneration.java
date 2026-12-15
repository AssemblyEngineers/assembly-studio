package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;

/** Runs the requested local render command through the bounded process adapter. */
public final class RenderGeneration {
  public record Outcome(CommandReport report, boolean rendered) {
    public Outcome {
      Objects.requireNonNull(report);
      if (rendered
          && (report.lifecycle().launch() != ProcessRunner.Launch.LAUNCHED
              || report.lifecycle().releaseBlocked()))
        throw new IllegalArgumentException(
            "Rendered outcome requires confirmed process termination.");
    }
  }

  private static final String UNCERTAIN =
      "Local render files may have been partially changed. Inspect them before retrying.";
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

  public static Invocation invocation(
      Path executable, Path site, String plan, String assets, String view, String image) {
    validateRequest(plan, assets, view, image);
    return new Invocation(
        executable,
        site,
        List.of("--json", "render", plan, "--assets", assets, "--view", view, "--image", image));
  }

  public void cancel() {
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    return runOutcome(invocation).report();
  }

  public Outcome runOutcome(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return new Outcome(invalid("run must not execute on the event dispatch thread."), false);
    if (invocation == null) return new Outcome(invalid("Choose a command before running."), false);
    try {
      validateInvocation(invocation);
    } catch (IllegalArgumentException e) {
      return new Outcome(invalid(e.getMessage()), false);
    }
    List<String> args = invocation.arguments();
    String invalid = CommandSupport.validatePaths(invocation);
    if (invalid != null) return new Outcome(invalid(invalid), false);
    var result = runner.run(invocation);
    var outcome = outcome(result, args.get(2), args.get(6), args.get(8));
    return new Outcome(outcome.report(), outcome.rendered());
  }

  static void validateInvocation(Invocation invocation) {
    List<String> args = invocation.arguments();
    if (args.size() != 9
        || !args.get(0).equals("--json")
        || !args.get(1).equals("render")
        || !args.get(3).equals("--assets")
        || !args.get(5).equals("--view")
        || !args.get(7).equals("--image"))
      throw new IllegalArgumentException("arguments must match the fixed render command.");
    validateRequest(args.get(2), args.get(4), args.get(6), args.get(8));
  }

  static Outcome outcome(ProcessRunner.Result result, String plan, String view, String image) {
    boolean rendered =
        result instanceof ProcessRunner.Completed completed
            && !result.lifecycle().releaseBlocked()
            && RenderEvents.parse(completed.stdout(), 0, plan, view, image)
                instanceof RenderEvents.Rendered;
    return new Outcome(report(result, plan, view, image), rendered);
  }

  static CommandReport report(ProcessRunner.Result result, String plan, String view, String image) {
    var report =
        CommandSupport.report(
            result, (stdout, exit) -> fromEvents(stdout, exit, plan, view, image));
    return !result.lifecycle().releaseBlocked()
            && (result instanceof ProcessRunner.Completed
                || result instanceof ProcessRunner.Nonzero)
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  private static CommandReport fromEvents(
      String stdout, int exit, String plan, String view, String image) {
    var parsed = RenderEvents.parse(stdout, exit, plan, view, image);
    String summary;
    if (parsed instanceof RenderEvents.Rendered rendered)
      summary =
          "Render finished at "
              + rendered.path()
              + ". This image shows the saved plan, not the world now.";
    else if (parsed instanceof RenderEvents.Unavailable unavailable) {
      var text = new StringBuilder("Render unavailable: view failed to produce an image.");
      CommandSupport.appendFindings(text, List.of(unavailable.finding()));
      summary = text.toString();
    } else if (parsed instanceof RenderEvents.Refused refused) {
      var text =
          new StringBuilder("Render refused: ")
              .append(refused.findings().size())
              .append(" findings.");
      CommandSupport.appendFindings(text, refused.findings());
      summary = text.toString();
    } else if (parsed instanceof RenderEvents.EngineFailure failure)
      summary = "Engine error (" + failure.invariant() + "): " + failure.message();
    else if (parsed instanceof RenderEvents.IoFailure failure)
      summary = "File error at " + failure.path() + ": " + failure.message();
    else if (parsed instanceof RenderEvents.Invalid invalid)
      summary = "The engine returned an unreadable result: " + invalid.reason();
    else summary = "Invalid: unsupported render event result.";
    CommandReport.Render findings =
        switch (parsed) {
          case RenderEvents.Unavailable unavailable ->
              new CommandReport.Render(List.of(unavailable.finding()));
          case RenderEvents.Refused refused -> new CommandReport.Render(refused.findings());
          default -> null;
        };
    var report =
        new CommandReport(
            summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
            stdout,
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            findings);
    return parsed instanceof RenderEvents.Rendered
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  private static CommandReport invalid(String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }

  static void validateRequest(String plan, String assets, String view, String image) {
    if (plan == null || !plan.matches("p-[0-9a-f]{16}"))
      throw new IllegalArgumentException("plan must be a full plan ID.");
    if (view == null || !view.matches("[a-z][a-z0-9_]*"))
      throw new IllegalArgumentException("view must be a valid name.");
    if (image == null || !List.of("change", "before", "after").contains(image))
      throw new IllegalArgumentException("image must be change, before or after.");
    validateArchivePath(assets);
  }

  /// Checks the Render command's archive argument before a form can share the choice.
  ///
  /// @throws IllegalArgumentException if the argument fails the Render command's path rules
  public static void validateArchivePath(String assets) {
    // The command adapter uses portable path spelling. The engine resolves a relative path against
    // the site and takes an absolute one as it is.
    if (assets == null
        || assets.isBlank()
        || assets.indexOf('\0') >= 0
        || assets.indexOf('\\') >= 0
        || assets.matches("^[A-Za-z]:.*"))
      throw new IllegalArgumentException("assets must be an archive path.");
    for (String part : (assets.startsWith("/") ? assets.substring(1) : assets).split("/", -1))
      if (part.isEmpty() || part.equals(".") || part.equals(".."))
        throw new IllegalArgumentException("assets must be an archive path without traversal.");
  }
}
