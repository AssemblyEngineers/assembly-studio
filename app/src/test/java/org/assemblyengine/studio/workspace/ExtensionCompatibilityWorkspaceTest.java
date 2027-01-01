package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ExtensionFixtures;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtensionCompatibilityWorkspaceTest {
  @TempDir Path temporary;

  @Test
  void theWorkspaceChecksBeforeUsingSavedConsentAndCanRetryFromTheCommand() throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site")).toRealPath();
    var state = temporary.resolve("state");
    ExtensionUiFixture.rememberConsent(site, state);
    var model = DemoSite.openWorld(ExtensionFixtures.world(site));
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    var executable = Files.writeString(temporary.resolve("ae"), SERVER);
    assertTrue(executable.toFile().setExecutable(true));
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(new MutationRuns())
              .engine(WorkspaceEngine.fixed(new Engine(executable)))
              .build();
        });
    try {
      var session = onEdt(view::extensionSession);
      session.ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(session.loadedModules().isEmpty());
        var notice = (JTextComponent) ExtensionUiFixture.named(view, "extensionLoadNotice");
        assertEquals(
            "AE8006 Cannot read world.lock.\nRestore world.lock.",
            notice.getText(),
            () -> model.lsp().state() + " " + model.lsp().exit());
        assertNull(view.unavailableReason("extensions.retry"));
        view.run("extensions.retry");
      });
      awaitState(() -> session.loadedModules().size() == 1, "the preapproved module");
      assertNotNull(onEdt(() -> view.unavailableReason("extensions.retry")));
      assertNull(onEdt(() -> ExtensionUiFixture.named(view, "extensionLoadNotice")));
      var original = onEdt(() -> session.loadedModules().getFirst().context());
      var lock = site.resolve("world.lock");
      Files.writeString(lock, "\n", StandardOpenOption.APPEND);
      awaitState(
          () -> !session.availability().checking() && original.isClosed(),
          "the old part to close and the new lock to be checked");
      assertTrue(onEdt(() -> session.loadedModules().isEmpty()));
      assertNotNull(onEdt(() -> view.unavailableReason("extensions.retry")));
      Files.writeString(lock, "\n", StandardOpenOption.APPEND);
      awaitState(() -> session.loadedModules().size() == 1, "the replacement to start");
      assertNull(onEdt(() -> ExtensionUiFixture.named(view, "extensionLoadNotice")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static final String SERVER =
      """
      #!/usr/bin/env python3
      import hashlib, json, sys
      from pathlib import Path
      if sys.argv[1:] == ['world','inspect','--json']:
        print(json.dumps(dict(assemblies=[dict(bounds=dict(min=[0,0,0],max=[1,2,3]),
            name='bay',dimension='minecraft:overworld')],engine=dict(features=[],read=[2],write=[2]),
            features=[],kind='world',operation=None,path='world.ae',reason=None,settlement=None,world='hall'),
            sort_keys=True, separators=(',', ':')))
        sys.exit(0)
      assert sys.argv[1:] == ['serve']
      def send(result):
        data = json.dumps(dict(jsonrpc='2.0',id=message['id'],result=result)).encode()
        sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(data)).encode()+data)
        sys.stdout.buffer.flush()
      checks = 0
      while True:
        headers = {}
        while line := sys.stdin.buffer.readline():
          if line == b'\\r\\n': break
          key,value = line.decode().split(':',1)
          headers[key.lower()] = value.strip()
        if not line: sys.exit(0)
        message = json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
        method = message['method']
        if method == 'initialize': send(dict(capabilities=dict(positionEncoding='utf-16')))
        elif method == 'ae/components/compatibility':
          lock = hashlib.sha256(Path('world.lock').read_bytes()).hexdigest()
          assert message['params'] == dict(lock=lock)
          checks += 1
          if checks == 1:
            send(dict(state='unavailable',finding=dict(code='AE8006',
                message='Cannot read world.lock.',help='Restore world.lock.')))
          elif checks == 3:
            send(dict(state='refused',lock=lock,findings=[dict(code='AE8006',
                message='Incompatible releases.',help='Replace the components.')]))
          else: send(dict(state='compatible',lock=lock,blocked=[]))
        elif method == 'shutdown': send(None)
        elif method == 'exit': sys.exit(0)
      """;
}
