package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions.Footprint;
import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.ActionSurfaceParityTest;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ToolPanelTest {
  private static final WorkspaceClient.ElementTarget PIECE =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
  private static final String UNREACHABLE_LEVEL =
      "Level -60 can’t be reached. Reachable levels: -61 only.";
  private static final String CHECKING_LEVEL = "Wait for the level check to finish.";

  enum FinishCommand {
    ENTER,
    BUTTON,
    PALETTE
  }

  @Test
  void coordinateEntryPreservesThousandthsAndRejectsLossyValues() {
    assertEquals(new Point(-1500, 0, 4250), InspectorTestHooks.parseCoordinates("-1.5, 0, 4.250"));
    assertEquals(new Point(1000, 2000, 3000), InspectorTestHooks.parseCoordinates("1 2 3"));
    assertThrows(IllegalArgumentException.class, () -> InspectorTestHooks.parseCoordinates("1, 2"));
    assertThrows(
        IllegalArgumentException.class, () -> InspectorTestHooks.parseCoordinates("1.0001, 2, 3"));
    assertThrows(
        IllegalArgumentException.class, () -> InspectorTestHooks.parseCoordinates("NaN, 2, 3"));
    assertThrows(
        IllegalArgumentException.class,
        () -> InspectorTestHooks.parseCoordinates("9223372036854775807, 2, 3"));
  }

  @ParameterizedTest
  @EnumSource(FinishCommand.class)
  void canvasTypingStaysInSyncWithAccessibleMeasurementAtNarrowWidth(FinishCommand command)
      throws Exception {
    var level = padLevel(-61, ignored -> Optional.of(new LevelRange(-61, -61)));
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try (var ui = new ToolPanelHarness(recordedTools())) {
        ui.view.setSize(380, 420);
        var writtenLevels = new ArrayList<MemberValue>();
        ui.panel.session().beginDrawing(padDraft(level, writtenLevels));
        ui.panel.session().addCell(new Point(0, -61, 0));
        focus.give(ui.view);
        ui.view.doLayout();
        var prompt = drawingPrompt(ui);
        ui.view.dispatchEvent(
            new MouseEvent(
                ui.view, MouseEvent.MOUSE_MOVED, 0, 0, 80, 80, 0, false, MouseEvent.NOBUTTON));
        assertAccessibleLevelEntry(ui, focus, prompt, command, writtenLevels);
        assertEscapeRestoresLevelBeforeCancelling(ui, focus, prompt, level);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  private static void assertAccessibleLevelEntry(
      ToolPanelHarness ui,
      Focus focus,
      DrawingPrompt prompt,
      FinishCommand command,
      List<MemberValue> writtenLevels) {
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
    assertEquals(UNREACHABLE_LEVEL, measurement.invalidMessage());
    assertTrue(ui.panel.measurementTyping());
    assertEquals("-60", ui.panel.measurementDisplayValue());

    var accessibleText = input.getAccessibleContext().getAccessibleEditableText();
    assertNotNull(accessibleText);
    accessibleText.setTextContents("0");
    assertEquals("0", input.getText());
    accessibleText.setTextContents("-60");
    assertEquals("-60", input.getText());
    assertEquals(UNREACHABLE_LEVEL, measurement.invalidMessage());

    var finish = finishButton(prompt);
    assertEquals("Add pad", finish.getText());
    assertTrue(finish.getToolTipText().startsWith("Add pad (Enter)"));
    switch (command) {
      case ENTER -> press(focus, canvas, KeyEvent.VK_ENTER);
      case BUTTON -> finish.doClick(0);
      case PALETTE -> chooseFinishInPalette(ui);
    }
    assertEquals(List.of(), writtenLevels, "Refusing the typed level must leave the design alone");
    assertNotNull(ui.panel.session().hostDraft());
    assertEquals("-60", input.getText());
    assertFinishRefused(ui, finish, UNREACHABLE_LEVEL);
    if (command == FinishCommand.PALETTE) assertEquals(UNREACHABLE_LEVEL, ui.messages.getLast());

    accessibleText.setTextContents("-61");
    press(focus, canvas, KeyEvent.VK_ENTER);
    assertNull(ui.panel.session().hostDraft());
    assertEquals(List.of(new MemberValue.IntegerValue(-61)), writtenLevels);
  }

  @Test
  void acceptingAReachableMeasurementChecksTheOtherInputBeforeSaving() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var ui = new ToolPanelHarness(recordedTools())) {
        ui.panel.layer().siteBounds(new Span(new Point(0, -64, 0), new Point(15, -59, 15)));
        var written = new ArrayList<MemberValue>();
        var draft =
            padDraft(padLevel(-61, ignored -> Optional.of(new LevelRange(-61, -58))), written);
        var prompt = openPad(ui, draft);
        var finish = finishButton(prompt);
        assertTrue(Buttons.acts(finish));
        assertTrue(finish.getToolTipText().contains("at level -61 (default)"));

        var input = prompt.measurementField().input();
        input.setText("-58");
        enter(input);
        assertFinishRefused(ui, finish, "Y -58 is outside the site, -64 to -59.");
        assertEquals("-58", input.getText());
        assertTrue(written.isEmpty());

        MenuBars.dispatch(ui, "tools.draw");
        var coordinates =
            descendants(prompt).stream()
                .filter(JTextField.class::isInstance)
                .map(JTextField.class::cast)
                .filter(
                    field -> "Y in blocks".equals(field.getAccessibleContext().getAccessibleName()))
                .findFirst()
                .orElseThrow();
        coordinates.setText("-61");
        input.setText("-59");
        assertFinishRefused(ui, finish, "Press Enter to accept the typed measurement.");
        assertEquals("Add pad", finish.getText());
        enter(input);
        assertEquals("-59", ui.panel.session().footprintLevelText());
        assertFinishRefused(ui, finish, "Submit the typed value or clear the field first.");
        assertSame(draft, ui.panel.session().hostDraft());
        assertTrue(written.isEmpty());

        coordinates.setText("");
        assertTrue(Buttons.acts(finish));
        assertTrue(finish.getToolTipText().contains("at level -59"));
        finish.doClick(0);
        assertEquals(List.of(new MemberValue.IntegerValue(-59)), written);
        assertNull(ui.panel.session().hostDraft());
      }
    });
  }

  @Test
  void unreachablePadLevelExplainsDisabledFinishInEveryTheme() throws Exception {
    try (var ui = onEdt(() -> new ToolPanelHarness(recordedTools()))) {
      SwingUtilities.invokeAndWait(() -> {
        ui.view.setMode(ViewMode.PLAN);
        var level = padLevel(-61, ignored -> Optional.of(new LevelRange(-61, -61)));
        var prompt = openPad(ui, padDraft(level, new ArrayList<>()));
        prompt.measurementField().input().setText("-60");
        assertFinishRefused(ui, finishButton(prompt), UNREACHABLE_LEVEL);
        assertEquals("Add pad", finishButton(prompt).getText());
      });
      ReviewScreenshotTest.shootEveryTheme(
          "drawing-pad-level-refused", ui.view, new Dimension(380, 420));
    }
  }

  @Test
  void validUncommittedLevelDoesNotNameThePreviousDefault() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var ui = new ToolPanelHarness(recordedTools())) {
        var written = new ArrayList<MemberValue>();
        var prompt =
            openPad(
                ui,
                padDraft(padLevel(-61, ignored -> Optional.of(new LevelRange(-61, -60))), written));
        var finish = finishButton(prompt);
        assertTrue(finish.getToolTipText().startsWith("Add pad at level -61 (default)"));
        var input = prompt.measurementField().input();
        input.setText("-60");
        assertFinishRefused(ui, finish, "Press Enter to accept the typed measurement.");
        assertEquals("Add pad", finish.getText());
        finish.doClick(0);
        assertTrue(written.isEmpty());
        enter(input);
        assertEquals(List.of(new MemberValue.IntegerValue(-60)), written);
        assertNull(ui.panel.session().hostDraft());
      }
    });
  }

  @Test
  void refusedAppliedDefaultIsNotNamedByTheFinishAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var ui = new ToolPanelHarness(recordedTools())) {
        var written = new ArrayList<MemberValue>();
        var prompt =
            openPad(
                ui,
                padDraft(padLevel(-60, ignored -> Optional.of(new LevelRange(-61, -61))), written));
        var finish = finishButton(prompt);
        assertFinishRefused(ui, finish, UNREACHABLE_LEVEL);
        assertEquals("Add pad", finish.getText());
        assertTrue(finish.getToolTipText().startsWith("Add pad (Enter)"));
        finish.doClick(0);
        assertTrue(written.isEmpty());
      }
    });
  }

  @Test
  void aPendingLevelCheckCannotSaveAnOldDraftOrFinishTheNextDrawing() throws Exception {
    var oldReach = new PendingReach();
    var newReach = new PendingReach();
    var oldWrites = new ArrayList<MemberValue>();
    var newWrites = new ArrayList<MemberValue>();
    var oldDraft = padDraft(padLevel(-61, oldReach), oldWrites);
    var newDraft = padDraft(padLevel(-62, newReach), newWrites);
    try (var ui = onEdt(() -> new ToolPanelHarness(recordedTools()))) {
      SwingUtilities.invokeAndWait(() -> {
        var prompt = openPad(ui, oldDraft);
        enterPendingLevel(ui, prompt, "-60");
        MenuBars.dispatch(ui, "tools.cancel");
        assertNull(ui.panel.session().hostDraft());
        assertEquals(
            List.of(new Footprint(0, 0, 5, 0), new Footprint(0, 0, 5, 1)), oldReach.cancelled);

        openPad(ui, newDraft);
        assertEquals("-62", prompt.measurementField().input().getText());
        enterPendingLevel(ui, prompt, "-59");
        oldReach.answer = new LevelRange(-60, -59);
        newReach.answer = new LevelRange(-62, -61);
      });

      String refusal = "Level -59 can’t be reached. Reachable levels: -62 to -61.";
      var prompt = onEdt(() -> drawingPrompt(ui));
      awaitState(
          () -> refusal.equals(ui.unavailableReason("tools.commit")),
          "the new drawing's checked level refusal");
      SwingUtilities.invokeAndWait(() -> {
        assertSame(newDraft, ui.panel.session().hostDraft());
        assertFinishRefused(ui, finishButton(prompt), refusal);
        chooseFinishInPalette(ui);
        assertEquals(refusal, ui.messages.getLast());
        assertTrue(oldWrites.isEmpty());
        assertTrue(newWrites.isEmpty());

        var input = prompt.measurementField().input();
        input.setText("-61");
        enter(input);
        assertEquals(List.of(new MemberValue.IntegerValue(-61)), newWrites);
        assertNull(ui.panel.session().hostDraft());
      });
    }
  }

  private static DrawingPrompt openPad(ToolPanelHarness ui, ToolSession.HostDraft draft) {
    ui.panel.session().beginDrawing(draft);
    ui.panel.session().addCell(new Point(0, -61, 0));
    var prompt = drawingPrompt(ui);
    var input = prompt.measurementField().input();
    input.setText("6");
    enter(input);
    input.setText("2");
    enter(input);
    assertEquals("Level in blocks", input.getAccessibleContext().getAccessibleName());
    return prompt;
  }

  private static void enterPendingLevel(ToolPanelHarness ui, DrawingPrompt prompt, String value) {
    var input = prompt.measurementField().input();
    input.setText(value);
    enter(input);
    assertEquals(value, input.getText());
    assertFinishRefused(ui, finishButton(prompt), CHECKING_LEVEL);
  }

  private static void enter(JTextField field) {
    Object binding = field.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
    field
        .getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, "Enter"));
  }

  private static void assertFinishRefused(ToolPanelHarness ui, JButton finish, String reason) {
    BlockedButtons.assertInert(finish);
    assertTrue(finish.getAccessibleContext().getAccessibleDescription().contains(reason));
    assertEquals(reason, ui.unavailableReason("tools.commit"));
  }

  private static DrawingPrompt drawingPrompt(ToolPanelHarness ui) {
    return descendants(ui.view).stream()
        .filter(DrawingPrompt.class::isInstance)
        .map(DrawingPrompt.class::cast)
        .findFirst()
        .orElseThrow();
  }

  private static JButton finishButton(DrawingPrompt prompt) {
    return descendants(prompt).stream()
        .filter(JButton.class::isInstance)
        .map(JButton.class::cast)
        .filter(button -> "drawingFinish".equals(button.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static void chooseFinishInPalette(ToolPanelHarness ui) {
    var palette = ActionSurfaceParityTest.palette(ui);
    palette.search().setText("Finish drawing");
    assertTrue(
        palette.results().getSelectedValue() instanceof StudioAction action
            && action.id().equals("tools.commit"));
    palette.chooseSelected();
  }

  private static void assertEscapeRestoresLevelBeforeCancelling(
      ToolPanelHarness ui, Focus focus, DrawingPrompt prompt, ToolSession.FootprintLevel level) {
    var canvas = ui.view;
    var writtenLevels = new ArrayList<MemberValue>();
    ui.panel.session().beginDrawing(padDraft(level, writtenLevels));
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
    assertEquals(List.of(), writtenLevels);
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
    panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
    assertNull(actions.unavailableReason(start));
    assertFalse(panel.ownsActiveTool("fixture.test", "reshape"));
    var job = new AtomicBoolean(true);
    var cancelled = new AtomicBoolean();
    var running = new AtomicReference<>("Solving piece");
    panel.externalJobs(job::get, running::get, () -> cancelled.set(true));
    // The strip and the reasons name the solve as the Inspector does, not as a tool job.
    assertEquals("Solving piece…", actions.unavailableReason(start));
    assertEquals(
        List.of("Cancel solve"),
        descendants(ui.view).stream()
            .filter(AbstractButton.class::isInstance)
            .map(AbstractButton.class::cast)
            .filter(Component::isVisible)
            .filter(button -> "tools.cancel-job".equals(button.getActionCommand()))
            .map(AbstractButton::getText)
            .toList());
    assertTrue(
        descendants(ui.view).stream()
            .filter(DrawingPrompt.class::isInstance)
            .map(prompt -> prompt.getAccessibleContext().getAccessibleName())
            .anyMatch(name -> name != null && name.contains("Solving piece…")));
    running.set(null);
    assertEquals("A solve is running.", actions.unavailableReason(start));
    assertNull(panel.unavailableReason("tools.cancel-job"));
    panel.run("tools.cancel-job");
    assertTrue(cancelled.get());
    job.set(false);
    panel.select(InspectorTestHooks.memberSelection(PIECE, members, true));
    assertFalse(actions.unavailableReason(start).contains("locked library"));
    var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", PIECE.start());
    panel.select(InspectorTestHooks.memberSelection(library, members, true));
    assertTrue(actions.unavailableReason(start).contains("locked library"));
    panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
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
    var result = new ArrayList<Component>();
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
        ui.panel.select(InspectorTestHooks.memberSelection(PIECE, members, false));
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

  private static ToolSession.HostDraft padDraft(
      ToolSession.FootprintLevel level, List<MemberValue> writtenLevels) {
    return new ToolSession.HostDraft(
        "Add pad",
        "",
        false,
        new ToolClient.Box(),
        List.of(),
        (points, value, done) -> {
          writtenLevels.add(value);
          done.accept(null);
        },
        null,
        "Add pad",
        new ToolSession.Footprint(level, null));
  }

  private static ToolSession.FootprintLevel padLevel(long initial, ToolSession.LevelReach reach) {
    return new ToolSession.FootprintLevel(
        "Pad level", MemberType.INTEGER, new MemberValue.IntegerValue(initial), reach);
  }

  private static final class PendingReach implements ToolSession.LevelReach {
    final List<Footprint> cancelled = new ArrayList<>();
    LevelRange answer;

    @Override
    public Optional<ReachableLevels> of(Optional<Footprint> footprint) {
      return Optional.ofNullable(answer);
    }

    @Override
    public void cancel(Optional<Footprint> footprint) {
      cancelled.add(footprint.orElseThrow());
    }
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
