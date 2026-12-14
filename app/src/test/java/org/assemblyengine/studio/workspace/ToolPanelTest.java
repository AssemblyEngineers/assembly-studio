package org.assemblyengine.studio.workspace;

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
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;

class ToolPanelTest {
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
    var root = Path.of(System.getProperty("studio.root", ".."));
    var channel = new RecordedServe(root.resolve("fixtures/test-extension/recordings"));
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var actions = new SiteActions();
    var focus = new Focus();
    var previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var lsp =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> {
                  if (method.getName().equals("state")) return LanguageServer.State.READY;
                  if (method.getName().equals("connectionGeneration")) return 1L;
                  if (method.getName().equals("fileVersions")
                      || method.getName().equals("elementVersions")) return Map.of();
                  if (method.getName().equals("elementsSnapshot")) return Optional.empty();
                  if (method.getName().equals("elementsStale")
                      || method.getName().equals("checkingDesign")) return false;
                  if (method.getName().equals("onChange")) return (Runnable) () -> {};
                  return null;
                });
    var level =
        new ToolSession.FootprintLevel(
            "Pad level",
            MemberType.INTEGER,
            new MemberValue.IntegerValue(-61),
            ignored ->
                Optional.of(new org.assemblyengine.studio.api.Contributions.LevelRange(-61, -61)));
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {
            if (actions.has(id)) actions.run(id);
            else panel[0].run(id);
          }

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String message) {}

          @Override
          public SiteActions siteActions() {
            return actions;
          }

          @Override
          public String unavailableReason(String id) {
            return actions.has(id) ? actions.unavailableReason(id) : panel[0].unavailableReason(id);
          }
        };
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(focus));
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        view[0] = new View3dPane(new SwitchingScene(null), ignored -> {});
        view[0].setSize(380, 420);
        panel[0] =
            new ToolPanel(
                lsp,
                channel,
                actions,
                context,
                view[0],
                path -> "original",
                (edit, done) -> done.accept(null));
        panel[0].session().beginDrawing(padDraft(level));
        panel[0].session().addCell(new Point(0, -61, 0));
        focus.give(view[0]);
      });
      SwingUtilities.invokeAndWait(() -> {
        var canvas = view[0];
        view[0].doLayout();
        var prompt =
            descendants(view[0]).stream()
                .filter(org.assemblyengine.studio.tools.DrawingPrompt.class::isInstance)
                .map(org.assemblyengine.studio.tools.DrawingPrompt.class::cast)
                .findFirst()
                .orElseThrow();
        view[0].dispatchEvent(
            new java.awt.event.MouseEvent(
                view[0],
                java.awt.event.MouseEvent.MOUSE_MOVED,
                0,
                0,
                80,
                80,
                0,
                false,
                java.awt.event.MouseEvent.NOBUTTON));

        key(focus, canvas, KeyEvent.VK_6, '6');
        assertEquals("6", prompt.measurementField().input().getText());
        assertTrue(panel[0].measurementTyping());
        press(focus, canvas, KeyEvent.VK_ENTER);
        assertEquals(
            "Length in blocks",
            prompt.measurementField().input().getAccessibleContext().getAccessibleName());

        key(focus, canvas, KeyEvent.VK_2, '2');
        press(focus, canvas, KeyEvent.VK_ENTER);
        assertEquals(
            "Level in blocks",
            prompt.measurementField().input().getAccessibleContext().getAccessibleName());
        assertEquals("-61", prompt.measurementField().input().getText());

        key(focus, canvas, KeyEvent.VK_MINUS, '-');
        key(focus, canvas, KeyEvent.VK_6, '6');
        key(focus, canvas, KeyEvent.VK_0, '0');
        assertEquals("-60", prompt.measurementField().input().getText());
        assertEquals(
            "Level -60 can't be reached. Reachable levels: -61 only.",
            prompt.measurementField().invalidMessage());
        assertTrue(panel[0].measurementTyping());
        assertEquals("-60", panel[0].measurementDisplayValue());

        var accessibleText =
            prompt.measurementField().input().getAccessibleContext().getAccessibleEditableText();
        assertNotNull(accessibleText);
        accessibleText.setTextContents("0");
        assertEquals("0", prompt.measurementField().input().getText());
        accessibleText.setTextContents("-60");
        assertEquals("-60", prompt.measurementField().input().getText());
        assertEquals(
            "Level -60 can't be reached. Reachable levels: -61 only.",
            prompt.measurementField().invalidMessage());

        accessibleText.setTextContents("-61");
        press(focus, canvas, KeyEvent.VK_ENTER);
        assertNull(panel[0].session().hostDraft());

        panel[0].session().beginDrawing(padDraft(level));
        panel[0].session().addCell(new Point(0, -61, 0));
        panel[0].session().oppositeCorner(new Point(1, -61, 1));
        focus.give(canvas);
        String defaultLevel = prompt.measurementField().input().getText();
        key(focus, canvas, KeyEvent.VK_5, '5');
        assertEquals("5", prompt.measurementField().input().getText());
        press(focus, canvas, KeyEvent.VK_ESCAPE);
        assertEquals(defaultLevel, prompt.measurementField().input().getText());
        press(focus, canvas, KeyEvent.VK_ESCAPE);
        assertNull(panel[0].session().hostDraft());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (panel[0] != null) panel[0].close();
        if (view[0] != null) view[0].close();
        actions.close();
      });
      SwingUtilities.invokeAndWait(
          () -> KeyboardFocusManager.setCurrentKeyboardFocusManager(previousFocus));
    }
  }

  @Test
  void discoveredToolActionsFollowTheSelectedKindAndLockedStateAndLeaveWithThePanel()
      throws Exception {
    var root = Path.of(System.getProperty("studio.root", ".."));
    var channel = new RecordedServe(root.resolve("fixtures/test-extension/recordings"));
    var members =
        new WorkspaceClient(channel).members("piece.ae", new WorkspaceEdit.Position(0, 0)).join();
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var actions = new SiteActions();
    var lsp =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> {
                  if (method.getName().equals("state")) return LanguageServer.State.READY;
                  if (method.getName().equals("connectionGeneration")) return 1L;
                  if (method.getName().equals("fileVersions")
                      || method.getName().equals("elementVersions")) return Map.of();
                  if (method.getName().equals("elementsSnapshot")) return Optional.empty();
                  if (method.getName().equals("elementsStale")
                      || method.getName().equals("checkingDesign")) return false;
                  if (method.getName().equals("onChange")) return (Runnable) () -> {};
                  return null;
                });
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {
            if (actions.has(id)) actions.run(id);
            else panel[0].run(id);
          }

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String message) {}

          @Override
          public SiteActions siteActions() {
            return actions;
          }

          @Override
          public String unavailableReason(String id) {
            return actions.has(id) ? actions.unavailableReason(id) : panel[0].unavailableReason(id);
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new View3dPane(new SwitchingScene(null), text -> {});
      panel[0] =
          new ToolPanel(
              lsp,
              channel,
              actions,
              context,
              view[0],
              path -> "original",
              (edit, done) -> done.accept(null));
    });
    SwingUtilities.invokeAndWait(() -> {});
    try {
      SwingUtilities.invokeAndWait(() -> {
        var start =
            actions.actions().stream()
                .filter(a -> a.id().startsWith("tools.start."))
                .findFirst()
                .orElseThrow();
        assertTrue(actions.actions().stream().noneMatch(a -> a.id().startsWith("tools.solve.")));
        assertNotNull(actions.unavailableReason(start.id()));
        var target =
            new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
        panel[0].select(new ElementInspector.MemberSelection(target, members, false));
        assertNull(actions.unavailableReason(start.id()));
        assertFalse(panel[0].ownsActiveTool("fixture.test", "reshape"));
        var job = new AtomicBoolean(true);
        var cancelled = new AtomicBoolean();
        panel[0].externalJobs(job::get, () -> cancelled.set(true));
        assertTrue(actions.unavailableReason(start.id()).contains("job"));
        assertNull(panel[0].unavailableReason("tools.cancel-job"));
        panel[0].run("tools.cancel-job");
        assertTrue(cancelled.get());
        job.set(false);
        panel[0].select(new ElementInspector.MemberSelection(target, members, true));
        assertFalse(actions.unavailableReason(start.id()).contains("locked library"));
        var library = new WorkspaceClient.ElementTarget(".ae/libraries/piece.ae", target.start());
        panel[0].select(new ElementInspector.MemberSelection(library, members, true));
        assertTrue(actions.unavailableReason(start.id()).contains("locked library"));
        panel[0].select(new ElementInspector.MemberSelection(target, members, false));
        var tool = new ToolClient(channel).list().join().getFirst();
        panel[0].session().begin(tool, Target.of("piece.ae", target.start()));
        assertTrue(panel[0].ownsActiveTool("fixture.test", "reshape"));
        assertFalse(panel[0].ownsActiveTool("another.component", "reshape"));
        assertFalse(panel[0].ownsActiveTool("fixture.test", "another-tool"));
        job.set(true);
        assertFalse(panel[0].ownsActiveTool("fixture.test", "reshape"));
        job.set(false);
        panel[0].run("tools.pick");
        assertEquals("Preview selection", panel[0].drawingActionName("tools.pick"));
        assertEquals("Clear selection", panel[0].drawingActionName("tools.cancel"));
        panel[0].run("tools.cancel");
        assertNull(panel[0].drawingActionName("tools.pick"));
        checkKeptCornerForm(panel[0]);
        panel[0].close();
        assertTrue(actions.actions().isEmpty());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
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
    var root = Path.of(System.getProperty("studio.root", ".."));
    var channel = new RecordedServe(root.resolve("fixtures/test-extension/recordings"));
    var members =
        new WorkspaceClient(channel).members("piece.ae", new WorkspaceEdit.Position(0, 0)).join();
    var state = new java.util.concurrent.atomic.AtomicReference<>(LanguageServer.State.PAUSED);
    var changed = new java.util.concurrent.atomic.AtomicReference<Runnable>();
    var lsp =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> state.get();
                      case "connectionGeneration" -> 1L;
                      case "fileVersions", "elementVersions" -> Map.of();
                      case "elementsSnapshot" -> Optional.empty();
                      // The engine marks every settled compile with findings stale.
                      case "elementsStale" -> true;
                      case "checkingDesign" -> false;
                      case "onChange" -> {
                        changed.set((Runnable) args[0]);
                        yield (Runnable) () -> {};
                      }
                      default -> null;
                    });
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var actions = new SiteActions();
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {}

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String message) {}

          @Override
          public SiteActions siteActions() {
            return actions;
          }

          @Override
          public String unavailableReason(String id) {
            return actions.has(id) ? actions.unavailableReason(id) : panel[0].unavailableReason(id);
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new View3dPane(new SwitchingScene(null), text -> {});
      panel[0] =
          new ToolPanel(
              lsp,
              channel,
              actions,
              context,
              view[0],
              path -> "original",
              (edit, done) -> done.accept(null));
    });
    SwingUtilities.invokeAndWait(() -> {});
    try {
      SwingUtilities.invokeAndWait(() -> {
        var start =
            actions.actions().stream()
                .filter(a -> a.id().startsWith("tools.start."))
                .findFirst()
                .orElseThrow();
        var target =
            new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
        panel[0].select(new ElementInspector.MemberSelection(target, members, false));
        assertNull(actions.unavailableReason(start.id()));
        state.set(LanguageServer.State.RELOADING);
        changed.get().run();
      });
      SwingUtilities.invokeAndWait(() -> {
        var start =
            actions.actions().stream()
                .filter(a -> a.id().startsWith("tools.start."))
                .findFirst()
                .orElseThrow();
        assertEquals(EngineReadiness.STARTING, actions.unavailableReason(start.id()));
        state.set(LanguageServer.State.STOPPED);
        changed.get().run();
      });
      SwingUtilities.invokeAndWait(() -> {
        var start =
            actions.actions().stream()
                .filter(a -> a.id().startsWith("tools.start."))
                .findFirst()
                .orElseThrow();
        assertEquals(EngineReadiness.NOT_RUNNING, actions.unavailableReason(start.id()));
        assertEquals(EngineReadiness.NOT_RUNNING, panel[0].unavailableReason("tools.scratch"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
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
