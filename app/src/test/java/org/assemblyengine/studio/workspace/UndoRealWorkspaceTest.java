package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.inspector.DesignMessagePanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The real workspace against the real engine: an Inspector edit says how to undo it, and the Edit
/// menu and the Undo link beside the message both undo it from a toolbar button.
class UndoRealWorkspaceTest {
  private static final Path GRADE = EarthworksWorkspaceFixture.WORLD_DESIGN;
  private static final String CUT_SLOPE = "field-cut_slope";
  private static final String CUT_SLOPE_UPDATED = "Cut slope updated.";
  private static final String PAD_RESIZED = "Pad 1 resized.";
  private static final String UNDO_DESIGN_EDIT = "edit.undo-workspace-edit";
  @TempDir Path temporary;

  @Test
  void removingAnOverrideNamesTheRestoredAssemblyValue() throws Exception {
    var view =
        openEarthworks(
            """

            earthwork resettable {
              areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
              cut_slope = 3/4
            }
            """);
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.resettable"));
      var inspector = edt(view::elementInspector);
      var sourceControl =
          waitFor(() -> find(inspector, "source-cut_slope--1-null"), "assembly value source");
      var reset =
          (AbstractButton)
              find(
                  sourceControl,
                  component ->
                      component instanceof AbstractButton button
                          && "inspector.resetToSite".equals(button.getActionCommand()));
      assertNotNull(reset, "Reset to assembly value button");
      assertTrue(edt(() -> source(view).getText().contains("cut_slope = 3/4")));
      var resetName = edt(() -> reset.getAccessibleContext().getAccessibleName());
      assertTrue(resetName.startsWith("Reset to assembly value "), resetName);
      assertEquals("inspector.resetToSite", edt(reset::getActionCommand));
      SwingUtilities.invokeAndWait(() -> reset.doClick(0));
      awaitState(
          () -> messageText(view).startsWith("Cut slope uses the assembly value again."),
          "outcome naming the restored assembly value",
          30);
      assertFalse(edt(() -> source(view).getText().contains("cut_slope =")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Typing in the design file while a pad grip is still held refuses the drag: the typing makes
  /// the Inspector set the pad's grips aside until the engine answers, which cancels the drag and
  /// says the file changed, and the release writes nothing. The typing stays, and once the engine
  /// answers for the typed design the grips work again.
  @Test
  void typingDuringAGripDragRefusesTheDragAndKeepsTheTyping() throws Exception {
    var view = openEarthworks("");
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      var shapes = edt(view::shapesForTest);
      var pad = new ShapeId("pads", 0, "box");
      var preview = edt(view::view3dPane);
      var canvas = edt(preview::sliceView);
      awaitState(
          () -> view.elementInspector().currentMembers() != null && shapes.contains(pad),
          "grade members with the pad",
          30);
      String original = edt(() -> source(view).getText());
      String typed = original.replace("level = -60", " level = -60");
      String typedAndResized = typed.replace("max = [7, -56, 7]", "max = [8, -56, 7]");
      assertNotEquals(typed, typedAndResized, "The fixture starts with an inline pad.");
      SwingUtilities.invokeAndWait(() -> {
        // The caret already sits in the pad, so typing never moves the selection elsewhere.
        var source = source(view);
        source.setCaretPosition(source.getText().indexOf("level = -60"));
        shapes.select(pad, view);
        preview.setMode(ViewMode.PLAN);
        layout(view);
        focus.focus(canvas);
        var from = canvas.shapePixel(8, -60, 8);
        var to = canvas.shapePixel(9, -60, 8);
        mouse(
            canvas,
            MouseEvent.MOUSE_PRESSED,
            from,
            MouseEvent.BUTTON1_DOWN_MASK,
            MouseEvent.BUTTON1);
        mouse(
            canvas,
            MouseEvent.MOUSE_DRAGGED,
            to,
            MouseEvent.BUTTON1_DOWN_MASK,
            MouseEvent.NOBUTTON);
        focus.type(source, ' ');
        focus.focus(canvas);
        mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0, MouseEvent.BUTTON1);
        assertTrue(
            preview
                .readoutText()
                .contains("Drag cancelled: bay/grade.ae changed while you were dragging."),
            preview.readoutText());
        assertEquals(typed, source.getText());
        assertNotNull(preview.selectedGripUnavailable(), "No grip stays for the old text");
      });
      // The engine answers for the typed design; the refused drag is never written late, and a
      // fresh drag on the grips that come back resizes the pad beside the typing.
      awaitState(() -> preview.selectedGripUnavailable() == null, "grips for the typed design", 30);
      awaitText(
          edt(() -> source(view)),
          typedAndResized::equals,
          () -> {
            assertEquals(typed, source(view).getText(), "Only the typing changed the design");
            shapes.select(pad, view);
            layout(view);
            focus.focus(canvas);
            drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
          },
          "a fresh drag after the engine answered");
      assertEquals(typedAndResized, edt(() -> source(view).getText()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anInspectorEditIsUndoneFromTheEditMenuAndFromTheLinkBesideItsMessage() throws Exception {
    var opened = openEarthworks("", Theme.DARK, null, null);
    var view = opened.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      var first = waitFor(() -> currentSlopeField(opened), "cut slope field of the current design");
      var source = edt(() -> source(view));
      String before = edt(source::getText);
      assertFalse(before.contains("cut_slope = 3/4"));
      var link = editSlopeAndFindRecoveryBeforeItsNotice(view, source, first);
      DesignEditUndoTest.awaitIdle(opened.operations());
      awaitText(
          source,
          before::equals,
          () -> {
            assertUndoOffer(view, link, CUT_SLOPE_UPDATED);
            undoFromEditMenu(view);
          },
          "menu undo");
      DesignEditUndoTest.awaitIdle(opened.operations());
      assertFalse(edt(link::isVisible), "Menu undo clears the first edit's link.");

      // Undo replaces the Inspector form while the engine checks the restored buffer.
      var second =
          waitFor(
              () -> {
                var field = currentSlopeField(opened);
                return field == first ? null : field;
              },
              "the cut slope field for the restored design");
      awaitText(
          source,
          text -> text.contains("cut_slope = 2/3"),
          () -> enterSlope(second, "2/3"),
          "the second slope edit");
      undoFromStatusLink(opened, source, before, CUT_SLOPE_UPDATED, "link undo");

      moveAreaAndCheckHistory(opened);
      dragPadAndUndoAroundTyping(opened);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static AbstractButton editSlopeAndFindRecoveryBeforeItsNotice(
      WorkspaceView view, RSyntaxTextArea source, JTextField field) throws Exception {
    var beforeNotice =
        new FutureTask<>(() -> {
          var link = statusRecovery(view);
          assertFalse(
              link.isVisible() && UNDO_DESIGN_EDIT.equals(link.getActionCommand()),
              "The buffer changes before the edit offers Undo.");
          return link;
        });
    awaitText(
        source,
        text -> {
          if (!text.contains("cut_slope = 3/4")) return false;
          // Queue this from the document event. The worker cannot queue the edit's completion
          // until the buffer update returns, so this sees the control before it is labeled Undo.
          SwingUtilities.invokeLater(beforeNotice);
          return true;
        },
        () -> enterSlope(field, "3/4"),
        "the first slope edit");
    return beforeNotice.get();
  }

  private static void assertUndoOffer(WorkspaceView view, AbstractButton link, String outcome) {
    var message = messageText(view);
    assertTrue(message.startsWith(outcome), message);
    assertTrue(
        message.endsWith("Undo with Command Z.") || message.endsWith("Undo with Ctrl Z."), message);
    assertTrue(link.isVisible(), () -> "Expected an Undo link beside " + message);
    assertEquals(UNDO_DESIGN_EDIT, link.getActionCommand());
    assertEquals("Undo", link.getText());
  }

  private static void undoFromEditMenu(WorkspaceView view) {
    try (var focus = new DesignEditUndoTest.Focus()) {
      var button = (JButton) ExtensionUiFixture.named(view, "workspaceSolve");
      var edit = MenuBars.build(view).getMenu(1);
      var undo = item(edit, "edit.undo");
      focus.focus(button);
      for (var listener : edit.getMenuListeners()) listener.menuSelected(new MenuEvent(edit));
      assertTrue(Buttons.acts(undo), undo.getToolTipText());
      assertTrue(undo.getText().startsWith("Undo Set "), undo.getText());
      assertTrue(undo.getText().toLowerCase().contains("cut slope"), undo.getText());
      undo.doClick(0);
    }
  }

  private static void moveAreaAndCheckHistory(Opened opened) throws Exception {
    var view = opened.view();
    var inspector = edt(view::elementInspector);
    var shapes = edt(view::shapesForTest);
    var shape =
        waitFor(
            () -> currentGradeMembers(opened) ? shapes.currentShape().orElse(null) : null,
            "the current shape of the rebuilt Inspector");
    var span = ((MemberValue.BoxValue) shape.value()).span();
    var moved = new MemberValue.BoxValue(new Span(eastOf(span.min()), eastOf(span.max())));
    var done = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() ->
        inspector.commit(
            shape.id(), shapes.withValue(shape.id(), moved), () -> true, done::complete));
    assertNull(done.get(30, TimeUnit.SECONDS));
    assertEquals("Undo Move Area 1", edt(() -> view.historyActionName(false, inspector)));
  }

  private static Point eastOf(Point point) {
    return new Point(point.x() + 1, point.y(), point.z());
  }

  private static void enterSlope(JTextField field, String value) {
    field.setText(value);
    field.postActionEvent();
  }

  private static JTextField currentSlopeField(Opened opened) {
    if (!currentGradeMembers(opened)) return null;
    return find(opened.view().elementInspector(), CUT_SLOPE) instanceof JTextField field
            && field.isEnabled()
        ? field
        : null;
  }

  private static boolean currentGradeMembers(Opened opened) {
    var engine = opened.engine();
    var selected = opened.view().elementInspector().currentMembers();
    if (selected == null || selected.readOnly() || engine.checkingDesign()) return false;
    var members = selected.members();
    return "bay.grade".equals(members.element().name())
        && engine.elementsSnapshot().filter(members.retained().snapshot()::equals).isPresent()
        && members.retained().versions().equals(engine.fileVersions());
  }

  @Test
  void aCommittedBowlFloorRoundTripsThroughUndoAndRedoInTheRealWorkspace() throws Exception {
    String bowl =
        """

        landform basin {
          shape = bowl
          points = [[4, 0, 4], [8, 0, 4], [7, 0, 8]]
          height = 4
          floor  =   -60 # Keep the bowl floor aligned.
        }
        """;
    var opened = openEarthworks(bowl, Theme.DARK, null, null);
    var view = opened.view();
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.basin"));
      var initial = awaitFloor(view, "-60");
      String original = edt(() -> source(view).getText());
      assertTrue(original.endsWith(bowl));
      String changed = original.replace("floor  =   -60", "floor  =   -61");
      var source = edt(() -> source(view));
      awaitText(
          source,
          changed::equals,
          () -> {
            initial.setText("-61");
            initial.postActionEvent();
          },
          "new bowl floor source");
      var committed = awaitFloor(view, "-61");
      awaitText(
          source, original::equals, () -> focus.press(committed, "edit.undo"), "bowl floor undo");
      var undone = awaitFloor(view, "-60");
      DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
      awaitText(source, changed::equals, () -> focus.press(undone, "edit.redo"), "bowl floor redo");
      awaitFloor(view, "-61");
      assertEquals(changed, save(opened), "saved bowl floor");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void delayedPrintExplainsTheWaitAndRetryWritesOnce(Theme theme) throws Exception {
    var gate = new DelayedWorkspacePrint(temporary);
    var clock = new ManualEngineTimer();
    var opened = openEarthworks("", theme, gate, clock);
    var view = opened.view();
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      var inspector = edt(view::elementInspector);
      var saving = new ManualSaveClock();
      SwingUtilities.invokeAndWait(() -> InspectorTestHooks.useSaveClock(inspector, saving));
      var original =
          new OriginalDesign(Files.readString(opened.file()), edt(() -> source(view).getText()));
      var scenario = new DelayedEdits(opened, gate, theme, focus, saving);
      retryInspectorEdit(scenario, clock, original);
      retryGripEdit(scenario, original.buffer());
    } finally {
      closeEarthworks(view, clock);
    }
  }

  private record OriginalDesign(String disk, String buffer) {}

  private record DelayedEdits(
      Opened opened,
      DelayedWorkspacePrint gate,
      Theme theme,
      DesignEditUndoTest.Focus focus,
      ManualSaveClock saving) {
    WorkspaceView view() {
      return opened.view();
    }
  }

  private void retryInspectorEdit(
      DelayedEdits scenario, ManualEngineTimer clock, OriginalDesign original) throws Exception {
    var opened = scenario.opened();
    var view = opened.view();
    var inspector = edt(view::elementInspector);
    var source = edt(() -> source(view));
    var field =
        waitFor(() -> currentSlopeField(opened), "editable cut slope field of the current design");
    SwingUtilities.invokeAndWait(() -> {
      field.setText("3/4");
      scenario.focus().focus(field);
      field.postActionEvent();
      assertNull(find(inspector, "inspectorSavingEdit"), "Do not flash on fast edits");
    });
    awaitPrint(() -> scenario.gate().ready(1), "first print held after the real engine replied");
    var size = new Dimension(480, 660);
    captureSaving(
        scenario.saving(),
        inspector,
        "inspectorSavingEdit",
        "inspector-edit",
        scenario.theme(),
        size);
    interruptInspectorPrint(scenario, inspector, clock);

    var retry =
        waitFor(
            () ->
                (JButton)
                    find(
                        inspector,
                        component ->
                            component instanceof JButton button
                                && "inspector.retry-edit".equals(button.getActionCommand())),
            "Inspector retry after print failure");
    assertEquals("Retry", edt(retry::getText));
    assertEquals("3/4", edt(() -> ((JTextField) find(inspector, CUT_SLOPE)).getText()));
    var problem =
        edt(() ->
            (JTextArea)
                find(
                    SwingUtilities.getAncestorOfClass(DesignMessagePanel.class, retry),
                    "designMessageText"));
    var message = edt(problem::getText);
    assertTrue(message.contains("wasn’t saved."), message);
    if (scenario.theme() == Theme.HIGH_CONTRAST)
      assertTrue(message.contains("The engine didn’t answer in time."), message);
    if (scenario.theme() == Theme.DARK)
      assertTrue(message.contains("You cancelled the edit."), message);
    ReviewScreenshotTest.shoot("inspector-save-retry", scenario.theme(), inspector, size);
    releaseLateReply(scenario, 1, original);

    awaitText(
        source,
        text -> text.contains("cut_slope = 3/4"),
        () -> clickRetryTwice(retry),
        "the retried slope");
    awaitState(() -> messageText(view).startsWith(CUT_SLOPE_UPDATED), "slope saved once", 30);
    assertEquals(2, scenario.gate().requests());
    assertTrue(save(opened).contains("cut_slope = 3/4"), "slope saved to disk");
    undoFromStatusLink(opened, source, original.buffer(), CUT_SLOPE_UPDATED, "one undo of retry");
  }

  private void interruptInspectorPrint(
      DelayedEdits scenario, ElementInspector inspector, ManualEngineTimer clock) throws Exception {
    var view = scenario.view();
    switch (scenario.theme()) {
      case HIGH_CONTRAST -> {
        // The client deadline outlives the engine's compile limit.
        clock.advance(Duration.ofSeconds(151));
        awaitPrint(() -> scenario.gate().cancelled(1), "Studio to cancel the timed-out print");
      }
      case DARK -> {
        awaitState(
            () -> view.unavailableReason("inspector.redraw") == null,
            "the selected area's redraw action",
            30);
        SwingUtilities.invokeAndWait(
            () -> escapeWhileSlopeIsSaving(view, inspector, scenario.focus()));
        awaitPrint(() -> scenario.gate().cancelled(1), "Escape to cancel the Inspector print");
      }
      default -> {
        assertEquals("3/4", edt(() -> ((JTextField) find(inspector, CUT_SLOPE)).getText()));
        scenario.gate().fail(1);
      }
    }
  }

  private static void escapeWhileSlopeIsSaving(
      WorkspaceView view, ElementInspector inspector, DesignEditUndoTest.Focus focus) {
    var preview = view.view3dPane();
    preview.setMode(ViewMode.PLAN);
    var canvas = preview.sliceView();
    view.run("inspector.redraw");
    assertNull(view.unavailableReason("tools.cancel"));
    pressEscape(focus, canvas);
    assertNotNull(
        view.unavailableReason("tools.cancel"), "Escape in the preview cancels the drawing");
    assertTrue(cancelButton(inspector).isVisible(), "The slope is still saving");
    view.run("inspector.redraw");
    assertNull(view.unavailableReason("tools.cancel"));
    var field = (JTextField) find(inspector, CUT_SLOPE);
    field.setText("4/5");
    pressEscape(focus, field);
    assertEquals("3/4", field.getText());
    assertTrue(cancelButton(inspector).isVisible(), "Reverting typing does not cancel");
    pressEscape(focus, field);
    assertNull(
        view.unavailableReason("tools.cancel"), "Escape in the field leaves the drawing active");
    pressEscape(focus, canvas);
    assertNotNull(view.unavailableReason("tools.cancel"));
  }

  private void retryGripEdit(DelayedEdits scenario, String original) throws Exception {
    var opened = scenario.opened();
    var view = opened.view();
    var source = edt(() -> source(view));
    var preview = edt(view::view3dPane);
    var beforeGrip = new OriginalDesign(Files.readString(opened.file()), original);
    startGripEdit(scenario);
    awaitPrint(() -> scenario.gate().ready(3), "grip print held after the real engine replied");
    var size = new Dimension(740, 400);
    captureSaving(
        scenario.saving(), preview, "previewSavingEdit", "preview-edit", scenario.theme(), size);
    SwingUtilities.invokeAndWait(() -> cancelButton(preview).doClick(0));
    awaitPrint(() -> scenario.gate().cancelled(3), "Cancel to send a preview print cancellation");
    var retry =
        waitFor(
            () ->
                find(preview, "previewRetryEdit") instanceof JButton button && button.isVisible()
                    ? button
                    : null,
            "preview retry after print failure");
    var message = edt(() -> progress(preview, "previewSavingEdit"));
    assertTrue(message.contains("wasn’t saved."), message);
    assertTrue(message.contains("You cancelled the edit."), message);
    assertEquals(original, edt(source::getText));
    ReviewScreenshotTest.shoot("preview-save-retry", scenario.theme(), preview, size);
    releaseLateReply(scenario, 3, beforeGrip);

    String resized = original.replace("max = [7, -56, 7]", "max = [8, -56, 7]");
    assertNotEquals(original, resized);
    awaitText(source, resized::equals, () -> clickRetryTwice(retry), "the retried grip");
    DesignEditUndoTest.awaitIdle(opened.operations());
    SwingUtilities.invokeAndWait(() -> assertUndoOffer(view, statusRecovery(view), PAD_RESIZED));
    assertEquals(4, scenario.gate().requests());
    assertEquals(resized, save(opened), "grip saved to disk");
    undoFromStatusLink(opened, source, original, PAD_RESIZED, "one undo of grip retry");
  }

  private static void startGripEdit(DelayedEdits scenario) throws Exception {
    var view = scenario.view();
    var inspector = edt(view::elementInspector);
    var pad = new ShapeId("pads", 0, "box");
    var shapes = edt(view::shapesForTest);
    var preview = edt(view::view3dPane);
    var canvas = edt(preview::sliceView);
    awaitState(
        () -> {
          var loaded = inspector.currentMembers();
          return currentGradeMembers(scenario.opened())
              && shapes.contains(pad)
              && loaded.members().members().stream()
                  .filter(member -> member.name().equals("cut_slope"))
                  .allMatch(member ->
                      member.written().stream()
                          .noneMatch(value -> "3/4".equals(value.value().toJson())));
        },
        "the undone settings and pad grips",
        30);
    SwingUtilities.invokeAndWait(() -> {
      shapes.select(pad, view);
      preview.setMode(ViewMode.PLAN);
      layout(view);
      scenario.focus().focus(canvas);
      drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
    });
  }

  private void releaseLateReply(DelayedEdits scenario, int request, OriginalDesign original)
      throws Exception {
    scenario.gate().release(request);
    awaitPrint(() -> scenario.gate().published(request), "late print reply " + request);
    // A later RPC proves the client read the released reply before the no-write assertions.
    scenario.opened().engine().request("ae/elements", null).get(15, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(scenario.opened().operations());
    assertEquals(original.disk(), Files.readString(scenario.opened().file()), "late reply on disk");
    assertEquals(
        original.buffer(), edt(() -> source(scenario.view()).getText()), "late reply in the tab");
  }

  private static void undoFromStatusLink(
      Opened opened, RSyntaxTextArea source, String restored, String outcome, String expected)
      throws Exception {
    var view = opened.view();
    var link = edt(() -> statusRecovery(view));
    // A matching buffer can precede the notice and the release of the Undo action.
    DesignEditUndoTest.awaitIdle(opened.operations());
    awaitText(
        source,
        restored::equals,
        () -> {
          assertUndoOffer(view, link, outcome);
          link.doClick(0);
        },
        expected);
    // The document publishes inside the replay. The status link clears when replay finishes.
    DesignEditUndoTest.awaitIdle(opened.operations());
    assertFalse(edt(link::isVisible), "The link goes with the message it undid.");
  }

  private static void clickRetryTwice(AbstractButton retry) {
    retry.doClick(0);
    retry.doClick(0);
  }

  private static String save(Opened opened) throws Exception {
    SwingUtilities.invokeAndWait(() -> opened.view().run("file.save"));
    DesignEditUndoTest.awaitIdle(opened.operations());
    return Files.readString(opened.file());
  }

  private void awaitPrint(Callable<Boolean> published, String expected) throws Exception {
    // The proxy writes marker files after forwarding the corresponding RPC.
    try (var watch = temporary.getFileSystem().newWatchService()) {
      temporary.register(watch, StandardWatchEventKinds.ENTRY_CREATE);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (!published.call()) {
        var key = watch.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        if (key == null) {
          assertTrue(published.call(), "Timed out waiting for " + expected);
          return;
        }
        key.pollEvents();
        assertTrue(key.reset(), "Lost the print proxy's marker directory");
      }
    }
  }

  private static void captureSaving(
      ManualSaveClock clock,
      Component pane,
      String name,
      String screenshot,
      Theme theme,
      Dimension size)
      throws Exception {
    clock.advance(Duration.ofSeconds(1));
    awaitState(() -> progress(pane, name).equals("Saving…"), screenshot + " saving", 30);
    var cancel = edt(() -> cancelButton(pane));
    assertTrue(cancel == null || !edt(cancel::isVisible), "Only slow engine waits are cancellable");
    ReviewScreenshotTest.shoot(screenshot + "-saving", theme, pane, size);
    clock.advance(Duration.ofSeconds(9));
    awaitState(
        () -> progress(pane, name).equals("Still saving: the engine is busy."),
        screenshot + " still saving",
        30);
    var slowCancel = edt(() -> cancelButton(pane));
    assertNotNull(slowCancel);
    assertEquals("Cancel", edt(slowCancel::getText));
    assertEquals("design.cancel-save", edt(slowCancel::getActionCommand));
    assertTrue(edt(slowCancel::isVisible));
    ReviewScreenshotTest.shoot(screenshot + "-still-saving", theme, pane, size);
  }

  private static JButton cancelButton(Component pane) {
    return (JButton)
        find(pane, pane instanceof ElementInspector ? "inspectorCancelSave" : "previewCancelSave");
  }

  private static void pressEscape(DesignEditUndoTest.Focus focus, Component target) {
    focus.focus(target);
    var key =
        new KeyEvent(
            target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
    focus.redispatchEvent(target, key);
  }

  private static String progress(Component pane, String name) {
    return find(pane, name) instanceof JTextArea text ? text.getText() : "";
  }

  private static JTextField awaitFloor(WorkspaceView view, String expected) throws Exception {
    return waitFor(
        () ->
            find(view.elementInspector(), "field-floor") instanceof JTextField field
                    && expected.equals(field.getText())
                    && view.designUndoAt(field)
                ? field
                : null,
        "committed bowl floor " + expected);
  }

  private WorkspaceView openEarthworks(String extraDesign) throws Exception {
    return openEarthworks(extraDesign, Theme.DARK, null, null).view();
  }

  private record Opened(
      WorkspaceView view, LanguageServerSession engine, Path file, SessionOperations operations) {}

  /// @param clock the engine's deadlines, or null for wall time
  private Opened openEarthworks(
      String extraDesign, Theme theme, DelayedWorkspacePrint gate, ManualEngineTimer clock)
      throws Exception {
    var fixture =
        EarthworksWorkspaceFixture.copySite(
            temporary.resolve("earthworks"), temporary.resolve("earthworks-state"));
    if (!extraDesign.isEmpty())
      Files.writeString(
          fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN),
          extraDesign,
          StandardOpenOption.APPEND);
    var root = WorldServeFixture.convert(fixture.executable(), fixture.site());
    var world = WorldServeFixture.scope(fixture.executable(), root).inspection();
    var file = fixture.site().resolve(GRADE);
    var model =
        clock == null ? DemoSite.openWorld(world) : DemoSite.openWorld(world, clock.timers());
    var engine = (LanguageServerSession) model.lsp();
    var operations = new SessionOperations();
    var launcher = gate == null ? fixture.executable() : gate.launcher(fixture.executable());
    var view = fixture.open(theme, model, launcher, operations);
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.setSize(new Dimension(1440, 900));
        view.doLayout();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(GRADE, 1, 1));
      fixture.selectWorldInputs(engine);
      EngineWaits.await(
          engine,
          () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
          "the engine to publish grade");
      awaitState(
          () -> GRADE.equals(view.editorPanel().currentFile()), "grade.ae in the editor", 30);
      return new Opened(view, engine, file, operations);
    } catch (Exception | Error failure) {
      try {
        closeEarthworks(view, clock);
      } catch (Exception | Error cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private static void closeEarthworks(WorkspaceView view, ManualEngineTimer clock)
      throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    if (clock == null) return;
    // The proxy can outlive polite shutdown. Advance the same clock that owns its kill deadline.
    clock.advance(Duration.ofSeconds(3));
    assertTrue(LiveLanguageServer.awaitClosed(Duration.ofSeconds(5)), "print proxy shut down");
  }

  private static void dragPadAndUndoAroundTyping(Opened opened) throws Exception {
    var view = opened.view();
    var shapes = edt(view::shapesForTest);
    var pad = new ShapeId("pads", 0, "box");
    var preview = edt(view::view3dPane);
    var canvas = edt(preview::sliceView);
    awaitState(
        () -> view.elementInspector().currentMembers() != null && shapes.contains(pad),
        "updated grade members",
        30);
    var area = edt(() -> source(view));
    String original = edt(area::getText);
    String resized = original.replace("max = [7, -56, 7]", "max = [8, -56, 7]");
    assertNotEquals(original, resized, "The fixture starts with an inline pad.");
    try (var focus = new DesignEditUndoTest.Focus()) {
      awaitText(
          area,
          resized::equals,
          () -> {
            shapes.select(pad, view);
            preview.setMode(ViewMode.PLAN);
            layout(view);
            focus.focus(canvas);
            drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
          },
          "pad resize, without reformat");
      DesignEditUndoTest.awaitIdle(opened.operations());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Undo Resize Pad 1", view.historyActionName(false, canvas));
        assertUndoOffer(view, statusRecovery(view), PAD_RESIZED);
      });
      String typed = original.replace("level = -60", " level = -60");
      awaitText(
          area,
          typed::equals,
          () -> {
            var source = source(view);
            source.setCaretPosition(source.getText().indexOf("level = -60"));
            focus.type(source, ' ');
            focus.press(canvas, "edit.undo");
          },
          "same-line preview undo");
      DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
      String redone = resized.replace("level = -60", " level = -60");
      awaitText(
          area, redone::equals, () -> focus.press(canvas, "edit.redo"), "same-line preview redo");
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static void drag(Component canvas, double[] from, double[] to) {
    mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1);
    mouse(canvas, MouseEvent.MOUSE_DRAGGED, to, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON);
    mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0, MouseEvent.BUTTON1);
  }

  private static void mouse(
      Component canvas, int event, double[] pixel, int modifiers, int button) {
    canvas.dispatchEvent(
        new MouseEvent(
            canvas,
            event,
            0,
            modifiers,
            (int) Math.round(pixel[0]),
            (int) Math.round(pixel[1]),
            1,
            false,
            button));
  }

  private static RSyntaxTextArea source(WorkspaceView view) {
    return view.editorPanel().selectedEditor().area();
  }

  private static String messageText(WorkspaceView view) {
    return ((javax.swing.JLabel) find(view, "statusMessage")).getText();
  }

  private static AbstractButton statusRecovery(WorkspaceView view) {
    return assertInstanceOf(
        AbstractButton.class, find(view.statusBar(), "statusRecovery"), "Status recovery control");
  }

  private static JMenuItem item(JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) return item;
    }
    throw new AssertionError("The Edit menu has no " + id);
  }

  private static Component find(Component root, String name) {
    return find(root, component -> name.equals(component.getName()));
  }

  private static Component find(Component root, Predicate<Component> matches) {
    if (matches.test(root)) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, matches);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T waitFor(Supplier<T> find, String what) throws Exception {
    var found = new AtomicReference<T>();
    awaitState(
        () -> {
          found.set(find.get());
          return found.get() != null;
        },
        what,
        30);
    return found.get();
  }
}
