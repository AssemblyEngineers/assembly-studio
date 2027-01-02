package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.jspecify.annotations.Nullable;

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
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);

  private static final int DEFAULT_ARGUMENTS = 9;
  private static final int CAMERA_ARGUMENTS = 17;

  public static Invocation invocation(
      Path executable, Path site, String plan, String assets, String view, String image) {
    return invocation(executable, site, plan, assets, view, image, null);
  }

  /// Builds the render command. A null or default camera gives the same 9 arguments as a render
  /// without camera options, so default runs stay the same command. A moved camera appends `--orbit
  /// --tilt --distance --shift` at fixed positions.
  public static Invocation invocation(
      Path executable,
      Path site,
      @Nullable String plan,
      String assets,
      String view,
      String image,
      @Nullable Camera camera) {
    validateRequest(plan, assets, view, image);
    // validateRequest refuses a missing plan.
    var requested = Objects.requireNonNull(plan);
    var args =
        new ArrayList<>(
            List.of(
                "--json",
                "render",
                requested,
                "--assets",
                assets,
                "--view",
                view,
                "--image",
                image));
    if (camera != null && !camera.isDefault()) {
      args.addAll(
          List.of(
              "--orbit",
              Integer.toString(camera.orbit()),
              "--tilt",
              Integer.toString(camera.tilt()),
              "--distance",
              Integer.toString(camera.distance()),
              "--shift",
              camera.shift().x() + "," + camera.shift().y() + "," + camera.shift().z()));
    }
    return new Invocation(executable, site, List.copyOf(args));
  }

  /// Reads the camera back out of validated render arguments. The default shape has none.
  static @Nullable Camera cameraOf(List<String> args) {
    return args.size() == DEFAULT_ARGUMENTS ? null : parseCamera(args);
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
      CommandLog.refused(invocation, "an argument is not valid.");
      return new Outcome(invalid(e.getMessage()), false);
    }
    List<String> args = invocation.arguments();
    String invalid = CommandSupport.validatePaths(invocation);
    if (invalid != null) return refused(invocation, invalid);
    var expected = invocation.world();
    if (expected == null)
      return outcome(runner.run(invocation), args.get(2), args.get(6), args.get(8), cameraOf(args));
    ProcessRunner.Result result = null;
    try {
      var current = PlanGeneration.inspectWorld(new WorldInspect(), invocation, expected, true);
      var manifest = PlanInspection.inspect(current.format(), args.get(2)).manifest();
      if (manifest == null || !manifest.views().contains(args.get(6)))
        return refused(invocation, "Choose a saved view of this world plan.");
      result = runner.scoped(invocation, current, null);
      return outcome(
          result,
          args.get(2),
          args.get(6),
          args.get(8),
          cameraOf(args),
          manifest.worldRenderDirectory());
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, result, failure, false);
      return new Outcome(invalid(CommandSupport.message(failure)), false);
    }
  }

  static void validateInvocation(Invocation invocation) {
    List<String> args = invocation.arguments();
    if ((args.size() != DEFAULT_ARGUMENTS && args.size() != CAMERA_ARGUMENTS)
        || !args.get(0).equals("--json")
        || !args.get(1).equals("render")
        || !args.get(3).equals("--assets")
        || !args.get(5).equals("--view")
        || !args.get(7).equals("--image"))
      throw new IllegalArgumentException("arguments must match the fixed render command.");
    validateRequest(args.get(2), args.get(4), args.get(6), args.get(8));
    if (args.size() == CAMERA_ARGUMENTS) parseCamera(args);
  }

  /// Parses the four camera options. A camera that spells the default is refused because a default
  /// run uses the 9-argument shape and the default image name.
  private static Camera parseCamera(List<String> args) {
    if (!args.get(9).equals("--orbit")
        || !args.get(11).equals("--tilt")
        || !args.get(13).equals("--distance")
        || !args.get(15).equals("--shift"))
      throw new IllegalArgumentException("camera options must match the fixed render command.");
    String[] shift = args.get(16).split(",", -1);
    if (shift.length != 3) throw new IllegalArgumentException("shift must be x,y,z.");
    try {
      var camera =
          new Camera(
              integer(args.get(10)),
              integer(args.get(12)),
              integer(args.get(14)),
              new RenderInspection.Position(
                  integer(shift[0]), integer(shift[1]), integer(shift[2])));
      if (camera.isDefault())
        throw new IllegalArgumentException("a default camera must use the default command.");
      return camera;
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("camera values must be integers.");
    }
  }

  private static int integer(String text) {
    if (!text.matches("-?[0-9]{1,9}")) throw new NumberFormatException(text);
    return Integer.parseInt(text);
  }

  static Outcome outcome(ProcessRunner.Result result, String plan, String view, String image) {
    return outcome(result, plan, view, image, null);
  }

  static Outcome outcome(
      ProcessRunner.Result result,
      String plan,
      String view,
      String image,
      @Nullable Camera camera) {
    return outcome(result, plan, view, image, camera, ".ae/plans/" + plan + "/renders/");
  }

  private static Outcome outcome(
      ProcessRunner.Result result,
      String plan,
      String view,
      String image,
      @Nullable Camera camera,
      String directory) {
    boolean rendered =
        result instanceof ProcessRunner.Completed completed
            && !result.lifecycle().releaseBlocked()
            && RenderEvents.parse(completed.stdout(), 0, plan, view, image, camera, directory)
                instanceof RenderEvents.Rendered;
    return new Outcome(report(result, plan, view, image, camera, directory), rendered);
  }

  static CommandReport report(ProcessRunner.Result result, String plan, String view, String image) {
    return report(result, plan, view, image, null);
  }

  static CommandReport report(
      ProcessRunner.Result result,
      String plan,
      String view,
      String image,
      @Nullable Camera camera) {
    return report(result, plan, view, image, camera, ".ae/plans/" + plan + "/renders/");
  }

  private static CommandReport report(
      ProcessRunner.Result result,
      String plan,
      String view,
      String image,
      @Nullable Camera camera,
      String directory) {
    var report =
        CommandSupport.report(
            result,
            (stdout, exit) -> fromEvents(stdout, exit, plan, view, image, camera, directory));
    return !result.lifecycle().releaseBlocked()
            && (result instanceof ProcessRunner.Completed
                || result instanceof ProcessRunner.Nonzero)
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  private static CommandReport fromEvents(
      String stdout,
      int exit,
      String plan,
      String view,
      String image,
      @Nullable Camera camera,
      String directory) {
    var parsed = RenderEvents.parse(stdout, exit, plan, view, image, camera, directory);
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

  /// For a reason in Studio's own words, which the log can take as it is.
  private static Outcome refused(Invocation invocation, String reason) {
    CommandLog.refused(invocation, reason);
    return new Outcome(invalid(reason), false);
  }

  private static CommandReport invalid(@Nullable String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }

  static void validateRequest(@Nullable String plan, String assets, String view, String image) {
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
