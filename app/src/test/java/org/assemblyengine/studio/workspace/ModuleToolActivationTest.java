package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

class ModuleToolActivationTest {
  @Test
  void aModuleRegistrationActivatesItsDeclaredWorkerToolAndOwnsCancellation() throws Exception {
    var recording =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings/api-tool-activation"));
    var requests = new ArrayList<String>();
    var beginTargets = new ArrayList<Object>();
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            requests.add(method);
            if (method.equals("ae/tool/begin")) beginTargets.add(params.get("target"));
            return recording.request(method, params);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object key) {
            return recording.notify(method, params, key);
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return recording.subscribe(method, listener);
          }
        };
    var members =
        new WorkspaceClient(channel).members("piece.ae", new WorkspaceEdit.Position(0, 0)).join();
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var registration = new Viewport.ToolRegistration[1];
    var actions = new SiteActions();
    var externalJob = new AtomicBoolean();
    String actionId = "extension.fixture.test.action.reshape";
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {
            if (id.equals("scene.mode-3d")) view[0].setMode(ViewMode.SCENE);
            else if (actions.has(id)) actions.run(id);
            else panel[0].run(id);
          }

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String message) {}

          @Override
          public SiteActions siteActions() {
            return actions;
          }

          @Override
          public String unavailableReason(String id) {
            return actions.has(id) ? actions.unavailableReason(id) : panel[0].unavailableReason(id);
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new View3dPane(new SwitchingScene(null), message -> {});
      panel[0] =
          new ToolPanel(
              language(),
              channel,
              actions,
              context,
              view[0],
              path -> "initial source",
              (edit, done) -> done.accept(null));
      panel[0].externalJobs(externalJob::get, () -> {});
      registration[0] =
          panel[0].registerAuthoringTool(
              "fixture.test",
              new Viewport.Tool(
                  "extension.fixture.test.tool.reshape",
                  "Reshape from module",
                  "Change the selected shape.",
                  "area",
                  "reshape",
                  actionId,
                  java.util.Optional::empty,
                  true));
    });
    SwingUtilities.invokeAndWait(() -> {});
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(
            actions.has(actionId), "the module's activation is in the common action registry");
        assertEquals(
            "Create a design file to draw in.", registration[0].unavailableReason().orElseThrow());
        var target =
            new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
        var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", target.start());
        panel[0].select(new ElementInspector.MemberSelection(library, members, true));
        assertTrue(registration[0].unavailableReason().orElseThrow().contains("locked library"));
        registration[0].requestActivation();
        assertFalse(requests.contains("ae/tool/begin"));
        panel[0].select(new ElementInspector.MemberSelection(target, members, false));
        externalJob.set(true);
        assertTrue(registration[0].unavailableReason().orElseThrow().contains("job"));
        registration[0].requestActivation();
        assertFalse(requests.contains("ae/tool/begin"));
        externalJob.set(false);
        assertTrue(registration[0].unavailableReason().isEmpty());
        actions.run(actionId);
        assertTrue(panel[0].ownsActiveTool("fixture.test", "reshape"));
        assertTrue(panel[0].command(actionId).active().getAsBoolean());
        assertEquals(
            List.of(
                Map.of(
                    "path",
                    "piece.ae",
                    "start",
                    Map.of("line", 0L, "character", 0L),
                    "snapshot",
                    members.retained().snapshot())),
            beginTargets);
        registration[0].requestActivation();
        assertNull(panel[0].session().tool(), "the active button ends its tool");
        assertEquals(
            1,
            requests.stream().filter("ae/tool/begin"::equals).count(),
            "one active worker session");
        var foreign =
            panel[0].registerAuthoringTool(
                "other.component",
                new Viewport.Tool(
                    "extension.other.component.tool.reshape",
                    "Foreign reshape",
                    "Change the selected shape.",
                    "area",
                    "reshape",
                    "extension.other.component.action.reshape",
                    java.util.Optional::empty,
                    true));
        assertTrue(foreign.unavailableReason().isPresent());
        foreign.requestActivation();
        assertEquals(1, requests.stream().filter("ae/tool/begin"::equals).count());
        foreign.close();
        registration[0].close();
        assertFalse(actions.has(actionId));
        assertNull(panel[0].session().session());
        assertEquals(1, requests.stream().filter("ae/tool/cancel"::equals).count());
        registration[0].close();
        assertThrows(IllegalStateException.class, registration[0]::requestActivation);
        assertEquals(
            1, requests.stream().filter("ae/tool/cancel"::equals).count(), "closing is idempotent");
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
  }

  private static LanguageServer language() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("state")) return LanguageServer.State.READY;
              if (method.getName().equals("connectionGeneration")) return 1L;
              if (method.getName().equals("fileVersions")
                  || method.getName().equals("elementVersions")) return Map.of();
              if (method.getName().equals("elementsSnapshot")) return Optional.empty();
              if (method.getName().equals("elementsStale")
                  || method.getName().equals("checkingDesign")) return false;
              if (method.getName().equals("onChange")) return (Runnable) () -> {};
              return null;
            });
  }
}
