package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

class ToolPanelTest {
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));

  @Test
  void coordinateEntryPreservesThousandthsAndRejectsLossyValues() {
    assertEquals(new Point(-1500, 0, 4250), ToolPanel.parseCoordinates("-1.5, 0, 4.250"));
    assertEquals(new Point(1000, 2000, 3000), ToolPanel.parseCoordinates("1 2 3"));
    assertThrows(IllegalArgumentException.class, () -> ToolPanel.parseCoordinates("1, 2"));
    assertThrows(IllegalArgumentException.class, () -> ToolPanel.parseCoordinates("1.0001, 2, 3"));
    assertThrows(IllegalArgumentException.class, () -> ToolPanel.parseCoordinates("NaN, 2, 3"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolPanel.parseCoordinates("9223372036854775807, 2, 3"));
  }

  @Test
  void canvasTypingStaysInSyncWithAccessibleMeasurementAtNarrowWidth() throws Exception {
    var level =
        new ToolSession.FootprintLevel(
            "Pad level",
            MemberType.INTEGER,
            new MemberValue.IntegerValue(-61),
            ignored -> Optional.of(new LevelRange(-61, -61)));
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try (var ui = new ToolPanelHarness(recordedTools())) {
        ui.view.setSize(380, 420);
        ui.panel.session().beginDrawing(padDraft(level));
        ui.panel.session().addCell(new Point(0, -61, 0));
        focus.give(ui.view);
        ui.view.doLayout();
        var prompt =
            descendants(ui.view).stream()
                .filter(DrawingPrompt.class::isInstance)
                .map(DrawingPrompt.class::cast)
                .findFirst()
                .orElseThrow();
        ui.view.dispatchEvent(
            new MouseEvent(
                ui.view, MouseEvent.MOUSE_MOVED, 0, 0, 80, 80, 0, false, MouseEvent.NOBUTTON));
        assertAccessibleLevelEntry(ui, focus, prompt);
        assertEscapeRestoresLevelBeforeCancelling(ui, focus, prompt, level);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  private static void assertAccessibleLevelEntry(
      ToolPanelHarness ui, Focus focus, DrawingPrompt prompt) {
    var canvas = ui.view;
    var measurement = prompt.measurementField();
    var input = measurement.input();
    key(focus, canvas, KeyEvent.VK_6, '6');
    assertEquals("6", input.getText());
    assertTrue(ui.panel.measurementTyping());
    press(focus, canvas, KeyEvent.VK_ENTER);
    assertEquals("Length in blocks", input.getAccessibleContext().getAccessibleName());

    key(focus, canvas, KeyEvent.VK_2, '2');
    press(focus, canvas, KeyEvent.VK_ENTER);
    assertEquals("Level in blocks", input.getAccessibleContext().getAccessibleName());
    assertEquals("-61", input.getText());

    key(focus, canvas, KeyEvent.VK_MINUS, '-');
    key(focus, canvas, KeyEvent.VK_6, '6');
    key(focus, canvas, KeyEvent.VK_0, '0');
    assertEquals("-60", input.getText());
    assertEquals(
        "Level -60 can't be reached. Reachable levels: -61 only.", measurement.invalidMessage());
    assertTrue(ui.panel.measurementTyping());
    assertEquals("-60", ui.panel.measurementDisplayValue());

    var accessibleText = input.getAccessibleContext().getAccessibleEditableText();
    assertNotNull(accessibleText);
    accessibleText.setTextContents("0");
    assertEquals("0", input.getText());
    accessibleText.setTextContents("-60");
    assertEquals("-60", input.getText());
    assertEquals(
        "Level -60 can't be reached. Reachable levels: -61 only.", measurement.invalidMessage());

    accessibleText.setTextContents("-61");
    press(focus, canvas, KeyEvent.VK_ENTER);
    assertNull(ui.panel.session().hostDraft());
  }

  private static void assertEscapeRestoresLevelBeforeCancelling(
      ToolPanelHarness ui, Focus focus, DrawingPrompt prompt, ToolSession.FootprintLevel level) {
    var canvas = ui.view;
    ui.panel.session().beginDrawing(padDraft(level));
    ui.panel.session().addCell(new Point(0, -61, 0));
    ui.panel.session().oppositeCorner(new Point(1, -61, 1));
    focus.give(canvas);
    String defaultLevel = prompt.measurementField().input().getText();
    key(focus, canvas, KeyEvent.VK_5, '5');
    assertEquals("5", prompt.measurementField().input().getText());
    press(focus, canvas, KeyEvent.VK_ESCAPE);
    assertEquals(defaultLevel, prompt.measurementField().input().getText());
    press(focus, canvas, KeyEvent.VK_ESCAPE);
    assertNull(ui.panel.session().hostDraft());
  }

  @Test
  void discoveredToolActionsFollowTheSelectedKindAndLockedStateAndLeaveWithThePanel()
      throws Exception {
    var channel = recordedTools();
    var members = new WorkspaceClient(channel).members(PIECE.path(), PIECE.start()).join();
    var tool = new ToolClient(channel).list().join().getFirst();
    try (var ui = onEdt(() -> new ToolPanelHarness(channel))) {
      awaitState(() -> !ui.panel.loading(), "recorded tool catalog");
      SwingUtilities.invokeAndWait(() -> {
        assertDiscoveredToolAvailability(ui, members, tool);
        checkKeptCornerForm(ui.panel);
        ui.panel.close();
        assertTrue(ui.actions.actions().isEmpty());
      });
    }
  }

  private static void assertDiscoveredToolAvailability(
      ToolPanelHarness ui, WorkspaceClient.Members members, ToolClient.ToolInfo tool) {
    var panel = ui.panel;
    var actions = ui.actions;
    var start = startAction(ui);
    assertTrue(actions.actions().stream().noneMatch(a -> a.id().startsWith("tools.solve.")));
    assertNotNull(actions.unavailableReason(start));
    panel.select(new ElementInspector.MemberSelection(PIECE, members, false));
    assertNull(actions.unavailableReason(start));
    assertFalse(panel.ownsActiveTool("fixture.test", "reshape"));
    var job = new AtomicBoolean(true);
    var cancelled = new AtomicBoolean();
    panel.externalJobs(job::get, () -> cancelled.set(true));
    assertTrue(actions.unavailableReason(start).contains("job"));
    assertNull(panel.unavailableReason("tools.cancel-job"));
    panel.run("tools.cancel-job");
    assertTrue(cancelled.get());
    job.set(false);
    panel.select(new ElementInspector.MemberSelection(PIECE, members, true));
    assertFalse(actions.unavailableReason(start).contains("locked library"));
    var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", PIECE.start());
    panel.select(new ElementInspector.MemberSelection(library, members, true));
    assertTrue(actions.unavailableReason(start).contains("locked library"));
    panel.select(new ElementInspector.MemberSelection(PIECE, members, false));
    panel.session().begin(tool, Target.of("piece.ae", PIECE.start()));
    assertTrue(panel.ownsActiveTool("fixture.test", "reshape"));
    assertFalse(panel.ownsActiveTool("another.component", "reshape"));
    assertFalse(panel.ownsActiveTool("fixture.test", "another-tool"));
    job.set(true);
    assertFalse(panel.ownsActiveTool("fixture.test", "reshape"));
    job.set(false);
    panel.run("tools.pick");
    assertEquals("Preview selection", panel.drawingActionName("tools.pick"));
    assertEquals("Clear selection", panel.drawingActionName("tools.cancel"));
    panel.run("tools.cancel");
    assertNull(panel.drawingActionName("tools.pick"));
  }

  private static void checkKeptCornerForm(ToolPanel panel) {
    var form = new AtomicReference<DialogScaffold>();
    var dismissed = new AtomicBoolean();
    panel.presentDialogs((scaffold, title, modal) -> {
      form.set(scaffold);
      scaffold.onDismiss(() -> dismissed.set(true));
    });
    var before = panel.session().handles();
    panel.run("tools.box");
    var fields =
        descendants(form.get()).stream()
            .filter(JTextField.class::isInstance)
            .map(JTextField.class::cast)
            .toList();
    fields.getFirst().setText("3, 4, 4");
    String second = fields.getLast().getText();
    fields.getLast().setText("not a position");
    form.get().primaryButton().doClick(0);
    assertFalse(dismissed.get());
    assertEquals(before, panel.session().handles());
    assertNotNull(fields.getLast().getAccessibleContext().getAccessibleDescription());
    assertEquals("3, 4, 4", fields.getFirst().getText());
    fields.getLast().setText(second);
    form.get().primaryButton().doClick(0);
    assertTrue(dismissed.get());
    assertEquals(new Point(3000, 4000, 4000), panel.session().handles().getFirst().position());
  }

  private static List<Component> descendants(Container parent) {
    var result = new java.util.ArrayList<Component>();
    for (var child : parent.getComponents()) {
      result.add(child);
      if (child instanceof Container container) result.addAll(descendants(container));
    }
    return result;
  }

  @Test
  void toolsStayAvailableWhileTheDesignHasFindingsAndRefuseWithoutARunningEngine()
      throws Exception {
    var channel = recordedTools();
    var members = new WorkspaceClient(channel).members(PIECE.path(), PIECE.start()).join();
    var language = new ToolPanelHarness.CatalogLanguage(LanguageServer.State.PAUSED, true);
    try (var ui =
        onEdt(
            () -> new ToolPanelHarness(Theme.DARK, language.server, channel, path -> "original"))) {
      awaitState(() -> !ui.panel.loading(), "recorded tool catalog with findings");
      SwingUtilities.invokeAndWait(() -> {
        ui.panel.select(new ElementInspector.MemberSelection(PIECE, members, false));
        assertNull(ui.actions.unavailableReason(startAction(ui)));
        language.setState(LanguageServer.State.RELOADING);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(EngineReadiness.STARTING, ui.actions.unavailableReason(startAction(ui)));
        language.setState(LanguageServer.State.STOPPED);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(EngineReadiness.NOT_RUNNING, ui.actions.unavailableReason(startAction(ui)));
        assertEquals(EngineReadiness.NOT_RUNNING, ui.panel.unavailableReason("tools.scratch"));
      });
    }
  }

  private static String startAction(ToolPanelHarness ui) {
    return ui.actions.actions().stream()
        .map(action -> action.id())
        .filter(id -> id.startsWith("tools.start."))
        .findFirst()
        .orElseThrow();
  }

  private static RecordedServe recordedTools() {
    return new RecordedServe(
        Path.of(System.getProperty("studio.root", ".."))
            .resolve("fixtures/test-extension/recordings"));
  }

  private static ToolSession.HostDraft padDraft(ToolSession.FootprintLevel level) {
    return new ToolSession.HostDraft(
        "Add pad",
        "",
        false,
        new ToolClient.Box(),
        List.of(),
        (points, value, done) -> done.accept(null),
        null,
        "Add pad",
        new ToolSession.Footprint(level, null));
  }

  private static void key(Focus focus, Component canvas, int keyCode, char character) {
    focus.redispatchEvent(
        canvas, new KeyEvent(canvas, KeyEvent.KEY_PRESSED, 0, 0, keyCode, character));
    focus.redispatchEvent(
        canvas, new KeyEvent(canvas, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, character));
    focus.redispatchEvent(
        canvas, new KeyEvent(canvas, KeyEvent.KEY_RELEASED, 0, 0, keyCode, character));
  }

  private static void press(Focus focus, Component canvas, int keyCode) {
    focus.redispatchEvent(
        canvas, new KeyEvent(canvas, KeyEvent.KEY_PRESSED, 0, 0, keyCode, KeyEvent.CHAR_UNDEFINED));
    focus.redispatchEvent(
        canvas,
        new KeyEvent(canvas, KeyEvent.KEY_RELEASED, 0, 0, keyCode, KeyEvent.CHAR_UNDEFINED));
  }

  private static final class Focus extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }
}
