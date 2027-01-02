package org.assemblyengine.studio.agent;

import static org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import static org.assemblyengine.studio.agent.AgentProtocol.ConfigUpdate;
import static org.assemblyengine.studio.agent.AgentProtocol.Initialized;
import static org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import static org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import static org.assemblyengine.studio.agent.AgentProtocol.PromptResult;
import static org.assemblyengine.studio.agent.AgentProtocol.Refusal;
import static org.assemblyengine.studio.agent.AgentProtocol.Session;
import static org.assemblyengine.studio.agent.AgentProtocol.Update;
import static org.assemblyengine.studio.agent.AgentProtocol.VERSION;
import static org.assemblyengine.studio.agent.AgentProtocol.object;
import static org.assemblyengine.studio.agent.AgentProtocol.string;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// One ACP process and connection. Closing supersedes all its requests; a new session supersedes
/// the earlier session. Pipe I/O runs on background threads, and the protocol reader accepts
/// lifecycle changes before dispatching updates or completing requests elsewhere. There is no
/// automatic restart: a crash must not silently repeat a turn or permission decision.
public final class AgentClient implements AutoCloseable {
  // An option's id, its values and the reason for a refusal are all the agent's own text, which can
  // name a person or a server or hold a key, and no test of its shape can tell. The log takes them
  // only when they are on these lists.
  private static final Set<String> LOGGED_OPTIONS = Set.of("mode", "model", "effort", "thinking");
  private static final Set<String> LOGGED_VALUES =
      Set.of(
          "default",
          "acceptEdits",
          "plan",
          "auto",
          "dontAsk",
          "bypassPermissions",
          "off",
          "low",
          "medium",
          "high",
          "xhigh",
          "max",
          "true",
          "false");
  // How the Claude adapter refuses a mode, with the mode left out.
  private static final List<String> LOGGED_REASONS =
      List.of(
          "Cannot set permission mode to %s: auto mode disabled by settings",
          "Invalid params: Mode %s is not available in this session");
  private static final String NOT_LOGGED = "[not logged]";
  private static final Logger LOG = LoggerFactory.getLogger(AgentClient.class);
  private static final int MAX_LINE = 8 * 1024 * 1024;
  private static final int QUEUE_LIMIT = 1024;

  /// How long an exited agent's output may still be read before its session closes.
  private static final Duration READER_DRAIN = Duration.ofSeconds(2);

  @FunctionalInterface
  public interface PermissionHandler {
    CompletionStage<PermissionDecision> request(PermissionRequest request);
  }

  /// How an agent process ended.
  ///
  /// @param stderr the last lines it wrote to its error stream, each cut at
  ///   [AgentLimits#STDERR_LINE] characters and together no more than [AgentLimits#STDERR]
  public record Exit(int code, List<String> stderr) {
    public Exit {
      stderr = List.copyOf(stderr);
    }

    /// The lines as one text. It is within [AgentLimits#STDERR] characters and their line breaks,
    /// so joining it costs the caller nothing to speak of.
    public String said() {
      return String.join("\n", stderr);
    }
  }

  private record Pending<T>(
      CompletableFuture<T> result,
      Function<@Nullable Object, @Nullable T> parse,
      long sessionGeneration) {}

  private final Process process;
  private final AgentPolicy policy;
  private final ChildProcesses children;
  private final PermissionHandler permissions;
  private final ExecutorService writer = serial("agent-writer");
  private final ExecutorService events = serial("agent-events");
  private final ExecutorService completions = Executors.newVirtualThreadPerTaskExecutor();
  private final Map<Long, Pending<?>> pending = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<Consumer<Update>> listeners = new CopyOnWriteArrayList<>();
  private final ArrayDeque<String> stderr = new ArrayDeque<>();
  private long stderrCharacters;
  private final CompletableFuture<Exit> exit = new CompletableFuture<>();
  private final CompletableFuture<Void> termination;
  private long ids;
  private long generation;
  private @Nullable Session session;
  // The name the agent reported for itself. Written and read on the reader thread.
  private String adapter = "";
  private boolean initialized;
  private boolean closed;

  /// Starts an agent process with only the environment Studio gives it.
  @FunctionalInterface
  public interface Launcher {
    Process start(List<String> command, Path cwd, Map<String, String> environment)
        throws IOException;
  }

  /// Starts the process with `environment` in place of Studio's own.
  public static final Launcher SYSTEM =
      (command, cwd, environment) -> {
        var builder = new ProcessBuilder(command).directory(cwd.toFile());
        builder.environment().clear();
        builder.environment().putAll(environment);
        return builder.start();
      };

  /// Starts off-thread in the site's directory. Discovery alone never calls this.
  public static CompletableFuture<AgentClient> start(
      AgentDiscovery.Found agent, AgentPolicy policy, PermissionHandler permissions) {
    return start(agent.command(), policy, SYSTEM, ChildProcesses.shared(), permissions);
  }

  public static CompletableFuture<AgentClient> start(
      List<String> command,
      AgentPolicy policy,
      Launcher launcher,
      ChildProcesses children,
      PermissionHandler permissions) {
    var result = new CompletableFuture<AgentClient>();
    var argv = List.copyOf(command);
    Thread.ofVirtual()
        .name("agent-start")
        .start(() -> {
          try {
            var client =
                new AgentClient(
                    launcher.start(argv, policy.site(), policy.environment()),
                    policy,
                    children,
                    permissions);
            if (!result.complete(client)) client.close();
          } catch (IOException | RuntimeException failure) {
            result.completeExceptionally(failure);
          }
        });
    return result;
  }

  private AgentClient(
      Process process, AgentPolicy policy, ChildProcesses children, PermissionHandler permissions) {
    this.process = process;
    this.policy = policy;
    this.children = children;
    this.permissions = Objects.requireNonNull(permissions);
    children.register(
        "ACP agent",
        process,
        ignored -> {
          invalidate(new IOException("Agent is stopping"));
          process.getOutputStream().close();
        });
    termination = children.ended(process);
    var reader = Thread.ofVirtual().name("agent-reader").start(this::read);
    var logs = Thread.ofVirtual().name("agent-stderr").start(this::readStderr);
    Thread.ofVirtual()
        .name("agent-exit")
        .start(() -> {
          try {
            int code = process.waitFor();
            logs.join();
            // The agent can write its last reply and exit before the reader has taken it from
            // the pipe. A child that kept the pipe open must not hold the session open for long.
            reader.join(READER_DRAIN);
            invalidate(new IOException("Agent exited with status " + code));
            synchronized (stderr) {
              exit.complete(new Exit(code, new ArrayList<>(stderr)));
            }
            completions.shutdown();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            exit.completeExceptionally(interrupted);
          }
        });
  }

  public synchronized CompletableFuture<Initialized> initialize() {
    if (initialized)
      return CompletableFuture.failedFuture(
          new IllegalStateException("Agent is already initialized"));
    return request(
        "initialize",
        Map.of(
            "protocolVersion",
            VERSION,
            "clientCapabilities",
            Map.of("fs", Map.of("readTextFile", false, "writeTextFile", false), "terminal", false),
            "clientInfo",
            Map.of("name", "assembly-studio", "title", "Assembly Studio", "version", "1")),
        0,
        value -> {
          var result = AgentProtocol.initialized(value);
          adapter = result.agent().map(info -> info.name().raw()).orElse("");
          initialized = true;
          return result;
        });
  }

  public synchronized CompletableFuture<Session> newSession() {
    requireReady();
    long epoch = ++generation;
    session = null;
    rejectSessions(new IOException("Agent session superseded"));
    return request(
        "session/new",
        Map.of("cwd", policy.site().toString(), "mcpServers", List.of(), "_meta", policy.meta()),
        epoch,
        value -> {
          var result = object(value);
          var options = offered(configOptions(result));
          var created = new Session(string(result, "sessionId"), epoch, options);
          session = created;
          return created;
        });
  }

  /// Chooses a value for one of the session's options and returns all the options as the agent now
  /// has them. An option that is on or off is sent as a boolean, with its type, as the protocol
  /// asks. The agent may refuse, and a session that was replaced meanwhile fails the request.
  ///
  /// @param value the choice's value, or `true` or `false` for an option that is on or off
  public synchronized CompletableFuture<List<ConfigOption>> setConfigOption(
      Session target, String configId, String value) {
    requireSession(target);
    var params = new LinkedHashMap<String, Object>();
    params.put("sessionId", target.id());
    params.put("configId", configId);
    boolean toggle =
        target.options().stream()
            .anyMatch(option -> option.id().equals(configId) && option.isBoolean());
    if (toggle) params.put("type", ConfigOption.BOOLEAN);
    params.put("value", toggle ? (Object) Boolean.valueOf(value) : value);
    CompletableFuture<List<ConfigOption>> reply =
        request(
            "session/set_config_option",
            params,
            target.generation(),
            result -> {
              var all = object(result).get("configOptions");
              if (!(all instanceof List<?>))
                throw new IllegalArgumentException("The agent did not say which options it has");
              return offered(AgentProtocol.configOptions(all));
            });
    reply.whenComplete((all, failure) -> {
      if (failure instanceof Refusal refusal) logRefusal(configId, value, refusal);
    });
    return reply;
  }

  private static void logRefusal(String option, String value, Refusal refusal) {
    var reason = refusal.reason().map(said -> logged(said.raw(), value)).orElse("none given");
    LOG.warn(
        "The agent refused to set {} to {} (code {}), reason: {}",
        LOGGED_OPTIONS.contains(option) ? option : NOT_LOGGED,
        LOGGED_VALUES.contains(value) ? value : NOT_LOGGED,
        refusal.code(),
        reason);
  }

  /// The reason as the log takes it: one of the known texts about the mode that was asked for.
  private static String logged(String reason, String mode) {
    boolean known =
        LOGGED_VALUES.contains(mode)
            && LOGGED_REASONS.stream().anyMatch(text -> text.formatted(mode).equals(reason));
    return known ? reason : NOT_LOGGED;
  }

  private List<ConfigOption> offered(List<ConfigOption> options) {
    return AgentPolicy.offered(adapter, options);
  }

  private Update offered(Update update) {
    return update instanceof ConfigUpdate config
        ? new ConfigUpdate(config.sessionId(), offered(config.options()))
        : update;
  }

  private static List<ConfigOption> configOptions(Map<String, @Nullable Object> result) {
    return AgentProtocol.configOptions(result.get("configOptions"));
  }

  /// Call with "default" after session/new to request the adapter's manual permission mode.
  public synchronized CompletableFuture<Void> setMode(Session target, String mode) {
    requireSession(target);
    return request(
        "session/set_mode",
        Map.of("sessionId", target.id(), "modeId", mode),
        target.generation(),
        value -> {
          object(value);
          return null;
        });
  }

  public synchronized CompletableFuture<PromptResult> prompt(Session target, String text) {
    return prompt(target, List.of(text));
  }

  /// Each text block is sent separately, keeping Studio context distinct from the user's message.
  public synchronized CompletableFuture<PromptResult> prompt(Session target, List<String> blocks) {
    requireSession(target);
    var content = blocks.stream().map(text -> Map.of("type", "text", "text", text)).toList();
    return request(
        "session/prompt",
        Map.of("sessionId", target.id(), "prompt", content),
        target.generation(),
        value -> new PromptResult(string(object(value), "stopReason")));
  }

  /// Cancellation is a notification; the prompt's eventual result reports whether it cancelled.
  public synchronized void cancel(Session target) {
    requireSession(target);
    send(
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/cancel",
            "params",
            Map.of("sessionId", target.id())));
  }

  public Runnable subscribe(Consumer<Update> listener) {
    synchronized (this) {
      requireOpen();
      listeners.add(listener);
    }
    return () -> listeners.remove(listener);
  }

  /// Whether the connection still accepts requests and permission decisions. The process may
  /// outlive its connection.
  public synchronized boolean isOpen() {
    return !closed;
  }

  /// A process report can arrive before a descendant that writes site files has exited.
  public CompletableFuture<Void> termination() {
    return termination.copy();
  }

  /// Confirms process exit independently of request completion or connection loss.
  public CompletableFuture<Exit> exit() {
    return exit.copy();
  }

  private synchronized <T> CompletableFuture<T> request(
      String method,
      Map<String, Object> params,
      long epoch,
      Function<@Nullable Object, @Nullable T> parse) {
    if (closed)
      return CompletableFuture.failedFuture(new IOException("Agent connection is closed"));
    long id = ++ids;
    var result = new CompletableFuture<T>();
    pending.put(id, new Pending<>(result, parse, epoch));
    send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
    return result;
  }

  private void send(Map<String, Object> message) {
    try {
      writer.execute(() -> {
        synchronized (this) {
          if (closed) return;
        }
        try {
          byte[] bytes = Json.encode(message).getBytes(StandardCharsets.UTF_8);
          if (bytes.length > MAX_LINE) throw new IOException("ACP message exceeds the 8 MiB limit");
          var out = process.getOutputStream();
          out.write(bytes);
          out.write('\n');
          out.flush();
        } catch (IOException | RuntimeException failure) {
          fail(failure);
        }
      });
    } catch (RejectedExecutionException full) {
      fail(full);
    }
  }

  private void read() {
    try (var input = reader(process.getInputStream())) {
      String line;
      while ((line = line(input)) != null) {
        if (line.isBlank()) continue;
        route(object(Json.parse(line)));
      }
      settleEvents();
      invalidate(new EOFException("Agent closed standard output"));
    } catch (IOException | RuntimeException failure) {
      fail(failure);
    }
  }

  /// Updates already read are the agent's last words. They reach listeners before the session
  /// closes, unless a listener holds the queue for longer than an exited agent is waited for.
  private void settleEvents() {
    try {
      events.submit(() -> {}).get(READER_DRAIN.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | RejectedExecutionException | TimeoutException gone) {
      // The queue was closed or is held; the session closes without the rest.
    }
  }

  private void route(Map<String, @Nullable Object> message) {
    if (!"2.0".equals(message.get("jsonrpc")))
      throw new IllegalArgumentException("Invalid ACP JSON-RPC version");
    if (message.get("method") == null) {
      receiveResponse(message);
    } else {
      var name = string(message, "method");
      var params = message.get("params");
      if (message.containsKey("id")) inbound(message.get("id"), name, params);
      else if (name.equals("session/update")) {
        var update = offered(AgentProtocol.update(params));
        dispatch(() -> publish(update));
      }
    }
  }

  private void publish(Update update) {
    synchronized (this) {
      if (!current(update.sessionId())) return;
    }
    for (var listener : listeners) {
      try {
        listener.accept(update);
      } catch (RuntimeException failed) {
        // One disposed view must not stop other listeners. The message can quote what the agent
        // said, so the message is left out.
        LOG.warn("An agent update listener failed", TraceOnly.of(failed));
      }
    }
  }

  private void receiveResponse(Map<String, @Nullable Object> message) {
    if (!(message.get("id") instanceof Long id))
      throw new IllegalArgumentException("Invalid ACP response id");
    if (message.containsKey("result") == message.containsKey("error"))
      throw new IllegalArgumentException("ACP response must have one result or error");
    // Validate the response envelope even for a request that is no longer pending.
    var failure = message.containsKey("error") ? refusal(message.get("error")) : null;
    synchronized (this) {
      var call = pending.get(id);
      if (call == null || superseded(call)) return;
      deliver(id, call, message.get("result"), failure);
    }
  }

  private static Refusal refusal(@Nullable Object raw) {
    var error = object(raw);
    if (!(error.get("code") instanceof Long code))
      throw new IllegalArgumentException("Invalid ACP error code");
    return new Refusal(code, string(error, "message"), error.get("data"));
  }

  // Called under the connection lock on the reader.
  private boolean superseded(Pending<?> call) {
    return closed || call.sessionGeneration() != 0 && call.sessionGeneration() != generation;
  }

  /// Decode and accept lifecycle transitions before reading the next notification. Completion
  /// callbacks still run elsewhere, so a listener may wait for another request without blocking
  /// I/O.
  private <T> void deliver(
      long id, Pending<T> call, @Nullable Object raw, @Nullable Throwable failure) {
    T value = null;
    if (failure == null) {
      try {
        value = call.parse().apply(raw);
      } catch (RuntimeException invalid) {
        failure = invalid;
      }
    }
    final T result = value;
    final Throwable refusal = failure;
    // Answered now, so a connection that closes before the completion runs cannot fail it. A new
    // session started meanwhile still supersedes it.
    pending.remove(id);
    completions.execute(() -> {
      boolean stale;
      synchronized (this) {
        stale = call.sessionGeneration() != 0 && call.sessionGeneration() != generation;
      }
      if (stale) call.result().completeExceptionally(new IOException("Agent request superseded"));
      else if (refusal != null) call.result().completeExceptionally(refusal);
      else call.result().complete(result);
    });
  }

  private void inbound(@Nullable Object id, String method, @Nullable Object params) {
    if (!(id instanceof Long || id instanceof String))
      throw new IllegalArgumentException("Invalid ACP request id");
    if (!method.equals("session/request_permission")) {
      send(
          Map.of(
              "jsonrpc",
              "2.0",
              "id",
              id,
              "error",
              Map.of("code", -32601, "message", "Method not found")));
      return;
    }
    final PermissionRequest permission;
    try {
      permission = AgentProtocol.permission(params);
    } catch (IllegalArgumentException invalid) {
      send(
          Map.of(
              "jsonrpc",
              "2.0",
              "id",
              id,
              "error",
              Map.of("code", -32602, "message", invalid.getMessage())));
      return;
    }
    final long epoch;
    synchronized (this) {
      epoch = generation;
    }
    dispatch(() -> {
      synchronized (this) {
        if (!current(permission.sessionId()) || generation != epoch) return;
      }
      try {
        permissions
            .request(permission)
            .whenComplete((decision, failure) -> {
              synchronized (this) {
                if (!current(permission.sessionId()) || generation != epoch) return;
                var offered =
                    failure == null && decision != null
                        ? decision.optionId()
                        : java.util.Optional.<String>empty();
                var selection =
                    offered.filter(selected ->
                        permission.options().stream()
                            .anyMatch(option -> option.id().equals(selected)));
                var outcome =
                    selection
                        .<Map<String, Object>>map(
                            option -> Map.of("outcome", "selected", "optionId", option))
                        .orElseGet(() -> Map.of("outcome", "cancelled"));
                send(Map.of("jsonrpc", "2.0", "id", id, "result", Map.of("outcome", outcome)));
              }
            });
      } catch (RuntimeException failure) {
        synchronized (this) {
          if (current(permission.sessionId()) && generation == epoch)
            send(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    id,
                    "result",
                    Map.of("outcome", Map.of("outcome", "cancelled"))));
        }
      }
    });
  }

  private void dispatch(Runnable work) {
    try {
      events.execute(work);
    } catch (RejectedExecutionException full) {
      fail(full);
    }
  }

  private void readStderr() {
    try (var input = reader(process.getErrorStream())) {
      String text;
      while ((text = stderrLine(input)) != null)
        synchronized (stderr) {
          stderr.addLast(text);
          stderrCharacters += text.length();
          // The oldest lines go first: the last ones say why the process ended.
          while (stderr.size() > 100
              || (stderrCharacters > AgentLimits.STDERR && stderr.size() > 1))
            stderrCharacters -= stderr.removeFirst().length();
        }
    } catch (IOException ignored) {
      /* Exit and protocol state are reported separately from logs. */
    }
  }

  private static BufferedReader reader(java.io.InputStream input) {
    return new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
  }

  /// A line of the error stream, cut at [AgentLimits#STDERR_LINE] characters with a note of how
  /// many more it had. The rest of a long line is read and dropped, never held.
  static @Nullable String stderrLine(java.io.Reader input) throws IOException {
    var text = new StringBuilder();
    long more = 0;
    int c;
    while ((c = input.read()) != -1 && c != '\n') {
      if (text.length() < AgentLimits.STDERR_LINE) text.append((char) c);
      else more++;
    }
    if (c == -1 && text.isEmpty()) return null;
    if (more > 0) {
      // Not in the middle of a character that takes two.
      if (Character.isHighSurrogate(text.charAt(text.length() - 1)))
        text.setLength(text.length() - 1);
      text.append(String.format(" … %,d more characters not kept", more));
    }
    return text.toString();
  }

  private static @Nullable String line(BufferedReader input) throws IOException {
    var text = new StringBuilder();
    int c;
    while ((c = input.read()) != -1 && c != '\n') {
      if (text.length() == MAX_LINE) throw new IOException("ACP line exceeds the 8 MiB limit");
      text.append((char) c);
    }
    return c == -1 && text.isEmpty() ? null : text.toString();
  }

  private boolean current(String id) {
    return !closed && session != null && session.id().equals(id);
  }

  private void requireOpen() {
    if (closed) throw new IllegalStateException("Agent connection is closed");
  }

  private void requireReady() {
    requireOpen();
    if (!initialized) throw new IllegalStateException("Initialize the agent first");
  }

  private void requireSession(Session target) {
    requireReady();
    if (!target.equals(session)) throw new IllegalStateException("Agent session superseded");
  }

  private void rejectSessions(Throwable failure) {
    var old =
        pending.entrySet().stream()
            .filter(entry -> entry.getValue().sessionGeneration() != 0)
            .toList();
    for (var entry : old) {
      pending.remove(entry.getKey());
      completeFailure(entry.getValue(), failure);
    }
  }

  private void completeFailure(Pending<?> call, Throwable failure) {
    completions.execute(() -> call.result().completeExceptionally(failure));
  }

  private synchronized void invalidate(Throwable failure) {
    if (closed) return;
    closed = true;
    session = null;
    pending.values().forEach(call -> completeFailure(call, failure));
    pending.clear();
    listeners.clear();
    writer.shutdownNow();
    events.shutdownNow();
  }

  private void fail(Throwable failure) {
    invalidate(failure);
    Thread.ofVirtual().start(() -> children.stop(process));
  }

  @Override
  public void close() {
    invalidate(new IOException("Agent connection is closed"));
    Thread.ofVirtual().start(() -> children.stop(process));
  }

  private static ExecutorService serial(String name) {
    return new ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(QUEUE_LIMIT),
        Thread.ofVirtual().name(name).factory(),
        new ThreadPoolExecutor.AbortPolicy());
  }
}
