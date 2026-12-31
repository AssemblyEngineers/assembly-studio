package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealToolRollbackTest {
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("bay/piece.ae", new WorkspaceEdit.Position(0, 0));

  @Test
  void cancelledDragAndInvalidCornerFormKeepTheLiveWorkerAndDesignUnchanged(@TempDir Path temporary)
      throws Exception {
    var runtime = TestEngine.runtime().resolve("ae");
    assertTrue(Files.isExecutable(runtime), "The pinned Engine runtime is required");
    var site = copyFixture(temporary.resolve("site"));
    var original = Files.readString(site.resolve("piece.ae"));
    try (var server =
        WorldServeFixture.connect(runtime, WorldServeFixture.convert(runtime, site))) {
      openFixture(server, site);
      var channel = ServeChannel.over(server);
      var members =
          new WorkspaceClient(channel)
              .members(PIECE.path(), PIECE.start())
              .get(20, TimeUnit.SECONDS);
      assertFalse(members.retained().stale());
      try (var ui =
          onEdt(() ->
              new ToolPanelHarness(
                  Theme.DARK,
                  server,
                  channel,
                  path -> server.buffer(Path.of(path)).orElse(null)))) {
        var action = selectReshape(ui, members);
        startReshape(ui, action);
        var before = onEdt(() -> ui.panel.session().handles());
        assertEquals(
            List.of(new Point(2000, 4000, 4000), new Point(6000, 4000, 8000)),
            before.stream().map(ToolClient.HandlePoint::position).toList());

        SwingUtilities.invokeAndWait(() -> cancelDraggedPoint(ui, before));
        assertWorkerKeptPoints(ui, before, "3", "11/2");
        SwingUtilities.invokeAndWait(() -> refuseSecondCorner(ui, before));
        assertWorkerKeptPoints(ui, before, "4", "6");

        SwingUtilities.invokeAndWait(() -> ui.run("tools.cancel"));
        awaitState(
            () -> !ui.panel.session().busy() && ui.panel.session().session() == null,
            "worker cancellation");
        startReshape(ui, action);
        assertEquals(
            before,
            onEdt(() -> ui.panel.session().handles()),
            "a fresh worker starts from the original points");
        assertEquals(original, server.buffer(Path.of(PIECE.path())).orElseThrow());
        assertEquals(original, Files.readString(site.resolve(PIECE.path())));
      }
    }
  }

  private static Path copyFixture(Path site) throws IOException {
    var fixture = TestEngine.projectRoot().resolve("fixtures/test-extension/site");
    try (var files = Files.walk(fixture)) {
      for (var source : files.toList()) {
        var target = site.resolve(fixture.relativize(source));
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target);
      }
    }
    return site;
  }

  private static void openFixture(LanguageServerSession server, Path site) throws Exception {
    var versions = Map.of("bay/assembly.ae", 1, PIECE.path(), 1, "bay/settings.ae", 1);
    for (String file : List.of("bay/assembly.ae", PIECE.path(), "bay/settings.ae")) {
      server.openDocument(Path.of(file), Files.readString(site.resolve(file)));
    }
    awaitState(
        () -> versions.equals(server.elementVersions()) && !server.elementsStale(),
        "compiled fixture documents and their retained versions",
        20);
  }

  private static String selectReshape(ToolPanelHarness ui, WorkspaceClient.Members members)
      throws Exception {
    awaitState(
        () ->
            !ui.panel.loading()
                && ui.actions.actions().stream()
                    .anyMatch(action -> action.name().equals("Reshape")),
        "live Reshape action",
        20);
    return onEdt(() -> {
      ui.view.setSize(800, 520);
      ui.view.moveTo(new Camera(4, 3, 6, Math.toRadians(145), Math.toRadians(30), 22));
      ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
      return ui.actions.actions().stream()
          .filter(action -> action.name().equals("Reshape"))
          .findFirst()
          .orElseThrow()
          .id();
    });
  }

  private static void startReshape(ToolPanelHarness ui, String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertNull(ui.unavailableReason(action));
      ui.run(action);
    });
    awaitState(
        () ->
            ui.panel.ownsActiveTool("fixture.test", "reshape")
                && ui.panel.session().handles().size() == 2,
        "live Reshape session",
        20);
  }

  private static void cancelDraggedPoint(ToolPanelHarness ui, List<ToolClient.HandlePoint> before) {
    var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new CanvasFocus();
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    try {
      focus.give(ui.view);
      var origin = pixel(ui.view, 2, 4, 4);
      var destination = pixel(ui.view, 4, 4, 4);
      mouse(ui.view, MouseEvent.MOUSE_PRESSED, origin, MouseEvent.BUTTON1);
      mouse(ui.view, MouseEvent.MOUSE_DRAGGED, destination, MouseEvent.NOBUTTON);
      assertNotEquals(before, ui.panel.session().handles(), "drag must change the local preview");
      ui.panel.layer().run("handles.cancel");
      assertEquals(
          before, ui.panel.session().handles(), "cancel restores the position before release");
      mouse(ui.view, MouseEvent.MOUSE_RELEASED, destination, MouseEvent.BUTTON1);
    } finally {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
    }
  }

  private static void refuseSecondCorner(ToolPanelHarness ui, List<ToolClient.HandlePoint> before) {
    var presented = new AtomicReference<DialogScaffold>();
    var dismissed = new AtomicBoolean();
    ui.panel.presentDialogs((form, title, modal) -> {
      presented.set(form);
      form.onDismiss(() -> dismissed.set(true));
    });
    ui.run("tools.box");
    var form = presented.get();
    assertNotNull(form, "focused grip should offer its two corners");
    var fields =
        descendants(form).filter(JTextField.class::isInstance).map(JTextField.class::cast).toList();
    assertEquals(2, fields.size());
    fields.getFirst().setText("3, 4, 4");
    fields.getLast().setText("invalid");
    form.primaryButton().doClick(0);
    assertFalse(dismissed.get(), "invalid input keeps the form open");
    assertEquals(
        "Enter X, Y and Z in blocks.",
        fields.getLast().getAccessibleContext().getAccessibleDescription());
    assertEquals(
        "3, 4, 4", fields.getFirst().getText(), "keep the valid entry available for correction");
    assertEquals(
        before, ui.panel.session().handles(), "an invalid second corner must not move the first");
    form.dismiss();
    assertTrue(dismissed.get());
  }

  private static void assertWorkerKeptPoints(
      ToolPanelHarness ui, List<ToolClient.HandlePoint> before, String from, String to)
      throws Exception {
    var session = ui.panel.session();
    var range = new ToolClient.RangeValue(from, to);
    // An accepted range crosses the move barrier and returns the worker's handles and overlay.
    SwingUtilities.invokeAndWait(() -> session.range("height", from, to));
    awaitState(
        () ->
            session.ranges().getFirst().value().filter(range::equals).isPresent()
                && !session.overlay().isEmpty(),
        "worker range " + range + " and its overlay",
        20);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(before, session.handles());
      var guides =
          session.overlay().stream()
              .filter(ToolClient.OverlayColumn.class::isInstance)
              .map(ToolClient.OverlayColumn.class::cast)
              .toList();
      assertEquals(
          List.of(List.of(2L, 4L), List.of(6L, 8L)),
          guides.stream().map(column -> List.of(column.x(), column.z())).toList(),
          "the worker's range overlay still follows the original X and Z");
    });
  }

  private static Stream<Component> descendants(Component component) {
    if (component instanceof Container container) {
      return Stream.concat(
          Stream.of(component),
          Arrays.stream(container.getComponents()).flatMap(RealToolRollbackTest::descendants));
    }
    return Stream.of(component);
  }

  private static void mouse(View3dPane pane, int event, java.awt.Point point, int button) {
    int modifiers = event == MouseEvent.MOUSE_DRAGGED ? MouseEvent.BUTTON1_DOWN_MASK : 0;
    pane.dispatchEvent(
        new MouseEvent(pane, event, 0, modifiers, point.x, point.y, 1, false, button));
  }

  private static java.awt.Point pixel(View3dPane pane, double x, double y, double z) {
    var m = pane.viewProjection();
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    var screenX = (m[0] * x + m[4] * y + m[8] * z + m[12]) / w;
    var screenY = (m[1] * x + m[5] * y + m[9] * z + m[13]) / w;
    return new java.awt.Point(
        (int) Math.round((screenX + 1) * pane.getWidth() / 2),
        (int) Math.round((1 - screenY) * pane.getHeight() / 2));
  }

  private static final class CanvasFocus extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }
}
