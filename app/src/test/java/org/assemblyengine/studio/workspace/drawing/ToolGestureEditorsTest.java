package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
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
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.json.Json;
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
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.setup.StartHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ToolGestureEditorsTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void handlesOnlyScratchAndBeginRefusalsLeaveNoSessionAndStayVisible(Theme theme)
      throws Exception {
    var worker = new HandlesOnlyWorker();
    var openedFile = new AtomicReference<Path>();
    var form = new AtomicReference<DialogScaffold>();
    try (var ui =
        onEdt(() ->
            new ToolPanelHarness(
                theme,
                worker,
                path ->
                    path.equals("a.ae") || Path.of(path).equals(openedFile.get())
                        ? "route item {}"
                        : null))) {
      awaitState(() -> !ui.panel.loading(), "catalog refusal");
      ReviewScreenshotTest.shoot("tool-list-refused", theme, ui.view, new Dimension(520, 360));
      SwingUtilities.invokeAndWait(() -> findButton(ui.view, "tools.retry-list").doClick(0));
      awaitState(() -> !ui.panel.loading(), "catalog retry");
      assertEquals(2, worker.catalogRequests.get());

      SwingUtilities.invokeAndWait(
          () -> assertScratchOffersToOpenDesign(ui.panel, openedFile, form));
      var declaration = new ToolClient(worker).list().join().getFirst();
      SwingUtilities.invokeAndWait(() -> assertStartRefusals(ui, declaration));
      ReviewScreenshotTest.shoot("tool-start-refused", theme, ui.view, new Dimension(520, 360));
      SwingUtilities.invokeAndWait(() -> assertNoticeDetailsAndRetry(ui, form, worker));
    }
  }

  private static void assertScratchOffersToOpenDesign(
      ToolPanel panel,
      AtomicReference<Path> openedFile,
      AtomicReference<DialogScaffold> presented) {
    panel.presentDialogs((form, title, modal) -> presented.set(form));
    panel.openDesignFile(openedFile::set);
    panel.designFiles(() -> List.of(Path.of("b.ae")));
    panel.run("tools.scratch");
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
  }

  private static void assertStartRefusals(ToolPanelHarness ui, ToolClient.ToolInfo declaration) {
    var session = ui.panel.session();
    session.scratch(declaration, "site.ae", "route", "new_route", null);
    assertNull(session.session());
    assertEquals("Open a design file other than site.ae before drawing.", session.message());
    assertNull(ui.panel.unavailableReason("tools.scratch"));
    session.scratch(declaration, "a.ae", "route", "new_route", null);
    assertNull(session.session());
    assertEquals("go.element", session.notice().actionId());
    findButton(ui.view, "go.element").doClick(0);
    assertEquals(List.of("go.element"), ui.forwarded);
    session.begin(declaration, Target.of("a.ae", new WorkspaceEdit.Position(0, 0)));
    assertNull(session.session());
    var notice = session.notice();
    assertTrue(notice.details().contains("Invalid params"));
    assertFalse(notice.text().contains("Invalid params"));
    assertTrue(session.canRetry());
  }

  private static void assertNoticeDetailsAndRetry(
      ToolPanelHarness ui, AtomicReference<DialogScaffold> presented, HandlesOnlyWorker worker) {
    findButton(ui.view, "tools.notice-details").doClick(0);
    assertTrue(
        descendants(presented.get()).stream()
            .filter(JTextArea.class::isInstance)
            .map(JTextArea.class::cast)
            .anyMatch(output -> output.getText().contains("Invalid params")));
    assertNotNull(findButton(presented.get(), "edit.copy"));
    presented.get().dismiss();
    findButton(ui.view, "tools.retry-drawing").doClick(0);
    assertEquals(2, worker.beginRequests.get());
  }

  private static final class HandlesOnlyWorker implements ServeChannel {
    private final AtomicInteger catalogRequests = new AtomicInteger();
    private final AtomicInteger beginRequests = new AtomicInteger();
    private final String beginError = caseError("absent-box-refused");
    private final String scratchError = caseError("handles-scratch-refused");

    private static String caseError(String id) {
      return (String) Json.object(fixture("handles", id).get("expected")).get("error");
    }

    private static final Map<String, Object> DECLARATION =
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

    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/tool/list" ->
            catalogRequests.incrementAndGet() == 1
                ? CompletableFuture.failedFuture(new IllegalStateException("fixture list failure"))
                : CompletableFuture.completedFuture(Map.of("tools", List.of(DECLARATION)));
        case "ae/job/list" -> CompletableFuture.completedFuture(Map.of("jobs", List.of()));
        case "ae/tool/begin" -> {
          beginRequests.incrementAndGet();
          yield CompletableFuture.failedFuture(new ServeRefusal(-32602, beginError, Map.of()));
        }
        case "ae/tool/scratch" ->
            CompletableFuture.failedFuture(new ServeRefusal(-32602, scratchError, Map.of()));
        default -> throw new AssertionError(method);
      };
    }

    public boolean notify(String method, Map<String, Object> params, Object key) {
      return true;
    }

    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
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
  void qualifiedChoicesUseTheComponentAndShowEmptyRulesBesideUsableOnes() throws Exception {
    var rule =
        new ToolClient.AspectRule(
            "sample.music:tunable",
            List.of("drum"),
            List.of(new ToolClient.KindMatch("sample.brass", "bell")));
    var mixed =
        new ToolClient.PickState(
            new ToolClient.PickSpec("sources", List.of("bell", "drum"), 1, 2, Optional.of(rule)),
            List.of());
    var empty = new ToolClient.PickState("other", List.of("pipe"), 1, 1, List.of());
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor =
          new ToolPickEditor(
              List.of(mixed, empty),
              context(new ArrayList<>()),
              () -> {},
              state -> state.equals(mixed));
      assertNotNull(editor.addReason("a", "sample.wind", "bell"));
      assertNull(editor.addReason("a", "sample.brass", "bell"));
      assertNull(editor.addReason("b", "sample.wind", "drum"));
      var choose =
          descendants(editor).stream()
              .filter(javax.swing.JComboBox.class::isInstance)
              .map(javax.swing.JComboBox.class::cast)
              .findFirst()
              .orElseThrow();
      choose.setSelectedIndex(1);
      assertEquals("Nothing in this design fits.", editor.finishReason());
      assertTrue(
          descendants(editor).stream()
              .filter(JButton.class::isInstance)
              .map(JButton.class::cast)
              .noneMatch(button ->
                  button.isVisible()
                      && "tools.pick-selected"
                          .equals(button.getClientProperty("studio.actionId"))));
      assertTrue(
          descendants(editor).stream()
              .filter(JTextArea.class::isInstance)
              .map(JTextArea.class::cast)
              .anyMatch(area -> area.getText().equals("Nothing in this design fits.")));
      choose.setSelectedIndex(0);
      assertTrue(findButton(editor, "tools.pick-selected").isVisible());
    });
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
      var editor = new ToolRangeEditor(state.ranges(), List.of(), "", context(requests), () -> {});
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
              List.of(),
              " Use Update road_1 to save the edit to the design file.",
              context(new ArrayList<>()),
              () -> {});
      editor[0].message(failure, true);
    });
    assertEquals(StudioTheme.px("dialog-width-compact"), editor[0].getPreferredSize().width);
    ReviewScreenshotTest.shoot("tool-range-editor", theme, editor[0], editor[0].getPreferredSize());
  }

  // Plant: leaving the note hidden says nothing about a line that can be pointed at.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void rangeEditorSaysWhichRangeLinesCanBePointedAt(Theme theme) throws Exception {
    var state = state("ranges", "range-fraction-decimal");
    var editor = new ToolRangeEditor[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      editor[0] =
          new ToolRangeEditor(
              state.ranges(),
              List.of(),
              " Use Update road_1 to save the edit to the design file.",
              context(new ArrayList<>()),
              () -> {});
      var note =
          descendants(editor[0]).stream()
              .filter(component -> "toolRangeLines".equals(component.getName()))
              .map(JTextArea.class::cast)
              .findFirst()
              .orElseThrow();
      assertFalse(note.isVisible());
      editor[0].states(state.ranges(), List.of("height", "cant"));
      assertEquals(
          "To point at the stations of height and cant in the view, use Pick stations in view.",
          note.getText());
      editor[0].states(state.ranges(), List.of("height"));
      assertEquals(
          "To point at the stations of height in the view, use Pick stations in view.",
          note.getText());
      assertTrue(note.isVisible());
    });
    ReviewScreenshotTest.shoot("tool-range-lines", theme, editor[0], editor[0].getPreferredSize());
  }

  // Plant: changing the note without fitting the sheet again leaves the note no room in it.
  @Test
  void rangeSheetGrowsToShowTheRangeLineNote() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var state = state("ranges", "range-fraction-decimal");
    var frame = new AtomicReference<JFrame>();
    var sheet = new AtomicReference<JDialog>();
    var editor = new AtomicReference<ToolRangeEditor>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var owner = new JFrame("Owner");
        owner.setBounds(120, 120, 900, 640);
        owner.setVisible(true);
        frame.set(owner);
        editor.set(
            new ToolRangeEditor(
                state.ranges(), List.of(), "", context(new ArrayList<>()), () -> {}));
        sheet.set(editor.get().show(owner, "Edit tool range"));
      });
      awaitState(() -> sheet.get().isShowing(), "the sheet to show");
      var before = onEdt(() -> sheet.get().getHeight());

      SwingUtilities.invokeAndWait(() -> editor.get().states(state.ranges(), List.of("height")));
      awaitState(
          () ->
              sheet.get().getHeight() > before
                  && editor.get().getHeight() == editor.get().getPreferredSize().height,
          "the sheet to grow for the note");
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (sheet.get() != null) sheet.get().dispose();
        if (frame.get() != null) frame.get().dispose();
      });
    }
  }

  @Test
  void typedPlacementAddsRemovesCancelsAndSendsOnlyTheCompleteDrawing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var sent = new ArrayList<Map<String, Object>>();
      try (var session = new ToolSession(sequenceWorker(sent), sequenceSource())) {
        beginSequence(session);
        var field = sequenceEditor(session);
        assertTypedPointCanBeRemoved(field, session);
        assertCompleteSequenceReachesWorker(field, session, sent);
        assertEscapeClearsOnlyPendingCoordinates(field, session, sent);
      }
    });
  }

  private static ServeChannel sequenceWorker(List<Map<String, Object>> sent) {
    return new ServeChannel() {
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        if (method.equals("ae/tool/begin"))
          return CompletableFuture.completedFuture(
              Map.of(
                  "session", "1", "handles", List.of(), "overlay", List.of(), "picks", List.of(),
                  "ranges", List.of()));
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
  }

  private static ToolSession.Host sequenceSource() {
    return new ToolSession.Host() {
      public String text(String path) {
        return "route r {}";
      }

      public void apply(WorkspaceEdit e, Consumer<String> done) {
        throw new AssertionError(e);
      }
    };
  }

  private static void beginSequence(ToolSession session) {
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
  }

  private static ToolDrawingEditor sequenceEditor(ToolSession session) {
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
    return editor[0];
  }

  private static void assertTypedPointCanBeRemoved(ToolDrawingEditor field, ToolSession session) {
    field.open("-1.5, 0.5, 9223372036854775807");
    field.postActionEvent();
    assertEquals(-1, session.drawing().getFirst().x());
    field.open("");
    var back = field.getInputMap().get(KeyStroke.getKeyStroke("BACK_SPACE"));
    field.getActionMap().get(back).actionPerformed(new ActionEvent(field, 0, ""));
    assertTrue(session.drawing().isEmpty());
  }

  private static void assertCompleteSequenceReachesWorker(
      ToolDrawingEditor field, ToolSession session, List<Map<String, Object>> sent) {
    for (String value : List.of("2,3,4", "2,3,4")) {
      field.open(value);
      field.postActionEvent();
    }
    assertTrue(sent.isEmpty());
    session.commit();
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
  }

  private static void assertEscapeClearsOnlyPendingCoordinates(
      ToolDrawingEditor field, ToolSession session, List<Map<String, Object>> sent) {
    field.open("1,2");
    var escape = field.getInputMap().get(KeyStroke.getKeyStroke("ESCAPE"));
    field.getActionMap().get(escape).actionPerformed(null);
    assertEquals("", field.getText());
    assertFalse(field.isOpen(), "Escape drops the pending coordinates.");
    assertEquals(2, session.drawing().size(), "Escape leaves the drawing alone.");
    assertEquals(1, sent.size());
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
