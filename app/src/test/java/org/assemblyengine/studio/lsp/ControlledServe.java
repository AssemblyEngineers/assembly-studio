package org.assemblyengine.studio.lsp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;

/// An `ae serve` the test plays by hand: an in-memory process whose standard streams the test reads
/// and writes frame by frame, and which ends only when the test, or a kill from Studio, ends it.
///
/// Nothing here sleeps. A test waits for a frame Studio wrote, or for the process to be killed, on
/// a monitor that the writing side signals.
final class ControlledServe extends Process {
  private static final AtomicLong PIDS = new AtomicLong(4_000_000);
  private static final Duration WAIT = Duration.ofSeconds(10);

  private final Pipe toStudio = new Pipe();
  private final Pipe errors = new Pipe();
  private final Pipe fromStudio = new Pipe();
  private final List<Map<String, Object>> received = new ArrayList<>();
  private final CompletableFuture<Integer> exited = new CompletableFuture<>();
  private final CompletableFuture<Void> killed = new CompletableFuture<>();
  private final Handle handle = new Handle(PIDS.incrementAndGet());

  ControlledServe() {
    Thread.ofVirtual()
        .name("controlled serve input")
        .start(() -> {
          try {
            while (true) {
              var frame = LspFrames.read(fromStudio.source);
              synchronized (this) {
                received.add(frame);
                notifyAll();
              }
            }
          } catch (IOException ended) {
            // Studio closed its end of the pipe, or the process ended.
          }
        });
  }

  /// Answers the handshake as `ae serve` does, with the status capability Studio asks for.
  void initialize() throws InterruptedException {
    reply(next("initialize"), Map.of("capabilities", Map.of("positionEncoding", "utf-16")));
    next("initialized");
  }

  /// Waits for the next frame Studio wrote with `method`, past every frame a wait already took.
  synchronized Map<String, Object> next(String method) throws InterruptedException {
    return next(frame -> method.equals(frame.get("method")), method);
  }

  synchronized Map<String, Object> next(Predicate<Map<String, Object>> match, String expected)
      throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (true) {
      for (int i = 0; i < received.size(); i++) {
        var frame = received.get(i);
        if (match.test(frame)) {
          received.remove(i);
          return frame;
        }
      }
      long left = deadline - System.nanoTime();
      if (left <= 0) throw new AssertionError("Studio didn’t send " + expected + ": " + received);
      TimeUnit.NANOSECONDS.timedWait(this, left);
    }
  }

  /// Waits for the next frame with `method`, or returns null once `done` holds. Whatever changes
  /// `done` must call [#wake].
  synchronized Map<String, Object> nextUnless(String method, BooleanSupplier done)
      throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (true) {
      for (int i = 0; i < received.size(); i++)
        if (method.equals(received.get(i).get("method"))) return received.remove(i);
      if (done.getAsBoolean()) return null;
      long left = deadline - System.nanoTime();
      if (left <= 0) throw new AssertionError("Studio didn’t send " + method + ": " + received);
      TimeUnit.NANOSECONDS.timedWait(this, left);
    }
  }

  /// Waits until Studio has written a frame with `method` after one with `marker`, then takes every
  /// frame with `method` received so far, in order.
  synchronized List<Map<String, Object>> takeAfter(String marker, String method)
      throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (true) {
      int seen = -1;
      int last = -1;
      for (int i = 0; i < received.size(); i++) {
        var name = received.get(i).get("method");
        if (marker.equals(name) && seen < 0) seen = i;
        if (method.equals(name) && seen >= 0) last = i;
      }
      if (last >= 0) {
        var taken = new ArrayList<Map<String, Object>>();
        for (var it = received.iterator(); it.hasNext(); ) {
          var frame = it.next();
          if (method.equals(frame.get("method"))) {
            taken.add(frame);
            it.remove();
          }
        }
        return taken;
      }
      long left = deadline - System.nanoTime();
      if (left <= 0) throw new AssertionError("Studio didn’t send " + method + " after " + marker);
      TimeUnit.NANOSECONDS.timedWait(this, left);
    }
  }

  /// Takes every frame with `method` received so far, in order.
  synchronized List<Map<String, Object>> drain(String method) {
    var taken = new ArrayList<Map<String, Object>>();
    for (var it = received.iterator(); it.hasNext(); ) {
      var frame = it.next();
      if (method.equals(frame.get("method"))) {
        taken.add(frame);
        it.remove();
      }
    }
    return taken;
  }

  /// Wakes a wait so that it checks its condition again.
  synchronized void wake() {
    notifyAll();
  }

  /// Every frame Studio wrote that no wait took, in order.
  synchronized List<String> unread() {
    return received.stream().map(frame -> String.valueOf(frame.get("method"))).toList();
  }

  void reply(Map<String, Object> request, Object result) {
    var body = new LinkedHashMap<String, Object>();
    body.put("jsonrpc", "2.0");
    body.put("id", request.get("id"));
    body.put("result", result);
    send(body);
  }

  void refuse(Map<String, Object> request, long code, String message, Map<String, Object> data) {
    send(
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            request.get("id"),
            "error",
            Map.of("code", code, "message", message, "data", data)));
  }

  void notify(String method, Map<String, Object> params) {
    send(Map.of("jsonrpc", "2.0", "method", method, "params", params));
  }

  void send(Map<String, Object> message) {
    byte[] body = Json.encode(message).getBytes(StandardCharsets.UTF_8);
    var frame = new ByteArrayOutputStream();
    frame.writeBytes(
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    frame.writeBytes(body);
    toStudio.write(frame.toByteArray());
  }

  /// Writes bytes to Studio as they are, for a frame that claims what it does not send.
  void write(String text) {
    toStudio.write(text.getBytes(StandardCharsets.US_ASCII));
  }

  /// Ends standard output while the process goes on.
  void endOutput() {
    toStudio.close();
  }

  /// Makes Studio's next write to standard input fail, as a write to a closed pipe does.
  void breakInput() {
    fromStudio.close();
  }

  /// Makes Studio's next read of standard output throw `error` in place of a frame, as a read that
  /// runs out of memory would.
  void failRead(Error error) {
    toStudio.fail(error);
  }

  /// Makes Studio's next write to standard input throw `error`, as a write that runs out of memory
  /// would.
  void failWrite(Error error) {
    fromStudio.refuse(error);
  }

  void stderr(String line) {
    errors.write((line + "\n").getBytes(StandardCharsets.UTF_8));
  }

  /// Whether Studio read everything written to standard error, as a real pipe must be read for the
  /// process writing it to go on.
  boolean awaitErrorsRead() throws InterruptedException {
    return errors.awaitRead(WAIT);
  }

  /// Ends the process by itself, with its output closed first as a real exit closes it.
  synchronized void exit(int status) {
    toStudio.close();
    errors.close();
    fromStudio.close();
    exited.complete(status);
  }

  /// Completes when Studio kills this process while it runs.
  CompletableFuture<Void> killed() {
    return killed;
  }

  boolean awaitKilled() throws Exception {
    killed.get(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    return true;
  }

  @Override
  public OutputStream getOutputStream() {
    return fromStudio.sink;
  }

  @Override
  public InputStream getInputStream() {
    return toStudio.source;
  }

  @Override
  public InputStream getErrorStream() {
    return errors.source;
  }

  @Override
  public int waitFor() throws InterruptedException {
    try {
      return exited.get();
    } catch (ExecutionException unreachable) {
      throw new IllegalStateException(unreachable);
    }
  }

  @Override
  public int exitValue() {
    var status = exited.getNow(null);
    if (status == null) throw new IllegalThreadStateException("running");
    return status;
  }

  @Override
  public void destroy() {
    kill();
  }

  @Override
  public Process destroyForcibly() {
    kill();
    return this;
  }

  @Override
  public boolean isAlive() {
    return !exited.isDone();
  }

  @Override
  public CompletableFuture<Process> onExit() {
    return exited.thenApply(status -> this);
  }

  @Override
  public ProcessHandle toHandle() {
    return handle;
  }

  /// A kill counts only while the process runs. Studio also signals a tree that already ended, to
  /// reach descendants a real engine may leave behind.
  private synchronized void kill() {
    if (!isAlive()) return;
    killed.complete(null);
    exit(137);
  }

  /// The handle Studio's process registry signals. Killing it ends this process.
  private final class Handle implements ProcessHandle {
    private final long pid;

    Handle(long pid) {
      this.pid = pid;
    }

    @Override
    public long pid() {
      return pid;
    }

    @Override
    public Optional<ProcessHandle> parent() {
      return Optional.empty();
    }

    @Override
    public Stream<ProcessHandle> children() {
      return Stream.empty();
    }

    @Override
    public Stream<ProcessHandle> descendants() {
      return Stream.empty();
    }

    @Override
    public Info info() {
      return ProcessHandle.current().info();
    }

    @Override
    public CompletableFuture<ProcessHandle> onExit() {
      return exited.thenApply(status -> this);
    }

    @Override
    public boolean supportsNormalTermination() {
      return true;
    }

    @Override
    public boolean destroy() {
      kill();
      return true;
    }

    @Override
    public boolean destroyForcibly() {
      kill();
      return true;
    }

    @Override
    public boolean isAlive() {
      return ControlledServe.this.isAlive();
    }

    @Override
    public int compareTo(ProcessHandle other) {
      return Long.compare(pid, other.pid());
    }
  }

  /// A byte pipe that never depends on which thread wrote last, unlike the JDK's piped streams.
  private static final class Pipe {
    private final Pending pending = new Pending();
    private int offset;
    private boolean closed;
    private Error failure;
    private Error refusal;

    final OutputStream sink =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
          }

          @Override
          public void write(byte[] bytes, int from, int length) throws IOException {
            synchronized (Pipe.this) {
              if (refusal != null) throw refusal;
              if (closed) throw new IOException("Broken pipe");
              pending.write(bytes, from, length);
              Pipe.this.notifyAll();
            }
          }
        };

    final InputStream source =
        new InputStream() {
          @Override
          public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
          }

          @Override
          public int read(byte[] into, int from, int length) throws IOException {
            if (length == 0) return 0;
            synchronized (Pipe.this) {
              while (offset == pending.size() && !closed && failure == null) {
                try {
                  Pipe.this.wait();
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new IOException(interrupted);
                }
              }
              if (failure != null) throw failure;
              if (offset == pending.size()) return -1;
              int count = Math.min(length, pending.size() - offset);
              pending.copy(offset, into, from, count);
              offset += count;
              Pipe.this.notifyAll();
              return count;
            }
          }
        };

    /// Waits until the reader has taken everything written so far.
    synchronized boolean awaitRead(Duration wait) throws InterruptedException {
      long deadline = System.nanoTime() + wait.toNanos();
      while (offset < pending.size()) {
        long left = deadline - System.nanoTime();
        if (left <= 0) return false;
        TimeUnit.NANOSECONDS.timedWait(this, left);
      }
      return true;
    }

    synchronized void write(byte[] bytes) {
      if (closed) return;
      pending.writeBytes(bytes);
      notifyAll();
    }

    synchronized void fail(Error error) {
      failure = error;
      notifyAll();
    }

    synchronized void refuse(Error error) {
      refusal = error;
    }

    synchronized void close() {
      closed = true;
      notifyAll();
    }
  }

  /// The bytes of a pipe, copied out a part at a time. Copying all of them for each read would take
  /// minutes on a frame at the size limit.
  private static final class Pending extends ByteArrayOutputStream {
    void copy(int from, byte[] into, int at, int count) {
      System.arraycopy(buf, from, into, at, count);
    }
  }
}
