package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;

class ModuleToolActivationTest {
  @Test
  void aModuleRegistrationActivatesItsDeclaredWorkerToolAndOwnsCancellation() throws Exception {
    var worker = new RecordedWorker();
    var members = new WorkspaceClient(worker).members(PIECE.path(), PIECE.start()).join();
    try (var ui = onEdt(() -> new ToolPanelHarness(worker))) {
      awaitState(() -> !ui.panel.loading(), "module worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        var jobs = new AtomicBoolean();
        ui.panel.externalJobs(jobs::get, () -> null, () -> {});
        var registration = register(ui.panel, "fixture.test", "Reshape from module", ACTIVATE);
        assertActivationGuards(ui, worker, registration, members, jobs);
        assertTogglesWorker(ui, worker, registration, members);
        assertRegistrationOwnership(ui, worker, registration);
      });
    }
  }

  @Test
  void aBoundDrawingStartsWithPicksInsteadOfTogglingTheExistingSession() throws Exception {
    var worker = new RecordedWorker();
    var members = new WorkspaceClient(worker).members(PIECE.path(), PIECE.start()).join();
    try (var ui = onEdt(() -> new ToolPanelHarness(worker))) {
      awaitState(() -> !ui.panel.loading(), "module worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
        var registration = register(ui.panel, "fixture.test", "Reshape from module", ACTIVATE);
        registration.requestActivation();
        registration.requestActivation(Map.of("anchors", List.of("a", "b")));
        assertEquals(2, worker.count("ae/tool/begin"));
        assertEquals(1, worker.count("ae/tool/cancel"));
        assertEquals(1, worker.count("ae/tool/pick"));
        var session = ui.panel.session();
        assertNull(session.notice());
        assertEquals("anchors", session.picks().getFirst().name());
        assertEquals(List.of("a", "b"), session.picks().getFirst().elements());
        registration.close();
      });
    }
  }

  @Test
  void aModuleCannotStartItsToolWhileTheWindowHoldsTheCommand() throws Exception {
    var worker = new RecordedWorker();
    var members = new WorkspaceClient(worker).members(PIECE.path(), PIECE.start()).join();
    try (var ui = onEdt(() -> new ToolPanelHarness(worker))) {
      awaitState(() -> !ui.panel.loading(), "module worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
        var registration = register(ui.panel, "fixture.test", "Reshape from module", ACTIVATE);
        ui.actions.holdWhile(id -> ACTIVATE.equals(id) ? "Wait for the restore." : null);
        registration.requestActivation();
        assertEquals(0, worker.count("ae/tool/begin"));
        assertTrue(ui.messages.contains("Wait for the restore."), ui.messages.toString());
        ui.actions.holdWhile(id -> null);
        registration.requestActivation();
        assertEquals(1, worker.count("ae/tool/begin"));
        registration.close();
      });
    }
  }

  @Test
  void anEditFromAToolWithoutAResultLabelIsNamedByTheToolInHistory() throws Exception {
    var worker = new RecordedWorker();
    var members = new WorkspaceClient(worker).members(PIECE.path(), PIECE.start()).join();
    try (var ui = onEdt(() -> new ToolPanelHarness(worker))) {
      awaitState(() -> !ui.panel.loading(), "module worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
        var registration = register(ui.panel, "fixture.test", "Reshape from module", ACTIVATE);
        registration.requestActivation();
        assertEquals("Reshape from module", ui.panel.drawingHistoryName());
        registration.close();
      });
    }
  }

  @Test
  void aRefusedSwitchWhileAnotherToolIsActiveSaysWhy() throws Exception {
    var worker = new RecordedWorker();
    var members = new WorkspaceClient(worker).members(PIECE.path(), PIECE.start()).join();
    try (var ui = onEdt(() -> new ToolPanelHarness(worker))) {
      awaitState(() -> !ui.panel.loading(), "module worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
        var first = register(ui.panel, "fixture.test", "Reshape from module", ACTIVATE);
        var other = register(ui.panel, "fixture.other", "Reshape elsewhere", OTHER);
        first.requestActivation();
        assertTrue(
            ui.panel.session().tool() != null,
            "first: " + first.unavailableReason() + " " + ui.messages);
        other.requestActivation();
        assertTrue(
            ui.messages.contains("This component doesn’t provide this drawing tool."),
            "the refused press explains itself: " + ui.messages);
      });
    }
  }

  private static final String OTHER = "extension.fixture.other.action.reshape";
  private static final String ACTIVATE = "extension.fixture.test.action.reshape";
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));

  private static Viewport.ToolRegistration register(
      ToolPanel panel, String component, String name, String actionId) {
    return panel.registerAuthoringTool(
        component,
        new Viewport.Tool(
            "extension." + component + ".tool.reshape",
            name,
            "Change the selected shape.",
            "area",
            "reshape",
            actionId,
            Optional::empty,
            true));
  }

  private static void assertActivationGuards(
      ToolPanelHarness ui,
      RecordedWorker worker,
      Viewport.ToolRegistration registration,
      WorkspaceClient.Members members,
      AtomicBoolean externalJob) {
    assertTrue(
        ui.actions.has(ACTIVATE), "the module's activation is in the common action registry");
    assertEquals(
        "Create a design file to draw in.", registration.unavailableReason().orElseThrow());
    var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", PIECE.start());
    ui.panel.select(InspectorTestHooks.memberSelection(library, members, true));
    assertTrue(registration.unavailableReason().orElseThrow().contains("locked library"));
    registration.requestActivation();
    assertEquals(0, worker.count("ae/tool/begin"));
    ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
    externalJob.set(true);
    assertTrue(registration.unavailableReason().orElseThrow().contains("solve"));
    registration.requestActivation();
    assertEquals(0, worker.count("ae/tool/begin"));
    externalJob.set(false);
    assertTrue(registration.unavailableReason().isEmpty());
  }

  private static void assertTogglesWorker(
      ToolPanelHarness ui,
      RecordedWorker worker,
      Viewport.ToolRegistration registration,
      WorkspaceClient.Members members) {
    ui.actions.run(ACTIVATE);
    assertTrue(ui.panel.ownsActiveTool("fixture.test", "reshape"));
    assertTrue(ui.panel.command(ACTIVATE).active().getAsBoolean());
    assertEquals(
        List.of(
            Map.of(
                "path",
                "piece.ae",
                "start",
                Map.of("line", 0L, "character", 0L),
                "snapshot",
                members.retained().snapshot())),
        worker.beginTargets);
    registration.requestActivation();
    assertNull(ui.panel.session().tool(), "the active button ends its tool");
    assertEquals(1, worker.count("ae/tool/begin"), "one active worker session");
  }

  private static void assertRegistrationOwnership(
      ToolPanelHarness ui, RecordedWorker worker, Viewport.ToolRegistration registration) {
    var foreign =
        register(
            ui.panel,
            "other.component",
            "Foreign reshape",
            "extension.other.component.action.reshape");
    assertTrue(foreign.unavailableReason().isPresent());
    foreign.requestActivation();
    assertEquals(1, worker.count("ae/tool/begin"));
    foreign.close();
    registration.close();
    assertFalse(ui.actions.has(ACTIVATE));
    assertNull(ui.panel.session().session());
    assertEquals(1, worker.count("ae/tool/cancel"));
    registration.close();
    assertThrows(IllegalStateException.class, registration::requestActivation);
    assertEquals(1, worker.count("ae/tool/cancel"), "closing is idempotent");
  }

  private static final class RecordedWorker implements ServeChannel {
    private final RecordedServe recording =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings/api-tool-activation"));
    private final List<String> requests = new ArrayList<>();
    final List<Object> beginTargets = new ArrayList<>();
    private Map<String, Object> begun = Map.of();

    long count(String method) {
      return requests.stream().filter(method::equals).count();
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      requests.add(method);
      if (method.equals("ae/tool/begin")) {
        beginTargets.add(params.get("target"));
        return recording
            .request(method, params)
            .thenApply(reply -> {
              begun = Json.object(reply);
              return reply;
            });
      }
      if (method.equals("ae/tool/pick"))
        return CompletableFuture.completedFuture(acceptedPick(params));
      return recording.request(method, params);
    }

    // The recording stops at begin. Keep its handles, overlay and ranges, and let the worker
    // answer the pick with the submitted list in the declared field.
    private Object acceptedPick(Map<String, Object> params) {
      assertEquals(begun.get("session"), params.get("session"));
      var pick = new LinkedHashMap<>(Json.object(Json.array(begun.get("picks")).getFirst()));
      assertEquals(pick.get("name"), params.get("pick"));
      pick.put("elements", params.get("elements"));
      var state = new LinkedHashMap<>(begun);
      state.remove("session");
      state.put("picks", List.of(pick));
      return state;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return recording.notify(method, params, key);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return recording.subscribe(method, listener);
    }
  }
}
