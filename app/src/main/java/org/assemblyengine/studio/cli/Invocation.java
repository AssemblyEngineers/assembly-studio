package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.jspecify.annotations.Nullable;

/// An executable, its working directory and its arguments.
///
/// @param engine the engine the executable belongs to, whose clean environment the process gets, or
///   null to run with Studio's own environment
/// @param readTarget the review to recheck before a fetch or local follow-up check, or null
public record Invocation(
    Path executable,
    Path directory,
    List<String> arguments,
    @Nullable Engine engine,
    MutationReview.@Nullable ReadTarget readTarget,
    WorldInspection.@Nullable World world) {
  public Invocation(
      Path executable,
      Path directory,
      List<String> arguments,
      @Nullable Engine engine,
      MutationReview.@Nullable ReadTarget readTarget) {
    this(executable, directory, arguments, engine, readTarget, null);
  }

  public Invocation(
      Path executable, Path directory, List<String> arguments, @Nullable Engine engine) {
    this(executable, directory, arguments, engine, null);
  }

  public Invocation(Path executable, Path directory, List<String> arguments) {
    this(executable, directory, arguments, null);
  }

  public Invocation {
    Objects.requireNonNull(executable);
    Objects.requireNonNull(directory);
    if (!executable.isAbsolute() || !directory.isAbsolute()) {
      throw new IllegalArgumentException("executable and directory must be absolute");
    }
    executable = executable.normalize();
    directory = directory.normalize();
    if (engine != null && !executable.equals(engine.executable())) {
      throw new IllegalArgumentException("executable must be the engine’s executable");
    }
    if (world != null && !world.format().root().equals(directory))
      throw new IllegalArgumentException("World root mismatch");
    arguments = List.copyOf(arguments);
    if (arguments.stream().anyMatch(argument -> argument.indexOf(0) >= 0)) {
      throw new IllegalArgumentException("arguments cannot contain NUL");
    }
  }

  /// The same command run by `engine`, with its executable and environment.
  public Invocation with(Engine engine) {
    Objects.requireNonNull(engine);
    return new Invocation(engine.executable(), directory, arguments, engine, readTarget, world);
  }

  /// Carries the review through the queue without changing the command shown or run.
  public Invocation withReadTarget(MutationReview.ReadTarget target) {
    return new Invocation(
        executable, directory, arguments, engine, Objects.requireNonNull(target), world);
  }

  /// The expected scope is part of the queued request. Only individual command adapters can
  /// authorize a launch after checking it against a fresh inspection.
  public Invocation inWorld(WorldInspection.@Nullable World expected) {
    return new Invocation(executable, directory, arguments, engine, readTarget, expected);
  }

  public String store() {
    return world == null ? ".ae" : ".ae-world";
  }

  /** Displays each argv item as data, never as a shell command. */
  public String preview() {
    var text = new StringBuilder();
    text.append("Executable: ").append(CommandSupport.quoted(executable.toString()));
    text.append("\nWorking directory: ").append(CommandSupport.quoted(directory.toString()));
    text.append("\nArguments:");
    for (String argument : arguments) text.append("\n").append(CommandSupport.quoted(argument));
    if (engine != null) text.append("\nEnvironment: ").append(new TreeMap<>(engine.environment()));
    return text.toString();
  }
}
