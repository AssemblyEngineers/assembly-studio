package org.assemblyengine.studio.cli;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** A launcher with two independently controlled children that can outlive its result. */
public final class LateProcess extends Process implements AutoCloseable {
  private final AtomicBoolean launcher = new AtomicBoolean(true);
  private final AtomicBoolean first = new AtomicBoolean(true);
  private final AtomicBoolean last = new AtomicBoolean(true);
  private final AtomicBoolean lastObservationLost = new AtomicBoolean();
  private final CountDownLatch firstExitObserved = new CountDownLatch(1);
  private final ProcessHandle firstHandle =
      child(() -> {
        if (first.get()) return true;
        firstExitObserved.countDown();
        return false;
      });
  private final ProcessHandle lastHandle =
      child(() -> {
        if (lastObservationLost.get())
          throw new IllegalStateException("Child liveness unavailable");
        return last.get();
      });
  private final boolean loseObservation;
  private final byte[] stdout;

  public LateProcess(boolean loseObservation) {
    this(loseObservation, null);
  }

  /// Exits normally with terminal output while the children stay alive.
  public LateProcess(String stdout) {
    this(false, stdout.getBytes(StandardCharsets.UTF_8));
  }

  private LateProcess(boolean loseObservation, byte[] stdout) {
    this.loseObservation = loseObservation;
    this.stdout = stdout;
  }

  public ProcessRunner runner() {
    return new ProcessRunner(1024, ignored -> this, 1);
  }

  public void exitFirst() {
    first.set(false);
  }

  public boolean awaitFirstExitObservation() throws InterruptedException {
    return firstExitObserved.await(5, TimeUnit.SECONDS);
  }

  public void exitLast() {
    last.set(false);
  }

  public void loseLastObservation() {
    lastObservationLost.set(true);
  }

  @Override
  public void close() {
    exitFirst();
    exitLast();
    lastObservationLost.set(false);
    launcher.set(false);
  }

  @Override
  public Stream<ProcessHandle> descendants() {
    if (loseObservation) throw new IllegalStateException("Process table unavailable");
    return isAlive() ? Stream.of(firstHandle, lastHandle) : Stream.empty();
  }

  @Override
  public OutputStream getOutputStream() {
    return new OutputStream() {
      @Override
      public void write(int value) {}

      @Override
      public void close() throws IOException {
        if (stdout == null) throw new IOException("Cannot close standard input");
      }
    };
  }

  @Override
  public InputStream getInputStream() {
    return stdout == null ? InputStream.nullInputStream() : new ByteArrayInputStream(stdout);
  }

  @Override
  public InputStream getErrorStream() {
    return InputStream.nullInputStream();
  }

  @Override
  public int waitFor() {
    launcher.set(false);
    return 0;
  }

  @Override
  public boolean waitFor(long timeout, TimeUnit unit) {
    waitFor();
    return true;
  }

  @Override
  public int exitValue() {
    if (isAlive()) throw new IllegalThreadStateException();
    return 0;
  }

  @Override
  public boolean isAlive() {
    return launcher.get();
  }

  @Override
  public void destroy() {}

  private static ProcessHandle child(BooleanSupplier alive) {
    return (ProcessHandle)
        Proxy.newProxyInstance(
            ProcessHandle.class.getClassLoader(),
            new Class<?>[] {ProcessHandle.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "isAlive" -> alive.getAsBoolean();
                  case "destroy", "destroyForcibly" -> false;
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }
}
