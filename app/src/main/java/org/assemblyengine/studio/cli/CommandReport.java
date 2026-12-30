package org.assemblyengine.studio.cli;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/** Summary and bounded process evidence for a local command. */
public record CommandReport(
    String summary,
    String stdout,
    String stderr,
    ProcessRunner.Lifecycle lifecycle,
    @Nullable Observation observation,
    String headline) {
  public sealed interface Observation
      permits Plan, Check, Fetch, Render, DryRun, DryRunFailure, Stopped, Settled {}

  /// The command stopped with an error before it started: it exited with `exitCode` and printed no
  /// events, so it changed nothing. Its headline says so, and its standard error says why.
  public record Stopped(int exitCode) implements Observation {
    /// What happened, for text that sits beside or inside the command's error output.
    public static final String FACT =
        "The engine stopped with an error before it started the command.";

    /// Where to look, where a Details disclosure holds the error output.
    public static final String DETAILS = "Open Details for its exit code and error output.";

    /// What happened and where to look.
    public static final String HEADLINE = FACT + " " + DETAILS;
  }

  public record Settled(org.assemblyengine.studio.artifacts.WorldInspection.Read read)
      implements Observation {
    public org.assemblyengine.studio.artifacts.WorldInspection.World world() {
      return read.world();
    }
  }

  public record DryRun(long cells) implements Observation {}

  public enum DryRunFailure implements Observation {
    CONNECTION_TIMEOUT,
    CONNECTION_FAILED
  }

  public record Plan(PlanEvents.Result result) implements Observation {
    public Plan {
      Objects.requireNonNull(result);
    }
  }

  public record Check(CheckEvents.Result result) implements Observation {
    public Check {
      Objects.requireNonNull(result);
    }
  }

  public record Render(List<EngineFinding> findings) implements Observation {
    public Render {
      findings = List.copyOf(findings);
    }
  }

  /// Whether a fetch stored its file, and if so its path relative to the site, such as
  /// `.ae/manifests/<digest>.json`, so what was fetched can be put to use.
  public record Fetch(@Nullable String path) implements Observation {
    private static final java.util.regex.Pattern STORED =
        java.util.regex.Pattern.compile(
            "\\.ae(?:-world)?/(snapshots|manifests|registry)/[0-9a-f]{64}\\.json");
    public static final Fetch NOT_STORED = new Fetch(null);

    /// @throws IllegalArgumentException if `path` is not where the Engine's store puts a file
    public Fetch {
      if (path != null && !STORED.matcher(path).matches())
        throw new IllegalArgumentException("Not a stored snapshot, manifest or registry dump.");
    }

    public static Fetch stored(String path) {
      return new Fetch(Objects.requireNonNull(path));
    }

    public boolean stored() {
      return path != null;
    }
  }

  public CommandReport(
      String summary,
      String stdout,
      String stderr,
      ProcessRunner.Lifecycle lifecycle,
      @Nullable Observation observation) {
    this(summary, stdout, stderr, lifecycle, observation, firstLine(summary));
  }

  private static String firstLine(String text) {
    int end = text.indexOf('\n');
    return end < 0 ? text : text.substring(0, end);
  }

  public CommandReport(
      String summary, String stdout, String stderr, ProcessRunner.Lifecycle lifecycle) {
    this(summary, stdout, stderr, lifecycle, null);
  }

  /** For validation and parsed-event reports before a process observation is attached. */
  public CommandReport(String summary, String stdout, String stderr) {
    this(summary, stdout, stderr, ProcessRunner.Lifecycle.notLaunched());
  }

  public CommandReport {
    Objects.requireNonNull(summary);
    Objects.requireNonNull(stdout);
    Objects.requireNonNull(stderr);
    Objects.requireNonNull(lifecycle);
    Objects.requireNonNull(headline);
  }
}
