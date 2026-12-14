package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs on a copied Earthworks site using the real engine behind a proxy that holds its initialize
/// reply until the test drops `release-initialize` in the site. The engine client's deadlines run
/// on a [ManualEngineTimer], so the test reaches ninety seconds without waiting for them. The proxy
/// writes its own PID followed by the engine PID to `r8-engine-pids` in the site.
class SlowEngineWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Dimension COMPACT = new Dimension(960, 640);
  @TempDir Path temporary;

  private record Workspace(WorkspaceView view, LanguageServerSession session, Path site) {}

  @Test
  void aNinetySecondStartNeedsNoActionAndCanBeStopped() throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
    var engine = slowProxy(ae);
    var clock = new ManualEngineTimer();
    var workspace = open(fixture, engine, "waiting", clock);
    var settings =
        edt(() -> {
          var panel =
              SettingsDialog.createPanel(
                  workspace.view(),
                  workspace.view().engines(),
                  () -> null,
                  SettingsDialog.Page.ENGINE);
          panel.addNotify();
          return panel;
        });
    Workspace stop = null;
    Workspace acknowledge = null;
    try {
      stop = open(fixture, engine, "stop", clock);
      acknowledge = open(fixture, engine, "keep-waiting", clock);
      for (var each : List.of(workspace, stop, acknowledge)) await(each.session()::connected, 45);
      long generation = verifySlowStart(workspace.session(), settings, clock);
      verifyWaitingWorkspace(workspace);
      stopEngine(stop, clock);
      acknowledgeStart(acknowledge);
      verifyReadyAfterNinetySeconds(workspace, settings, clock, generation);
    } finally {
      SwingUtilities.invokeAndWait(settings::removeNotify);
      try {
        if (stop != null) close(stop, clock);
        if (acknowledge != null) close(acknowledge, clock);
      } finally {
        close(workspace, clock);
      }
    }
  }

  private static long verifySlowStart(
      LanguageServerSession session, Component settings, ManualEngineTimer clock) throws Exception {
    assertEquals("Starting", edt(() -> engineState(settings)));
    clock.advanceTo(Duration.ofSeconds(14));
    assertFalse(session.startingSlowly(), "Slow before fifteen seconds");
    clock.advanceTo(Duration.ofSeconds(15));
    await(session::startingSlowly, 10);
    long generation = session.connectionGeneration();
    clock.advanceTo(Duration.ofSeconds(64));
    assertTrue(session.startingSlowly());
    assertEquals(LanguageServer.State.RELOADING, session.state());
    assertEquals("Starting slowly", edt(() -> engineState(settings)));
    ReviewScreenshotTest.shootEveryTheme(
        "r9-engine-settings-starting-slowly", settings, new Dimension(640, 420));
    return generation;
  }

  private static void verifyWaitingWorkspace(Workspace workspace) throws Exception {
    var view = workspace.view();
    edt(() -> {
      var banner = view.editorPanel();
      assertEquals("Keep waiting", assertButton(button(banner, "engine.keep-waiting")).getText());
      assertEquals("Stop engine", assertButton(button(banner, "language.disconnect")).getText());
      var preview = view.view3dPane();
      assertNull(button(preview, "language.disconnect"));
      assertNull(visibleNamed(preview, "previewUpdating"));
      assertEquals(
          "Engine is starting slowly",
          ((AbstractButton) visibleNamed(view.statusBar(), "engineStatus")).getText());
      return null;
    });
    ReviewScreenshotTest.shootEveryTheme("r8-engine-waiting", view, WINDOW);
    ReviewScreenshotTest.shootEveryTheme("r8-engine-waiting-compact", view, COMPACT);
    edt(() -> {
      var link = assertButton(button(view.view3dPane(), "engine.details"));
      assertEquals("Engine is starting slowly", link.getText());
      assertTrue(
          link.getWidth() >= link.getPreferredSize().width, "Compact preview clips the link");
      return null;
    });
  }

  private static void verifyReadyAfterNinetySeconds(
      Workspace workspace, Component settings, ManualEngineTimer clock, long generation)
      throws Exception {
    var session = workspace.session();
    var view = workspace.view();
    // Ninety seconds in, the same process can still finish starting without user action.
    clock.advanceTo(Duration.ofSeconds(90));
    assertTrue(session.startingSlowly());
    assertEquals(LanguageServer.State.RELOADING, session.state());
    assertEquals(generation, session.connectionGeneration());
    Files.createFile(workspace.site().resolve("release-initialize"));

    await(
        () ->
            session.designCurrent()
                && session.elements().stream().anyMatch(e -> e.name().equals("grade")),
        90);
    assertEquals(generation, session.connectionGeneration());
    assertFalse(session.startingSlowly());
    assertNull(edt(() -> button(view.editorPanel(), "engine.keep-waiting")));
    assertEquals("Ready", edt(() -> engineState(settings)));
    ReviewScreenshotTest.shootEveryTheme("r8-engine-ready", view, WINDOW);
    SwingUtilities.invokeAndWait(() -> view.run("language.disconnect"));
    await(() -> !session.connected(), 10);
    assertEquals("Stopped", edt(() -> engineState(settings)));
  }

  private Path slowProxy(Path ae) throws Exception {
    var encoded =
        Base64.getEncoder().encodeToString(ae.toString().getBytes(StandardCharsets.UTF_8));
    var proxy = temporary.resolve("ae");
    Files.writeString(
        proxy,
        """
        #!/usr/bin/env python3
        import base64, json, os, subprocess, sys, threading, time

        real = base64.b64decode("%s").decode("utf-8")
        args = sys.argv[1:]
        if "serve" not in args:
            os.execv(real, [real] + args)

        child = subprocess.Popen([real] + args, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        with open("r8-engine-pids", "w") as pids:
            pids.write(f"{os.getpid()} {child.pid}\\n")
        slow_ids = set()
        lock = threading.Lock()
        out = sys.stdout.buffer

        def frames(stream):
            while True:
                headers = {}
                while True:
                    line = stream.readline()
                    if not line:
                        return
                    line = line.strip()
                    if not line:
                        break
                    key, _, value = line.partition(b":")
                    headers[key.strip().lower()] = value.strip()
                yield stream.read(int(headers.get(b"content-length", b"0")))

        def frame(body):
            return b"Content-Length: %%d\\r\\n\\r\\n" %% len(body) + body

        def up():
            for body in frames(sys.stdin.buffer):
                message = json.loads(body)
                if isinstance(message, dict) and message.get("method") == "initialize":
                    with lock:
                        slow_ids.add(message.get("id"))
                child.stdin.write(frame(body))
                child.stdin.flush()
            child.stdin.close()

        def send(body):
            with lock:
                out.write(frame(body))
                out.flush()

        def release(body):
            while not os.path.exists("release-initialize"):
                time.sleep(0.05)
            send(body)

        def down():
            for body in frames(child.stdout):
                message = json.loads(body)
                with lock:
                    delay = isinstance(message, dict) and message.get("id") in slow_ids
                if delay:
                    threading.Thread(target=release, args=(body,), daemon=True).start()
                else:
                    send(body)

        threading.Thread(target=up, daemon=True).start()
        down()
        sys.exit(child.wait())
        """
            .formatted(encoded));
    Files.setPosixFilePermissions(proxy, PosixFilePermissions.fromString("rwx------"));
    return proxy;
  }

  private static String engineState(Component settings) {
    return ((JTextComponent) visibleNamed(settings, "engineSettingsState")).getText();
  }

  private void acknowledgeStart(Workspace workspace) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = workspace.view().editorPanel();
      assertButton(button(editor, "engine.keep-waiting")).doClick(0);
      assertNull(button(editor, "engine.keep-waiting"));
      assertNull(button(editor, "language.disconnect"));
      assertTrue(workspace.session().startingSlowly());
      assertEquals(
          "Engine is starting slowly",
          ((AbstractButton) visibleNamed(workspace.view().statusBar(), "engineStatus")).getText());
    });
    ReviewScreenshotTest.shoot("r8-engine-keep-waiting", Theme.DARK, workspace.view(), COMPACT);
  }

  private void stopEngine(Workspace stop, ManualEngineTimer clock) throws Exception {
    assertTrue(stop.session().startingSlowly());
    var processes = processes(stop);
    assertEquals(2, processes.size(), "Expected the proxy and real engine to be alive");
    var proxy = processes.getFirst();
    var engine = processes.getLast();
    assertTrue(proxy.isAlive());
    assertTrue(engine.isAlive());
    SwingUtilities.invokeAndWait(
        () -> assertButton(button(stop.view().editorPanel(), "language.disconnect")).doClick(0));
    // Past the kill Studio schedules for a stopped engine that has not exited.
    clock.advance(Duration.ofSeconds(3));
    await(() -> !proxy.isAlive() && !engine.isAlive(), 10);
    assertFalse(stop.session().connected());
    assertFalse(stop.session().startingSlowly());
    ReviewScreenshotTest.shoot("r8-engine-stopped", Theme.DARK, stop.view(), WINDOW);
  }

  private static void close(Workspace workspace, ManualEngineTimer clock) throws Exception {
    var processes =
        processes(workspace).stream()
            .flatMap(process -> Stream.concat(Stream.of(process), process.descendants()))
            .distinct()
            .toList();
    SwingUtilities.invokeAndWait(workspace.view()::dispose);
    clock.advance(Duration.ofSeconds(3));
    await(() -> processes.stream().noneMatch(ProcessHandle::isAlive), 10);
  }

  private static List<ProcessHandle> processes(Workspace workspace) throws Exception {
    var pids = workspace.site().resolve("r8-engine-pids");
    if (!Files.isRegularFile(pids)) return List.of();
    return Arrays.stream(Files.readString(pids).strip().split(" "))
        .map(Long::parseLong)
        .map(ProcessHandle::of)
        .flatMap(Optional::stream)
        .toList();
  }

  private Workspace open(Path fixture, Path engine, String name, ManualEngineTimer clock)
      throws Exception {
    var base = temporary.resolve(name);
    var site = base.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var state = base.resolve("state");
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var model = DemoSite.openLocal(site, clock.timers());
    var prefs = new StudioPreferences(state.resolve("preferences.properties"));
    prefs.setSiteTrust(model.root(), true);
    prefs.setEnginePath(engine);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(model, path -> {}, selection -> {}, null, prefs);
        });
    return new Workspace(view, (LanguageServerSession) model.lsp(), site);
  }

  private static AbstractButton assertButton(AbstractButton button) {
    assertNotNull(button);
    assertTrue(button.isEnabled(), button.getText());
    return button;
  }

  private static AbstractButton button(Component component, String action) {
    if (!component.isVisible()) return null;
    if (component instanceof AbstractButton button
        && action.equals(button.getClientProperty("studio.actionId"))) return button;
    if (component instanceof Container group) {
      for (var child : group.getComponents()) {
        var found = button(child, action);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Component visibleNamed(Component component, String name) {
    if (!component.isVisible()) return null;
    if (name.equals(component.getName())) return component;
    if (component instanceof Container group) {
      for (var child : group.getComponents()) {
        var found = visibleNamed(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void await(BooleanSupplier condition, int seconds) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() >= deadline) fail("Condition not reached in " + seconds + " seconds");
      Thread.sleep(25);
    }
  }
}
