package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.lsp.LanguageServer;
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
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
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
  void enterKeepsTheDrawingAfterAWorkerRefusalAndRebasesOntoChangedText() throws Exception {
    var requests = new ArrayList<Request>();
    var refuseNextGesture = new boolean[] {true};
    var buffer = new java.util.concurrent.atomic.AtomicReference<>(PAD);
    var reported = new ArrayList<String>();
    var designOpen = new boolean[] {false};
    var files = new ArrayList<java.nio.file.Path>();
    files.add(java.nio.file.Path.of("site.ae"));
    var replyEdit = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>(EDIT);
    var channel =
        new ServeChannel() {
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            requests.add(new Request(method, params));
            return switch (method) {
              case "ae/tool/list" ->
                  CompletableFuture.completedFuture(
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
                                  "gesture", Map.of("type", "box")))));
              case "ae/job/list" -> CompletableFuture.completedFuture(Map.of("jobs", List.of()));
              case "ae/tool/scratch", "ae/tool/begin" ->
                  CompletableFuture.completedFuture(
                      Map.of(
                          "session", "1", "handles", List.of(), "overlay", List.of(), "picks",
                          List.of(), "ranges", List.of()));
              case "ae/tool/gesture" -> {
                if (refuseNextGesture[0]) {
                  refuseNextGesture[0] = false;
                  yield CompletableFuture.failedFuture(
                      new ServeRefusal(-32602, "Input refused", Map.of("gesture", "box")));
                }
                yield CompletableFuture.completedFuture(
                    Map.of(
                        "session",
                        "1",
                        "handles",
                        List.of(),
                        "overlay",
                        List.of(),
                        "edit",
                        replyEdit.get()));
              }
              case "ae/tool/commit" ->
                  CompletableFuture.completedFuture(Map.of("edit", replyEdit.get()));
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
        };
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "connectionGeneration" -> 1L;
                      case "fileVersions", "elementVersions" -> Map.of();
                      case "elementsSnapshot" -> Optional.empty();
                      case "elementsStale", "checkingDesign" -> false;
                      case "elements" -> List.of();
                      case "onChange" -> (Runnable) () -> {};
                      default -> throw new AssertionError(method.getName());
                    });
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var actions = new SiteActions();
    var ran = new ArrayList<String>();
    var applied = new ArrayList<WorkspaceEdit>();
    var dialogs = new ArrayList<DialogScaffold>();
    var titles = new ArrayList<String>();
    var context =
        new ActionContext() {
          public void run(String id) {
            ran.add(id);
            if (id.startsWith("tools.")) panel[0].run(id);
          }

          public String commandLine(String id) {
            return null;
          }

          public void status(String text) {
            reported.add(text);
          }

          public String unavailableReason(String id) {
            return id.startsWith("tools.") ? panel[0].unavailableReason(id) : null;
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new View3dPane(new SwitchingScene(null), text -> {});
      panel[0] =
          new ToolPanel(
              language,
              channel,
              actions,
              context,
              view[0],
              path -> path.equals("pad.ae") && designOpen[0] ? buffer.get() : null,
              (edit, done) -> {
                applied.add(edit);
                var change =
                    assertInstanceOf(WorkspaceEdit.FileEdit.class, edit.changes().getFirst());
                buffer.set(
                    assertDoesNotThrow(() ->
                        org.assemblyengine.studio.documents.WorkspaceEditApplier.proposedText(
                            java.nio.file.Path.of("pad.ae"), buffer.get(), change.edits())));
                done.accept(null);
              });
      panel[0].activeFile(() -> "site.ae");
      panel[0].designFiles(() -> files);
      panel[0].openDesignFileForDrawing((file, done) -> {
        assertEquals(java.nio.file.Path.of("pad.ae"), file);
        designOpen[0] = true;
        done.run();
      });
      panel[0].presentDialogs((dialog, title, modal) -> {
        dialogs.add(dialog);
        titles.add(title + (modal ? " (modal)" : ""));
      });
    });
    SwingUtilities.invokeAndWait(() -> {});
    try {
      SwingUtilities.invokeAndWait(() -> {
        var session = panel[0].session();
        var events = new ArrayList<org.assemblyengine.studio.api.Viewport.Finished>();
        var registration =
            panel[0].registerAuthoringTool(
                "earthworks",
                new org.assemblyengine.studio.api.Viewport.Tool(
                    "area",
                    "Grade area",
                    "Mark the ground to reshape.",
                    "area",
                    "grade_area",
                    "earthworks.grade",
                    Optional::empty,
                    true,
                    "Add area"));
        assertEquals(
            Optional.of("Create a design file to draw in."), registration.unavailableReason());
        files.add(java.nio.file.Path.of("pad.ae"));
        assertTrue(registration.unavailableReason().isEmpty());
        registration.listenFinished(events::add);
        actions.run("earthworks.grade");
        assertEquals("earthwork_2", requests.getLast().params().get("name"));
        assertEquals("pad.ae", requests.getLast().params().get("path"));
        panel[0].layer().siteBounds(new Span(new Point(0, -64, 0), new Point(15, 0, 15)));
        var finish = button(view[0], "Add area");
        assertFalse(finish.isEnabled());
        panel[0].run("tools.draw");
        var invalid = field(view[0], "Drawing point X, Y, Z in blocks");
        invalid.setText("111,-63,2");
        String outside = "X 111 is outside the site, 0 to 15.";
        assertEquals(outside, invalid.getAccessibleContext().getAccessibleDescription());
        int before = requests.size();
        invalid.postActionEvent();
        assertEquals(before, requests.size());
        assertTrue(session.drawing().isEmpty());
        assertEquals("Place point", button(view[0], "Place point").getText());
        for (String xyz : List.of("2,-63,2", "5,-60,5")) {
          panel[0].run("tools.draw");
          var field = field(view[0], "Drawing point X, Y, Z in blocks");
          field.setText(xyz);
          field.postActionEvent();
        }
        assertTrue(dialogs.isEmpty());
        assertTrue(finish.isEnabled(), "A typed corner is not itself the finish action");
        assertTrue(finish.getToolTipText().contains("Writes to this design file."));
        assertTrue(
            finish
                .getAccessibleContext()
                .getAccessibleDescription()
                .contains("Writes to this design file."));
        panel[0].run("tools.draw");
        var height = field(view[0], "Y in blocks");
        assertEquals("Set height", button(view[0], "Set height").getText());
        height.setText("1");
        assertFalse(finish.isEnabled(), "An unsubmitted coordinate must not be discarded");
        height.postActionEvent();
        assertEquals(
            "Y 1 is outside the site, -64 to 0.",
            height.getAccessibleContext().getAccessibleDescription());
        assertEquals(-60, session.drawing().getLast().y());
        height.setText("-60");
        height.postActionEvent();
        assertTrue(finish.isEnabled());
        MenuBars.dispatch(context, "tools.commit");
        var gesture = requests.getLast();
        assertEquals("ae/tool/gesture", gesture.method());
        assertEquals(
            Map.of(
                "session",
                "1",
                "gesture",
                Map.of(
                    "type",
                    "box",
                    "first",
                    List.of(2L, -63L, 2L),
                    "second",
                    List.of(5L, -60L, 5L))),
            gesture.params());
        assertTrue(session.notice().details().contains("Input refused"));
        assertFalse(session.drawingError().contains("Input refused"));
        assertEquals(2, session.drawing().size());

        buffer.set(PAD + "# Unsaved edit\n");
        MenuBars.dispatch(context, "tools.commit");
        assertEquals(
            2, requests.stream().filter(r -> r.method().equals("ae/tool/scratch")).count());
        assertEquals(
            2, requests.stream().filter(r -> r.method().equals("ae/tool/gesture")).count());
        assertEquals(1, events.size());
        assertEquals("earthwork_2", events.getFirst().after().elements().getFirst().id());
        assertEquals(buffer.get(), events.getFirst().design().orElseThrow().text());
        assertEquals(1, applied.size());
        assertNull(session.session());
        var status = org.assemblyengine.studio.actions.Actions.designUndoHint();
        assertTrue(reported.contains("earthwork_2 added. " + status));

        var existing = new Span(new Point(0, 0, 0), new Point(1, 1, 1));
        var drawn = new Span(new Point(2, -63, 2), new Point(5, -60, 5));
        panel[0].select(areas(1, existing));
        replyEdit.set(appendAreaEdit());
        registration.requestActivation();
        session.addCell(drawn.min());
        session.addCell(drawn.max());
        MenuBars.dispatch(context, "tools.commit");
        assertEquals(2, applied.size());
        assertTrue(buffer.get().startsWith("earthwork earthwork_1 {\n  areas = ["));
        panel[0].select(areas(2, existing, drawn));
        assertTrue(reported.contains("Area 2 added. " + status), reported.toString());
        registration.close();
        var section =
            panel[0].registerAuthoringTool(
                "earthworks",
                new org.assemblyengine.studio.api.Viewport.Tool(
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
        assertEquals("Show section", button(view[0], "Show section").getText());
        panel[0].layer().siteBounds(null);
        session.addCell(new Point(0, 0, 0));
        session.addCell(new Point(1, 1, 1));
        session.commit();
        assertEquals(2, applied.size(), "a points-only tool discards canonical replacement text");
        assertTrue(events.getLast().design().isEmpty());
        assertEquals(events.getLast().before(), events.getLast().after());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
  }

  @Test
  void aDrawingRetainsItsInputWhenOnlyTheEngineCheckChanges() {
    var original = areas(1, new Span(new Point(0, 0, 0), new Point(1, 1, 1)));
    var reply = original.members();
    var rechecked =
        new ElementInspector.MemberSelection(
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
            new ElementInspector.MemberSelection(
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
    return new ElementInspector.MemberSelection(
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
