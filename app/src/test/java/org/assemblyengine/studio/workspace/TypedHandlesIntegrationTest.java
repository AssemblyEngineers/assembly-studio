package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TypedHandlesIntegrationTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", ".."));
  @TempDir Path root;

  @Test
  void releaseRequestsOneEnginePrintAndWritesOnlyTheChangedValueAsOneUndoableEdit()
      throws Exception {
    try (var fixture = new Fixture()) {
      fixture.drag(false);
      assertEquals(1, fixture.prints.get());
      assertEquals(0, fixture.applies.get(), "the edit waits for print, but dragging never did");
      fixture.finishPrint();
      assertTrue(fixture.applied.await(10, TimeUnit.SECONDS));
      assertEquals(1, fixture.applies.get());
      assertInstanceOf(
          WorkspaceEditApplier.Applied.class,
          fixture.outcome.get(),
          fixture.outcome.get()::toString);
      var printed = (WorkspaceEdit.FileEdit) fixture.printed.get().changes().getFirst();
      assertEquals(new WorkspaceEdit.Position(1, 8), printed.edits().getFirst().range().start());
      assertEquals(
          fixture.original.replace("max = [6, 3, 8]", "max = [6, 4, 8]"), fixture.text.get());
      var committed = fixture.text.get();
      fixture.sourceKey("edit.undo", fixture.original);
      fixture.sourceKey("edit.redo", committed);
    }
  }

  @Test
  void onlyTheMemberWithARecordedPrintOffersGrips() throws Exception {
    try (var fixture = new Fixture()) {
      SwingUtilities.invokeAndWait(() -> {
        fixture.pane.setMode(ViewMode.PLAN);
        var hint = ExtensionUiFixture.named(fixture.pane, "previewGripHint");
        assertNotNull(hint);
        assertNull(fixture.pane.selectedGripUnavailable(), "the recorded box edit stays available");
        fixture.shapes.select(new ElementShapes.ShapeId("points", -1, null), fixture);
        assertEquals("points", fixture.shapes.currentShape().orElseThrow().id().member());
        assertNotNull(fixture.pane.selectedGripUnavailable(), "there is no recorded point edit");
        assertTrue(!hint.isVisible(), "read-only points do not advertise keyboard or drag editing");
      });
    }
  }

  @Test
  void aFileChangedWhilePrintIsPendingNeverReachesTheApplier() throws Exception {
    try (var fixture = new Fixture()) {
      fixture.drag();
      fixture.text.set(fixture.original + "# typed during print\n");
      fixture.finishPrint();
      awaitState(
          () ->
              fixture
                  .pane
                  .readoutText()
                  .contains("Drag cancelled: piece.ae changed while you were dragging."),
          "visible notice that the pending drag was cancelled");
      assertEquals(1, fixture.prints.get());
      assertEquals(0, fixture.applies.get());
      assertTrue(fixture.text.get().endsWith("# typed during print\n"));
    }
  }

  @Test
  void previewUndoAndRedoOfADragLeaveLaterSourceTypingInPlace() throws Exception {
    try (var fixture = new Fixture()) {
      String moved = fixture.move();
      fixture.typeInto("grade = 1/6", "grade = ".length(), '2');
      String typed = fixture.original.replace("grade = 1/6", "grade = 2/6");
      String movedAndTyped = moved.replace("grade = 1/6", "grade = 2/6");
      fixture.awaitSource(movedAndTyped);

      fixture.previewKey("edit.undo");
      fixture.awaitStatus("Undid “Move Outline”.");
      fixture.awaitSource(typed);
      fixture.pressSourceKey("edit.undo");
      fixture.awaitSource(movedAndTyped);
      fixture.pressSourceKey("edit.redo");
      fixture.awaitSource(typed);
      fixture.previewKey("edit.redo");
      fixture.awaitStatus("Redid “Move Outline”.");
      fixture.awaitSource(movedAndTyped);

      fixture.pressSourceKey("edit.undo");
      fixture.awaitSource(moved);
      fixture.sourceKey("edit.undo", fixture.original);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void previewUndoRefusesWhenTypingChangedTheDraggedCoordinate(Theme theme) throws Exception {
    try (var fixture = new Fixture(theme)) {
      String moved = fixture.move();
      fixture.typeInto("max = [6, 4, 8]", "max = [6, ".length(), '5');
      String conflict = moved.replace("max = [6, 4, 8]", "max = [6, 5, 8]");
      fixture.awaitSource(conflict);

      fixture.previewKey("edit.undo");
      String standard =
          "Outline was changed after the move; undo that first. Your changes are kept.";
      fixture.awaitStatus(standard);
      fixture.awaitSource(conflict);
      // The status line is easy to miss, so the same sentence is where the builder looks.
      SwingUtilities.invokeAndWait(() -> {
        for (Component place :
            List.of(fixture.view.view3dPane(), fixture.view.elementInspector())) {
          // The Inspector also says why its settings did not load; this fixture has no engine.
          var area =
              place == fixture.view.elementInspector()
                  ? ExtensionUiFixture.named(place, "inspectorElementMessage")
                  : place;
          var message = ExtensionUiFixture.named(area, "designMessageText");
          var prose = assertInstanceOf(javax.swing.text.JTextComponent.class, message);
          assertEquals(standard, prose.getText());
          assertTrue(message.isVisible(), place.getClass().getSimpleName());
        }
      });
      ReviewScreenshotTest.shoot(
          "preview-undo-conflict", theme, fixture.view, new Dimension(1440, 900));
      fixture.pressSourceKey("edit.undo");
      fixture.awaitSource(moved);
      fixture.previewKey("edit.undo");
      fixture.awaitSource(fixture.original);
      SwingUtilities.invokeAndWait(() ->
          assertNull(
              ExtensionUiFixture.named(fixture.view.view3dPane(), "designMessageText"),
              "a successful undo takes the notice away"));
    }
  }

  private static boolean hasLabel(Component root, String text) {
    if (root instanceof JLabel label && text.equals(label.getText())) return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (hasLabel(child, text)) return true;
    return false;
  }

  private final class Fixture implements AutoCloseable {
    final ElementShapes shapes = new ElementShapes();
    final RecordedServe recording =
        new RecordedServe(ROOT.resolve("fixtures/test-extension/recordings"));
    final String original;
    final AtomicReference<String> text;
    final AtomicInteger prints = new AtomicInteger();
    final AtomicInteger applies = new AtomicInteger();
    final AtomicReference<WorkspaceEdit> printed = new AtomicReference<>();
    final AtomicReference<WorkspaceEditApplier.Outcome> outcome = new AtomicReference<>();
    final CountDownLatch applied = new CountDownLatch(1);
    final CompletableFuture<Object> delayed = new CompletableFuture<>();
    final AtomicReference<Object> printReply = new AtomicReference<>();
    final CountDownLatch members = new CountDownLatch(1);
    final SessionOperations operations = new SessionOperations();
    View3dPane pane;
    ElementInspector inspector;
    EditorPanel editor;
    WorkspaceView view;

    Fixture() throws Exception {
      this(Theme.DARK);
    }

    Fixture(Theme theme) throws Exception {
      root = root.toRealPath();
      original = Files.readString(ROOT.resolve("fixtures/test-extension/site/piece.ae"));
      text = new AtomicReference<>(original);
      openWorkspace(createSite(), theme);
      awaitSource(original);
      SwingUtilities.invokeAndWait(() -> attachHandles(delayedPrintChannel()));
      assertTrue(members.await(10, TimeUnit.SECONDS), "element members did not reach the handles");
    }

    private DemoSite createSite() throws Exception {
      Files.writeString(root.resolve("piece.ae"), original);
      Files.writeString(root.resolve("site.ae"), "site test {}\n");
      var constructor =
          DemoSite.class.getDeclaredConstructor(
              Path.class, LanguageServer.class, boolean.class, List.class);
      constructor.setAccessible(true);
      return constructor.newInstance(
          root, language(), false, List.of(Path.of("site.ae"), Path.of("piece.ae")));
    }

    private void openWorkspace(DemoSite demo, Theme theme) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var runs = new MutationRuns();
        view =
            new WorkspaceView(
                demo,
                path -> {},
                StudioTheme::switchTo,
                null,
                null,
                runs,
                new LocalCommandRuns(runs.ownership()),
                operations);
        editor = view.editorPanel();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> editor.open(Path.of("piece.ae")));
    }

    private ServeChannel delayedPrintChannel() {
      return new ServeChannel() {
        @Override
        public CompletableFuture<Object> request(String method, Map<String, Object> params) {
          if (!method.equals("ae/workspace/print")) return recording.request(method, params);
          prints.incrementAndGet();
          printReply.set(recording.request(method, params).join());
          return delayed;
        }

        @Override
        public boolean notify(String method, Map<String, Object> params, Object key) {
          return false;
        }

        @Override
        public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
          return () -> {};
        }
      };
    }

    private void attachHandles(ServeChannel channel) {
      view.setSize(1440, 900);
      pane =
          new View3dPane(
              new SwitchingScene(null),
              message -> {},
              new Camera(4, 3, 6, Math.toRadians(145), Math.toRadians(30), 22));
      pane.setSize(800, 520);
      pane.attachActions(view);
      var selection = new ElementSelection();
      inspector =
          new ElementInspector(
              language(),
              new SchematicView(),
              selection,
              new WorkspaceClient(channel, recording::supportsPrint),
              this::applyPrint,
              id -> {});
      var handles = new HandleLayer(pane, shapes, path -> text.get(), inspector::commit);
      inspector.onMembers(selected -> {
        if (selected == null) handles.show(null, null, true);
        else {
          handles.show(
              selected.target(),
              selected.members(),
              selected.readOnly(),
              selected.uneditableMembers());
          members.countDown();
        }
      });
      selection.select("sample");
    }

    private void applyPrint(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      applies.incrementAndGet();
      printed.set(edit);
      var relocated =
          new WorkspaceEdit(
              edit.changes().stream()
                  .map(change -> {
                    var file = (WorkspaceEdit.FileEdit) change;
                    return (WorkspaceEdit.Change)
                        new WorkspaceEdit.FileEdit(
                            root.resolve("piece.ae").toUri().toString(),
                            file.version(),
                            file.edits());
                  })
                  .toList());
      editor.applyPrintedEdit(
          relocated,
          "Move Outline",
          result -> {
            text.set(editor.currentText());
            outcome.set(result);
            done.accept(result);
            applied.countDown();
          });
    }

    void sourceKey(String id, String expected) throws Exception {
      boolean redo = id.endsWith("redo");
      String title = (redo ? "Redo" : "Undo") + " Move Outline";
      awaitState(() -> title.equals(editor.historyName(redo, false)), "editor history " + title);
      pressSourceKey(id);
      awaitSource(expected);
    }

    String move() throws Exception {
      drag();
      finishPrint();
      assertTrue(applied.await(10, TimeUnit.SECONDS));
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome.get());
      return text.get();
    }

    void previewKey(String id) throws Exception {
      DesignEditUndoTest.awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        try (var focus = new DesignEditUndoTest.Focus()) {
          focus.press(pane, id);
        }
      });
    }

    void typeInto(String context, int offset, char character) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        var area = editor.selectedEditor().area();
        int at = area.getText().indexOf(context);
        assertTrue(at >= 0, context);
        area.select(at + offset, at + offset + 1);
        try (var focus = new DesignEditUndoTest.Focus()) {
          focus.type(area, character);
        }
      });
    }

    void pressSourceKey(String id) throws Exception {
      DesignEditUndoTest.awaitIdle(operations);
      SwingUtilities.invokeAndWait(() -> {
        try (var focus = new DesignEditUndoTest.Focus()) {
          focus.press(editor.selectedEditor().area(), id);
        }
      });
    }

    void awaitStatus(String expected) throws Exception {
      awaitState(() -> hasLabel(view, expected), "workspace status " + expected);
    }

    void awaitSource(String expected) throws Exception {
      awaitState(
          () -> expected.equals(editor.currentText()) && !editor.isBusy(),
          "settled editor source:\n" + expected);
    }

    void drag() throws Exception {
      drag(true);
    }

    void drag(boolean sendMotion) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        var from = pixel(7, 4, 9);
        var to = pixel(7, 5, 9);
        int leftDown = MouseEvent.BUTTON1_DOWN_MASK;
        int shift = MouseEvent.SHIFT_DOWN_MASK;
        int pressModifiers = sendMotion ? leftDown : leftDown | shift;
        gripEvent(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, pressModifiers);
        if (sendMotion)
          gripEvent(
              MouseEvent.MOUSE_DRAGGED, pixel(7, 4.4, 9), MouseEvent.NOBUTTON, leftDown | shift);
        assertEquals(0, prints.get());
        gripEvent(MouseEvent.MOUSE_RELEASED, to, MouseEvent.BUTTON1, 0);
      });
    }

    private void gripEvent(int type, int[] at, int button, int modifiers) {
      pane.dispatchEvent(
          new MouseEvent(
              pane, type, 0, modifiers, at[0], at[1], button == 0 ? 0 : 1, false, button));
    }

    int[] pixel(double x, double y, double z) {
      var m = pane.camera().viewProjection((double) pane.getWidth() / pane.getHeight());
      double w = m[3] * x + m[7] * y + m[11] * z + m[15];
      return new int[] {
        (int) Math.round(((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2),
        (int) Math.round((1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2)
      };
    }

    void finishPrint() {
      assertNotNull(printReply.get(), "the exact recorded value was requested");
      delayed.complete(printReply.get());
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(() -> {
          inspector.dispose();
          pane.close();
          view.dispose();
        });
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(failure);
      } catch (InvocationTargetException failure) {
        throw new IllegalStateException(failure.getCause());
      }
    }
  }

  private static LanguageServer language() {
    var element =
        new LanguageServer.Element(
            "sample",
            "test_piece",
            "fixture.test",
            "piece.ae",
            0,
            12,
            new LanguageServer.Box(2, 3, 4, 6, 3, 8));
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("state")) return LanguageServer.State.READY;
              if (method.getName().equals("elements") || method.getName().equals("shownElements"))
                return List.of(element);
              if (method.getName().equals("fileVersions")) return Map.of("piece.ae", 1);
              return method.invoke(unavailable, args);
            });
  }
}
