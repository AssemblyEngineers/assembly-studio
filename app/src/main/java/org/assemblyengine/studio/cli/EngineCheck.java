package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import org.assemblyengine.studio.json.Json;

/// Asks an engine whether it runs, without touching a site or a world.
///
/// `ae --help` prints its usage and runs nothing, so it proves the launcher starts, its runtime is
/// in place and the program is the engine, which is all Studio needs to know before it uses one.
/// The engine has no version command, so the version is read from the files beside the program.
public final class EngineCheck {
  private EngineCheck() {}

  /// How long the engine has to answer.
  public static final Duration LIMIT = Duration.ofSeconds(10);

  /// What a check found.
  ///
  /// @param ready whether the engine runs
  /// @param version what the engine's folder says it is, or null when it says nothing
  /// @param problem what is wrong, in a sentence, or null when the engine is ready
  /// @param fix what to do about it, in a sentence, or null when the engine is ready
  /// @param details the exact output or error behind the problem, or null
  public record Result(boolean ready, String version, String problem, String fix, String details) {}

  /// Checks the engine. Runs the engine, so never on the event thread.
  public static Result run(Engine engine) {
    return run(engine, LIMIT);
  }

  static Result run(Engine engine, Duration limit) {
    var version = version(engine);
    var runner = new ProcessRunner(64 * 1024);
    var invocation =
        new Invocation(
            engine.executable(), engine.executable().getParent(), List.of("--help"), engine);
    var watchdog =
        Thread.ofVirtual()
            .name("studio-check-engine-deadline")
            .start(() -> {
              try {
                Thread.sleep(limit);
                runner.cancel();
              } catch (InterruptedException finished) {
                // The check ended in time.
              }
            });
    try {
      return switch (runner.run(invocation)) {
        case ProcessRunner.Completed done ->
            done.stdout().contains("Usage: ae")
                ? new Result(true, version, null, null, null)
                : problem(
                    version,
                    "This program is not the Assembly engine. It did not describe itself as ae.",
                    done.stdout());
        case ProcessRunner.Nonzero failed ->
            problem(
                version,
                "The program stopped with an error when Studio asked it for help.",
                CommandSupport.exitDetails(failed.exitCode(), failed.stderr()));
        case ProcessRunner.StartupFailure refused ->
            problem(
                version,
                "Studio can’t run " + engine.executable() + ".",
                String.valueOf(refused.cause()));
        case ProcessRunner.Cancelled slow ->
            problem(
                version,
                "The program did not answer within "
                    + Math.max(1, limit.toSeconds())
                    + (Math.max(1, limit.toSeconds()) == 1 ? " second." : " seconds."),
                null);
        case ProcessRunner.IoFailure failed ->
            problem(
                version, "Studio couldn’t read the program’s answer.", failed.cause().toString());
        case ProcessRunner.LimitExceeded ignored ->
            problem(version, "The program printed far more than a help text.", null);
        case ProcessRunner.InvalidUtf8 ignored ->
            problem(version, "The program’s answer is not text.", null);
        case ProcessRunner.DrainTimeout ignored ->
            problem(version, "The program kept running after it answered.", null);
        case ProcessRunner.TooManyProcesses ignored ->
            problem(
                version, "Studio stopped the program because it started too many processes.", null);
      };
    } finally {
      watchdog.interrupt();
    }
  }

  private static Result problem(String version, String problem, String details) {
    return new Result(
        false,
        version,
        problem,
        "Choose the ae program of an installed engine.",
        details == null || details.isBlank() ? null : details.strip());
  }

  /// What the engine's folder says it is: the source revision of a build, or the first line of a
  /// `VERSION` file. The folder is the one that holds `lib`, which is the program's folder or, for
  /// an install with a `bin` folder, the folder above it.
  static String version(Engine engine) {
    var folder = engine.executable().getParent();
    if (folder == null) return null;
    var roots =
        folder.getFileName() != null && folder.getFileName().toString().equals("bin")
            ? List.of(folder.getParent(), folder)
            : List.of(folder);
    for (var root : roots) {
      if (root == null) continue;
      var file = root.resolve("VERSION");
      if (Files.isRegularFile(file)) {
        try {
          var line = Files.readString(file, StandardCharsets.UTF_8).lines().findFirst().orElse("");
          if (!line.isBlank()) return line.strip();
        } catch (IOException | RuntimeException unreadable) {
          // The next place may say.
        }
      }
      var candidate = root.resolve("candidate.json");
      if (Files.isRegularFile(candidate)) {
        try {
          var json = Json.object(Json.read(candidate));
          if (json.get("source_revision") instanceof String revision && !revision.isBlank()) {
            var text = "Build " + revision.substring(0, Math.min(9, revision.length()));
            return json.get("status") instanceof String status
                    && status.startsWith("local integration build")
                ? text + ", local integration build"
                : text;
          }
        } catch (RuntimeException unreadable) {
          // A file that is not the build's record says nothing.
        }
      }
    }
    return null;
  }
}
