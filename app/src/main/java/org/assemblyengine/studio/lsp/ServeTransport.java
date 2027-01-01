package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lsp.LanguageServerSession.Inspection;
import org.assemblyengine.studio.lsp.LiveLanguageServer.RequestFailure;
import org.assemblyengine.studio.lsp.LiveLanguageServer.RequestTimeout;
import org.jspecify.annotations.Nullable;

/// One connection to an `ae serve` process: its framing, its writer thread, the requests it has
/// sent and not seen answered, and the order in which it ends.
///
/// Nothing here takes the server's lock. The server calls in while it holds its lock, and the timer
/// that ends an unanswered shutdown calls [#finish] without it, so every method only touches this
/// connection's memory, its [Outbox] and its [PendingRequests], and hands writes to the writer
/// thread. What needs the server goes through [Owner], whose methods start their work on another
/// thread, but for [Owner#writeFailed], which the writer thread calls while it holds no lock.
///
/// Replies are completed on the reader thread, in the order they are read, by [#answer]. A
/// continuation of one reply therefore runs before the next reply is read.
final class ServeTransport implements SiteSuccession.Member {
  /// What a connection needs from the server that owns it.
  interface Owner {
    /// The connection can no longer be written to. The server checks, under its lock and on another
    /// thread, whether `transport` is still its connection, and ends the process.
    void broken(ServeTransport transport, String message);

    /// An `Error` is ending the writer thread's work. Only that thread calls this, holding no lock,
    /// so the server may take its own and act before the thread dies.
    void writeFailed(ServeTransport transport, Error error);

    /// The connection ended with `ending` while `left` still waited. The server fails them once the
    /// state that ended the connection is in place, so a caller that hears of it never sees the old
    /// connection as ready.
    void ended(List<CompletableFuture<Object>> left, ConnectionEnding ending);
  }

  private static final int OUTBOX_LIMIT = 1024;

  /// A request that needs a compile may wait for one, so it outlives the compile limit Studio asks
  /// for in the handshake.
  private static final int COMPILE_REQUEST_TIMEOUT_SECONDS =
      ServeHandshake.COMPILE_LIMIT_SECONDS + 30;

  // The id of a connection's one `shutdown`. Request ids count up from 1.
  private static final long SHUTDOWN_ID = 0;
  // The requests a connection holds unanswered. Past them, a request is refused as busy.
  static final int MAX_PENDING = 256;
  // The most of them background streams hold. The tiles and cells of a far view once took every
  // place, and the cells read of an agent's checkpoint was refused.
  static final int MAX_BACKGROUND = 32;
  // The places background streams never take, kept for requests someone waits on.
  static final int RESERVED = 16;

  /// One message for the writer thread.
  ///
  /// @param shutdown whether the message is allowed on a retiring transport
  /// @param body the encoded frame body, or null when the message must not be sent after all
  /// @param live whether the message still matters when its turn comes
  /// @param dropped what to do when a newer message replaces it unsent
  private record Out(
      boolean shutdown,
      Supplier<byte[]> body,
      BooleanSupplier live,
      Runnable dropped,
      @Nullable CompletableFuture<Void> written) {
    Out(boolean shutdown, Supplier<byte[]> body, BooleanSupplier live, Runnable dropped) {
      this(shutdown, body, live, dropped, null);
    }
  }

  private final long epoch;
  private final AtomicLong ids;
  private final EngineTimer timer;
  private final Owner owner;
  private final StudioDiagnostics.Activity startup = StudioDiagnostics.activity("engine startup");
  private final ExecutorService writer =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("ae-lsp-writer").factory());
  private final Outbox<Out> outbox = new Outbox<>(OUTBOX_LIMIT);
  private final PendingRequests requests =
      new PendingRequests(MAX_PENDING, MAX_BACKGROUND, RESERVED);
  // Answered by the reply to `shutdown`, which no caller waits for and the end of the
  // connection does not fail: a process that exits instead is simply never sent `exit`.
  private final CompletableFuture<Void> shutdownAnswered = new CompletableFuture<>();
  private final CompletableFuture<Void> exitWritten = new CompletableFuture<>();
  private final CompletableFuture<Void> watchesRegistered = new CompletableFuture<>();
  // Completes once the process and its descendants have ended, or at once if none started.
  private final CompletableFuture<Void> ended = new CompletableFuture<>();
  private volatile @Nullable Process process;
  private volatile @Nullable Inspection inspection;
  private volatile boolean retiring;
  // Only the log reads this, for the level of the exit line. [#retiring] also stops sends and
  // restarts.
  private final AtomicBoolean stopLogged = new AtomicBoolean();
  private volatile boolean terminal;
  private volatile boolean launchReturned;
  private volatile boolean startupExpired;
  private volatile Runnable cancelDeadline = () -> {};

  /// @param ids the request ids of the owning server, shared by its connections so a reply to an
  ///   earlier connection never answers a request of this one
  ServeTransport(long epoch, AtomicLong ids, EngineTimer timer, Owner owner) {
    this.epoch = epoch;
    this.ids = ids;
    this.timer = timer;
    this.owner = owner;
  }

  long epoch() {
    return epoch;
  }

  @Override
  public @Nullable Process process() {
    return process;
  }

  /// The launched process, from now on the one this connection writes to.
  void attach(Process p) {
    process = p;
  }

  @Override
  public CompletableFuture<Void> ended() {
    return ended;
  }

  @Override
  public boolean closing() {
    return retiring || terminal;
  }

  /// Logs why Studio is about to end the process, unless the log already says why it ends.
  ///
  /// @param failure one whose message holds no more than a path and the system's reason, or a trace
  void logStop(String cause, @Nullable Throwable failure) {
    if (retiring || !stopLogged.compareAndSet(false, true)) return;
    var p = process;
    var words =
        "ending engine after "
            + cause
            + " generation="
            + epoch
            + " pid="
            + (p == null ? "not started" : p.pid());
    if (failure == null) StudioDiagnostics.warn(words);
    else StudioDiagnostics.warn(words, failure);
  }

  /// Notes that another line says why Studio ends the process.
  void stopLogged() {
    stopLogged.set(true);
  }

  /// Whether the end of the process is Studio's doing and the log says why.
  boolean endedByStudio() {
    return retiring || stopLogged.get();
  }

  /// Whether the connection was closed, replaced or broken, and takes only its shutdown now.
  boolean retiring() {
    return retiring;
  }

  /// Whether the connection has ended and takes nothing.
  boolean terminal() {
    return terminal;
  }

  void inspecting(@Nullable Inspection command) {
    inspection = command;
  }

  CompletableFuture<Void> exitWritten() {
    return exitWritten;
  }

  CompletableFuture<Void> watchesRegistered() {
    return watchesRegistered;
  }

  /// The launch deadline's cancel, run when the handshake finishes or the connection ends.
  void deadline(Runnable cancel) {
    cancelDeadline = cancel;
  }

  /// The handshake finished: the launch deadline and the startup activity are over.
  void started() {
    cancelDeadline.run();
    startup.close();
  }

  boolean launchReturned() {
    return launchReturned;
  }

  void markLaunchReturned() {
    launchReturned = true;
  }

  boolean startupExpired() {
    return startupExpired;
  }

  void expireStartup() {
    startupExpired = true;
  }

  /// Stops taking messages after a write broke. The server ends the process, and its exit ends the
  /// connection.
  void abandon() {
    retiring = true;
  }

  /// The number of messages waiting for the writer thread.
  int unsent() {
    return outbox.size();
  }

  /// Ends a connection that is closed or replaced. In order: the connection stops accepting
  /// messages and drops the ones not yet written, every request waiting on it settles as `ending`,
  /// `shutdown` is sent, `exit` follows its reply, and a process still running two seconds later is
  /// killed. An impolite end, before the handshake finished, kills the process at once.
  void retire(boolean polite, ConnectionEnding ending) {
    if (terminal || retiring) return;
    cancelDeadline.run();
    retiring = true;
    var p = process;
    StudioDiagnostics.record(
        "engine detach generation="
            + epoch
            + " pid="
            + (p == null ? "not started" : p.pid())
            + " deadlineMs=2000");
    if (p == null || !polite) {
      finish(ending);
      if (p != null) kill(p);
      return;
    }
    outbox.removeIf(out -> true);
    endRequests(ending);
    send(request(SHUTDOWN_ID, "shutdown", null), null, () -> true, () -> {});
    shutdownAnswered.thenRun(() -> {
      // Seen while ae serve is still their parent, so a process it leaves behind on exit,
      // such as one still writing scene tiles, is killed when it exits.
      ChildProcesses.shared().remember(p);
      byte[] exit = encode(notification("exit", null));
      enqueue(null, false, new Out(true, () -> exit, () -> true, () -> {}, exitWritten));
    });
    timer.schedule(
        () ->
            Thread.ofVirtual()
                .start(() -> {
                  if (!terminal) {
                    if (!exitWritten.isDone() || !ChildProcesses.shared().exiting()) kill(p);
                    finish(ending);
                  }
                }),
        Duration.ofSeconds(2));
  }

  /// Ends the connection now: nothing more is written and every request still waiting settles as
  /// `ending`.
  void finish(ConnectionEnding ending) {
    terminal = true;
    var command = inspection;
    if (command != null) Thread.ofVirtual().start(command::cancel);
    cancelDeadline.run();
    startup.close();
    outbox.removeIf(out -> true);
    writer.shutdown();
    endRequests(ending);
  }

  /// Ends the request table and hands what still waited to the owner, which settles it.
  private void endRequests(ConnectionEnding ending) {
    var left = requests.end(ending);
    if (!left.isEmpty()) owner.ended(left, ending);
  }

  /// Completes the request a reply answers, synchronously on the reader thread. Returns false when
  /// `message` is not a reply.
  boolean answer(Map<String, @Nullable Object> message) {
    if (!(message.get("id") instanceof Number n) || message.containsKey("method")) return false;
    if (n.longValue() == SHUTDOWN_ID) {
      if (retiring) shutdownAnswered.complete(null);
      return true;
    }
    var f = requests.answer(n.longValue());
    if (f != null) {
      if (message.containsKey("error"))
        f.completeExceptionally(ServeRefusal.of(message.get("error")));
      else f.complete(message.get("result"));
    }
    return true;
  }

  /// Sends a request. With a `key`, an unsent request of the same key is replaced and fails.
  CompletableFuture<Object> request(
      String method, @Nullable Object params, @Nullable Object key, boolean background) {
    long id = ids.incrementAndGet();
    CompletableFuture<Object> f;
    switch (requests.admit(id, background)) {
      case PendingRequests.Admission.Admitted(var reply) -> f = reply;
      case PendingRequests.Admission.Refused(var failure) -> {
        return CompletableFuture.failedFuture(failure);
      }
    }
    var activity =
        StudioDiagnostics.activity(
            method.matches("[a-zA-Z0-9_/$-]{1,80}") ? "rpc " + method : "rpc");
    f.whenComplete((value, failure) -> activity.close());
    try {
      if (!send(
          request(id, method, params),
          key,
          () -> requests.waiting(id, f),
          () -> {
            if (requests.withdraw(id, f))
              f.completeExceptionally(new IOException("Superseded by a newer request"));
          })) {
        if (requests.withdraw(id, f))
          f.completeExceptionally(
              new RequestFailure(
                  "Studio couldn’t reach the engine.", "Unable to send language server request"));
        return f;
      }
    } catch (RuntimeException e) {
      if (requests.withdraw(id, f)) f.completeExceptionally(e);
      return f;
    } catch (Error error) {
      // Left in the table it would hold a place until the connection ended.
      if (requests.withdraw(id, f)) f.completeExceptionally(error);
      throw error;
    }
    // Initialize waits for the live process or a user stop, either of which ends it.
    if (!method.equals("initialize")) armTimeout(method, id, f);
    return f;
  }

  private void armTimeout(String method, long id, CompletableFuture<Object> f) {
    final Runnable timeout;
    try {
      timeout =
          timer.schedule(
              () -> {
                if (requests.withdraw(id, f)) {
                  Thread.ofVirtual()
                      .start(() -> {
                        f.completeExceptionally(new RequestTimeout(method));
                        cancel(id);
                      });
                }
              },
              Duration.ofSeconds(COMPILE_REQUEST_TIMEOUT_SECONDS));
    } catch (RejectedExecutionException e) {
      if (requests.withdraw(id, f)) f.completeExceptionally(e);
      return;
    }
    f.whenComplete((v, e) -> {
      timeout.run();
      if (f.isCancelled() && requests.withdraw(id, f)) cancel(id);
    });
  }

  private void cancel(long id) {
    send(notification("$/cancelRequest", Map.of("id", id)), null, () -> true, () -> {});
  }

  /// Queues `message`. With a `key`, it replaces the unsent message of the same key.
  ///
  /// @param live whether the message still matters when its turn comes
  /// @param dropped what to do when a newer message replaces it unsent
  boolean send(
      Map<String, Object> message, @Nullable Object key, BooleanSupplier live, Runnable dropped) {
    if (process == null || terminal) return false;
    var method = message.get("method");
    boolean shutdown = "shutdown".equals(method) || "exit".equals(method);
    if (retiring && !shutdown) return false;
    byte[] body;
    try {
      body = encode(message);
    } catch (IllegalArgumentException failure) {
      logUnsent(failure);
      owner.broken(this, String.valueOf(failure.getMessage()));
      return false;
    }
    return enqueue(key, key != null, new Out(shutdown, () -> body, live, dropped));
  }

  /// Queues a document message whose body is encoded when its turn comes. With `replaceable`, it
  /// replaces the unsent message for the same document if that is the last one queued for it.
  boolean queue(Object document, boolean replaceable, Supplier<byte[]> body) {
    return enqueue(document, replaceable, new Out(false, body, () -> true, () -> {}));
  }

  static Map<String, Object> notification(String method, @Nullable Object params) {
    var m = new LinkedHashMap<String, Object>();
    m.put("jsonrpc", "2.0");
    m.put("method", method);
    if (params != null) m.put("params", params);
    return m;
  }

  /// The encoded body of a notification.
  ///
  /// @throws IllegalArgumentException when it exceeds the frame limit
  static byte[] notificationBody(String method, @Nullable Object params) {
    return encode(notification(method, params));
  }

  private static Map<String, Object> request(long id, String method, @Nullable Object params) {
    var m = new LinkedHashMap<String, Object>();
    m.put("jsonrpc", "2.0");
    m.put("id", id);
    m.put("method", method);
    if (params != null) m.put("params", params);
    return m;
  }

  private static byte[] encode(Map<String, Object> message) {
    byte[] body = Json.encode(message).getBytes(StandardCharsets.UTF_8);
    if (body.length > LspFrames.MAX_BODY)
      throw new IllegalArgumentException("Language server message exceeds the 64 MiB limit");
    return body;
  }

  private boolean enqueue(@Nullable Object key, boolean replaceable, Out out) {
    if (terminal || retiring && !out.shutdown()) return false;
    var offered = outbox.offer(key, replaceable, out);
    var displaced = offered.displaced();
    if (displaced != null) Thread.ofVirtual().start(displaced.dropped());
    if (!offered.accepted()) {
      StudioDiagnostics.warn("engine output queue is full generation=" + epoch);
      owner.broken(this, "Language server output queue is full");
      return false;
    }
    if (offered.wake()) {
      try {
        writer.execute(this::drain);
      } catch (RejectedExecutionException rejected) {
        StudioDiagnostics.warn("engine writer is no longer available generation=" + epoch);
        owner.broken(this, "The engine writer is no longer available");
        return false;
      }
    }
    return true;
  }

  /// The message of such a failure can quote what was being sent, so only its trace is logged.
  private void logUnsent(RuntimeException failure) {
    StudioDiagnostics.warn("engine message not sent generation=" + epoch, TraceOnly.of(failure));
  }

  private void drain() {
    try {
      while (!terminal) {
        var next = outbox.poll();
        if (next.isEmpty()) return;
        write(next.get());
      }
    } catch (RuntimeException e) {
      logUnsent(e);
      owner.broken(this, "Unable to write to the language server: " + e.getMessage());
    } catch (Error error) {
      // The outbox still counts this thread as draining, so nothing more would ever be sent.
      owner.writeFailed(this, error);
      throw error;
    }
  }

  private void write(Out out) {
    // Nothing is queued before a process is attached, and none is taken away again.
    Process p = Objects.requireNonNull(process);
    if (!p.isAlive() || retiring && !out.shutdown() || !out.live().getAsBoolean()) return;
    byte[] body = out.body().get();
    if (terminal || retiring && !out.shutdown()) return;
    try {
      var stream = p.getOutputStream();
      stream.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      stream.write(body);
      stream.flush();
      var written = out.written();
      if (written != null) written.complete(null);
    } catch (IOException e) {
      // A process that is gone broke the pipe itself, and its exit line says how it ended.
      if (stillRunning(p)) logStop("write failure", e);
      kill(p);
    }
  }

  private static final long EXIT_GRACE_MILLIS = 500;

  /// A process that crashes closes its pipes a moment before Java has its exit status. Waiting that
  /// long keeps such a crash from being logged as a stop of Studio's.
  static boolean stillRunning(Process p) {
    try {
      return !p.waitFor(EXIT_GRACE_MILLIS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return p.isAlive();
    }
  }

  private static void kill(Process p) {
    ChildProcesses.shared().killAsync(p);
  }
}
