package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolGestureFixtures;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ToolGestureEditorsTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void handlesOnlyScratchAndBeginRefusalsLeaveNoSessionAndStayVisible(Theme theme)
      throws Exception {
    var refused = Json.object(fixture("handles", "absent-box-refused").get("expected"));
    var scratchRefused = Json.object(fixture("handles", "handles-scratch-refused").get("expected"));
    var catalogRequests = new AtomicInteger();
    var beginRequests = new AtomicInteger();
    var ran = new ArrayList<String>();
    var openedFile = new AtomicReference<Path>();
    var presented = new AtomicReference<DialogScaffold>();
    var tool =
        Map.of(
            "component",
            "fixture.gestures",
            "name",
            "handles",
            "kinds",
            List.of("route"),
            "handles",
            List.of(Map.of("name", "shape", "axes", List.of("x", "z"), "snap", 1000L)),
            "picks",
            List.of(),
            "ranges",
            List.of());
    var channel =
        new ServeChannel() {
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            return switch (method) {
              case "ae/tool/list" ->
                  catalogRequests.incrementAndGet() == 1
                      ? CompletableFuture.failedFuture(
                          new IllegalStateException("fixture list failure"))
                      : CompletableFuture.completedFuture(Map.of("tools", List.of(tool)));
              case "ae/job/list" -> CompletableFuture.completedFuture(Map.of("jobs", List.of()));
              case "ae/tool/begin" -> {
                beginRequests.incrementAndGet();
                yield CompletableFuture.failedFuture(
                    new ServeRefusal(-32602, (String) refused.get("error"), Map.of()));
              }
              case "ae/tool/scratch" ->
                  CompletableFuture.failedFuture(
                      new ServeRefusal(-32602, (String) scratchRefused.get("error"), Map.of()));
              default -> throw new AssertionError(method);
            };
          }

          public boolean notify(String method, Map<String, Object> params, Object key) {
            return true;
          }

          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "connectionGeneration" -> 1L;
                      case "fileVersions", "elementVersions" -> Map.of();
                      case "elementsSnapshot" -> Optional.empty();
                      case "elementsStale", "checkingDesign" -> false;
                      case "onChange" -> (Runnable) () -> {};
                      default -> throw new AssertionError(method.getName());
                    });
    var panel = new ToolPanel[1];
    var view = new View3dPane[1];
    var actions = new SiteActions();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view[0] = new View3dPane(new SwitchingScene(null), text -> {});
      panel[0] =
          new ToolPanel(
              language,
              channel,
              actions,
              new ActionContext() {
                public void run(String id) {
                  if (actions.has(id)) actions.run(id);
                  else ran.add(id);
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String message) {}

                public SiteActions siteActions() {
                  return actions;
                }

                public String unavailableReason(String id) {
                  return actions.has(id) ? actions.unavailableReason(id) : null;
                }
              },
              view[0],
              path ->
                  path.equals("a.ae") || Path.of(path).equals(openedFile.get())
                      ? "route item {}"
                      : null,
              (edit, done) -> done.accept(null));
    });
    SwingUtilities.invokeAndWait(() -> {});
    try {
      ReviewScreenshotTest.shoot(
          "tool-list-refused", theme, view[0], new java.awt.Dimension(520, 360));
      SwingUtilities.invokeAndWait(() -> findButton(view[0], "tools.retry-list").doClick(0));
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(2, catalogRequests.get());
      SwingUtilities.invokeAndWait(() -> {
        var panelView = panel[0];
        panelView.presentDialogs((form, title, modal) -> presented.set(form));
        panelView.openDesignFile(openedFile::set);
        panelView.designFiles(() -> List.of(Path.of("b.ae")));
        panelView.run("tools.scratch");
        var fields =
            descendants(presented.get()).stream()
                .filter(JTextField.class::isInstance)
                .map(JTextField.class::cast)
                .toList();
        fields.getFirst().setText("b.ae");
        fields.getLast().setText("new_route");
        presented.get().primaryButton().doClick(0);
        assertNull(openedFile.get());
        findButton(presented.get(), "tools.open-design-file").doClick(0);
        assertEquals(Path.of("b.ae"), openedFile.get());
        assertEquals("new_route", fields.getLast().getText());
        presented.get().dismiss();
      });
      var declaration = new ToolClient(channel).list().join().getFirst();
      SwingUtilities.invokeAndWait(() -> {
        panel[0].session().scratch(declaration, "site.ae", "route", "new_route", null);
        assertNull(panel[0].session().session());
        assertEquals(
            "Open a design file other than site.ae before drawing.", panel[0].session().message());
        assertNull(panel[0].unavailableReason("tools.scratch"));
        panel[0].session().scratch(declaration, "a.ae", "route", "new_route", null);
        assertNull(panel[0].session().session());
        assertEquals("go.element", panel[0].session().notice().actionId());
        findButton(view[0], "go.element").doClick(0);
        assertEquals(List.of("go.element"), ran);
        panel[0].session().begin(declaration, Target.of("a.ae", new WorkspaceEdit.Position(0, 0)));
        assertNull(panel[0].session().session());
        var notice = panel[0].session().notice();
        assertTrue(notice.details().contains("Invalid params"));
        assertFalse(notice.text().contains("Invalid params"));
        assertTrue(panel[0].session().canRetry());
      });
      ReviewScreenshotTest.shoot(
          "tool-start-refused", theme, view[0], new java.awt.Dimension(520, 360));
      SwingUtilities.invokeAndWait(() -> {
        findButton(view[0], "tools.notice-details").doClick(0);
        assertTrue(
            descendants(presented.get()).stream()
                .filter(javax.swing.JTextArea.class::isInstance)
                .map(javax.swing.JTextArea.class::cast)
                .anyMatch(output -> output.getText().contains("Invalid params")));
        assertNotNull(findButton(presented.get(), "edit.copy"));
        presented.get().dismiss();
        findButton(view[0], "tools.retry-drawing").doClick(0);
        assertEquals(2, beginRequests.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
  }

  private static JButton findButton(Container container, String id) {
    return descendants(container).stream()
        .filter(JButton.class::isInstance)
        .map(JButton.class::cast)
        .filter(button ->
            button.isVisible()
                && (id.equals(button.getActionCommand())
                    || id.equals(button.getClientProperty("studio.actionId"))))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void picksKeepUserOrderAndRejectWrongKindsDuplicatesAndExcessElements() throws Exception {
    var state = state("declarations", "initial-inputs");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = new ToolPickEditor(state.picks(), context(new ArrayList<>()), () -> {});
      assertEquals("targets", editor.state().name());
      assertTrue(editor.elements().isEmpty(), "The initial empty selection need not meet min");
      assertNotNull(editor.addReason("a", "other"));
      editor.add("b");
      editor.add("a");
      assertEquals(List.of("b", "a"), editor.elements());
      assertNotNull(editor.addReason("a", "route"));
      var list =
          (JList<?>)
              descendants(editor).stream()
                  .filter(JList.class::isInstance)
                  .findFirst()
                  .orElseThrow();
      list.setSelectedIndex(0);
      assertTrue(editor.hasRemoval());
      editor.remove();
      assertEquals(List.of("a"), editor.elements());
      for (int index = 1; index < 64; index++) editor.add("element" + index);
      assertNotNull(editor.addReason("extra", "route"));
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theInViewPickUsesTheDrawingPromptAndItsThreeKeys(Theme theme) throws Exception {
    var picked = state("declarations", "initial-inputs").picks();
    var prompts = new DrawingPrompt[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var actions = new ArrayList<String>();
      var editor = new ToolPickEditor(picked, context(actions), () -> {});
      editor.add("south");
      editor.add("north");
      var prompt = prompts[0] = new DrawingPrompt();
      prompt.commands(ignored -> null, actions::add);
      prompt.picking(editor);
      try (var language = new LanguageServerSession()) {
        var session =
            new ToolSession(
                ServeChannel.over(language),
                new ToolSession.Host() {
                  public String text(String path) {
                    throw new AssertionError(path);
                  }

                  public void apply(WorkspaceEdit edit, Consumer<String> done) {
                    throw new AssertionError(edit);
                  }
                });
        try {
          prompt.update(session, false, false);
          assertTrue(SwingUtilities.isDescendingFrom(editor, prompt));
          assertTrue(
              descendants(prompt).stream()
                  .filter(JButton.class::isInstance)
                  .map(JButton.class::cast)
                  .anyMatch(button ->
                      button.isVisible() && "Preview selection".equals(button.getText())));
          for (int key : new int[] {KeyEvent.VK_ENTER, KeyEvent.VK_BACK_SPACE, KeyEvent.VK_ESCAPE})
            assertTrue(
                SwingUtilities.processKeyBindings(
                    new KeyEvent(
                        editor, KeyEvent.KEY_PRESSED, 0, 0, key, KeyEvent.CHAR_UNDEFINED)));
          assertEquals(List.of("tools.pick", "tools.draw-remove", "tools.cancel"), actions);
        } finally {
          session.close();
        }
      }
    });
    var size = StartHarness.onEdt(() -> prompts[0].fit(400));
    ReviewScreenshotTest.shoot("tool-pick-prompt", theme, prompts[0], size);
  }

  @Test
  void rangeEditorPreservesExactStringsAndDispatchesItsRegisteredAction() throws Exception {
    var state = state("ranges", "range-fraction-decimal");
    var requests = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = new ToolRangeEditor(state.ranges(), "", context(requests), () -> {});
      assertEquals("station", editor.range());
      assertEquals("1/6", editor.from());
      assertEquals("6.25", editor.to());
      var fields =
          descendants(editor).stream()
              .filter(JTextField.class::isInstance)
              .map(JTextField.class::cast)
              .toList();
      fields.get(0).setText("18446744073709551614/2");
      fields.get(1).setText("9223372036854775807");
      fields.get(1).postActionEvent();
      assertEquals("18446744073709551614/2", editor.from());
      assertEquals("9223372036854775807", editor.to());
      assertEquals(List.of("tools.range"), requests);
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void exactRangeEditorAndWorkerRefusalInEveryTheme(Theme theme) throws Exception {
    var state = state("ranges", "range-fraction-decimal");
    String failure = "The range didn’t change. Check both endpoints and preview again.";
    var editor = new ToolRangeEditor[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      editor[0] =
          new ToolRangeEditor(
              state.ranges(),
              " Use Update road_1 to save the edit to the design file.",
              context(new ArrayList<>()),
              () -> {});
      editor[0].message(failure, true);
    });
    assertEquals(StudioTheme.px("dialog-width-compact"), editor[0].getPreferredSize().width);
    ReviewScreenshotTest.shoot("tool-range-editor", theme, editor[0], editor[0].getPreferredSize());
  }

  @Test
  void typedPlacementAddsRemovesCancelsAndSendsOnlyTheCompleteDrawing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var sent = new ArrayList<Map<String, Object>>();
      var channel =
          new ServeChannel() {
            public CompletableFuture<Object> request(String method, Map<String, Object> params) {
              if (method.equals("ae/tool/begin"))
                return CompletableFuture.completedFuture(
                    Map.of(
                        "session", "1", "handles", List.of(), "overlay", List.of(), "picks",
                        List.of(), "ranges", List.of()));
              if (method.equals("ae/tool/cancel")) return CompletableFuture.completedFuture(null);
              assertEquals("ae/tool/gesture", method);
              sent.add(params);
              return CompletableFuture.failedFuture(
                  new ServeRefusal(-32602, "Input refused", Map.of("gesture", "sequence")));
            }

            public boolean notify(String method, Map<String, Object> params, Object key) {
              throw new AssertionError(method);
            }

            public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
              return () -> {};
            }
          };
      var host =
          new org.assemblyengine.studio.tools.ToolSession.Host() {
            public String text(String path) {
              return "route r {}";
            }

            public void apply(WorkspaceEdit e, Consumer<String> done) {
              throw new AssertionError();
            }
          };
      try (var session = new org.assemblyengine.studio.tools.ToolSession(channel, host)) {
        session.begin(
            new ToolClient.ToolInfo(
                "fixture",
                "draw",
                List.of("route"),
                List.of(),
                List.of(),
                List.of(),
                Optional.of(new ToolClient.Sequence(2, 3, false))),
            Target.of("a.ae", new WorkspaceEdit.Position(0, 0)));
        var editor = new ToolDrawingEditor[1];
        var context =
            new ActionContext() {
              public void run(String id) {
                switch (id) {
                  case "tools.draw-add" -> editor[0].addPoint();
                  case "tools.draw-remove" -> session.removeCell();
                  case "tools.commit" -> session.commit();
                  case "tools.cancel" -> session.cancel();
                  default -> fail(id);
                }
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String m) {}
            };
        editor[0] = new ToolDrawingEditor(session, context, () -> {}, () -> {});
        var field = editor[0];
        field.open("-1.5, 0.5, 9223372036854775807");
        field.postActionEvent();
        assertEquals(-1, session.drawing().getFirst().x());
        field.open("");
        var back = field.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("BACK_SPACE"));
        field
            .getActionMap()
            .get(back)
            .actionPerformed(new java.awt.event.ActionEvent(field, 0, ""));
        assertTrue(session.drawing().isEmpty());
        for (String value : List.of("2,3,4", "2,3,4")) {
          field.open(value);
          field.postActionEvent();
        }
        assertTrue(sent.isEmpty());
        context.run("tools.commit");
        assertEquals(
            List.of(
                Map.of(
                    "session",
                    "1",
                    "gesture",
                    Map.of(
                        "type",
                        "sequence",
                        "points",
                        List.of(List.of(2L, 3L, 4L), List.of(2L, 3L, 4L))))),
            sent);
        assertEquals(2, session.drawing().size(), "refusal preserves draft");
        field.open("1,2");
        var escape = field.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ESCAPE"));
        field.getActionMap().get(escape).actionPerformed(null);
        assertEquals("", field.getText());
        assertFalse(field.isOpen(), "Escape drops the pending coordinates.");
        assertEquals(2, session.drawing().size(), "Escape leaves the drawing alone.");
        assertEquals(1, sent.size());
      }
    });
  }

  private static ActionContext context(List<String> requests) {
    return new ActionContext() {
      public void run(String id) {
        requests.add(id);
      }

      public String commandLine(String id) {
        return null;
      }

      public void status(String message) {}
    };
  }

  private static List<Component> descendants(Container container) {
    var result = new ArrayList<Component>();
    for (var component : container.getComponents()) {
      result.add(component);
      if (component instanceof Container child) result.addAll(descendants(child));
    }
    return result;
  }

  private static ToolClient.Session state(String file, String id) throws Exception {
    var expected = new LinkedHashMap<>(Json.object(fixture(file, id).get("expected")));
    expected.keySet().retainAll(List.of("handles", "overlay", "picks", "ranges"));
    expected.putIfAbsent("handles", List.of());
    expected.putIfAbsent("overlay", List.of());
    expected.put("session", "1");
    var channel =
        new ServeChannel() {
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            return CompletableFuture.completedFuture(expected);
          }

          public boolean notify(String method, Map<String, Object> params, Object key) {
            return true;
          }

          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    return new ToolClient(channel)
        .begin("fixture.gestures", "gesture", Target.of("a.ae", new WorkspaceEdit.Position(0, 0)))
        .join();
  }

  private static Map<String, Object> fixture(String file, String id) {
    return ToolGestureFixtures.caseNamed(file, id);
  }
}
