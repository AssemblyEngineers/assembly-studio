package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class HorizontalPathGripIntegrationTest {
  private static final String FILE = "trail.ae";
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final String EDIT_IN_TOP = "Saved ground height unavailable. Edit points in Top.";
  private static final Map<String, Integer> VERSIONS = Map.of(FILE, 1, "site.ae", 1);
  private static final MemberValue.PositionsValue BEFORE =
      new MemberValue.PositionsValue(
          List.of(new Point(4, 120, 4), new Point(10, -93, 4), new Point(8, 31, 10)));
  private static final MemberValue.PositionsValue AFTER =
      new MemberValue.PositionsValue(
          List.of(new Point(6, 120, 5), new Point(10, -93, 4), new Point(8, 31, 10)));
  private static final String OLD_VALUE = "[[4, 120, 4], [10, -93, 4], [8, 31, 10]]";
  private static final String NEW_VALUE = "[[6, 120, 5], [10, -93, 4], [8, 31, 10]]";
  private static final String BEFORE_TEXT = "trail ridge {\n  route = " + OLD_VALUE + "\n}\n";
  private static final String AFTER_TEXT = BEFORE_TEXT.replace(OLD_VALUE, NEW_VALUE);

  @TempDir Path root;

  private enum DragDelivery {
    INTERMEDIATE_MOTION,
    RELEASE_ONLY
  }

  @ParameterizedTest
  @EnumSource(DragDelivery.class)
  void mountedTopGripPrintsAuthoredTriplesAndCreatesOnePreviewUndoStep(DragDelivery delivery)
      throws Exception {
    var sitePath = root.toRealPath();
    Files.writeString(sitePath.resolve("site.ae"), "site sample {}\n");
    Files.writeString(sitePath.resolve(FILE), BEFORE_TEXT);
    var engine = new PathReplies();
    var operations = new SessionOperations();
    var workspace = mount(site(sitePath, engine.language()), operations);
    try {
      WorkspaceTestSupport.awaitLoaded(workspace);
      SwingUtilities.invokeAndWait(() -> workspace.editorPanel().open(Path.of(FILE)));
      awaitSource(workspace, BEFORE_TEXT);
      SwingUtilities.invokeAndWait(() -> workspace.selectElementForTest("ridge"));
      awaitState(
          () ->
              workspace
                  .shapesForTest()
                  .currentShape()
                  .map(ElementShapes.Shape::horizontalPath)
                  .orElse(false),
          "the typed point list in the mounted workspace");
      dragInTop(workspace, engine, delivery);
      assertEquals(expectedPrint(), engine.printed.get(5, TimeUnit.SECONDS));
      engine.allowPrint.complete(printReply(sitePath.resolve(FILE)));
      awaitSource(workspace, AFTER_TEXT);
      DesignEditUndoTest.awaitIdle(operations);

      previewKey(workspace, "edit.undo");
      awaitSource(workspace, BEFORE_TEXT);
      DesignEditUndoTest.awaitIdle(operations);
      previewKey(workspace, "edit.redo");
      awaitSource(workspace, AFTER_TEXT);
      assertEquals(1, engine.prints.get(), "undo and redo replay the one printed edit");
    } finally {
      SwingUtilities.invokeAndWait(workspace::dispose);
    }
  }

  private static void dragInTop(WorkspaceView workspace, PathReplies engine, DragDelivery delivery)
      throws Exception {
    var canvas = onEdt(() -> selectTop(workspace));
    SwingUtilities.invokeAndWait(() -> {
      var from = canvas.placementPixel(4, -40, 4);
      mouse(canvas, MouseEvent.MOUSE_PRESSED, from);
    });
    if (delivery == DragDelivery.INTERMEDIATE_MOTION) {
      SwingUtilities.invokeAndWait(() -> {
        mouse(canvas, MouseEvent.MOUSE_EXITED, new double[] {-1, -1});
        var intermediate = canvas.placementPixel(5, -40, 4);
        mouse(canvas, MouseEvent.MOUSE_ENTERED, intermediate);
        mouse(canvas, MouseEvent.MOUSE_DRAGGED, intermediate);
      });
    }
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, engine.prints.get());
      assertEquals(BEFORE_TEXT, workspace.editorPanel().currentText());
      assertEquals(
          new ElementShapes.ShapeId("route", 0, null),
          workspace.shapesForTest().current().orElseThrow());
      mouse(canvas, MouseEvent.MOUSE_RELEASED, canvas.placementPixel(6, -40, 5));
      assertEquals(-40, canvas.layerY());
    });
  }

  private static SchematicView selectTop(WorkspaceView workspace) {
    var pane = workspace.view3dPane();
    pane.designFacts(
        new DesignState.Facts(
            DesignState.Engine.READY,
            1,
            0,
            0,
            0,
            false,
            false,
            Optional.empty(),
            DesignState.Cells.HERE,
            false,
            null,
            true));
    pane.solvingElements(true, List.of("prepare"));
    pane.setMode(ViewMode.ELEVATION);
    layout(workspace);
    assertEquals(EDIT_IN_TOP, workspace.unavailableReason("inspector.editWithKeys"));
    var solver = assertInstanceOf(JTextArea.class, visibleNotice(pane, "previewSolvingElements"));
    assertEquals("Go to prepare for this element’s solve controls.", solver.getText());
    assertEquals(solver.getText(), solver.getAccessibleContext().getAccessibleName());
    var guidance = assertInstanceOf(JLabel.class, visibleNotice(pane, "previewReadout"));
    assertTrue(guidance.getText().contains(EDIT_IN_TOP), guidance.getText());
    assertTrue(guidance.getAccessibleContext().getAccessibleName().contains(EDIT_IN_TOP));
    pane.setMode(ViewMode.PLAN);
    var canvas = pane.sliceView();
    canvas.setLayerY(-40);
    layout(workspace);
    assertNull(workspace.unavailableReason("inspector.editWithKeys"));
    return canvas;
  }

  private static Component visibleNotice(Component root, String name) {
    var text = ExtensionUiFixture.named(root, name);
    assertNotNull(text, name);
    for (Component component = text; component != root; component = component.getParent())
      assertTrue(component.isVisible(), name);
    return text;
  }

  private static void awaitSource(WorkspaceView workspace, String expected) throws Exception {
    var editor = workspace.editorPanel();
    awaitState(() -> expected.equals(editor.currentText()) && !editor.isBusy(), expected);
  }

  private static void previewKey(WorkspaceView workspace, String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(workspace.view3dPane().sliceView(), id);
      }
    });
  }

  private static void mouse(Component canvas, int type, double[] point) {
    boolean pressed = type == MouseEvent.MOUSE_PRESSED;
    boolean released = type == MouseEvent.MOUSE_RELEASED;
    canvas.dispatchEvent(
        new MouseEvent(
            canvas,
            type,
            System.currentTimeMillis(),
            released ? 0 : MouseEvent.BUTTON1_DOWN_MASK,
            (int) Math.round(point[0]),
            (int) Math.round(point[1]),
            pressed || released ? 1 : 0,
            false,
            pressed || released ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON));
  }

  private static WorkspaceView mount(DemoSite site, SessionOperations operations) throws Exception {
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      var view =
          new WorkspaceView(
              site,
              path -> {},
              StudioTheme::switchTo,
              null,
              null,
              mutations,
              new LocalCommandRuns(mutations.ownership()),
              operations);
      view.setSize(1440, 900);
      layout(view);
      return view;
    });
  }

  private static DemoSite site(Path path, LanguageServer language) throws Exception {
    var constructor =
        DemoSite.class.getDeclaredConstructor(
            Path.class, LanguageServer.class, boolean.class, List.class);
    constructor.setAccessible(true);
    return constructor.newInstance(
        path, language, false, List.of(Path.of("site.ae"), Path.of(FILE)));
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static Map<String, Object> expectedPrint() {
    return Map.of(
        "target",
        Map.of("path", FILE, "start", position(0, 0)),
        "snapshot",
        SNAPSHOT,
        "member",
        "route",
        "value",
        AFTER.toJson());
  }

  private static Map<String, Object> membersReply() {
    var route = new HashMap<String, Object>();
    route.put("name", "route");
    route.put("type", "POSITIONS");
    route.put("presence", "required");
    route.put("words", null);
    route.put("fields", null);
    route.put("range", range(1, 10, 1, 10 + OLD_VALUE.length()));
    route.put("value", BEFORE.toJson());
    route.put("footprint", true);
    var reply = retained();
    reply.put("element", Map.of("name", "ridge", "kind", "trail", "component", "example"));
    reply.put("members", List.of(route));
    return reply;
  }

  private static Map<String, Object> printReply(Path file) {
    var fileEdit =
        Map.of(
            "textDocument", Map.of("uri", file.toUri().toString(), "version", 1L),
            "edits",
                List.of(Map.of("range", range(0, 0, 2, 1), "newText", AFTER_TEXT.stripTrailing())));
    var reply = retained();
    reply.put("text", NEW_VALUE);
    reply.put("edit", Map.of("documentChanges", List.of(fileEdit)));
    return reply;
  }

  private static Map<String, Object> retained() {
    return new HashMap<>(
        Map.of(
            "compile",
            1L,
            "snapshot",
            SNAPSHOT,
            "stale",
            false,
            "versions",
            Map.of(FILE, 1L, "site.ae", 1L)));
  }

  private static Map<String, Object> range(int startLine, int start, int endLine, int end) {
    return Map.of("start", position(startLine, start), "end", position(endLine, end));
  }

  private static Map<String, Object> position(int line, int character) {
    return Map.of("line", (long) line, "character", (long) character);
  }

  private static final class PathReplies {
    final CompletableFuture<Map<?, ?>> printed = new CompletableFuture<>();
    final CompletableFuture<Object> allowPrint = new CompletableFuture<>();
    final AtomicInteger prints = new AtomicInteger();
    final LanguageServer.Element element =
        new LanguageServer.Element("ridge", "trail", "example", FILE, 0, 2, null);

    LanguageServer language() {
      var unavailable = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "elements", "shownElements" -> List.of(element);
                    case "elementVersions", "fileVersions" -> VERSIONS;
                    case "elementsSnapshot" -> Optional.of(SNAPSHOT);
                    case "request", "backgroundRequest" ->
                        request((String) args[0], (Map<?, ?>) args[1]);
                    default -> method.invoke(unavailable, args);
                  });
    }

    private CompletableFuture<Object> request(String method, Map<?, ?> params) {
      return switch (method) {
        case "ae/workspace/members" -> CompletableFuture.completedFuture(membersReply());
        case "ae/workspace/print" -> {
          prints.incrementAndGet();
          printed.complete(params);
          yield allowPrint;
        }
        default -> CompletableFuture.failedFuture(new UnsupportedOperationException(method));
      };
    }
  }
}
