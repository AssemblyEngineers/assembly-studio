package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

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
    void update(int completed, @Nullable Invocation current);
  }

  public enum Status {
    RENDERED,
    STOPPED,
    NOT_STARTED
  }

  public record Child(Invocation invocation, Status status, @Nullable CommandReport report) {}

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
  private @Nullable Renderer current;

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
      // Render all never moves the camera, so only the 9-argument default shape is a child.
      if (invocation.arguments().size() != 9)
        throw new IllegalArgumentException("Batch commands must use the default camera.");
      var a = invocation.arguments();
      var b = first.arguments();
      if (!Objects.equals(invocation.world(), first.world())
          || !Objects.equals(invocation.engine(), first.engine())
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

  public Result run(@Nullable Progress progress) {
    claimRun();
    var children = new ArrayList<Child>();
    var budget = new ReportBudget();
    boolean stopped = false;
    int completed = 0;
    for (Invocation invocation : invocations) {
      var child =
          stopped
              ? new Child(invocation, Status.NOT_STARTED, null)
              : renderChild(invocation, progress, completed);
      if (child.report() != null)
        child = new Child(invocation, child.status(), budget.retain(child.report()));
      children.add(child);
      boolean rendered = child.status() == Status.RENDERED;
      if (rendered) {
        completed++;
        if (progress != null) progress.update(completed, null);
      }
      stopped = !rendered || budget.exhausted();
    }
    synchronized (this) {
      return new Result(children, cancelled, budget.truncated);
    }
  }

  private synchronized void claimRun() {
    if (started) throw new IllegalStateException("Batch already started.");
    started = true;
  }

  private synchronized @Nullable Renderer createRenderer() {
    if (cancelled) return null;
    current = Objects.requireNonNull(factory.get());
    return current;
  }

  private Child renderChild(Invocation invocation, @Nullable Progress progress, int completed) {
    Renderer renderer;
    try {
      renderer = createRenderer();
    } catch (Throwable e) {
      var report =
          new CommandReport(
              "Render worker could not be created: " + e.getClass().getSimpleName(), "", "");
      return new Child(invocation, Status.NOT_STARTED, report);
    }
    if (renderer == null) return new Child(invocation, Status.NOT_STARTED, null);

    if (progress != null) progress.update(completed, invocation);
    try {
      var outcome = Objects.requireNonNull(renderer.run(invocation));
      var report = Objects.requireNonNull(outcome.report());
      boolean rendered = outcome.rendered() && !report.lifecycle().releaseBlocked();
      return new Child(invocation, rendered ? Status.RENDERED : Status.STOPPED, report);
    } catch (Throwable e) {
      var report =
          new CommandReport(
              "Studio couldn’t collect the render result. Files may have changed and the command"
                  + " may still be running. Check and stop it and its child processes before trying"
                  + " again. "
                  + e.getClass().getSimpleName(),
              "",
              "",
              ProcessRunner.Lifecycle.unknown());
      return new Child(invocation, Status.STOPPED, report);
    } finally {
      synchronized (this) {
        current = null;
      }
    }
  }

  private static final class ReportBudget {
    private int stdout;
    private int stderr;
    private int summary;
    private boolean truncated;

    CommandReport retain(CommandReport report) {
      String out = prefix(report.stdout(), LIMIT - stdout);
      String err = prefix(report.stderr(), LIMIT - stderr);
      String sum = prefix(report.summary(), LIMIT - summary);
      stdout += bytes(out);
      stderr += bytes(err);
      summary += bytes(sum);
      boolean stdoutIntact = out.equals(report.stdout());
      if (stdoutIntact && err.equals(report.stderr()) && sum.equals(report.summary()))
        return report;
      truncated = true;
      // A parsed observation describes the complete stdout, which may no longer be retained.
      return new CommandReport(
          sum, out, err, report.lifecycle(), stdoutIntact ? report.observation() : null);
    }

    boolean exhausted() {
      // Clipping can leave bytes unused when the next code point does not fit.
      return truncated || stdout >= LIMIT || stderr >= LIMIT || summary >= LIMIT;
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
