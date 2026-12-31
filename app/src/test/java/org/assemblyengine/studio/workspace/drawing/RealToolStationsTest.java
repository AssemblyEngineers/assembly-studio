package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The test extension's span tool against the Engine: its walk gives the stations, the two that are
/// clicked are written with the road, and the reason the tool gives for refusing others is shown.
class RealToolStationsTest {
  private static final String SPAN = "bay/span.ae";

  @Test
  void theRoadAndTwoClicksWriteCarriesFromAndTo(@TempDir Path temporary) throws Exception {
    var written = new AtomicReference<WorkspaceEdit>();
    onTheWalk(
        temporary,
        written,
        ui -> {
          var stations = ui.panel.layer().stations();
          var line = onEdt(() -> stations.line().orElseThrow());
          var cells = line.cells();
          assertEquals(100, line.start());
          assertEquals(new Point(2, 4, 6), cells.getFirst());
          assertEquals(new Point(14, 4, 14), cells.getLast());
          assertTrue(!cells.contains(new Point(14, 4, 6)), "the Engine's walk rounds the corner");
          for (int i = 1; i < cells.size(); i++) {
            long dx = Math.abs(cells.get(i).x() - cells.get(i - 1).x());
            long dz = Math.abs(cells.get(i).z() - cells.get(i - 1).z());
            assertTrue(Math.max(dx, dz) == 1, "cell " + i + " touches the one before it");
          }

          click(ui.view, cells.get(3));
          assertEquals(OptionalLong.of(103), onEdt(stations::from));
          click(ui.view, cells.get(14));
          awaitState(() -> written.get() != null, "the commit", 20);
        });
    var text = new StringBuilder();
    for (var change : written.get().changes())
      if (change instanceof WorkspaceEdit.FileEdit file)
        file.edits().forEach(edit -> text.append(edit.newText()));
    for (var member : List.of("carries = sample", "from = 103", "to = 114"))
      assertTrue(text.toString().contains(member), () -> member + " in " + text);
  }

  @Test
  void aStationOffTheWalkShowsTheToolsReason(@TempDir Path temporary) throws Exception {
    var written = new AtomicReference<WorkspaceEdit>();
    onTheWalk(
        temporary,
        written,
        ui -> {
          var stations = ui.panel.layer().stations();
          var line = onEdt(() -> stations.line().orElseThrow());
          long last = line.start() + line.cells().size() - 1;
          var reason = "The walk runs from station 100 to " + last + ".";
          var dialogs = new ArrayList<DialogScaffold>();
          SwingUtilities.invokeAndWait(() -> {
            ui.panel.presentDialogs((dialog, title, modal) -> dialogs.add(dialog));
            ui.run("tools.range");
            var fields = all(dialogs.getLast(), JTextField.class);
            fields.get(0).setText("99");
            fields.get(1).setText("103");
            ui.run("tools.range");
          });

          awaitState(() -> !ui.panel.session().busy(), "the tool's answer", 20);
          assertEquals(reason, onEdt(() -> ui.panel.session().notice().text()));
          assertEquals(
              reason,
              onEdt(() ->
                  all(dialogs.getLast(), JTextArea.class).stream()
                      .filter(area -> "toolRangeMessage".equals(area.getName()) && area.isVisible())
                      .findFirst()
                      .orElseThrow()
                      .getText()));
          assertTrue(onEdt(() -> ui.panel.session().ranges().getFirst().value().isEmpty()));
          SwingUtilities.invokeAndWait(() -> dialogs.getLast().dismiss());
        });
    assertNull(written.get(), "a refused range writes nothing");
  }

  private interface OnWalk {
    void run(ToolPanelHarness ui) throws Exception;
  }

  /// Starts the span tool on a new span, picks the road and hands over once the walk has arrived.
  private static void onTheWalk(Path temporary, AtomicReference<WorkspaceEdit> written, OnWalk then)
      throws Exception {
    var runtime = TestEngine.runtime().resolve("ae");
    assertTrue(Files.isExecutable(runtime), "The pinned Engine runtime is required");
    var site = copySite(temporary.resolve("site"));
    Files.writeString(site.resolve("span.ae"), "test_span crossing {}\n");
    var files = List.of("bay/assembly.ae", "bay/piece.ae", "bay/settings.ae", SPAN);
    try (var server =
        WorldServeFixture.connect(runtime, WorldServeFixture.convert(runtime, site))) {
      for (var file : files)
        server.openDocument(Path.of(file), Files.readString(site.resolve(file)));
      var versions = Map.of("bay/assembly.ae", 1, "bay/piece.ae", 1, "bay/settings.ae", 1, SPAN, 1);
      awaitState(
          () -> versions.equals(server.elementVersions()) && !server.elementsStale(),
          "compiled fixture documents",
          20);
      var channel = ServeChannel.over(server);
      var target = new WorkspaceClient.ElementTarget(SPAN, new WorkspaceEdit.Position(0, 0));
      var members =
          new WorkspaceClient(channel).members(SPAN, target.start()).get(20, TimeUnit.SECONDS);
      var buffer =
          new ToolPanelHarness.DesignBuffer() {
            @Override
            public String text(String path) {
              return server.buffer(Path.of(path)).orElse(null);
            }

            @Override
            public void apply(WorkspaceEdit edit, java.util.function.Consumer<String> done) {
              written.set(edit);
              done.accept(null);
            }
          };
      try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, server, channel, buffer))) {
        SwingUtilities.invokeAndWait(() -> ui.panel.useAssembly(Path.of("bay")));
        awaitState(
            () ->
                !ui.panel.loading()
                    && ui.actions.actions().stream()
                        .anyMatch(action -> action.name().equals("Span")),
            "the Span action",
            20);
        var stations = ui.panel.layer().stations();
        SwingUtilities.invokeAndWait(() -> {
          ui.view.setSize(800, 520);
          layout(ui.view);
          ui.view.moveTo(new Camera(8, 4, 10, Math.toRadians(20), Math.toRadians(70), 30));
          ui.panel.select(InspectorTestHooks.memberSelection(target, members, false));
          ui.run(
              ui.actions.actions().stream()
                  .filter(action -> action.name().equals("Span"))
                  .findFirst()
                  .orElseThrow()
                  .id());
        });
        awaitState(
            () -> stations.phase() == StationGesture.Phase.ELEMENT, "the pick to be asked", 20);
        SwingUtilities.invokeAndWait(() -> stations.choose("bay.sample"));
        awaitState(() -> stations.phase() == StationGesture.Phase.FROM, "the walk", 20);

        then.run(ui);
      }
    }
  }

  private static <T extends Component> List<T> all(Container root, Class<T> type) {
    var found = new ArrayList<T>();
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) found.add(type.cast(child));
      if (child instanceof Container inner) found.addAll(all(inner, type));
    }
    return found;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static Path copySite(Path site) throws Exception {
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

  private static void click(View3dPane view, Point cell) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var m = view.viewProjection();
      double x = cell.x() + 0.5, y = cell.y() + 0.5, z = cell.z() + 0.5;
      double w = m[3] * x + m[7] * y + m[11] * z + m[15];
      int px =
          (int)
              Math.round(((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * view.getWidth() / 2);
      int py =
          (int)
              Math.round((1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * view.getHeight() / 2);
      assertTrue(view.editBounds().contains(px, py), cell + " is in view");
      for (int id : new int[] {MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED})
        view.dispatchEvent(
            new MouseEvent(
                view,
                id,
                System.currentTimeMillis(),
                id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0,
                px,
                py,
                1,
                false,
                MouseEvent.BUTTON1));
    });
  }
}
