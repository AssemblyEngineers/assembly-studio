package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.MAC)
class PipeShutdownTest {
  @Test
  void sigtermExits143WhileAReparentedDescendantHoldsFilledStdin() throws Exception {
    runFixture("term", 143, 5);
  }

  @Test
  void quitStillExitsWhenCloseCommitAndARealEnginePipeAreBlocked() throws Exception {
    runFixture("quit", 0, 10);
  }

  private static void runFixture(String mode, int expected, int seconds) throws Exception {
    var classPath =
        Path.of(Fixture.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            + File.pathSeparator
            + Path.of(
                QuitCoordinator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var jvm =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true",
                "-cp",
                classPath,
                Fixture.class.getName(),
                mode)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    ProcessHandle child = null;
    ProcessHandle descendant = null;
    try {
      var line =
          CompletableFuture.supplyAsync(
                  () -> {
                    try {
                      return jvm.inputReader().readLine();
                    } catch (IOException failure) {
                      throw new UncheckedIOException(failure);
                    }
                  })
              .get(10, TimeUnit.SECONDS);
      assertTrue(line != null && line.startsWith("ready "), String.valueOf(line));
      var pids = line.split(" ");
      child = ProcessHandle.of(Long.parseLong(pids[1])).orElse(null);
      descendant = ProcessHandle.of(Long.parseLong(pids[2])).orElseThrow();
      if (mode.equals("term")) assertTrue(jvm.toHandle().destroy());
      assertTrue(jvm.waitFor(seconds, TimeUnit.SECONDS), "Studio didn’t exit within the bound");
      assertEquals(expected, jvm.exitValue());
      if (child != null) {
        child.onExit().get(5, TimeUnit.SECONDS);
        assertFalse(child.isAlive(), "the child survived Studio");
      }
      descendant.onExit().get(5, TimeUnit.SECONDS);
      assertFalse(descendant.isAlive(), "the inherited pipe holder survived Studio");
    } finally {
      // A failed assertion must never leave the test's artificial pipe holder running.
      if (descendant != null) descendant.destroyForcibly();
      if (child != null) child.destroyForcibly();
      jvm.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
      jvm.toHandle().destroyForcibly();
    }
  }

  public static final class Fixture {
    public static void main(String[] args) throws Exception {
      var child =
          new ProcessBuilder(
                  "python3",
                  "-c",
                  """
                  import os, signal
                  if os.fork() == 0:
                      print(os.getpid(), flush=True)
                  while True:
                      signal.pause()
                  """)
              .start();
      var descendant = child.inputReader().readLine();
      var children = ChildProcesses.shared();
      children.register("pipe fixture", child, ChildProcesses.StopStrategy.closeInput());
      Runtime.getRuntime()
          .addShutdownHook(new Thread(children::killAll, "studio-kill-child-processes"));
      var writer =
          Thread.ofPlatform()
              .daemon()
              .name("fixture-filled-pipe")
              .start(() -> {
                try {
                  child.getOutputStream().write(new byte[8 * 1024 * 1024]);
                  child.getOutputStream().flush();
                } catch (IOException expected) {
                  // Closing the last inherited reader also frees this writer.
                }
              });
      long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (Arrays.stream(writer.getStackTrace())
          .noneMatch(frame -> frame.getMethodName().equals("writeBytes"))) {
        if (!writer.isAlive() || System.nanoTime() >= stop)
          throw new AssertionError("pipe was not filled");
        Thread.yield();
      }
      var ready = "ready " + child.pid() + " " + descendant;
      var never = new CompletableFuture<Void>();
      if (args[0].equals("term")) {
        // The original registry forgot the entire tree as soon as this launcher exited.
        child.toHandle().destroyForcibly();
        if (!child.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("launcher did not exit");
        System.out.println(ready);
        never.join();
      } else {
        EventQueue.invokeAndWait(() -> {
          var quit = new QuitCoordinator();
          quit.register(done ->
              done.accept(
                  new QuitCoordinator.PreparedClose(
                      () -> true,
                      () -> {
                        System.out.println(ready);
                        never.join();
                      })));
          quit.requestQuit(
              () -> Runtime.getRuntime().halt(9),
              () -> Runtime.getRuntime().halt(8),
              Runnable::run,
              () -> Runtime.getRuntime().halt(0));
        });
      }
    }
  }
}
