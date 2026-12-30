package org.assemblyengine.studio.workspace.drawing;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolClient.ToolInfo;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// Owns discovery on the workspace event thread. A previous result can name disabled palette
/// actions while a new check or request is in flight. Only a result for the live input can start a
/// drawing. A bound drawing follows its session's connection and retry rules.
final class DrawingToolCatalog implements AutoCloseable {
  private static final String LOADING = "Loading drawing tools…";
  private static final String WAIT_FOR_CHECK =
      "Drawing tools will load after the design check finishes.";
  private static final String CHECK_FINDINGS =
      "Open Findings to see what is preventing the design from loading.";
  private static final String CHOOSE_AGAIN = "The drawing tools changed. Choose a tool again.";
  private static final String RELOADING = "Reloading drawing tools after the design changed…";
  private static final String AFTER_JOB = "Drawing tools will load after the current job finishes.";

  /// The reasons this catalog gives while it cannot yet offer tools for the live input. A status
  /// line that repeats one of them stops being true once the tools load or a drawing starts.
  static final List<String> PENDING_REASONS =
      List.of(LOADING, WAIT_FOR_CHECK, CHECK_FINDINGS, RELOADING, AFTER_JOB);

  // Recorded workspaces can use independent language and worker services.
  private record Connection(long language, long worker) {}

  private record Input(
      Connection connection,
      long check,
      Map<String, Integer> versions,
      Optional<String> snapshot) {}

  private record Binding(Input input, @Nullable String refusal, boolean waitingForCheck) {}

  record Choice(Connection connection, ToolInfo tool) {
    long workerGeneration() {
      return connection.worker();
    }
  }

  record Result(Input input, List<ToolInfo> tools) implements Discovery {
    Choice choose(ToolInfo tool) {
      return new Choice(input.connection(), tool);
    }

    Optional<String> snapshot() {
      return input.snapshot();
    }
  }

  private sealed interface Discovery permits Waiting, Request, Result, Retry, Failed {
    Input input();
  }

  private record Waiting(Input input, @Nullable String reason) implements Discovery {}

  private record Request(Input input) implements Discovery {}

  private record Retry(Input input, Timer timer, String reason) implements Discovery {}

  private record Failed(Input input, ToolSession.Notice notice) implements Discovery {}

  private final LanguageServer language;
  private final ServeChannel channel;
  private final Runnable connectionChanged;
  private final Runnable changed;
  private final Runnable unsubscribe;
  private @Nullable Discovery discovery;
  private @Nullable Result previous;
  private boolean closed;

  DrawingToolCatalog(
      LanguageServer language, ServeChannel channel, Runnable connectionChanged, Runnable changed) {
    this.language = language;
    this.channel = channel;
    this.connectionChanged = connectionChanged;
    this.changed = changed;
    unsubscribe = language.onChange(() -> SwingUtilities.invokeLater(this::refresh));
  }

  void refresh() {
    if (!closed) refresh(binding());
  }

  /// Publishes what `binding` says. A caller that has read it hands it on: the reader thread can
  /// end a check between two reads, and the second then finds nothing to change.
  private void refresh(Binding binding) {
    var input = binding.input();
    var waiting = new Waiting(input, binding.refusal());
    if (waiting.equals(discovery)
        || binding.refusal() == null
            && discovery != null
            && !(discovery instanceof Waiting)
            && discovery.input().equals(input)) return;
    boolean replaced =
        discovery != null && !discovery.input().connection().equals(input.connection());
    if (replaced) previous = null;
    if (binding.refusal() == null) publish(new Request(input), replaced);
    else publish(waiting, replaced);
  }

  private void publish(Discovery next, boolean replaced) {
    if (discovery instanceof Retry retry) retry.timer().stop();
    discovery = next;
    if (replaced) connectionChanged.run();
    if (closed || discovery != next) return;
    changed.run();
    if (next instanceof Request request && isCurrent(request)) list(request);
  }

  private void list(Request request) {
    var pinned = ServeChannel.pinned(channel, request.input().connection().worker(), () -> {});
    new ToolClient(pinned)
        .list()
        .whenComplete(
            (tools, failure) -> SwingUtilities.invokeLater(() -> finish(request, tools, failure)));
  }

  private void finish(Request request, List<ToolInfo> tools, @Nullable Throwable failure) {
    if (!isCurrent(request)) return;
    if (failure == null) {
      previous = new Result(request.input(), tools);
      publish(previous, false);
      return;
    }
    var cause = failure;
    while (cause instanceof CompletionException && cause.getCause() != null)
      cause = cause.getCause();
    if (cause instanceof ServeError.ContentModified) {
      scheduleRetry(request.input(), RELOADING, 150);
    } else if (cause instanceof ServeError.JobRunning) {
      scheduleRetry(request.input(), AFTER_JOB, 500);
    } else {
      publish(new Failed(request.input(), failureNotice(cause)), false);
    }
  }

  private boolean isCurrent(Request request) {
    if (closed || discovery != request) return false;
    var binding = binding();
    if (binding.refusal() == null && request.input().equals(binding.input())) return true;
    refresh(binding);
    return false;
  }

  private void scheduleRetry(Input input, String reason, int milliseconds) {
    var timer = new Timer(milliseconds, event -> retryDue((Timer) event.getSource()));
    timer.setRepeats(false);
    timer.start();
    publish(new Retry(input, timer, reason), false);
  }

  private void retryDue(Timer timer) {
    if (closed || !(discovery instanceof Retry retry) || retry.timer() != timer) return;
    discovery = new Waiting(retry.input(), retry.reason());
    refresh();
  }

  private static ToolSession.Notice failureNotice(Throwable cause) {
    String details =
        cause instanceof ServeError error
            ? Json.encode(
                Map.of("code", error.code(), "message", error.getMessage(), "data", error.data()))
            : cause.toString();
    return new ToolSession.Notice(
        "Studio couldn’t load the drawing tools.", details, "tools.retry-list");
  }

  boolean loading() {
    var binding = binding();
    return applies(binding) && (discovery instanceof Request || discovery instanceof Retry);
  }

  ToolSession.@Nullable Notice problem() {
    return discovery instanceof Failed failed && applies(binding()) ? failed.notice() : null;
  }

  void retry() {
    if (discovery instanceof Failed failed && problem() != null) {
      publish(new Request(failed.input()), false);
    }
  }

  private Connection connection() {
    return new Connection(language.connectionGeneration(), channel.generation());
  }

  private Binding binding() {
    var input =
        new Input(
            connection(),
            language.designCheckRevision(),
            language.fileVersions(),
            language.elementsSnapshot());
    var engine = EngineReadiness.refusal(language.state());
    if (engine.isPresent()) return new Binding(input, engine.get(), false);
    if (language.checkingDesign()) return new Binding(input, WAIT_FOR_CHECK, true);
    // A settled check with findings can still bind these versions. A failed source check can
    // retain the previous binding even when the open document versions have not changed.
    if (language.completedDesignCheck().filter(check -> !check.bound()).isPresent())
      return new Binding(input, CHECK_FINDINGS, false);
    if (language.elementVersions().entrySet().containsAll(input.versions().entrySet()))
      return new Binding(input, null, false);
    // A stopped check publishes nothing more for this text, so there is nothing left to wait for.
    var stop = language.checkStop();
    if (stop.isPresent()) return new Binding(input, stop.get().sentence(), false);
    // A kit's finding leaves the design waiting for its check as none does.
    return language.diagnostics().stream().allMatch(SolveStanding::inKit)
        ? new Binding(input, WAIT_FOR_CHECK, true)
        : new Binding(input, CHECK_FINDINGS, false);
  }

  private boolean applies(Binding binding) {
    return !closed
        && binding.refusal() == null
        && discovery != null
        && discovery.input().equals(binding.input());
  }

  List<ToolInfo> lastKnown() {
    return previous != null && previous.input().connection().equals(connection())
        ? previous.tools()
        : List.of();
  }

  @Nullable Result current() {
    return discovery instanceof Result result && applies(binding()) ? result : null;
  }

  @Nullable String unavailableReason() {
    return unavailableReason(binding());
  }

  private @Nullable String unavailableReason(Binding binding) {
    if (closed) return "This site is closed.";
    if (binding.refusal() != null) return binding.refusal();
    var found = discovery;
    if (found == null || !applies(binding)) return LOADING;
    return switch (found) {
      case Result result -> result.tools().isEmpty() ? "This site has no drawing tools." : null;
      case Retry retry -> retry.reason();
      case Failed failed -> failed.notice().text();
      case Waiting ignored -> LOADING;
      case Request ignored -> LOADING;
    };
  }

  /// Opening a file can start a new check. A pending choice can use its result only if the same
  /// connection still offers the exact tool the builder chose.
  @Nullable String refusal(Choice choice) {
    var binding = binding();
    if (!choice.connection().equals(binding.input().connection())) return CHOOSE_AGAIN;
    if (discovery instanceof Result result && applies(binding))
      return result.tools().contains(choice.tool()) ? null : CHOOSE_AGAIN;
    return unavailableReason(binding);
  }

  /// Whether this catalog has no answer for `choice` yet. A held [Waiting] counts after the reason
  /// for it has passed, because the change that ended it has not been looked at here.
  boolean waitingFor(Choice choice) {
    if (closed) return false;
    var binding = binding();
    if (!choice.connection().equals(binding.input().connection())) return false;
    if (binding.waitingForCheck()) return true;
    if (binding.refusal() != null) return false;
    return !applies(binding) || !(discovery instanceof Result || discovery instanceof Failed);
  }

  @Override
  public void close() {
    closed = true;
    unsubscribe.run();
    if (discovery instanceof Retry retry) retry.timer().stop();
    discovery = null;
    previous = null;
  }
}
