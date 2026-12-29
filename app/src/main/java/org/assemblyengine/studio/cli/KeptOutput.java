package org.assemblyengine.studio.cli;

import java.util.Arrays;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// What a settled run keeps of a command's output. Studio reads the report once, while the run
/// settles, and a run stays in the history for the rest of the session.
final class KeptOutput {
  /// The most characters, or bytes of a capture that failed, kept of each stream.
  static final int LIMIT = 64 * 1024;

  private KeptOutput() {}

  static boolean cuts(ProcessRunner.@Nullable Result result) {
    return switch (result) {
      case null -> false;
      case ProcessRunner.Completed done -> longer(done.stdout()) || longer(done.stderr());
      case ProcessRunner.Nonzero done -> longer(done.stdout()) || longer(done.stderr());
      default -> {
        var evidence = CommandSupport.evidence(result);
        yield evidence.stdout().length > LIMIT || evidence.stderr().length > LIMIT;
      }
    };
  }

  static ProcessRunner.@Nullable Result of(ProcessRunner.@Nullable Result result) {
    if (!cuts(result)) return result;
    // Nothing is cut from a result that is not there.
    return switch (Objects.requireNonNull(result)) {
      case ProcessRunner.Completed done ->
          new ProcessRunner.Completed(first(done.stdout()), first(done.stderr()), done.lifecycle());
      case ProcessRunner.Nonzero done ->
          new ProcessRunner.Nonzero(
              done.exitCode(), first(done.stdout()), first(done.stderr()), done.lifecycle());
      case ProcessRunner.IoFailure failed ->
          new ProcessRunner.IoFailure(failed.cause(), first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.LimitExceeded failed ->
          new ProcessRunner.LimitExceeded(first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.InvalidUtf8 failed ->
          new ProcessRunner.InvalidUtf8(
              failed.cause(), first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.Cancelled failed ->
          new ProcessRunner.Cancelled(first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.DrainTimeout failed ->
          new ProcessRunner.DrainTimeout(first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.TooManyProcesses failed ->
          new ProcessRunner.TooManyProcesses(
              failed.limit(), first(failed.evidence()), failed.lifecycle());
      case ProcessRunner.StartupFailure failed -> failed;
    };
  }

  private static boolean longer(String text) {
    return text != null && text.length() > LIMIT;
  }

  private static String first(String text) {
    if (!longer(text)) return text;
    // Never half of a surrogate pair.
    return text.substring(0, Character.isHighSurrogate(text.charAt(LIMIT - 1)) ? LIMIT - 1 : LIMIT);
  }

  private static ProcessRunner.Evidence first(ProcessRunner.Evidence evidence) {
    return new ProcessRunner.Evidence(
        evidence.exitCode(), first(evidence.stdout()), first(evidence.stderr()));
  }

  private static byte[] first(byte[] bytes) {
    return bytes.length > LIMIT ? Arrays.copyOf(bytes, LIMIT) : bytes;
  }
}
