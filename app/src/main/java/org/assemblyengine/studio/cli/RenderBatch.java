package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Sequential render observations. The caller must own the site for the entire run. */
public final class RenderBatch {
  static final int LIMIT = 1024 * 1024;
  static final int MAX_COMMANDS = 64;

  public interface Renderer {
    RenderGeneration.Outcome run(Invocation invocation);

    void cancel();
  }

  @FunctionalInterface
  public interface Progress {
    /// Reports finished views, and the invocation currently rendering, if any.
    void update(int completed, Invocation current);
  }

  public enum Status {
    RENDERED,
    STOPPED,
    NOT_STARTED
  }

  public record Child(Invocation invocation, Status status, CommandReport report) {}

  public record Result(List<Child> children, boolean cancelled, boolean evidenceTruncated) {
    public Result {
      children = List.copyOf(children);
    }

    public boolean releaseBlocked() {
      return children.stream()
          .anyMatch(c -> c.report() != null && c.report().lifecycle().releaseBlocked());
    }
  }

  private final List<Invocation> invocations;
  private final Supplier<? extends Renderer> factory;
  private boolean cancelled;
  private boolean started;
  private Renderer current;

  public RenderBatch(List<Invocation> invocations) {
    this(
        invocations,
        () -> {
          var render = new RenderGeneration();
          return new Renderer() {
            public RenderGeneration.Outcome run(Invocation invocation) {
              return render.runOutcome(invocation);
            }

            public void cancel() {
              render.cancel();
            }
          };
        });
  }

  RenderBatch(List<Invocation> invocations, Supplier<? extends Renderer> factory) {
    this.invocations = List.copyOf(invocations);
    this.factory = Objects.requireNonNull(factory);
    if (this.invocations.isEmpty() || this.invocations.size() > MAX_COMMANDS)
      throw new IllegalArgumentException("Batch must contain 1 to 64 commands.");
    Invocation first = this.invocations.get(0);
    var views = new HashSet<String>();
    for (Invocation invocation : this.invocations) {
      RenderGeneration.validateInvocation(invocation);
      var a = invocation.arguments();
      var b = first.arguments();
      if (!Objects.equals(invocation.engine(), first.engine())
          || !invocation.executable().equals(first.executable())
          || !invocation.directory().equals(first.directory())
          || !a.get(2).equals(b.get(2))
          || !a.get(4).equals(b.get(4))
          || !a.get(8).equals(b.get(8))
          || !views.add(a.get(6)))
        throw new IllegalArgumentException("Batch inputs must match and views must be distinct.");
      if (invocation.preview().length() > 8192)
        throw new IllegalArgumentException("Command preview exceeds the batch limit.");
    }
  }

  public List<Invocation> invocations() {
    return invocations;
  }

  public void cancel() {
    Renderer renderer;
    synchronized (this) {
      cancelled = true;
      renderer = current;
    }
    if (renderer != null) renderer.cancel();
  }

  public Result run() {
    return run(null);
  }

  public Result run(Progress progress) {
    synchronized (this) {
      if (started) throw new IllegalStateException("Batch already started.");
      started = true;
    }
    var children = new ArrayList<Child>();
    int stdout = 0, stderr = 0, summary = 0;
    boolean stopped = false, truncated = false;
    int completed = 0;
    for (Invocation invocation : invocations) {
      Renderer renderer = null;
      Throwable creationFailure = null;
      synchronized (this) {
        if (!stopped && !cancelled) {
          try {
            renderer = Objects.requireNonNull(factory.get());
            current = renderer;
          } catch (Throwable e) {
            stopped = true;
            creationFailure = e;
          }
        }
      }
      if (renderer == null) {
        CommandReport failure =
            creationFailure == null
                ? null
                : new CommandReport(
                    "Render worker could not be created: "
                        + creationFailure.getClass().getSimpleName(),
                    "",
                    "");
        if (failure != null) {
          String retained = prefix(failure.summary(), LIMIT - summary);
          truncated |= !retained.equals(failure.summary());
          summary += bytes(retained);
          failure = new CommandReport(retained, "", "");
        }
        children.add(new Child(invocation, Status.NOT_STARTED, failure));
        continue;
      }
      RenderGeneration.Outcome outcome;
      if (progress != null) progress.update(completed, invocation);
      try {
        outcome = Objects.requireNonNull(renderer.run(invocation));
        Objects.requireNonNull(outcome.report());
      } catch (Throwable e) {
        outcome =
            new RenderGeneration.Outcome(
                new CommandReport(
                    "Studio could not collect the render result. Files may have changed and the command may still be running. Check and stop it and its child processes before trying again. "
                        + e.getClass().getSimpleName(),
                    "",
                    "",
                    ProcessRunner.Lifecycle.unknown()),
                false);
      } finally {
        synchronized (this) {
          current = null;
        }
      }
      CommandReport report = Objects.requireNonNull(outcome.report());
      String out = prefix(report.stdout(), LIMIT - stdout);
      String err = prefix(report.stderr(), LIMIT - stderr);
      String sum = prefix(report.summary(), LIMIT - summary);
      boolean clipped =
          !out.equals(report.stdout())
              || !err.equals(report.stderr())
              || !sum.equals(report.summary());
      stdout += bytes(out);
      stderr += bytes(err);
      summary += bytes(sum);
      truncated |= clipped;
      if (clipped) {
        report =
            new CommandReport(
                sum,
                out,
                err,
                report.lifecycle(),
                out.equals(report.stdout()) ? report.observation() : null);
      }
      boolean rendered = outcome.rendered() && !report.lifecycle().releaseBlocked();
      children.add(new Child(invocation, rendered ? Status.RENDERED : Status.STOPPED, report));
      if (rendered) {
        completed++;
        if (progress != null) progress.update(completed, null);
      }
      synchronized (this) {
        stopped =
            !rendered
                || cancelled
                || clipped
                || stdout >= LIMIT
                || stderr >= LIMIT
                || summary >= LIMIT;
      }
    }
    synchronized (this) {
      return new Result(children, cancelled, truncated);
    }
  }

  private static int bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8).length;
  }

  private static String prefix(String value, int limit) {
    int end = 0, used = 0;
    while (end < value.length()) {
      int code = value.codePointAt(end);
      int count = code <= 0x7f ? 1 : code <= 0x7ff ? 2 : code <= 0xffff ? 3 : 4;
      if (Character.isSurrogate(value.charAt(end)) && Character.charCount(code) == 1) count = 1;
      if (used + count > limit) break;
      used += count;
      end += Character.charCount(code);
    }
    return value.substring(0, end);
  }
}
