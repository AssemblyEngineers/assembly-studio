package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.TestKitFormat;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class ExtensionSiteIsolationTest {
  private static final String COMPONENT = "fixture.test";
  private static final String OPEN_KIT = "extension.fixture.test.kit-open";
  private static final String PANE = "extension.fixture.test.status";
  private static final String SHOW_PANE = ExtensionPresentation.paneActionId(COMPONENT, "status");
  private static final String GREET = ExtensionPresentation.actionId(COMPONENT, "greet");
  private static final Path DESIGN = Path.of("site.ae");
  private static final String KIT = "stone.testkit";
  private static final String PAINTED_ROW = "leg . . . . . barrier";

  @TempDir Path temporary;
  private final List<WorkspaceView> workspaces = new ArrayList<>();
  private final MutationRuns mutations = new MutationRuns();
  private final LocalCommandRuns commands = new LocalCommandRuns(mutations.ownership());
  private final SessionOperations operations = new SessionOperations();

  @AfterEach
  void closeWorkspaces() throws Exception {
    SwingUtilities.invokeAndWait(() -> workspaces.reversed().forEach(WorkspaceView::dispose));
  }

  @Test
  void aChangedLockRetiresOnlyItsSiteWhileKitsAreDirtyAndJobsAreRunning() throws Exception {
    var changed = copySite("changed");
    var other = copySite("other");
    var state = temporary.resolve("state");
    ExtensionUiFixture.rememberConsent(changed, state);
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(changed, true);
    preferences.setSiteTrust(other, true);
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    var first = open(changed, preferences);
    var second = open(other, preferences);
    var firstJob = startJob(first);
    var secondJob = startJob(second);
    var firstKit = openKit(first.view());
    var secondKit = openKit(second.view());
    var firstEdit = editDesign(first, "First site draft");
    var secondEdit = editDesign(second, "Second site draft");
    var firstStatus = onEdt(() -> paneStatus(first.view()));
    var prompt = new AtomicReference<String>();
    onEdt(() -> {
      assertEquals("running", firstJob.current().state());
      assertEquals("running", secondJob.current().state());
      first
          .view()
          .kitPanes()
          .unsavedDecisionForTest(message -> {
            prompt.set(message);
            return 0;
          });
      return null;
    });
    hideAndReopenKit(first.view(), firstKit);

    Files.writeString(changed.resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
    awaitState(() -> loadNotice(first.view()) != null, "the changed lock notice");
    assertEquals(1L, request(first, "test/awaitCancellation"));
    awaitState(() -> !first.view().kitPanes().saving(), "the kit save on unload");
    assertNotNull(prompt.get(), "Studio must ask before closing the dirty kit");
    assertTrue(prompt.get().contains(KIT));
    assertTrue(Files.readString(changed.resolve(KIT)).contains(PAINTED_ROW));
    assertFalse(Files.readString(other.resolve(KIT)).contains(PAINTED_ROW));
    assertEquals("Studio module closed", onEdt(firstStatus::getText));
    assertIsolated(first, second, secondKit, secondJob);
    saveDesign(first, firstEdit);
    saveDesign(second, secondEdit);

    SwingUtilities.invokeAndWait(first.view()::dispose);
    var reopened = open(changed, preferences);
    SwingUtilities.invokeAndWait(() -> {
      reopened.view().run(SHOW_PANE);
      assertEquals("Studio module started", paneStatus(reopened.view()).getText());
      assertNull(loadNotice(reopened.view()));
    });
    assertEquals(0L, request(second, "test/finish"));
    awaitState(() -> secondJob.current().report().isPresent(), "the other site's job report");
    assertEquals("done", onEdt(() -> secondJob.current().state()));
  }

  private Path copySite(String name) throws Exception {
    var root = ExtensionUiFixture.copySite(temporary.resolve(name)).toRealPath();
    try (var kit =
        getClass()
            .getResourceAsStream(
                "/org/assemblyengine/studio/extensions/span-site/kits/stone.testkit")) {
      Files.copy(kit, root.resolve(KIT));
    }
    return root;
  }

  private OpenSite open(Path root, StudioPreferences preferences) throws Exception {
    var site = DemoSite.openLocal(root);
    var language = (LanguageServerSession) site.lsp();
    var view =
        onEdt(() -> {
          var workspace =
              WorkspaceView.of(site)
                  .onQuit(() -> {})
                  .preferences(preferences)
                  .mutationRuns(mutations)
                  .commandRuns(commands)
                  .operations(operations)
                  .engine(WorkspaceEngine.none())
                  .build();
          workspaces.add(workspace);
          return workspace;
        });
    onEdt(view::extensionSession).ready().get(10, TimeUnit.SECONDS);
    return new OpenSite(root, view, language);
  }

  private Jobs.OwnedJob startJob(OpenSite site) throws Exception {
    var recording =
        Path.of(
            System.getProperty("studio.root"), "fixtures/test-extension/recordings/observed.jsonl");
    site.language()
        .connect(List.of("python3", "-c", JOB_ADAPTER, recording.toString()), site.root());
    EngineWaits.awaitResponsive(site.language(), 5);
    var job =
        onEdt(() -> {
          assertTrue(
              EngineReadiness.accepts(site.language().state()),
              () ->
                  site.language()
                      .exit()
                      .map(LanguageServer.Exit::stderr)
                      .orElse(List.of())
                      .toString());
          var context = site.view().extensionSession().loadedModules().getFirst().context();
          // The packaged module has no kit codec. Publish the test codec on its actual context so
          // the kit and the job share the module lifetime managed by the workspace.
          context.kitFormat(new TestKitFormat());
          return context
              .jobs()
              .start(
                  new Jobs.Request(
                      "trace", Map.of("path", "piece.ae", "line", "0", "character", "0")));
        });
    SolvePreviewSteps.start(site.view());
    awaitState(() -> "running".equals(job.current().state()), "the job to start in " + site.root());
    return job;
  }

  private static KitEditor openKit(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(OPEN_KIT));
    awaitState(() -> !view.kitPanes().editors().isEmpty(), "the kit editor");
    return onEdt(() -> {
      var kit = view.kitPanes().editors().getFirst();
      kit.chooseFill("leg");
      kit.moveTo(0, 0);
      kit.paintCell();
      assertTrue(kit.changed());
      return kit;
    });
  }

  private static void hideAndReopenKit(WorkspaceView view, KitEditor kit) throws Exception {
    var pane =
        onEdt(() -> {
          var dock = view.dockHost();
          var id = dock.selectedDrawerPane();
          assertNotNull(id, "The open kit is in the drawer");
          assertTrue(dock.railPressed(view.extensionPanes().find(id)));
          assertNull(dock.selectedDrawerPane());
          view.run(OPEN_KIT);
          return id;
        });
    awaitState(() -> pane.equals(view.dockHost().selectedDrawerPane()), "the reopened kit pane");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(kit), view.kitPanes().editors());
      assertTrue(kit.changed());
    });
  }

  private static void assertIsolated(
      OpenSite first, OpenSite second, KitEditor otherKit, Jobs.OwnedJob otherJob)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = first.view();
      assertTrue(loadNotice(view).getText().contains("Close and reopen the site"));
      assertFalse(view.siteActions().has(SHOW_PANE));
      assertFalse(view.siteActions().has(GREET));
      assertFalse(view.siteActions().has(OPEN_KIT));
      assertNull(view.extensionPanes().find(PANE));
      assertTrue(view.kitPanes().editors().isEmpty());

      var other = second.view();
      assertNull(loadNotice(other));
      assertEquals(List.of(otherKit), other.kitPanes().editors());
      assertTrue(otherKit.changed());
      other.run(SHOW_PANE);
      other.run(GREET);
      assertEquals("Action invoked 1", paneStatus(other).getText());
      assertEquals("running", otherJob.current().state());
    });
  }

  private static String editDesign(OpenSite site, String comment) throws Exception {
    var editor = site.view().editorPanel();
    awaitState(() -> DESIGN.equals(editor.currentFile()) && !editor.isBusy(), "the design editor");
    return onEdt(() -> {
      var text = ExtensionUiFixture.currentEditor(editor);
      text.append("\n# " + comment + "\n");
      return text.getText();
    });
  }

  private static void saveDesign(OpenSite site, String expected) throws Exception {
    var view = site.view();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(expected, ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      assertNull(view.unavailableReason("file.save"));
      view.run("file.save");
    });
    awaitState(() -> !view.editorPanel().hasUnsavedDesignFiles(), "the saved design file");
    assertEquals(expected, Files.readString(site.root().resolve(DESIGN)));
  }

  private static JLabel paneStatus(WorkspaceView view) {
    var pane = view.extensionPanes().find(PANE);
    assertNotNull(pane);
    var status = (JLabel) ExtensionUiFixture.named(pane.component(), "fixture.test.status");
    assertNotNull(status);
    return status;
  }

  private static JTextComponent loadNotice(WorkspaceView view) {
    return (JTextComponent) ExtensionUiFixture.named(view, "extensionLoadNotice");
  }

  private static Object request(OpenSite site, String method) throws Exception {
    return site.language().request(method, Map.of()).get(5, TimeUnit.SECONDS);
  }

  private record OpenSite(Path root, WorkspaceView view, LanguageServerSession language) {}

  // Each connection uses the same job ID, as two copies of the same saved inputs can do.
  // The adapter only speaks over stdio. The test controls when each result can arrive.
  private static final String JOB_ADAPTER =
      """
      import json, sys

      def reply(id, result):
          body = json.dumps(dict(jsonrpc='2.0', id=id, result=result)).encode()
          sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n' % len(body)).encode() + body)
          sys.stdout.buffer.flush()

      def receive():
          size = None
          while (line := sys.stdin.buffer.readline()).strip():
              if line.lower().startswith(b'content-length:'):
                  size = int(line.split(b':')[1])
          return None if size is None else json.loads(sys.stdin.buffer.read(size))

      with open(sys.argv[1]) as recording:
          replies = {entry['method']: entry['result'] for entry in map(json.loads, recording)
                     if entry.get('method') in ('ae/job/list', 'ae/workspace/members', 'ae/tool/list')}
      job = 'a' * 64
      outcome = None
      result_id = cancellation_id = None
      cancellations = 0
      while (message := receive()) is not None:
          method, id = message.get('method'), message.get('id')
          if method == 'exit':
              break
          if id is None or method is None:
              continue
          result = replies.get(method)
          if method == 'initialize':
              serve = dict(namespaces=['job', 'tool', 'workspace'], protocol=1)
              result = dict(capabilities=dict(positionEncoding='utf-16',
                            experimental=dict(ae=dict(protocol=1, serve=serve))))
          elif method == 'ae/setContext':
              result = dict(generation=1, snapshot=None, registry=None)
          elif method == 'ae/elements':
              result = dict(elements=[], versions={}, stale=True, snapshot=None)
          elif method == 'ae/job/start':
              assert message['params']['component'] == 'fixture.test'
              assert message['params']['solver'] == 'trace'
              result = dict(job=job, directory='.ae/jobs/' + job + '/')
          elif method == 'ae/job/result':
              result_id = id
              id = None
          elif method == 'ae/job/cancel':
              assert message['params'] == dict(job=job)
              cancellations += 1
              outcome = 'cancelled'
          elif method == 'test/awaitCancellation':
              cancellation_id = id
              id = None
          elif method == 'test/finish':
              outcome = outcome or 'done'
              result = cancellations
          if id is not None:
              reply(id, result)
          if cancellations and cancellation_id is not None:
              reply(cancellation_id, cancellations)
              cancellation_id = None
          if outcome and result_id is not None:
              result = dict(job=job, outcome=outcome, files=[],
                            report=dict(summary='Trace finished', stops=[]), edit=None)
              if outcome == 'done':
                  result['refused'] = dict(reason='content_modified')
              reply(result_id, result)
              result_id = None
      """;
}
