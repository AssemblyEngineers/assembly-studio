package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The tool that asks for a road and two stations along it, completed with keys and commands only.
class StationKeyboardTest {
  private final LineWorker worker = new LineWorker(Map.of("road_a", LineWorker.curve()));

  private static void select(ToolPanelHarness ui) {
    var start = new WorkspaceEdit.Position(0, 0);
    ui.panel.select(
        InspectorTestHooks.memberSelection(
            new WorkspaceClient.ElementTarget("ends.ae", start),
            new WorkspaceClient.Members(
                new Retained(1, "0".repeat(64), Map.of(), false),
                new WorkspaceClient.ElementRef("road_a", "test_piece", "fixture"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of()),
            false));
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN"})
  void theRoadAndBothStationsNeedNoPointer(ViewMode mode) throws Exception {
    var saved =
        new ToolPanelHarness.DesignBuffer() {
          int edits;

          @Override
          public String text(String path) {
            return "original";
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            edits++;
            done.accept(null);
          }
        };
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, saved))) {
      var stations = ui.panel.layer().stations();
      SwingUtilities.invokeAndWait(() -> {
        ui.view.setMode(mode);
        ui.panel.session().begin(LineWorker.TOOL, LineWorker.target());
        select(ui);
        ui.run("tools.pick");
        ui.run("tools.pick-selected");
      });
      var canvas = onEdt(() -> mode == ViewMode.SCENE ? ui.view : ui.view.sliceView());
      press(canvas, KeyEvent.VK_ENTER);
      assertEquals(StationGesture.Phase.FROM, onEdt(stations::phase));

      press(canvas, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP);
      assertEquals(OptionalLong.of(102), onEdt(stations::at));
      press(canvas, KeyEvent.VK_ENTER);
      assertEquals(OptionalLong.of(102), onEdt(stations::from));
      assertSays(ui, "Step 3 of 3");
      assertSays(ui, "To station");
      assertSays(ui, "From station 102");

      // Escape takes back From, and Return sets it again where the keys still are.
      press(canvas, KeyEvent.VK_ESCAPE);
      assertEquals(StationGesture.Phase.FROM, onEdt(stations::phase));
      assertEquals(OptionalLong.empty(), onEdt(stations::from));
      press(canvas, KeyEvent.VK_ENTER, KeyEvent.VK_BACK_SPACE, KeyEvent.VK_ENTER);
      assertEquals(StationGesture.Phase.TO, onEdt(stations::phase));
      press(canvas, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT);
      assertEquals(OptionalLong.of(102), onEdt(stations::at));
      press(canvas, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);

      assertEquals(List.of(List.of("102", "105")), worker.spans);
      assertEquals(1, worker.count("ae/tool/commit"));
      assertEquals(1, saved.edits);
    }
  }

  @Test
  void arrowsInTheRangeDialogMoveItsNumbersByOne() throws Exception {
    var form = new AtomicReference<DialogScaffold>();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, path -> "original"))) {
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.presentDialogs((dialog, title, modal) -> form.set(dialog));
        ui.panel.session().begin(LineWorker.TOOL, LineWorker.target());
        ui.run("tools.range");
        var fields = fields(form.get());
        fields.getFirst().setText("101");
        fields.getLast().setText("11/2");
        arrow(fields.getFirst(), "UP");
        arrow(fields.getLast(), "DOWN");
        assertEquals("102", fields.getFirst().getText());
        assertEquals("9/2", fields.getLast().getText());
        // Without a field or a station being waited for, the arrows' command does nothing.
        assertNotNull(ui.panel.unavailableReason("tools.station-next"));
        form.get().dismiss();
      });
    }
  }

  @Test
  void anAnswerTooLargeToSendEndsTheGestureAndOffersTheDialog() throws Exception {
    var form = new AtomicReference<DialogScaffold>();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, path -> "original"))) {
      var stations = ui.panel.layer().stations();
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.presentDialogs((dialog, title, modal) -> form.set(dialog));
        ui.panel.session().begin(LineWorker.TOOL, LineWorker.target());
        stations.choose("road_a");
      });
      pump();
      worker.rangeFailure = ServeError.of(-32803, "Response too large", Map.of());
      press(ui.view, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      assertEquals(StationGesture.Phase.NUMBERS, onEdt(stations::phase));
      var offer =
          onEdt(() ->
              buttons(ui.view).stream()
                  .filter(button -> button.isVisible() && "Edit range…".equals(button.getText()))
                  .findFirst()
                  .orElseThrow());
      SwingUtilities.invokeAndWait(offer::doClick);
      assertNotNull(onEdt(form::get), "the dialog opens from the notice");
      SwingUtilities.invokeAndWait(() -> form.get().dismiss());
    }
  }

  @Test
  void finishStaysWhileStationsArePointedAtAndTypedStationsEndThePointing() throws Exception {
    var form = new AtomicReference<DialogScaffold>();
    try (var ui = onEdt(() -> new ToolPanelHarness(Theme.DARK, worker, path -> "original"))) {
      var stations = ui.panel.layer().stations();
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.presentDialogs((dialog, title, modal) -> form.set(dialog));
        ui.panel.session().begin(LineWorker.TOOL, LineWorker.target());
        stations.choose("road_a");
      });
      pump();
      var finish = onEdt(() -> named(ui.view, "drawingFinish"));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(finish.isVisible() && ui.unavailableReason("tools.commit") == null);
        assertEquals(finish.getText(), finish.getToolTipText(), "Return is the stations' key");
        stations.nudge(1);
        var prompt = (JComponent) SwingUtilities.getAncestorOfClass(DrawingPrompt.class, finish);
        prompt.getActionMap().get("finish").actionPerformed(new ActionEvent(prompt, 0, "finish"));
        assertEquals(StationGesture.Phase.TO, stations.phase(), "Return in the prompt sets From");
        ui.run("tools.range");
        var fields = fields(form.get());
        fields.getFirst().setText("101");
        fields.getLast().setText("104");
        ui.run("tools.range");
      });
      pump();
      assertEquals(StationGesture.Phase.IDLE, onEdt(stations::phase));
      assertEquals(List.of(List.of("101", "104")), worker.spans);
      assertTrue(onEdt(finish::getToolTipText).contains("(Enter)"));
      assertEquals(0, worker.count("ae/tool/commit"), "typed stations are previewed only");
    }
  }

  private static AbstractButton named(Container container, String name) {
    return buttons(container).stream()
        .filter(button -> name.equals(button.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static List<AbstractButton> buttons(Container container) {
    var found = new ArrayList<AbstractButton>();
    for (var child : container.getComponents()) {
      if (child instanceof AbstractButton button) found.add(button);
      else if (child instanceof Container inner) found.addAll(buttons(inner));
    }
    return found;
  }

  /// The prompt says where the gesture is in words, whatever the colors in the view.
  private static void assertSays(ToolPanelHarness ui, String words) throws Exception {
    var said = onEdt(() -> said(ui.view));
    assertTrue(said.stream().anyMatch(text -> text.contains(words)), () -> words + " in " + said);
  }

  private static List<String> said(Container container) {
    var found = new ArrayList<String>();
    for (var child : container.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && label.getText() != null) found.add(label.getText());
      if (child instanceof JTextComponent text) found.add(text.getText());
      if (child instanceof Container inner) found.addAll(said(inner));
    }
    return found;
  }

  private static List<JTextField> fields(Container container) {
    var found = new ArrayList<JTextField>();
    for (var child : container.getComponents()) {
      if (child instanceof JTextField field) found.add(field);
      else if (child instanceof Container inner) found.addAll(fields(inner));
    }
    return found;
  }

  private static void arrow(JTextField field, String key) {
    var id = field.getInputMap().get(KeyStroke.getKeyStroke(key));
    field.getActionMap().get(id).actionPerformed(new ActionEvent(field, 0, key));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void escapeWalksBackToThePickAndThenCancelsTheTool(Theme theme) throws Exception {
    try (var ui = onEdt(() -> new ToolPanelHarness(theme, worker, path -> "original"))) {
      var stations = ui.panel.layer().stations();
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.session().begin(LineWorker.TOOL, LineWorker.target());
        stations.choose("road_a");
      });
      pump();
      press(ui.view, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      assertEquals(StationGesture.Phase.TO, onEdt(stations::phase));
      press(ui.view, KeyEvent.VK_ESCAPE);
      assertEquals(StationGesture.Phase.FROM, onEdt(stations::phase));
      press(ui.view, KeyEvent.VK_ESCAPE);
      assertEquals(StationGesture.Phase.ELEMENT, onEdt(stations::phase));
      // The command brings the stations back without picking again.
      SwingUtilities.invokeAndWait(() -> ui.run("tools.stations"));
      assertEquals(StationGesture.Phase.FROM, onEdt(stations::phase));
      press(ui.view, KeyEvent.VK_ESCAPE, KeyEvent.VK_ESCAPE);
      assertNull(onEdt(() -> ui.panel.session().tool()), "the last Escape cancels the drawing");
    }
  }

  private static void press(java.awt.Component canvas, int... keys) throws Exception {
    for (int key : keys) {
      SwingUtilities.invokeAndWait(() ->
          KeyboardFocusManager.getCurrentKeyboardFocusManager()
              .redispatchEvent(
                  canvas,
                  new KeyEvent(
                      canvas,
                      KeyEvent.KEY_PRESSED,
                      System.currentTimeMillis(),
                      0,
                      key,
                      KeyEvent.CHAR_UNDEFINED)));
      pump();
    }
  }
}
