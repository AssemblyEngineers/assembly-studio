package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.diagnostics.LogFolderForTests;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuitDuringPreviewTest {
  @TempDir Path site;

  @Test
  void quitLetsAnEngineCleanUpWhileTheNextStudioEditsTheSameSite() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site example {}\n");
    var engine = site.resolve("slow-engine.py");
    Files.writeString(engine, ENGINE);
    try (var cleanup = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      cleanup.setSoTimeout(60_000);
      var first = start(engine, cleanup.getLocalPort(), true);
      var log = site.resolve("log-first");
      try (var lines = first.inputReader();
          var commands = first.outputWriter()) {
        awaitLine(lines, "preview pending");
        var exitTime = first.onExit().thenApply(ignored -> Instant.now());
        commands.write("quit\n");
        commands.flush();
        // The stub has accepted protocol exit, but won't release its own session file yet.
        try (var retiring = cleanup.accept()) {
          retiring.setSoTimeout(60_000);
          assertEquals(115, retiring.getInputStream().read());
          var exited = exitTime.get(60, TimeUnit.SECONDS);
          var second = start(engine, cleanup.getLocalPort(), false);
          try (var next = second.inputReader();
              var nextCommands = second.outputWriter()) {
            assertNotEquals(first.pid(), second.pid());
            awaitLine(next, "same-site edit confirmed");
            assertTrue(Files.exists(site.resolve("serve-1")), "first engine still owns its ledger");
            assertFalse(first.isAlive());
            retiring.getOutputStream().write(1);
            assertEquals(-1, retiring.getInputStream().read());
            assertFalse(Files.exists(site.resolve("serve-1")), "first engine finished its cleanup");
            nextCommands.write("quit\n");
            nextCommands.flush();
            assertTrue(second.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, second.exitValue());
            try (var stopped = cleanup.accept()) {
              stopped.setSoTimeout(60_000);
              assertEquals(-1, stopped.getInputStream().read());
            }
            assertFalse(
                Files.exists(site.resolve("serve-2")), "second engine finished its cleanup");
          } finally {
            second.destroyForcibly();
          }
          var printed = lines.lines().toList();
          assertEquals(0, first.exitValue(), printed.toString());
          var logged = LogFolderForTests.read(log).lines().toList();
          var approved = stamp(logged, "quit approved");
          var closed = stamp(logged, "quit windows closed");
          var finished = stamp(logged, "quit cleanup complete");
          var afterApproval = Duration.between(approved, exited);
          var afterWindows = Duration.between(closed, exited);
          System.out.println(
              "Quit approval to exit: "
                  + afterApproval.toMillis()
                  + " ms; windows closed to exit: "
                  + afterWindows.toMillis()
                  + " ms; windows closed to cleanup complete: "
                  + Duration.between(closed, finished).toMillis()
                  + " ms");
          assertTrue(afterApproval.compareTo(Duration.ofSeconds(1)) < 0, afterApproval.toString());
        }
      } finally {
        first.destroyForcibly();
      }
    }
  }

  private Process start(Path engine, int port, boolean first) throws IOException {
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Djava.awt.headless=true",
            "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
            "-cp",
            System.getProperty("studio.test.classpath"),
            Fixture.class.getName(),
            System.getProperty("studio.root"),
            engine.toString(),
            String.valueOf(port),
            first ? "first" : "second")
        .redirectErrorStream(true)
        .start();
  }

  private static Instant stamp(List<String> lines, String marker) {
    return lines.stream()
        .filter(line -> line.contains(StudioDiagnostics.class.getName() + ": " + marker))
        .map(line -> Instant.parse(line.substring(0, line.indexOf(' '))))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Missing " + marker + ": " + lines));
  }

  private static void awaitLine(BufferedReader input, String expected) throws Exception {
    var received = new StringBuilder();
    var ready = new CompletableFuture<Boolean>();
    Thread.ofVirtual()
        .start(() -> {
          try {
            String line;
            while ((line = input.readLine()) != null) {
              if (line.equals(expected)) {
                ready.complete(true);
                return;
              }
              received.append(line).append('\n');
            }
            ready.complete(false);
          } catch (IOException failure) {
            ready.completeExceptionally(failure);
          }
        });
    assertTrue(ready.get(15, TimeUnit.SECONDS), received.toString());
  }

  public static final class Fixture {
    public static void main(String[] args) throws Exception {
      var root = Path.of(args[0]);
      var engine = Path.of(args[1]);
      var site = engine.getParent();
      // The test reads the times of the quit from this log.
      LogFolderForTests.start(Files.createDirectory(site.resolve("log-" + args[3])));
      StudioDiagnostics.start();
      Runtime.getRuntime().addShutdownHook(new Thread(ChildProcesses.shared()::killAll));
      var session = new LanguageServerSession();
      var ready = new CompletableFuture<Void>();
      Runnable stopListening =
          session.onChange(() -> {
            if (session.state() == LanguageServer.State.READY) ready.complete(null);
          });
      try {
        session.connect(List.of("python3", engine.toString(), args[2], args[3]), site);
        ready.get(10, TimeUnit.SECONDS);
      } finally {
        stopListening.run();
      }
      boolean first = args[3].equals("first");
      var quit = new QuitCoordinator();
      var context = new AtomicReference<Screens.WelcomeActions>();
      var screens =
          new Screens(
              root,
              null,
              Screens::exitProcess,
              quit,
              java.util.concurrent.Executors.newSingleThreadExecutor(Thread.ofVirtual().factory()),
              () -> Runtime.getRuntime().halt(3));
      EventQueue.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        if (screens.welcomePanel(path -> {}).getComponentCount() == 0)
          throw new AssertionError("No welcome content");
        quit.register(done ->
            done.accept(
                new QuitCoordinator.PreparedClose(
                    () -> true,
                    () -> {
                      session.close();
                      EventQueue.invokeLater(() -> {
                        screens.showWelcome();
                        if (java.util.Arrays.stream(Window.getWindows())
                            .anyMatch(Window::isDisplayable)) Runtime.getRuntime().halt(4);
                      });
                    })));
        context.set(screens.new WelcomeActions(null, selection -> {}, path -> Optional.empty()));
      });
      if (first) {
        var tile = session.request("ae/scene/tiles", Map.of());
        assertEquals(
            Boolean.TRUE, session.request("test/tile-pending", Map.of()).get(5, TimeUnit.SECONDS));
        assertFalse(tile.isDone());
        System.out.println("preview pending");
      } else {
        session.openDocument(Path.of("site.ae"), Files.readString(site.resolve("site.ae")));
        session.changeDocument(Path.of("site.ae"), "site example { }\n");
        assertEquals(
            "site example { }\n", session.request("test/edit", Map.of()).get(5, TimeUnit.SECONDS));
        System.out.println("same-site edit confirmed");
      }
      if (System.in.read() != 'q') throw new IllegalStateException("Expected Quit");
      EventQueue.invokeAndWait(() -> MenuBars.dispatch(context.get(), "app.quit"));
    }
  }

  private static final String ENGINE =
      """
      import fcntl, json, os, socket, sys
      port, mode = int(sys.argv[1]), sys.argv[2]
      def send(i, result):
        body = json.dumps({'jsonrpc':'2.0', 'id':i, 'result':result}).encode()
        sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n' % len(body)).encode()+body)
        sys.stdout.buffer.flush()
      def receive():
        lines = {}
        while (line := sys.stdin.buffer.readline().strip()):
          name, value = line.split(b':', 1)
          lines[name.lower()] = value
        if not lines: sys.exit(2)
        return json.loads(sys.stdin.buffer.read(int(lines[b'content-length'])))
      slot = 1
      while True:
        ledger = 'serve-%d' % slot
        try:
          owned = open(ledger, 'x')
          fcntl.flock(owned, fcntl.LOCK_EX)
          break
        except FileExistsError: slot += 1
      pending = False
      edited = None
      assert slot == (1 if mode == 'first' else 2)
      while True:
        request = receive()
        method = request.get('method')
        i = request.get('id')
        if method == 'initialize': send(i, {'capabilities': {'positionEncoding': 'utf-16'}})
        elif method == 'ae/elements': send(i, {'elements':[], 'versions':{}, 'stale':False, 'snapshot':'a'*64})
        elif method == 'ae/scene/tiles': pending = True
        elif method == 'test/tile-pending': send(i, pending)
        elif method == 'textDocument/didChange': edited = request['params']['contentChanges'][0]['text']
        elif method == 'test/edit': send(i, edited)
        elif method == 'shutdown': send(i, None)
        elif method == 'exit':
          if mode == 'first':
            with socket.create_connection(('127.0.0.1', port), timeout=20) as gate:
              gate.sendall(b's')
              gate.recv(1)
              os.unlink(ledger)
          else:
            with socket.create_connection(('127.0.0.1', port), timeout=5):
              os.unlink(ledger)
          break
      """;
}
