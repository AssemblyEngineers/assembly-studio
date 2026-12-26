package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class BoundToolDrawingTest {
  private static final String PATH = "water.ae";
  private static final String OTHER = "other.ae";
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String RECHECKED = "b".repeat(64);
  private static final WorkspaceEdit.Position START = new WorkspaceEdit.Position(2, 2);
  private static final List<Point> OUTLINE =
      List.of(new Point(0, 0, 0), new Point(4, 0, 0), new Point(0, 0, 4));

  @ParameterizedTest
  @EnumSource(Theme.class)
  void channelOverALakeStartsASeparateDraftAndCanBeCancelled(Theme theme) throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(theme, worker)) {
      var screenshot =
          onEdt(() -> {
            ui.panel.select(selected);
            register(ui, "water", "Water body");
            register(ui, "water_line", "Channel").requestActivation();
            assertScratch(worker, "water_2", "water_body");
            assertTrue(
                prompt(ui.view)
                    .guidance()
                    .contains(
                        "Drawing a new channel. Use Water body to redraw the selected lake."));
            var image = paintPrompt(prompt(ui.view));
            MenuBars.dispatch(ui, "tools.draw");
            var field =
                control(prompt(ui.view), "Drawing point X, Y, Z in blocks", JTextField.class);
            field.setText("1,0,2");
            field.postActionEvent();
            assertEquals(List.of(new Point(1, 0, 2)), ui.panel.session().drawing());
            MenuBars.dispatch(ui, "tools.cancel");
            assertEquals("ae/tool/cancel", worker.requests.getLast().method());
            assertNull(ui.panel.session().session());
            assertEquals(selected, ui.panel.selection());
            assertFalse(worker.sent("ae/tool/gesture"));
            assertFalse(worker.sent("ae/tool/commit"));
            return image;
          });
      var directory = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(directory);
      ImageIO.write(
          screenshot,
          "png",
          directory.resolve("drawing-new-channel-" + theme.id() + ".png").toFile());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "water_body, lake, water_line, water_2",
    "water_body, channel, water, water_2",
    "landform, hill, landform_line, landform_2",
    "landform, bowl, landform_line, landform_2",
    "landform, ridge, landform, landform_2",
    "landform, valley, landform, landform_2"
  })
  void discoveredToolRoutesEachMismatchToANewElement(
      String kind, String shape, String tool, String name) throws Exception {
    var worker = new Worker();
    worker.kind = kind;
    worker.shape = shape;
    worker.writtenShape = !shape.equals("lake");
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(selected);
        var title = ToolPanel.humanTitle(tool);
        var action =
            ui.actions.actions().stream()
                .filter(candidate -> candidate.name().equals(title))
                .findFirst()
                .orElseThrow();
        MenuBars.dispatch(ui, action.id());
        assertScratch(worker, name, kind);
        assertFalse(worker.sent("ae/tool/begin"));
      });
    }
  }

  @Test
  void aKeptDiscoveredRedrawSurvivesARefusedSecondChoiceOfItself() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    var opened = new ArrayList<Runnable>();
    var action = new ArrayList<String>();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(selected);
        worker.closed = true;
        ui.panel.designFiles(() -> List.of(java.nio.file.Path.of(PATH)));
        ui.panel.openDesignFileForDrawing((file, done) -> opened.add(done));
        action.add(
            ui.actions.actions().stream()
                .filter(candidate -> candidate.name().equals("Water line"))
                .findFirst()
                .orElseThrow()
                .id());
        MenuBars.dispatch(ui, action.getFirst());
        worker.closed = false;
        worker.checking = true;
        opened.getFirst().run();
        MenuBars.dispatch(ui, action.getFirst());
        assertFalse(worker.sent("ae/tool/scratch"));
        worker.checking = false;
        worker.tellListeners();
      });
      SwingUtilities.invokeAndWait(() -> assertScratch(worker, "water_2", "water_body"));
    }
  }

  @Test
  void explicitScratchRetainsItsChosenFileAndNameAlongsideABoundElement() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(selected);
        var dialogs = new ArrayList<DialogScaffold>();
        ui.panel.presentDialogs((dialog, title, modal) -> dialogs.add(dialog));
        MenuBars.dispatch(ui, "tools.scratch");
        var dialog = dialogs.getFirst();
        JComboBox<?> tool = control(dialog, "Authoring tool", JComboBox.class);
        tool.setSelectedItem("Water line");
        control(dialog, "Design file", JTextField.class).setText(OTHER);
        control(dialog, "New element name", JTextField.class).setText("chosen_bank");
        dialog.primaryButton().doClick(0);
        var request = worker.requests.getLast();
        assertEquals("ae/tool/scratch", request.method());
        assertEquals("water_line", request.params().get("tool"));
        assertEquals(OTHER, request.params().get("path"));
        assertEquals("chosen_bank", request.params().get("name"));
        assertFalse(worker.sent("ae/tool/begin"));
        assertEquals(selected, ui.panel.selection());
      });
    }
  }

  @Test
  void aLateMembersReplyCannotReopenAnOlderSnapshot() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        startBound(ui, worker, selected);
        worker.recheck("lake");
        var reply = worker.members();
        worker.pending = new CompletableFuture<>();
        MenuBars.dispatch(ui, "tools.commit");
        worker.recheck("channel");
        worker.pending.complete(reply);
        assertEquals("ae/workspace/members", worker.requests.getLast().method());
        assertTrue(ui.panel.session().drawingError().contains("The design changed again."));
        assertEquals(OUTLINE, ui.panel.session().drawing());
        assertFalse(worker.sent("ae/tool/gesture"));
      });
    }
  }

  @Test
  void aBoundDraftReopensAtTheFreshAddressAndKeepsItsPointsIfTheShapeChanges() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        startBound(ui, worker, selected);
        worker.recheck("channel");
        MenuBars.dispatch(ui, "tools.commit");
        assertEquals("ae/workspace/members", worker.requests.getLast().method());
        assertEquals(RECHECKED, worker.requests.getLast().params().get("snapshot"));
        assertEquals(OUTLINE, ui.panel.session().drawing());
        assertTrue(ui.panel.session().drawingError().contains("changed shape"));
        assertFalse(worker.sent("ae/tool/scratch"));
        assertFalse(worker.sent("ae/tool/gesture"));

        worker.recheck("lake");
        MenuBars.dispatch(ui, "tools.retry-drawing");
        assertBegin(worker, worker.snapshot, worker.start);
        assertEquals(OUTLINE, ui.panel.session().drawing());
        assertNull(ui.panel.session().notice());
      });
    }
  }

  @Test
  void aDrawingStartedOrRetriedFromTheProfileChartIsDrawnInTheView() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        ui.view.setMode(ViewMode.PROFILE);
        startBound(ui, worker, selected);
        assertEquals(ViewMode.SCENE, ui.view.mode());

        worker.recheck("channel");
        MenuBars.dispatch(ui, "tools.commit");
        ui.view.setMode(ViewMode.PROFILE);
        worker.recheck("lake");
        MenuBars.dispatch(ui, "tools.retry-drawing");
        assertEquals(ViewMode.SCENE, ui.view.mode());
        assertEquals(OUTLINE, ui.panel.session().drawing());
      });
    }
  }

  @Test
  void aDrawingLeftForTheProfileChartKeepsItsControls() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        startBound(ui, worker, selected);
        ui.view.setMode(ViewMode.PROFILE);
        ui.view.setSize(960, 640);
        layout(ui.view);
        for (var id : List.of("tools.commit", "tools.draw-remove", "tools.cancel")) {
          var button = shownButton(ui.view, id);
          assertNotNull(button, id);
          var at =
              SwingUtilities.convertPoint(
                  button, button.getWidth() / 2, button.getHeight() / 2, ui.view);
          var hit = SwingUtilities.getDeepestComponentAt(ui.view, at.x, at.y);
          assertTrue(hit == button, () -> id + " is under " + hit);
        }
        MenuBars.dispatch(ui, "tools.cancel");
        assertNull(ui.panel.session().tool());
      });
    }
  }

  private static AbstractButton shownButton(Component component, String id) {
    if (!component.isVisible()) return null;
    if (component instanceof AbstractButton button
        && (id.equals(button.getActionCommand())
            || id.equals(button.getClientProperty("studio.actionId")))) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = shownButton(child, id);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  @Test
  void cancellingWhileTheFreshMembersAreInFlightPreventsALateBegin() throws Exception {
    var worker = new Worker();
    var selected = worker.selection();
    try (var ui = open(Theme.DARK, worker)) {
      SwingUtilities.invokeAndWait(() -> {
        startBound(ui, worker, selected);
        worker.recheck("lake");
        worker.pending = new CompletableFuture<>();
        MenuBars.dispatch(ui, "tools.commit");
        assertEquals("ae/workspace/members", worker.requests.getLast().method());
        MenuBars.dispatch(ui, "tools.cancel");
        assertNull(ui.panel.session().tool());
      });
      worker.pending.complete(worker.members());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("ae/workspace/members", worker.requests.getLast().method());
        assertFalse(worker.sent("ae/tool/scratch"));
        assertFalse(worker.sent("ae/tool/gesture"));
        assertEquals(selected, ui.panel.selection());
      });
    }
  }

  private static void startBound(
      ToolPanelHarness ui, Worker worker, ElementInspector.MemberSelection selected) {
    ui.panel.select(selected);
    register(ui, "water", "Water body").requestActivation();
    assertBegin(worker, SNAPSHOT, START);
    OUTLINE.forEach(ui.panel.session()::addCell);
  }

  private static void assertBegin(Worker worker, String snapshot, WorkspaceEdit.Position start) {
    var request = worker.requests.getLast();
    assertEquals("ae/tool/begin", request.method());
    assertEquals(
        Map.of("path", PATH, "start", position(start), "snapshot", snapshot),
        request.params().get("target"));
  }

  private static void assertScratch(Worker worker, String name, String kind) {
    var request = worker.requests.getLast();
    assertEquals("ae/tool/scratch", request.method());
    assertEquals(name, request.params().get("name"));
    assertEquals(PATH, request.params().get("path"));
    assertEquals(kind, request.params().get("kind"));
    assertEquals(SNAPSHOT, request.params().get("snapshot"));
  }

  private static ToolPanelHarness open(Theme theme, Worker worker) throws Exception {
    var ui = onEdt(() -> new ToolPanelHarness(theme, worker.language(), worker, worker::text));
    awaitState(() -> !ui.panel.loading(), "drawing tool catalog");
    return ui;
  }

  private static Viewport.ToolRegistration register(
      ToolPanelHarness ui, String tool, String title) {
    return ui.panel.registerAuthoringTool(
        "earthworks",
        new Viewport.Tool(
            tool,
            title,
            "Draw points.",
            "area",
            tool,
            "earthworks." + tool.replace('_', '-'),
            Optional::empty,
            true,
            "Finish drawing"));
  }

  private static DrawingPrompt prompt(Component root) {
    return component(root, DrawingPrompt.class);
  }

  private static <T extends JComponent> T control(Container root, String name, Class<T> type) {
    return descendants(root).stream()
        .filter(type::isInstance)
        .map(type::cast)
        .filter(c -> name.equals(c.getAccessibleContext().getAccessibleName()))
        .findFirst()
        .orElseThrow();
  }

  private static List<Component> descendants(Container root) {
    var components = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      components.add(child);
      if (child instanceof Container nested) components.addAll(descendants(nested));
    }
    return components;
  }

  private static BufferedImage paintPrompt(DrawingPrompt prompt) {
    var size = prompt.fit(420);
    prompt.setSize(size);
    prompt.doLayout();
    for (var child : descendants(prompt))
      if (child instanceof Container container) container.doLayout();
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      prompt.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static Map<String, Long> position(WorkspaceEdit.Position point) {
    return Map.of("line", point.line(), "character", point.character());
  }

  private record Request(String method, Map<String, Object> params) {}

  private static final class Worker implements ServeChannel {
    private final List<Request> requests = new ArrayList<>();
    private String kind = "water_body";
    private String shape = "lake";
    private boolean writtenShape = true;
    private String snapshot = SNAPSHOT;
    private WorkspaceEdit.Position start = START;
    private int revision = 1;
    private CompletableFuture<Object> pending;
    private int sessions;
    private boolean checking;
    private boolean closed;
    private final List<Runnable> listeners = new ArrayList<>();

    void tellListeners() {
      List.copyOf(listeners).forEach(Runnable::run);
    }

    ElementInspector.MemberSelection selection() {
      var target = new WorkspaceClient.ElementTarget(PATH, start);
      var reply = new WorkspaceClient(this).members(PATH, start, snapshot).join();
      return InspectorTestHooks.memberSelection(target, reply, false);
    }

    String text(String path) {
      if (closed) return null;
      if (path.equals(OTHER)) return "";
      if (!path.equals(PATH)) return null;
      String reserved = kind.equals("water_body") ? "water_1" : "landform_1";
      String written = writtenShape ? "    shape = " + shape + "\n" : "";
      return "# "
          + reserved
          + " is reserved\n\n"
          + "\n".repeat(revision - 1)
          + "  "
          + kind
          + " mere {\n"
          + written
          + "    points = [[0, 0, 0], [4, 0, 0], [0, 0, 4]]\n  }\n";
    }

    void recheck(String nextShape) {
      revision++;
      shape = nextShape;
      snapshot = revision == 2 ? RECHECKED : "c".repeat(64);
      start = new WorkspaceEdit.Position(start.line() + 1, start.character());
    }

    boolean sent(String method) {
      return requests.stream().anyMatch(request -> request.method().equals(method));
    }

    LanguageServer language() {
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "checkingDesign" -> checking;
                    case "onChange" -> {
                      var listener = (Runnable) args[0];
                      listeners.add(listener);
                      yield (Runnable) () -> listeners.remove(listener);
                    }
                    case "elementsSnapshot" -> Optional.of(snapshot);
                    case "fileVersions", "elementVersions" -> Map.of(PATH, revision);
                    case "retainedTarget" ->
                        Optional.of(
                            new LanguageServer.ElementKey(
                                PATH,
                                Math.toIntExact(start.line()),
                                Math.toIntExact(start.character()),
                                snapshot));
                    default -> method.invoke(fallback, args);
                  });
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      requests.add(new Request(method, params));
      if (method.equals("ae/workspace/members") && pending != null) return pending;
      return CompletableFuture.completedFuture(
          switch (method) {
            case "ae/tool/list" ->
                Map.of(
                    "tools",
                    List.of(
                        tool("landform", "landform", true),
                            tool("landform_line", "landform", false),
                        tool("water", "water_body", true),
                            tool("water_line", "water_body", false)));
            case "ae/workspace/members" -> members();
            case "ae/tool/begin", "ae/tool/scratch" ->
                Map.of(
                    "session",
                    Integer.toString(++sessions),
                    "handles",
                    List.of(),
                    "overlay",
                    List.of(),
                    "picks",
                    List.of(),
                    "ranges",
                    List.of());
            case "ae/tool/cancel" -> null;
            default -> throw new AssertionError(method);
          });
    }

    private static Map<String, Object> tool(String name, String kind, boolean closed) {
      return Map.of(
          "component",
          "earthworks",
          "name",
          name,
          "kinds",
          List.of(kind),
          "gesture",
          Map.of("type", "sequence", "closed", closed, "min", closed ? 3L : 2L, "max", 64L),
          "picks",
          List.of(),
          "ranges",
          List.of(),
          "handles",
          List.of());
    }

    private Map<String, Object> members() {
      boolean water = kind.equals("water_body");
      var choice = member("shape", "CHOICE", writtenShape ? shape : null);
      choice.put("presence", "optional");
      choice.put(
          "words", water ? List.of("lake", "channel") : List.of("hill", "ridge", "bowl", "valley"));
      choice.put("default", water ? "lake" : "hill");
      var points = member("points", "POSITIONS", OUTLINE.stream().map(Point::toJson).toList());
      points.put(
          "closedWhen",
          Map.of("member", "shape", "words", water ? List.of("lake") : List.of("hill", "bowl")));
      return Map.of(
          "compile",
          (long) revision,
          "snapshot",
          snapshot,
          "stale",
          false,
          "versions",
          Map.of(PATH, (long) revision),
          "element",
          Map.of("name", "mere", "kind", kind, "component", "earthworks"),
          "members",
          List.of(choice, points));
    }

    private static Map<String, Object> member(String name, String type, Object value) {
      var member = new LinkedHashMap<String, Object>();
      member.put("name", name);
      member.put("type", type);
      member.put("presence", "required");
      member.put("words", null);
      member.put("fields", null);
      member.put("value", value);
      var start = position(new WorkspaceEdit.Position(3, 4));
      var end = position(new WorkspaceEdit.Position(3, 8));
      member.put("range", value == null ? null : Map.of("start", start, "end", end));
      return member;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      throw new AssertionError(method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
