package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The real workspace against the real engine: an Inspector edit says how to undo it, and the Edit
/// menu and the Undo link beside the message both undo it from a toolbar button.
class UndoRealWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path temporary;

  @Test
  void removingAnOverrideNamesTheRestoredSiteValue() throws Exception {
    var view =
        openEarthworks(
            """

            earthwork resettable {
              areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
              cut_slope = 3/4
            }
            """);
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("resettable"));
      var inspector = edt(view::elementInspector);
      var sourceControl =
          waitFor(() -> find(inspector, "source-cut_slope--1-null"), "site value source");
      var reset =
          (AbstractButton)
              find(
                  sourceControl,
                  component ->
                      component instanceof AbstractButton button
                          && "inspector.resetToSite".equals(button.getActionCommand()));
      assertNotNull(reset, "Reset to site value button");
      assertTrue(edt(() -> source(view).getText().contains("cut_slope = 3/4")));
      var resetName = edt(() -> reset.getAccessibleContext().getAccessibleName());
      assertTrue(resetName.startsWith("Reset to site value "), resetName);
      assertEquals("inspector.resetToSite", edt(reset::getActionCommand));
      SwingUtilities.invokeAndWait(() -> reset.doClick(0));
      waitUntil(
          () -> edt(() -> messageText(view).startsWith("Cut slope uses the site value again.")),
          "outcome names the restored site value");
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
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      var shapes = edt(view::shapesForTest);
      var pad = new ShapeId("pads", 0, "box");
      var preview = edt(view::view3dPane);
      var canvas = edt(preview::sliceView);
      waitUntil(
          () -> edt(() -> view.elementInspector().currentMembers() != null && shapes.contains(pad)),
          "grade members with the pad");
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
                .contains("Drag cancelled: grade.ae changed while you were dragging."),
            preview.readoutText());
        assertEquals(typed, source.getText());
        assertNotNull(preview.selectedGripUnavailable(), "No grip stays for the old text");
      });
      // The engine answers for the typed design; the refused drag is never written late, and a
      // fresh drag on the grips that come back resizes the pad beside the typing.
      waitUntil(
          () ->
              edt(() -> {
                String text = source(view).getText();
                if (typedAndResized.equals(text)) return true;
                assertEquals(typed, text, "Only the typing changed the design");
                if (preview.selectedGripUnavailable() != null) return false;
                shapes.select(pad, view);
                layout(view);
                focus.focus(canvas);
                drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
                return false;
              }),
          "a fresh drag after the engine answered");
      assertEquals(typedAndResized, edt(() -> source(view).getText()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anInspectorEditIsUndoneFromTheEditMenuAndFromTheLinkBesideItsMessage() throws Exception {
    var view = openEarthworks("");
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      var inspector = edt(view::elementInspector);
      waitFor(() -> find(inspector, "field-cut_slope"), "cut slope field");
      String before = edt(() -> source(view).getText());
      assertFalse(before.contains("cut_slope = 3/4"));

      // First undo: the Edit menu, with focus on a toolbar button.
      var firstField = new java.util.concurrent.atomic.AtomicReference<JTextField>();
      waitUntil(
          () ->
              edt(() -> {
                var current = (JTextField) find(inspector, "field-cut_slope");
                if (current == null || !current.isEnabled()) return false;
                firstField.set(current);
                current.setText("3/4");
                current.postActionEvent();
                return true;
              }),
          "the current cut slope field");
      waitUntil(
          () -> edt(() -> source(view).getText()).contains("cut_slope = 3/4"), "edit written");
      var message = edt(() -> messageText(view));
      assertTrue(
          message.endsWith("Undo with Command Z.") || message.endsWith("Undo with Ctrl Z."),
          message);
      var link = edt(() -> statusUndo(view));
      assertTrue(edt(link::isVisible), "The message offers an Undo link: " + message);
      assertEquals("Undo", edt(link::getText));

      try (var focus = new DesignEditUndoTest.Focus()) {
        var button = edt(() -> (JButton) ExtensionUiFixture.named(view, "workspaceSolve"));
        var bar = edt(() -> MenuBars.build(view));
        var edit = edt(() -> bar.getMenu(1));
        var undo = edt(() -> item(edit, "edit.undo"));
        SwingUtilities.invokeAndWait(() -> {
          focus.focus(button);
          for (var listener : edit.getMenuListeners()) listener.menuSelected(new MenuEvent(edit));
          assertTrue(undo.isEnabled(), undo.getToolTipText());
          assertTrue(undo.getText().startsWith("Undo Set "), undo.getText());
          assertTrue(undo.getText().toLowerCase().contains("cut slope"), undo.getText());
          undo.doClick(0);
        });
      }
      waitUntil(() -> before.equals(edt(() -> source(view).getText())), "menu undo");

      // Second undo: the link beside the message of a new edit. Undo rebuilds the form more than
      // once while the engine answers, and an edit typed into a field that is then replaced is
      // lost, so the edit is made on each new field until one of them takes.
      var tried = new java.util.IdentityHashMap<Component, Boolean>();
      waitUntil(
          () ->
              edt(() -> {
                if (source(view).getText().contains("cut_slope = 2/3")) return true;
                var current = (JTextField) find(inspector, "field-cut_slope");
                if (current != null
                    && current != firstField.get()
                    && tried.put(current, true) == null) {
                  current.setText("2/3");
                  current.postActionEvent();
                }
                return false;
              }),
          "second edit");
      waitUntil(() -> edt(link::isVisible), "the link for the second edit");
      SwingUtilities.invokeAndWait(() -> link.doClick(0));
      waitUntil(() -> before.equals(edt(() -> source(view).getText())), "link undo");
      assertFalse(edt(link::isVisible), "The link goes with the message it undid.");

      // A move of a shape names the act and the address: Undo Move Area 1.
      var shapes = edt(view::shapesForTest);
      var shape =
          waitFor(() -> shapes.currentShape().orElse(null), "the current shape of the Inspector");
      var span = ((org.assemblyengine.studio.serve.MemberValue.BoxValue) shape.value()).span();
      var moved =
          new org.assemblyengine.studio.serve.MemberValue.BoxValue(
              new org.assemblyengine.studio.serve.Span(
                  new org.assemblyengine.studio.serve.Point(
                      span.min().x() + 1, span.min().y(), span.min().z()),
                  new org.assemblyengine.studio.serve.Point(
                      span.max().x() + 1, span.max().y(), span.max().z())));
      var whole = (org.assemblyengine.studio.serve.MemberValue) shapes.withValue(shape.id(), moved);
      // The Inspector is rebuilding after the undo and answers "No element selected" until its
      // members arrive, so the move is made again until it is taken.
      String refusal = "No element selected";
      for (int attempt = 0; attempt < 100 && "No element selected".equals(refusal); attempt++) {
        var failure = new java.util.concurrent.CompletableFuture<String>();
        SwingUtilities.invokeAndWait(
            () -> inspector.commit(shape.id().member(), whole, failure::complete));
        refusal = failure.get(30, TimeUnit.SECONDS);
        if ("No element selected".equals(refusal)) Thread.sleep(100);
      }
      assertNull(refusal);
      assertEquals("Undo Move Area 1", edt(() -> view.historyActionName(false, inspector)));
      dragPadAndUndoAroundTyping(view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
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
    var view = openEarthworks(bowl);
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> view.reveal("basin"));
      var initial = awaitFloor(view, "-60");
      String original = edt(() -> source(view).getText());
      assertTrue(original.endsWith(bowl));
      String changed = original.replace("floor  =   -60", "floor  =   -61");
      SwingUtilities.invokeAndWait(() -> {
        initial.setText("-61");
        initial.postActionEvent();
      });
      waitUntil(() -> changed.equals(edt(() -> source(view).getText())), "new bowl floor source");
      var committed = awaitFloor(view, "-61");
      SwingUtilities.invokeAndWait(() -> focus.press(committed, "edit.undo"));
      waitUntil(() -> original.equals(edt(() -> source(view).getText())), "bowl floor undo");
      var undone = awaitFloor(view, "-60");
      DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
      SwingUtilities.invokeAndWait(() -> focus.press(undone, "edit.redo"));
      waitUntil(() -> changed.equals(edt(() -> source(view).getText())), "bowl floor redo");
      awaitFloor(view, "-61");
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      var file = temporary.resolve("earthworks/grade.ae");
      waitUntil(() -> changed.equals(Files.readString(file)), "saved bowl floor");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void delayedPrintExplainsTheWaitAndRetryWritesOnce(Theme theme) throws Exception {
    var engineGate = new DelayedWorkspacePrint(temporary);
    var clock = new ManualEngineTimer();
    var opened = openEarthworks("", theme, engineGate, clock);
    var view = opened.view();
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      var inspector = edt(view::elementInspector);
      var saving = new ManualSaveClock();
      SwingUtilities.invokeAndWait(() -> inspector.useSaveClock(saving));
      var file = temporary.resolve("earthworks/grade.ae");
      String original = Files.readString(file);
      String originalSource = edt(() -> source(view).getText());
      waitFor(
          () -> {
            var selected = inspector.currentMembers();
            if (selected == null
                || selected.readOnly()
                || opened.engine().checkingDesign()
                || opened
                    .engine()
                    .elementsSnapshot()
                    .filter(selected.members().retained().snapshot()::equals)
                    .isEmpty()
                || !(find(inspector, "field-cut_slope") instanceof JTextField field)) return null;
            field.setText("3/4");
            focus.focus(field);
            long started = System.nanoTime();
            field.postActionEvent();
            assertNull(find(inspector, "inspectorSavingEdit"), "Do not flash on fast edits");
            return started;
          },
          "editable cut slope field of the current design");
      waitUntil(() -> engineGate.ready(1), "first print held after the real engine replied");
      captureSaving(
          saving,
          inspector,
          "inspectorSavingEdit",
          "inspector-edit",
          theme,
          new Dimension(480, 660));
      if (theme == Theme.HIGH_CONTRAST) {
        // Past the engine client's request timeout, which outlives the engine's compile limit.
        clock.advance(Duration.ofSeconds(151));
        waitUntil(() -> engineGate.cancelled(1), "Studio to cancel the timed-out print");
      } else if (theme == Theme.DARK) {
        waitUntil(
            () -> edt(() -> view.unavailableReason("inspector.redraw") == null),
            "the selected area's redraw action");
        SwingUtilities.invokeAndWait(() -> {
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
          var savingField = (JTextField) find(inspector, "field-cut_slope");
          savingField.setText("4/5");
          pressEscape(focus, savingField);
          assertEquals("3/4", savingField.getText());
          assertTrue(cancelButton(inspector).isVisible(), "Reverting typing does not cancel");
          pressEscape(focus, savingField);
          assertNull(
              view.unavailableReason("tools.cancel"),
              "Escape in the field leaves the drawing active");
          pressEscape(focus, canvas);
          assertNotNull(view.unavailableReason("tools.cancel"));
        });
        waitUntil(() -> engineGate.cancelled(1), "Escape cancels the Inspector print");
      } else {
        SwingUtilities.invokeAndWait(() -> {
          assertEquals("3/4", ((JTextField) find(inspector, "field-cut_slope")).getText());
        });
        engineGate.fail(1);
      }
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
      assertEquals("3/4", edt(() -> ((JTextField) find(inspector, "field-cut_slope")).getText()));
      var problem =
          edt(() ->
              (JTextArea)
                  find(
                      SwingUtilities.getAncestorOfClass(DesignMessagePanel.class, retry),
                      "designMessageText"));
      assertTrue(edt(problem::getText).contains("wasn’t saved."));
      if (theme == Theme.HIGH_CONTRAST)
        assertTrue(edt(problem::getText).contains("The engine didn’t answer in time."));
      if (theme == Theme.DARK)
        assertTrue(edt(problem::getText).contains("You cancelled the edit."));
      ReviewScreenshotTest.shoot("inspector-save-retry", theme, inspector, new Dimension(480, 660));
      engineGate.release(1);
      waitUntil(() -> engineGate.published(1), "late print reply released");
      opened.engine().request("ae/elements", null).get(15, TimeUnit.SECONDS);
      assertEquals(original, Files.readString(file));
      assertEquals(originalSource, edt(() -> source(view).getText()));
      SwingUtilities.invokeAndWait(() -> {
        retry.doClick(0);
        retry.doClick(0);
      });
      waitUntil(
          () -> edt(() -> source(view).getText()).contains("cut_slope = 3/4"), "retried slope");
      waitUntil(
          () -> edt(() -> messageText(view)).startsWith("Cut slope updated."), "slope saved once");
      assertEquals(2, engineGate.requests());
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> Files.readString(file).contains("cut_slope = 3/4"), "slope saved to disk");
      var link = edt(() -> statusUndo(view));
      SwingUtilities.invokeAndWait(() -> link.doClick(0));
      waitUntil(
          () -> originalSource.equals(edt(() -> source(view).getText())), "one undo of retry");
      assertFalse(edt(link::isVisible));

      String beforeGrip = Files.readString(file);
      var pad = new ShapeId("pads", 0, "box");
      var shapes = edt(view::shapesForTest);
      var preview = edt(view::view3dPane);
      var canvas = edt(preview::sliceView);
      waitUntil(
          () ->
              edt(() -> {
                var loaded = inspector.currentMembers();
                return loaded != null
                    && shapes.contains(pad)
                    && loaded.members().members().stream()
                        .filter(member -> member.name().equals("cut_slope"))
                        .allMatch(member ->
                            member.written().stream()
                                .noneMatch(value -> "3/4".equals(value.value().toJson())));
              }),
          "the undone settings and pad grips");
      SwingUtilities.invokeAndWait(() -> {
        shapes.select(pad, view);
        preview.setMode(ViewMode.PLAN);
        layout(view);
        focus.focus(canvas);
        drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
      });
      waitUntil(() -> engineGate.ready(3), "grip print held after the real engine replied");
      captureSaving(
          saving, preview, "previewSavingEdit", "preview-edit", theme, new Dimension(740, 400));
      SwingUtilities.invokeAndWait(() -> cancelButton(preview).doClick(0));
      waitUntil(() -> engineGate.cancelled(3), "Cancel sends a preview print cancellation");
      var gripRetry =
          waitFor(
              () ->
                  find(preview, "previewRetryEdit") instanceof JButton button && button.isVisible()
                      ? button
                      : null,
              "preview retry after print failure");
      assertTrue(edt(() -> progress(preview, "previewSavingEdit")).contains("wasn’t saved."));
      assertTrue(
          edt(() -> progress(preview, "previewSavingEdit")).contains("You cancelled the edit."));
      assertEquals(originalSource, edt(() -> source(view).getText()));
      ReviewScreenshotTest.shoot("preview-save-retry", theme, preview, new Dimension(740, 400));
      engineGate.release(3);
      waitUntil(() -> engineGate.published(3), "late grip print reply released");
      opened.engine().request("ae/elements", null).get(15, TimeUnit.SECONDS);
      assertEquals(beforeGrip, Files.readString(file));
      assertEquals(originalSource, edt(() -> source(view).getText()));
      SwingUtilities.invokeAndWait(() -> {
        gripRetry.doClick(0);
        gripRetry.doClick(0);
      });
      String resized = originalSource.replace("max = [7, -56, 7]", "max = [8, -56, 7]");
      assertNotEquals(originalSource, resized);
      waitUntil(() -> resized.equals(edt(() -> source(view).getText())), "retried grip");
      waitUntil(() -> edt(link::isVisible), "grip is saved once");
      assertEquals(4, engineGate.requests());
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      waitUntil(() -> resized.equals(Files.readString(file)), "grip saved to disk");
      SwingUtilities.invokeAndWait(() -> link.doClick(0));
      waitUntil(
          () -> originalSource.equals(edt(() -> source(view).getText())), "one undo of grip retry");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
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
    waitUntil(() -> edt(() -> progress(pane, name)).equals("Saving…"), screenshot + " saving");
    var cancel = edt(() -> cancelButton(pane));
    assertTrue(cancel == null || !edt(cancel::isVisible), "Only slow engine waits are cancellable");
    ReviewScreenshotTest.shoot(screenshot + "-saving", theme, pane, size);
    clock.advance(Duration.ofSeconds(9));
    waitUntil(
        () -> edt(() -> progress(pane, name)).equals("Still saving: the engine is busy."),
        screenshot + " still saving");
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

  private record Opened(WorkspaceView view, LanguageServerSession engine) {}

  /// @param clock the engine's deadlines, or null for wall time
  private Opened openEarthworks(
      String extraDesign, Theme theme, DelayedWorkspacePrint gate, ManualEngineTimer clock)
      throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive a real workspace");
    var site = temporary.toRealPath().resolve("earthworks");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    if (!extraDesign.isEmpty())
      Files.writeString(
          site.resolve("grade.ae"), extraDesign, java.nio.file.StandardOpenOption.APPEND);
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var state = Files.createDirectories(temporary.resolve("earthworks-state"));
    Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        state
            .resolve("extension-consent")
            .resolve(((String) pins.get("earthworks")).substring(7) + ".decision"),
        "allowed\n");
    var model = clock == null ? DemoSite.openLocal(site) : DemoSite.openLocal(site, clock.timers());
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(gate == null ? ae : gate.launcher(ae));
    var engine = (LanguageServerSession) model.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.setSize(new Dimension(1440, 900));
        view.doLayout();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      while (engine.state() != LanguageServer.State.READY
          && engine.state() != LanguageServer.State.PAUSED) {
        assertTrue(System.nanoTime() < deadline, "The engine did not start: " + engine.state());
        Thread.sleep(50);
      }
      engine
          .setContext(
              LanguageContext.Change.select(selector(site.resolve(".ae/snapshots"))),
              LanguageContext.Change.select(selector(site.resolve(".ae/registry"))))
          .get(60, TimeUnit.SECONDS);
      while (engine.elements().stream().noneMatch(e -> e.name().equals("grade"))) {
        assertTrue(System.nanoTime() < deadline, "The engine did not publish grade.");
        Thread.sleep(50);
      }
      return new Opened(view, engine);
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private static void dragPadAndUndoAroundTyping(WorkspaceView view) throws Exception {
    var shapes = edt(view::shapesForTest);
    var pad = new ShapeId("pads", 0, "box");
    var preview = edt(view::view3dPane);
    var canvas = edt(preview::sliceView);
    waitUntil(
        () -> edt(() -> view.elementInspector().currentMembers() != null && shapes.contains(pad)),
        "updated grade members");
    String original = edt(() -> source(view).getText());
    String resized = original.replace("max = [7, -56, 7]", "max = [8, -56, 7]");
    assertNotEquals(original, resized, "The fixture starts with an inline pad.");
    try (var focus = new DesignEditUndoTest.Focus()) {
      SwingUtilities.invokeAndWait(() -> {
        shapes.select(pad, view);
        preview.setMode(ViewMode.PLAN);
        layout(view);
        focus.focus(canvas);
        drag(canvas, canvas.shapePixel(8, -60, 8), canvas.shapePixel(9, -60, 8));
      });
      waitUntil(
          () -> resized.equals(edt(() -> source(view).getText())), "pad resize, without reformat");
      assertEquals("Undo Resize Pad 1", edt(() -> view.historyActionName(false, canvas)));
      assertTrue(edt(() -> messageText(view)).startsWith("Pad 1 resized."));
      var link = edt(() -> statusUndo(view));
      assertTrue(edt(link::isVisible));
      SwingUtilities.invokeAndWait(() -> {
        var source = source(view);
        source.setCaretPosition(source.getText().indexOf("level = -60"));
        focus.type(source, ' ');
        focus.press(canvas, "edit.undo");
      });
      String typed = original.replace("level = -60", " level = -60");
      waitUntil(() -> typed.equals(edt(() -> source(view).getText())), "same-line preview undo");
      DesignEditUndoTest.awaitAction(view, "edit.redo-workspace-edit");
      SwingUtilities.invokeAndWait(() -> focus.press(canvas, "edit.redo"));
      String redone = resized.replace("level = -60", " level = -60");
      waitUntil(() -> redone.equals(edt(() -> source(view).getText())), "same-line preview redo");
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

  private static AbstractButton statusUndo(WorkspaceView view) {
    return (AbstractButton)
        find(
            view.statusBar(),
            component ->
                component instanceof AbstractButton button && "Undo".equals(button.getText()));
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

  private static Component find(Component root, java.util.function.Predicate<Component> matches) {
    if (matches.test(root)) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, matches);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T waitFor(java.util.concurrent.Callable<T> find, String what)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      var found = edt(find);
      if (found != null) return found;
      Thread.sleep(50);
    }
    throw new AssertionError("Never found " + what);
  }

  private static void waitUntil(java.util.concurrent.Callable<Boolean> condition, String what)
      throws Exception {
    waitUntil(condition, what, 30);
  }

  private static void waitUntil(
      java.util.concurrent.Callable<Boolean> condition, String what, int seconds) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    while (System.nanoTime() < deadline) {
      if (condition.call()) return;
      Thread.sleep(50);
    }
    throw new AssertionError("Timed out waiting for " + what);
  }

  private static String selector(Path directory) throws Exception {
    try (var entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }
}
