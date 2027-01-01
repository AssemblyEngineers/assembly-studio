package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;

/// A drawing with no worker handles is kept directly in the editor, not a review or a dialog.
class ToolDrawingFlowTest {
  private static final String PAD =
      "earthwork earthwork_1 {\n  areas = [{ box = { min = [0,0,0] max = [1,1,1] } }]\n}\n";
  private static final Map<String, Object> EDIT =
      Map.of(
          "documentChanges",
          List.of(
              Map.of(
                  "textDocument",
                  Map.of("uri", "file:///site/pad.ae", "version", 3L),
                  "edits",
                  List.of(
                      Map.of(
                          "range",
                          Map.of(
                              "start", Map.of("line", 3L, "character", 0L),
                              "end", Map.of("line", 3L, "character", 0L)),
                          "newText",
                          "earthwork earthwork_2 {\n  areas = [{ box = { min = [2,-63,2] max = [5,-60,5] }"
                              + " }]\n}\n")))));

  private record Request(String method, Map<String, Object> params) {}

  @Test
  void aLegacyScratchFinishedByPickingKeepsTheCurrentSelection() throws Exception {
    var worker = new DrawingWorker();
    worker.pickOnly = true;
    var source = new DrawingSource();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, source))) {
      awaitState(() -> !ui.panel.loading(), "drawing tool catalog");
      SwingUtilities.invokeAndWait(() -> {
        source.attach(ui.panel);
        var selection = new ElementSelection();
        ui.panel.workspaceSelection(selection);
        ui.panel.onSelectElement((element, position) -> selection.select(element.id()));
        var events = new ArrayList<Viewport.Finished>();
        var tool = startArea(ui, worker, source, events);
        selection.select("earthwork_1", Path.of("pad.ae"));
        var session = ui.panel.session();
        session.pick("target", List.of("earthwork_1"));
        assertEquals(List.of("earthwork_1"), session.picks().getFirst().elements());
        session.commit();
        assertEquals(1, source.applied.size());
        assertEquals("earthwork_1", selection.current());
        assertEquals("earthwork_1", events.getFirst().after().elements().getFirst().id());
        tool.close();
      });
    }
  }

  @Test
  void numberedHeightEditsInTheCoordinateFieldKeepThePointChoiceThroughInsertion()
      throws Exception {
    var worker = new DrawingWorker();
    worker.sequence = true;
    var source = new DrawingSource();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, source))) {
      awaitState(() -> !ui.panel.loading(), "drawing tool catalog");
      SwingUtilities.invokeAndWait(() -> {
        source.attach(ui.panel);
        var tool = startArea(ui, worker, source, new ArrayList<>());
        var session = ui.panel.session();
        for (String input : List.of("4 7 0", "4 7 0", "2 Y 7.1", "insert 1 3 6 0", "remove 2")) {
          ui.panel.run("tools.draw");
          var field = field(ui.view, "Drawing point X, Y, Z in blocks");
          field.setText(input);
          field.postActionEvent();
        }
        assertEquals(List.of(new Point(3, 6, 0), new Point(4, 7, 0)), session.drawing());
        ui.panel.run("tools.commit");
        var gesture = worker.requests.getLast();
        assertEquals("ae/tool/gesture", gesture.method());
        assertEquals(
            Map.of(
                "type",
                "sequence",
                "points",
                List.of(List.of(3L, 6L, 0L), List.of(4L, 7L, 0L)),
                "explicitHeights",
                List.of(1L)),
            gesture.params().get("gesture"));
        ui.panel.run("tools.draw");
        var field = field(ui.view, "Drawing point X, Y, Z in blocks");
        field.setText("move 2 4 8 0");
        field.postActionEvent();
        assertEquals(new Point(4, 8, 0), session.drawing().getLast());
        tool.close();
      });
    }
  }

  @Test
  void aCornerTypedInTheCoordinateFieldIsTheBottomOfASizedBox() throws Exception {
    var worker = new DrawingWorker();
    var source = new DrawingSource();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, source))) {
      awaitState(() -> !ui.panel.loading(), "box worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        source.attach(ui.panel);
        var tool = startArea(ui, worker, source, new ArrayList<>());
        var session = ui.panel.session();
        ui.panel.layer().siteBounds(new Span(new Point(0, -64, 0), new Point(15, 0, 15)));
        ui.panel.run("tools.draw");
        var field = field(ui.view, "Drawing point X, Y, Z in blocks");
        field.setText("2,-40,2");
        field.postActionEvent();
        assertTrue(session.setBoxDimensions(4, 4));
        assertEquals(-40, session.drawing().getFirst().y());
        tool.close();
      });
    }
  }

  @Test
  void enterKeepsTheDrawingAfterAWorkerRefusalAndRebasesOntoChangedText() throws Exception {
    var worker = new DrawingWorker();
    var source = new DrawingSource();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, source))) {
      awaitState(() -> !ui.panel.loading(), "area worker catalog");
      SwingUtilities.invokeAndWait(() -> {
        source.attach(ui.panel);
        var events = new ArrayList<Viewport.Finished>();
        var area = startArea(ui, worker, source, events);
        var finish = button(ui.view, "Add area");
        assertTypedCorners(ui, worker, source, finish);
        assertHeightValidation(ui, finish);
        assertGestureRefusalKeepsDraft(ui, worker, source);
        assertRetryKeepsUnsavedText(ui, worker, source, events);
        assertAppendReportsNewRow(ui, worker, source, area);
        area.close();
        assertPointsOnlyDiscardsEdit(ui, source, events);
      });
    }
  }

  private static Viewport.ToolRegistration startArea(
      ToolPanelHarness ui,
      DrawingWorker worker,
      DrawingSource source,
      List<Viewport.Finished> events) {
    var registration =
        ui.panel.registerAuthoringTool(
            "earthworks",
            new Viewport.Tool(
                "area",
                "Grade area",
                "Mark the ground to reshape.",
                "area",
                "grade_area",
                "earthworks.grade",
                Optional::empty,
                true,
                "Add area"));
    assertEquals(Optional.of("Create a design file to draw in."), registration.unavailableReason());
    source.files.add(Path.of("pad.ae"));
    assertTrue(registration.unavailableReason().isEmpty());
    registration.listenFinished(events::add);
    ui.actions.run("earthworks.grade");
    assertEquals("earthwork_2", worker.requests.getLast().params().get("name"));
    assertEquals("pad.ae", worker.requests.getLast().params().get("path"));
    return registration;
  }

  private static void assertTypedCorners(
      ToolPanelHarness ui, DrawingWorker worker, DrawingSource source, JButton finish) {
    var session = ui.panel.session();
    ui.panel.layer().siteBounds(new Span(new Point(0, -64, 0), new Point(15, 0, 15)));
    BlockedButtons.assertInert(finish);
    ui.panel.run("tools.draw");
    var invalid = field(ui.view, "Drawing point X, Y, Z in blocks");
    invalid.setText("111,-63,2");
    String outside = "X 111 is outside the site, 0 to 15.";
    assertEquals(outside, invalid.getAccessibleContext().getAccessibleDescription());
    int before = worker.requests.size();
    invalid.postActionEvent();
    assertEquals(before, worker.requests.size());
    assertTrue(session.drawing().isEmpty());
    assertEquals("Place point", button(ui.view, "Place point").getText());
    for (String xyz : List.of("2,-63,2", "5,-60,5")) {
      ui.panel.run("tools.draw");
      var field = field(ui.view, "Drawing point X, Y, Z in blocks");
      field.setText(xyz);
      field.postActionEvent();
    }
    assertTrue(source.dialogs.isEmpty());
    assertTrue(Buttons.acts(finish), "A typed corner is not itself the finish action");
    assertTrue(finish.getToolTipText().contains("Writes to this design file."));
    assertTrue(
        finish
            .getAccessibleContext()
            .getAccessibleDescription()
            .contains("Writes to this design file."));
  }

  private static void assertHeightValidation(ToolPanelHarness ui, JButton finish) {
    var session = ui.panel.session();
    ui.panel.run("tools.draw");
    var height = field(ui.view, "Y in blocks");
    assertEquals("Set height", button(ui.view, "Set height").getText());
    height.setText("1");
    assertFalse(Buttons.acts(finish), "An unsubmitted coordinate must not be discarded");
    height.postActionEvent();
    assertEquals(
        "Y 1 is outside the site, -64 to 0.",
        height.getAccessibleContext().getAccessibleDescription());
    assertEquals(-60, session.drawing().getLast().y());
    height.setText("-60");
    height.postActionEvent();
    assertTrue(Buttons.acts(finish));
  }

  private static void assertGestureRefusalKeepsDraft(
      ToolPanelHarness ui, DrawingWorker worker, DrawingSource source) {
    var session = ui.panel.session();
    MenuBars.dispatch(ui, "tools.commit");
    var gesture = worker.requests.getLast();
    assertEquals("ae/tool/gesture", gesture.method());
    assertEquals(
        Map.of(
            "session",
            "1",
            "gesture",
            Map.of("type", "box", "first", List.of(2L, -63L, 2L), "second", List.of(5L, -60L, 5L))),
        gesture.params());
    assertTrue(session.notice().details().contains("Input refused"));
    assertFalse(session.drawingError().contains("Input refused"));
    assertEquals(List.of(DRAWN.min(), DRAWN.max()), session.drawing());
    assertEquals(PAD, source.text);
    assertTrue(source.applied.isEmpty(), "refusing the gesture must leave the design untouched");
  }

  private static void assertRetryKeepsUnsavedText(
      ToolPanelHarness ui,
      DrawingWorker worker,
      DrawingSource source,
      List<Viewport.Finished> events) {
    var session = ui.panel.session();
    String unsaved = "# Unsaved edit\n";
    source.text = PAD + unsaved;
    MenuBars.dispatch(ui, "tools.commit");
    assertEquals(
        2, worker.requests.stream().filter(r -> r.method().equals("ae/tool/scratch")).count());
    assertEquals(
        2, worker.requests.stream().filter(r -> r.method().equals("ae/tool/gesture")).count());
    assertEquals(1, events.size());
    assertEquals("earthwork_2", events.getFirst().after().elements().getFirst().id());
    assertEquals(source.text, events.getFirst().design().orElseThrow().text());
    assertEquals(1, source.applied.size());
    assertTrue(source.text.endsWith(unsaved), source.text);
    assertNull(session.session());
    var status = Actions.designUndoHint();
    assertTrue(ui.messages.contains("earthwork_2 added. " + status));
  }

  private static final Span EXISTING = new Span(new Point(0, 0, 0), new Point(1, 1, 1));
  private static final Span DRAWN = new Span(new Point(2, -63, 2), new Point(5, -60, 5));

  private static void assertAppendReportsNewRow(
      ToolPanelHarness ui,
      DrawingWorker worker,
      DrawingSource source,
      Viewport.ToolRegistration registration) {
    var session = ui.panel.session();
    ui.panel.select(areas(1, EXISTING));
    worker.edit = appendAreaEdit();
    registration.requestActivation();
    session.addCell(DRAWN.min());
    session.addCell(DRAWN.max());
    MenuBars.dispatch(ui, "tools.commit");
    assertEquals(2, source.applied.size());
    assertTrue(source.text.startsWith("earthwork earthwork_1 {\n  areas = ["));
    ui.panel.select(areas(2, EXISTING, DRAWN));
    assertTrue(
        ui.messages.contains("Area 2 added. " + Actions.designUndoHint()), ui.messages.toString());
  }

  private static void assertPointsOnlyDiscardsEdit(
      ToolPanelHarness ui, DrawingSource source, List<Viewport.Finished> events) {
    var session = ui.panel.session();
    var selection = new ElementSelection();
    var solved = Map.of("result", Workspace.SolveState.CURRENT);
    selection.select("earthwork_1", Path.of("pad.ae"));
    selection.solved(solved);
    ui.panel.workspaceSelection(selection);
    var section =
        ui.panel.registerAuthoringTool(
            "earthworks",
            new Viewport.Tool(
                "section",
                "Section",
                "Measure the ground.",
                "section",
                "grade_area",
                "earthworks.section",
                Optional::empty,
                false,
                "Show section"));
    section.listenFinished(events::add);
    section.requestActivation();
    selection.solved(Map.of("result", Workspace.SolveState.STALE));
    assertEquals("Show section", button(ui.view, "Show section").getText());
    ui.panel.layer().siteBounds(null);
    session.addCell(new Point(0, 0, 0));
    session.addCell(new Point(1, 1, 1));
    session.commit();
    assertEquals(
        2, source.applied.size(), "a points-only tool discards canonical replacement text");
    assertTrue(events.getLast().design().isEmpty());
    assertEquals(
        List.of(new Workspace.Element("earthwork_1", Optional.of("pad.ae"), solved)),
        events.getLast().before().elements());
    assertEquals(events.getLast().before(), events.getLast().after());
  }

  private static final class DrawingSource implements ToolPanelHarness.DesignBuffer {
    final List<Path> files = new ArrayList<>(List.of(Path.of("site.ae")));
    final List<DialogScaffold> dialogs = new ArrayList<>();
    final List<WorkspaceEdit> applied = new ArrayList<>();
    String text = PAD;
    private boolean open;

    void attach(ToolPanel panel) {
      panel.activeFile(() -> "site.ae");
      panel.designFiles(() -> files);
      panel.openDesignFileForDrawing((file, done) -> {
        assertEquals(Path.of("pad.ae"), file);
        open = true;
        done.run();
      });
      panel.presentDialogs((dialog, title, modal) -> dialogs.add(dialog));
    }

    @Override
    public String text(String path) {
      return path.equals("pad.ae") && open ? text : null;
    }

    @Override
    public void apply(WorkspaceEdit edit, Consumer<String> done) {
      applied.add(edit);
      var change = assertInstanceOf(WorkspaceEdit.FileEdit.class, edit.changes().getFirst());
      text =
          assertDoesNotThrow(
              () -> WorkspaceEditApplier.proposedText(Path.of("pad.ae"), text, change.edits()));
      done.accept(null);
    }
  }

  private static final class DrawingWorker implements ServeChannel {
    final List<Request> requests = new ArrayList<>();
    Map<String, Object> edit = EDIT;
    private boolean refuseNextGesture = true;
    private boolean sequence;
    private boolean pickOnly;

    private static Map<String, Object> pickSpec() {
      return Map.of("name", "target", "kinds", List.of("earthwork"), "min", 1L, "max", 1L);
    }

    private static Map<String, Object> pickState(List<String> elements) {
      var pick = new java.util.HashMap<>(pickSpec());
      pick.put("elements", elements);
      return Map.of(
          "session",
          "1",
          "handles",
          List.of(),
          "overlay",
          List.of(),
          "picks",
          List.of(pick),
          "ranges",
          List.of());
    }

    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      requests.add(new Request(method, params));
      return switch (method) {
        case "ae/tool/list" -> {
          if (pickOnly)
            yield CompletableFuture.completedFuture(
                Map.of(
                    "tools",
                    List.of(
                        Map.of(
                            "component",
                            "earthworks",
                            "name",
                            "grade_area",
                            "kinds",
                            List.of("earthwork"),
                            "handles",
                            List.of(),
                            "picks",
                            List.of(pickSpec()),
                            "ranges",
                            List.of()))));
          yield CompletableFuture.completedFuture(
              Map.of(
                  "tools",
                  List.of(
                      Map.of(
                          "component", "earthworks",
                          "name", "grade_area",
                          "kinds", List.of("earthwork"),
                          "handles", List.of(),
                          "picks", List.of(),
                          "ranges", List.of(),
                          "gesture",
                              sequence
                                  ? Map.of(
                                      "type",
                                      "sequence",
                                      "min",
                                      2L,
                                      "max",
                                      3L,
                                      "closed",
                                      false,
                                      "preview",
                                      true)
                                  : Map.of("type", "box")))));
        }
        case "ae/job/list" -> CompletableFuture.completedFuture(Map.of("jobs", List.of()));
        case "ae/tool/pick" -> {
          var state = new java.util.HashMap<>(pickState(List.of("earthwork_1")));
          state.remove("session");
          yield CompletableFuture.completedFuture(state);
        }
        case "ae/tool/scratch", "ae/tool/begin" ->
            CompletableFuture.completedFuture(
                pickOnly
                    ? pickState(List.of())
                    : Map.of(
                        "session", "1", "handles", List.of(), "overlay", List.of(), "picks",
                        List.of(), "ranges", List.of()));
        case "ae/tool/preview-sequence" ->
            CompletableFuture.completedFuture(Map.of("session", "1", "overlay", List.of()));
        case "ae/tool/gesture" -> {
          if (refuseNextGesture) {
            refuseNextGesture = false;
            yield CompletableFuture.failedFuture(
                new ServeRefusal(
                    -32602, "Input refused", Map.of("gesture", sequence ? "sequence" : "box")));
          }
          yield CompletableFuture.completedFuture(
              Map.of("session", "1", "handles", List.of(), "overlay", List.of(), "edit", edit));
        }
        case "ae/tool/commit" -> CompletableFuture.completedFuture(Map.of("edit", edit));
        case "ae/tool/cancel" -> CompletableFuture.completedFuture(null);
        default -> throw new AssertionError(method);
      };
    }

    public boolean notify(String method, Map<String, Object> params, Object key) {
      throw new AssertionError("A drawing never moves handles: " + method);
    }

    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }

  @Test
  void aDrawingRetainsItsInputWhenOnlyTheEngineCheckChanges() {
    var original = areas(1, new Span(new Point(0, 0, 0), new Point(1, 1, 1)));
    var reply = original.members();
    var rechecked =
        InspectorTestHooks.memberSelection(
            original.target(),
            new WorkspaceClient.Members(
                new Retained(2, reply.retained().snapshot(), reply.retained().versions(), true),
                reply.element(),
                reply.members(),
                Map.of("solved", org.assemblyengine.studio.api.Workspace.SolveState.STALE),
                reply.presentation(),
                reply.groups()),
            false);
    assertNotEquals(original, rechecked);
    assertTrue(HostShapeDrawing.sameDrawingInput(original, rechecked));
    assertFalse(HostShapeDrawing.sameDrawingInput(original, areas(2)));
    assertFalse(
        HostShapeDrawing.sameDrawingInput(
            original,
            InspectorTestHooks.memberSelection(
                new WorkspaceClient.ElementTarget("other.ae", original.target().start()),
                reply,
                false)));
  }

  private static ElementInspector.MemberSelection areas(int compile, Span... spans) {
    var start = new WorkspaceEdit.Position(0, 0);
    var value =
        new MemberValue.RecordsValue(
            java.util.Arrays.stream(spans)
                .map(span -> Map.<String, MemberValue>of("box", new MemberValue.BoxValue(span)))
                .toList());
    var areas =
        new Member(
            "areas",
            MemberType.RECORDS,
            true,
            List.of(),
            List.of(new Member.Field("box", MemberType.BOX, true, List.of())),
            Optional.of(new Member.Written(value, new WorkspaceEdit.Range(start, start))));
    return InspectorTestHooks.memberSelection(
        new WorkspaceClient.ElementTarget("pad.ae", start),
        new WorkspaceClient.Members(
            new Retained(compile, Integer.toString(compile).repeat(64), Map.of(), false),
            new WorkspaceClient.ElementRef("earthwork_1", "earthwork", "earthworks"),
            List.of(areas),
            Map.of(),
            Map.of(),
            List.of()),
        false);
  }

  private static Map<String, Object> appendAreaEdit() {
    return Map.of(
        "documentChanges",
        List.of(
            Map.of(
                "textDocument",
                Map.of("uri", "file:///site/pad.ae", "version", 3L),
                "edits",
                List.of(
                    Map.of(
                        "range",
                        Map.of(
                            "start", Map.of("line", 0L, "character", 0L),
                            "end", Map.of("line", 3L, "character", 0L)),
                        "newText",
                        PAD.replace(
                            " } }]", " } }, { box = { min = [2,-63,2] max = [5,-60,5] } } ]"))))));
  }

  private static JTextField field(Container container, String accessibleName) {
    return descendants(container).stream()
        .filter(c -> c instanceof JTextField)
        .map(c -> (JTextField) c)
        .filter(f -> accessibleName.equals(f.getAccessibleContext().getAccessibleName()))
        .findFirst()
        .orElseThrow();
  }

  private static JButton button(Container container, String text) {
    return descendants(container).stream()
        .filter(JButton.class::isInstance)
        .map(JButton.class::cast)
        .filter(b -> b.isVisible() && b.getText().equals(text))
        .findFirst()
        .orElseThrow();
  }

  private static List<Component> descendants(Container container) {
    var result = new ArrayList<Component>();
    for (var component : container.getComponents()) {
      result.add(component);
      if (component instanceof Container child) result.addAll(descendants(child));
    }
    return result;
  }
}
