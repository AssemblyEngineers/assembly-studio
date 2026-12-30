package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A drawing's edit joins the editor's undo as one step, held open until every owner releases it. A
/// module that finishes the drawing can join it only while its first edit is being delivered.
class DrawingEditTest {
  private static final Path FILE = Path.of("first.ae");

  @TempDir Path root;

  private EditorPanel panel;
  private SessionOperations operations;

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void aPausedRestoreBlocksEditorWritesAndKeepsOtherHoldsUntilReleased() throws Exception {
    open();
    var joined = new AtomicReference<EditorPanel.DrawingEdit>();
    var drawn = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    SwingUtilities.invokeAndWait(() ->
        panel.applyDrawing(
            edit(0, 6, "drawn"),
            "Draw area",
            outcome -> {
              joined.set(panel.joinDrawing());
              drawn.complete(outcome);
            }));
    assertInstanceOf(WorkspaceEditApplier.Applied.class, drawn.get(5, TimeUnit.SECONDS));
    var waiting = "Waiting for the restore.";
    SwingUtilities.invokeAndWait(() -> {
      panel.restoreReason(waiting);
      panel.restoreReason(null);
      assertFalse(area().isEditable());
      panel.restoreReason(waiting);
      joined.get().release();
      assertFalse(area().isEditable());
      assertTrue(panel.canSearch());
      assertFalse(panel.canFormatDocument());
      assertFalse(panel.textCommands().undo());
      assertEquals(waiting, panel.designHistoryReason(false));
      panel.saveCurrent(outcome -> assertEquals(waiting, outcome.error().getMessage()));
      panel.applyPrintedEdit(
          edit(0, 5, "changed"),
          "Edit design",
          outcome ->
              assertEquals(
                  waiting,
                  assertInstanceOf(WorkspaceEditApplier.Refused.class, outcome).message()));
      panel.open(Path.of("site.ae"));
    });
    idle();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Path.of("site.ae"), panel.currentFile());
      assertFalse(area().isEditable());
      assertFalse(panel.isBusy());
      panel.restoreReason(null);
      assertTrue(area().isEditable());
      assertTrue(panel.selectPath(FILE));
      assertTrue(area().isEditable());
      assertEquals("drawn\n", panel.currentText());
    });
    assertEquals("before\n", Files.readString(root.resolve(FILE)));
  }

  @Test
  void aJoinedOwnerKeepsTheTabReadOnlyUntilBothReleaseAndOneStepIsRecorded() throws Exception {
    open();
    assertNull(edt(panel::joinDrawing), "no drawing is being delivered");
    var joined = new AtomicReference<EditorPanel.DrawingEdit>();
    var first = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    edt(() -> {
      panel.applyDrawing(
          edit(0, 6, "drawn"),
          "Draw area",
          outcome -> {
            joined.set(panel.joinDrawing());
            first.complete(outcome);
          });
      return null;
    });
    assertInstanceOf(WorkspaceEditApplier.Applied.class, first.get(5, TimeUnit.SECONDS));
    assertNotNull(joined.get(), "a listener joins while the first edit is delivered");
    edt(() -> {
      assertEquals("drawn\n", panel.currentText());
      assertFalse(area().isEditable(), "the first owner released, the joined one holds");
      assertEquals("Undo", panel.historyName(false, true), "no step until both release");
      assertNull(panel.joinDrawing(), "joining ends with the delivery");
      return null;
    });
    var second = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    edt(() -> {
      joined.get().apply(edit(0, 5, "drawn and linked"), second::complete);
      return null;
    });
    assertInstanceOf(WorkspaceEditApplier.Applied.class, second.get(5, TimeUnit.SECONDS));
    edt(() -> {
      assertFalse(area().isEditable());
      joined.get().release();
      assertTrue(area().isEditable(), "the last release gives the tab back");
      assertEquals("Undo Draw area", panel.historyName(false, true));
      return null;
    });
    idle();
    assertEquals(Optional.empty(), edt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS));
    edt(() -> {
      assertEquals("before\n", panel.currentText(), "one step undoes both edits");
      assertEquals("Undo", panel.historyName(false, true), "and it was the only step");
      return null;
    });
  }

  @Test
  void aDrawingIsRefusedWhileADesignReplayRuns() throws Exception {
    open();
    var refused = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    edt(() ->
        panel.rememberHistory(
            "Shared step",
            List.of(FILE),
            (redo, discard, done) -> {
              panel.applyDrawing(edit(0, 6, "drawn"), "Draw area", refused::complete);
              done.accept(null);
            },
            () -> {},
            null));
    idle();
    assertEquals(Optional.empty(), edt(() -> panel.replayDesign(false)).get(5, TimeUnit.SECONDS));
    var outcome = refused.get(5, TimeUnit.SECONDS);
    assertEquals(
        "Wait for the current drawing to finish.",
        assertInstanceOf(WorkspaceEditApplier.Refused.class, outcome).message());
    assertEquals("before\n", edt(panel::currentText));
  }

  private WorkspaceEdit edit(int from, int to, String text) {
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.FileEdit(
                root.resolve(FILE).toUri().toString(),
                1L,
                List.of(
                    new WorkspaceEdit.TextEdit(
                        new WorkspaceEdit.Range(
                            new WorkspaceEdit.Position(0, from), new WorkspaceEdit.Position(0, to)),
                        text)))));
  }

  private RSyntaxTextArea area() {
    return panel.selectedEditor().area();
  }

  private void open() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(root.resolve(FILE), "before\n");
    operations = new SessionOperations();
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              DemoSite.openLocal(root), ignored -> {}, ignored -> null, operations, server());
        });
    var opened = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> panel.openForDrawing(FILE, () -> opened.complete(null)));
    opened.get(5, TimeUnit.SECONDS);
    idle();
  }

  private void idle() throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  /// Gives the open file a version, as a workspace edit needs to name it.
  private static LanguageServer server() {
    var versions = Map.of(FILE.toString(), 1);
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("fileVersions") ? versions : method.invoke(fallback, args));
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
