package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QuitExitTest {
  @ParameterizedTest(name = "menu quit with native reopen: {0}")
  @ValueSource(booleans = {false, true})
  void menuQuitEndsTheProcessAndOnlyHandsOffAnExplicitReopen(boolean nativeReopen)
      throws Exception {
    var decision = new CompletableFuture<QuitCoordinator.PreparedClose>();
    var exited = new CompletableFuture<Integer>();
    var helpers = new AtomicInteger();
    var reopenAfterQuit = new ReopenAfterQuit(helpers::incrementAndGet);
    var welcome =
        new WelcomeReturn(() -> false, () -> false, reopenAfterQuit, () -> fail("showed Welcome"));
    var quit =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            EventQueue::invokeLater);
    quit.register(decision::thenAccept);
    var writes = Executors.newSingleThreadExecutor();
    try {
      EventQueue.invokeAndWait(() -> {
        var screens =
            new Screens(
                Path.of(System.getProperty("studio.root")),
                null,
                () -> exited.complete(helpers.get()),
                quit,
                writes,
                null,
                reopenAfterQuit);
        var context =
            screens.new WelcomeActions(null, ignored -> {}, ignored -> java.util.Optional.empty());
        MenuBars.dispatch(context, "app.quit");
        if (nativeReopen) welcome.dockClick().appReopened(null);
        assertEquals(0, helpers.get(), "helper started before quit was approved");
        decision.complete(new QuitCoordinator.PreparedClose(() -> true, () -> {}));
      });
      assertEquals(nativeReopen ? 1 : 0, exited.get(10, TimeUnit.SECONDS));
      assertTrue(Arrays.stream(Window.getWindows()).noneMatch(Window::isDisplayable));
    } finally {
      writes.shutdownNow();
    }
  }

  @Test
  void queuedReopenDuringCleanupIsHandedOffBeforeProcessExit() throws Exception {
    var exited = new CompletableFuture<Integer>();
    var helpers = new AtomicInteger();
    var reopenAfterQuit = new ReopenAfterQuit(helpers::incrementAndGet);
    var welcome =
        new WelcomeReturn(() -> false, () -> false, reopenAfterQuit, () -> fail("showed Welcome"));

    EventQueue.invokeAndWait(() -> {
      reopenAfterQuit.beginQuit();
      reopenAfterQuit.exiting();
      Screens.exitProcess(
          () -> exited.complete(helpers.get()),
          () -> exited.completeExceptionally(new AssertionError("exit deadline expired")));
      EventQueue.invokeLater(() -> welcome.dockClick().appReopened(null));
    });

    assertEquals(1, exited.get(10, TimeUnit.SECONDS));
  }

  @Test
  void stalledPreferenceWriteCannotPreventConfirmedExitOrCauseADuplicateExit() throws Exception {
    var writes = Executors.newSingleThreadExecutor();
    var started = new CountDownLatch(1);
    var release = new CompletableFuture<Void>();
    var deadline = new AtomicReference<Runnable>();
    var exits = new AtomicInteger();
    var quit =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            EventQueue::invokeLater,
            expired -> {
              deadline.set(expired);
              return () -> {};
            });
    var screens =
        new Screens(
            Path.of(System.getProperty("studio.root")), null, exits::incrementAndGet, quit, writes);
    writes.execute(() -> {
      started.countDown();
      release.join();
    });
    try {
      assertTrue(started.await(10, TimeUnit.SECONDS), "preference write never started");
      EventQueue.invokeAndWait(screens::requestQuit);
      assertEquals(0, exits.get());

      deadline.get().run();
      EventQueue.invokeAndWait(() -> {});
      assertEquals(1, exits.get());

      release.complete(null);
      assertTrue(writes.awaitTermination(10, TimeUnit.SECONDS));
      EventQueue.invokeAndWait(screens::requestQuit);
      assertEquals(1, exits.get());
    } finally {
      release.complete(null);
      writes.shutdownNow();
    }
  }

  @Test
  void stalledChildCleanupCannotPreventConfirmedExit() throws Exception {
    var writes = Executors.newSingleThreadExecutor();
    var stopChildren = new AtomicReference<Runnable>();
    var deadline = new AtomicReference<Runnable>();
    var exits = new AtomicInteger();
    var quit =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            stopChildren::set,
            EventQueue::invokeLater,
            expired -> {
              deadline.set(expired);
              return () -> {};
            });
    var screens =
        new Screens(
            Path.of(System.getProperty("studio.root")), null, exits::incrementAndGet, quit, writes);
    try {
      EventQueue.invokeAndWait(screens::requestQuit);
      assertEquals(0, exits.get());

      deadline.get().run();
      EventQueue.invokeAndWait(() -> {});
      assertEquals(1, exits.get());

      stopChildren.get().run();
      assertTrue(writes.awaitTermination(10, TimeUnit.SECONDS));
      EventQueue.invokeAndWait(screens::requestQuit);
      assertEquals(1, exits.get());
    } finally {
      writes.shutdownNow();
    }
  }

  @Test
  void cancelledWindowDoesNotStartShutdownOrTheExitDeadline() throws Exception {
    var writes = Executors.newSingleThreadExecutor();
    var deadline = new AtomicReference<Runnable>();
    var exits = new AtomicInteger();
    var quit =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            EventQueue::invokeLater,
            expired -> {
              deadline.set(expired);
              return () -> {};
            });
    quit.register(done -> done.accept(null));
    var screens =
        new Screens(
            Path.of(System.getProperty("studio.root")), null, exits::incrementAndGet, quit, writes);
    try {
      EventQueue.invokeAndWait(screens::requestQuit);
      assertEquals(0, exits.get());
      assertNull(deadline.get());
      assertFalse(writes.isShutdown());
    } finally {
      writes.shutdownNow();
    }
  }

  @Test
  void genuineExitEndsAnIdleNonDaemonWorkerAfterConfirmedCleanupTimesOut() throws Exception {
    var classPath =
        Path.of(QuitExitTest.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            + File.pathSeparator
            + Path.of(
                QuitCoordinator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true",
                "-cp",
                classPath,
                ConfirmedExitFixture.class.getName())
            .redirectErrorStream(true)
            .start();
    try {
      assertTrue(process.waitFor(20, TimeUnit.SECONDS), "confirmed quit never exited");
      var diagnostics = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(0, process.exitValue(), diagnostics);
      assertTrue(diagnostics.contains("Confirmed window close failed"), diagnostics);
      assertTrue(diagnostics.contains("Confirmed quit cleanup exceeded its deadline"), diagnostics);
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void studioQuitMenuActionEndsTheJvmEvenWhenAShutdownHookStalls() throws Exception {
    long first = startAndQuitStudio(true);
    assertTrue(startAndQuitStudio(true) != first, "The next Studio needs its own process");
  }

  @Test
  void quitActionLetsASecondStudioCreateItsOwnWindow() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
    long first = startAndQuitStudio(false);
    assertTrue(startAndQuitStudio(false) != first, "The new welcome window needs a new process");
  }

  private long startAndQuitStudio(boolean headless) throws Exception {
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=" + headless,
                "-Dapple.awt.UIElement=true",
                "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
                "-cp",
                System.getProperty("studio.test.classpath"),
                MenuExitFixture.class.getName(),
                System.getProperty("studio.root"))
            .redirectErrorStream(true)
            .start();
    try (var lines = process.inputReader(StandardCharsets.UTF_8);
        var commands = process.outputWriter(StandardCharsets.UTF_8)) {
      var ready = new StringBuilder();
      var startup =
          CompletableFuture.supplyAsync(() -> {
            try {
              String line;
              while ((line = lines.readLine()) != null) {
                ready.append(line).append('\n');
                if (line.equals("Welcome ready in " + process.pid())) return true;
              }
              return false;
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          });
      assertTrue(startup.get(30, TimeUnit.SECONDS), ready.toString());
      commands.write("quit\n");
      commands.flush();
      assertTrue(process.waitFor(8, TimeUnit.SECONDS), "Quit left the Java process alive");
      var diagnostics = lines.lines().collect(java.util.stream.Collectors.joining("\n"));
      assertEquals(0, process.exitValue(), diagnostics);
      assertTrue(diagnostics.contains("Shutdown hook entered"), diagnostics);
      return process.pid();
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
  }

  public static final class MenuExitFixture {
    public static void main(String[] arguments) throws Exception {
      var neverFinished = new CompletableFuture<Void>();
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(() -> {
                System.out.println("Shutdown hook entered");
                neverFinished.join();
              }));
      var context = new AtomicReference<Screens.WelcomeActions>();
      EventQueue.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var screens = new Screens(Path.of(arguments[0]));
        javax.swing.JFrame frame = null;
        if (java.awt.GraphicsEnvironment.isHeadless()) {
          if (screens.welcomePanel(ignored -> {}).getComponentCount() == 0)
            throw new AssertionError("No welcome content");
        } else {
          frame = screens.welcome();
          // Allocate its native window without showing it over the working desktop.
          frame.addNotify();
          if (!frame.isDisplayable() || !Arrays.asList(Window.getWindows()).contains(frame))
            throw new AssertionError("No native welcome window");
        }
        context.set(
            screens
            .new WelcomeActions(frame, ignored -> {}, ignored -> java.util.Optional.empty()));
      });
      System.out.println("Welcome ready in " + ProcessHandle.current().pid());
      if (System.in.read() != 'q') System.exit(2);
      EventQueue.invokeAndWait(() -> MenuBars.dispatch(context.get(), "app.quit"));
    }
  }

  public static final class ConfirmedExitFixture {
    private ConfirmedExitFixture() {}

    public static void main(String[] arguments) throws Exception {
      var neverFinished = new CompletableFuture<Void>();
      Runtime.getRuntime()
          .addShutdownHook(new Thread(neverFinished::join, "blocked-child-cleanup-hook"));
      new Thread(neverFinished::join, "idle-editor-io").start();
      EventQueue.invokeAndWait(() -> {
        var quit = new QuitCoordinator();
        quit.register(done ->
            done.accept(
                new QuitCoordinator.PreparedClose(
                    () -> true,
                    () -> {
                      throw new IllegalStateException("agent UI disposal failed");
                    })));
        quit.requestQuit(
            Screens::exitProcess, () -> System.exit(2), done -> neverFinished.thenRun(done));
      });
    }
  }
}
