package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JList;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.extensions.TestModuleServices;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.drawing.ToolPanelHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModuleToolPicksTest {
  @TempDir Path root;
  private static final Dimension SIZE = new Dimension(800, 760);
  private static final List<String> PAIR = List.of("west", "east");

  @Test
  void aModuleStartsTheSameEditableDrawingFromAPickableAndItsKeyboardEntry() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      var module = onEdt(() -> new Module(ui, root));
      SwingUtilities.invokeAndWait(() -> {
        ui.view.moveTo(new Camera(0, 0, 0, Math.PI, 0, 20));
        ui.view.setSize(SIZE);
        View3dPaneTest.layoutAfresh(ui.view);
      });
      SwingUtilities.invokeAndWait(() -> {
        paint(ui);
        ui.view.click(SIZE.width / 2, SIZE.height / 2);
        assertEquals(PAIR, filled(ui).getFirst());
        ui.run("tools.pick");
        paint(ui);
      });
      ReviewScreenshotTest.shoot("initial-picks", Theme.DARK, ui.view, SIZE);
      SwingUtilities.invokeAndWait(() -> {
        var list = pickList(ui.view);
        assertNotNull(list);
        assertEquals(
            PAIR, List.of(list.getModel().getElementAt(0), list.getModel().getElementAt(1)));
        list.setSelectedIndex(0);
        ui.run("tools.pick-remove");
        ui.run("tools.pick");
        assertEquals(List.of("east"), filled(ui).getFirst());
        ui.panel.session().cancel();
        paint(ui);
        var picker = OverlayControls.picker(ui.view.overlayPicks());
        var search = picker.search();
        var enter = search.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
        search.getActionMap().get(enter).actionPerformed(null);
        assertEquals(PAIR, filled(ui).getFirst());
        assertEquals(2, worker.starts);
        module.close();
      });
    }
  }

  @Test
  void theRequestSnapshotsEveryFieldAndWaitsForEachAcceptanceInOrder() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        var picks = new LinkedHashMap<String, List<String>>();
        var first = new ArrayList<>(PAIR);
        picks.put("middle", first);
        picks.put("end", List.of("south", "north"));
        picks.put("start", List.of("outer", "inner"));
        worker.opening = new CompletableFuture<>();
        worker.answer = new CompletableFuture<>();
        var answer = worker.answer;
        module.tool.requestActivation(picks);
        picks.clear();
        first.clear();
        assertEquals(List.of(), worker.calls);
        worker.opening.complete(worker.begun());
        assertEquals(List.of("middle"), worker.calls);
        assertTrue(ui.panel.session().busy());
        module.tool.requestActivation(Map.of());
        assertEquals(1, worker.starts);
        answer.complete(worker.state());
        assertEquals(List.of("middle", "end", "start"), worker.calls);
        assertEquals(
            List.of(List.of("outer", "inner"), PAIR, List.of("south", "north")), filled(ui));
        module.close();
      });
    }
  }

  @Test
  void theFirstRefusalStopsSubmissionAndKeepsTheSameStateAndWordsAsAHandPick() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        for (var bad : List.of(List.of("gone"), List.of("wrong"), List.of("a", "b", "c"))) {
          var picks = new LinkedHashMap<String, List<String>>();
          picks.put("start", PAIR);
          picks.put("middle", bad);
          picks.put("end", PAIR);
          worker.calls.clear();
          module.tool.requestActivation(picks);
          var session = ui.panel.session();
          assertNotNull(session.session());
          assertEquals(List.of(PAIR, List.of(), List.of()), filled(ui));
          assertEquals(
              bad.size() > 2 ? List.of("start") : List.of("start", "middle"), worker.calls);
          var notice = session.notice().text();
          session.pick("middle", bad);
          assertEquals(notice, session.notice().text());
          assertEquals(List.of(PAIR, List.of(), List.of()), filled(ui));
        }
        module.close();
      });
    }
  }

  @Test
  void aCanceledRequestCannotFillTheNextSessionEvenWithTheSameToolAndWorkerId() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        worker.answer = new CompletableFuture<>();
        var late = worker.answer;
        module.tool.requestActivation(Map.of("start", PAIR, "end", PAIR));
        var oldState = worker.state();
        module.tool.requestActivation();
        assertNull(ui.panel.session().session());
        module.tool.requestActivation(Map.of("middle", PAIR));
        late.complete(oldState);
        assertEquals(2, worker.calls.size());
        assertEquals(List.of(List.of(), PAIR, List.of()), filled(ui));
        module.close();
      });
    }
  }

  @Test
  void aCanceledStartCannotSubmitItsPicksWhenTheWorkerFinallyAnswers() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        var first = new CompletableFuture<Object>();
        worker.opening = first;
        module.tool.requestActivation(Map.of("start", PAIR));
        module.tool.requestActivation();
        worker.opening = null;
        module.tool.requestActivation(Map.of("end", PAIR));
        assertEquals(1, worker.starts);
        first.complete(worker.begun());
        assertEquals(2, worker.starts);
        assertEquals(List.of("end"), worker.calls);
        assertEquals(List.of(List.of(), List.of(), PAIR), filled(ui));
        module.close();
      });
    }
  }

  @Test
  void aFreshRequestReplacesAStoppedWorkersHeldDraft() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        var session = ui.panel.session();
        module.tool.requestActivation(Map.of());
        session.addCell(new Point(1, 2, 3));
        session.connectionChanged("The connection changed.");
        assertTrue(session.canRetry());
        assertEquals(List.of(new Point(1, 2, 3)), session.drawing());
        module.tool.requestActivation(Map.of("start", PAIR));
        assertTrue(session.drawing().isEmpty());
        assertEquals(PAIR, filled(ui).getFirst());
        module.close();
      });
    }
  }

  @Test
  void aRefusedSwitchDoesNotEndTheDrawingAndAChangeDuringCancellationStopsTheNewStart()
      throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      SwingUtilities.invokeAndWait(() -> {
        var module = new Module(ui, root);
        var jobs = new java.util.concurrent.atomic.AtomicBoolean();
        ui.panel.externalJobs(jobs::get, () -> null, () -> {});
        module.tool.requestActivation(Map.of("start", PAIR));
        jobs.set(true);
        module.tool.requestActivation(Map.of("middle", PAIR));
        assertEquals(PAIR, filled(ui).getFirst());
        assertEquals(1, worker.starts);
        jobs.set(false);
        worker.cancelling = new CompletableFuture<>();
        module.tool.requestActivation(Map.of("middle", PAIR));
        module.blocked = true;
        worker.cancelling.complete(null);
        assertNull(ui.panel.session().session());
        assertEquals(1, worker.starts);
        assertEquals(List.of("start"), worker.calls);
        module.close();
      });
    }
  }

  @Test
  void anUnavailableRestartPreservesTheDraftAndAnEmptyMapRestartsIt() throws Exception {
    var worker = new Worker();
    try (var ui = open(worker)) {
      var module = onEdt(() -> new Module(ui, root));
      assertThrows(IllegalStateException.class, () -> module.tool.requestActivation(Map.of()));
      SwingUtilities.invokeAndWait(() -> {
        module.tool.requestActivation(Map.of("start", PAIR));
        module.blocked = true;
        module.tool.requestActivation(Map.of());
        assertEquals(1, worker.starts);
        assertEquals(PAIR, filled(ui).getFirst());
        assertTrue(ui.messages.contains("Wait for the next design."));
        module.blocked = false;
        assertThrows(NullPointerException.class, () -> module.tool.requestActivation(null));
        assertThrows(
            NullPointerException.class,
            () ->
                module.tool.requestActivation(
                    Map.of("start", java.util.Arrays.asList("first", null))));
        assertEquals(1, worker.starts);
        module.tool.requestActivation(Map.of());
        assertEquals(2, worker.starts);
        assertTrue(filled(ui).stream().allMatch(List::isEmpty));
        ui.run("extension.test.module.action.draw");
        assertNull(ui.panel.session().session());
        module.close();
        assertThrows(IllegalStateException.class, () -> module.tool.requestActivation(Map.of()));
      });
    }
  }

  private static ToolPanelHarness open(Worker worker) throws Exception {
    var ui = onEdt(() -> new ToolPanelHarness(worker));
    awaitState(() -> !ui.panel.loading(), "tool catalog");
    SwingUtilities.invokeAndWait(() -> ui.panel.activeFile(() -> "design.ae"));
    return ui;
  }

  private static List<List<String>> filled(ToolPanelHarness ui) {
    return ui.panel.session().picks().stream().map(ToolClient.PickState::elements).toList();
  }

  private static void paint(ToolPanelHarness ui) {
    ReviewScreenshotTest.capture(ui.view, SIZE, () -> {});
  }

  private static JList<?> pickList(java.awt.Container panel) {
    for (var child : panel.getComponents()) {
      if (child instanceof JList<?> list
          && "Selected elements, in order".equals(list.getAccessibleContext().getAccessibleName()))
        return list;
      if (child instanceof java.awt.Container inner) {
        var found = pickList(inner);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static final class Module implements StudioModule {
    final ToolPanelHarness ui;
    final ModuleContext context;
    Viewport.ToolRegistration tool;
    boolean blocked;

    Module(ToolPanelHarness ui, Path root) {
      this.ui = ui;
      context =
          TestModuleServices.withTools(
              root, declaration -> ui.panel.registerAuthoringTool("test.module", declaration));
      start(context);
    }

    @Override
    public void start(StudioContext context) {
      tool =
          context.tool(
              new Viewport.Tool(
                  "draw",
                  "Connect",
                  "Choose the elements to connect.",
                  "area",
                  "connect",
                  "draw",
                  () -> blocked ? Optional.of("Wait for the next design.") : Optional.empty(),
                  true));
      var item =
          new Viewport.Pickable(
              List.of(
                  new Viewport.Line(
                      new Workspace.Point(-3, 0, 0),
                      new Workspace.Point(3, 0, 0),
                      "accent",
                      "stroke-selection",
                      Viewport.LineStyle.SOLID)),
              "Connect these elements",
              () -> tool.requestActivation(Map.of("start", PAIR)));
      context.overlay("guide", () -> new Viewport.Overlay(List.of(item)));
      ui.view.moduleOverlay(
          "test.module", 0, "guide", this.context.overlays().get("guide"), Runnable::run);
    }

    @Override
    public void close() {
      context.close();
    }
  }

  /// A worker that gives back the session's current state on each accepted pick. It deliberately
  /// reuses the session ID so a late answer can only be rejected by its ownership.
  private static final class Worker implements ServeChannel {
    final List<String> calls = new ArrayList<>();
    final Map<String, Object> selections = new LinkedHashMap<>();
    CompletableFuture<Object> opening;
    CompletableFuture<Object> answer;
    CompletableFuture<Object> cancelling = CompletableFuture.completedFuture(null);
    int starts;

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/tool/list" ->
            CompletableFuture.completedFuture(
                Map.of(
                    "tools",
                    List.of(
                        Map.of(
                            "component",
                            "test.module",
                            "name",
                            "connect",
                            "kinds",
                            List.of("shape"),
                            "handles",
                            List.of(),
                            "gesture",
                            Map.of("type", "box"),
                            "picks",
                            fields(false),
                            "ranges",
                            List.of()))));
        case "ae/tool/scratch" -> {
          starts++;
          selections.clear();
          yield opening == null ? CompletableFuture.completedFuture(begun()) : opening;
        }
        case "ae/tool/pick" -> pick(params);
        case "ae/tool/cancel" -> cancelling;
        default -> throw new AssertionError(method);
      };
    }

    private CompletableFuture<Object> pick(Map<String, Object> params) {
      String field = (String) params.get("pick");
      calls.add(field);
      var elements = params.get("elements");
      if (elements.equals(List.of("gone")))
        return CompletableFuture.failedFuture(
            ServeError.of(-32602, "Unknown element", Map.of("element", "gone")));
      if (elements.equals(List.of("wrong")))
        return CompletableFuture.failedFuture(
            ServeError.of(-32602, "Wrong kind", Map.of("element", "wrong", "kind", "other")));
      selections.put(field, elements);
      if (answer == null) return CompletableFuture.completedFuture(state());
      var pending = answer;
      answer = null;
      return pending;
    }

    private List<Map<String, Object>> fields(boolean includeElements) {
      return List.of("start", "middle", "end").stream()
          .map(name -> {
            var field = new LinkedHashMap<String, Object>();
            field.put("name", name);
            field.put("min", 1L);
            field.put("max", 2L);
            field.put("kinds", List.of("shape"));
            if (includeElements) field.put("elements", selections.getOrDefault(name, List.of()));
            return Map.copyOf(field);
          })
          .toList();
    }

    private Object begun() {
      var begun = new LinkedHashMap<>(state());
      begun.put("session", "1");
      return begun;
    }

    private Map<String, Object> state() {
      return Map.of(
          "handles", List.of(), "overlay", List.of(), "picks", fields(true), "ranges", List.of());
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return true;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
