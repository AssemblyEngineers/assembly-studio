package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorSharedHistoryTest {
  private static final Path FIRST = Path.of("first.ae");
  private static final Path SECOND = Path.of("second.ae");
  private static final Path CLOSED = Path.of("closed.ae");
  private static final String BEFORE = "# before\n";
  private static final String AFTER = "# after\n";
  private static final String TYPED = "# later typing\n";

  @TempDir Path root;

  @Test
  void refusedUndoRestoresBothNativeTypingStepsAndSuccessfulReplayKeepsThemTogether()
      throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    for (var file : List.of(FIRST, SECOND, CLOSED)) Files.writeString(root.resolve(file), BEFORE);
    var operations = new SessionOperations();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor =
              new EditorPanel(
                  DemoSite.openLocal(root), ignored -> {}, ignored -> null, operations, server());
          editor.onHistoryConfirmation(
              sheet -> operations.whenIdle(() -> sheet.primaryButton().doClick(0)));
          return editor;
        });
    try {
      var first = open(panel, FIRST);
      var second = open(panel, SECOND);
      idle(operations);
      var applied = apply(panel);
      assertEquals(List.of(FIRST, SECOND, CLOSED), applied.files());
      SwingUtilities.invokeAndWait(() -> {
        first.area().append(TYPED);
        second.area().append(TYPED);
      });
      Files.writeString(root.resolve(CLOSED), "# changed on disk\n");

      idle(operations);
      var refusal = replay(panel, false).orElseThrow();
      assertTrue(refusal.contains("closed.ae"), refusal);
      assertEquals("# changed on disk\n", Files.readString(root.resolve(CLOSED)));
      assertNativeTyping(first);
      assertNativeTyping(second);

      Files.writeString(root.resolve(CLOSED), AFTER);
      idle(operations);
      assertEquals(Optional.empty(), replay(panel, false));
      assertDocuments(first, second, BEFORE, BEFORE);
      idle(operations);
      assertEquals(Optional.empty(), replay(panel, true));
      assertDocuments(first, second, AFTER + TYPED, AFTER);
      idle(operations);
      assertEquals(Optional.empty(), replay(panel, false));
      assertDocuments(first, second, BEFORE, BEFORE);
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void aLaterExternalSaveIsNotTheExtensionsSavedVersion() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(root.resolve(FIRST), BEFORE);
    var operations = new SessionOperations();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              DemoSite.openLocal(root), ignored -> {}, ignored -> null, operations, server());
        });
    try {
      var first = open(panel, FIRST);
      idle(operations);
      String external = "# saved outside Studio after the draft\n";
      var edit = new WorkspaceEdit(List.of(replace(FIRST, 1L)));
      var outcome = new CompletableFuture<org.assemblyengine.studio.documents.ReviewDraft>();
      SwingUtilities.invokeAndWait(() -> {
        panel.onSiteDiskChange(change -> {
          try {
            Files.writeString(root.resolve(FIRST), external);
            first.area().append(TYPED);
          } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        });
        panel.saveReviewDraft(edit, () -> true, outcome::complete);
      });
      var draft = outcome.get(5, TimeUnit.SECONDS);
      assertTrue(draft.refusal().isEmpty(), draft::toString);
      assertEquals(BEFORE + TYPED, edt(panel::currentText));
      assertEquals(AFTER, edt(() -> panel.current().buffer.savedText()));
      assertEquals(external, edt(() -> panel.current().buffer.diskChange()));
      var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> panel.saveCurrent(saved::complete));
      assertEquals(
          org.assemblyengine.studio.documents.StudioDocument.SaveResult.CONFLICT,
          saved.get(5, TimeUnit.SECONDS).result());
      assertEquals(external, Files.readString(root.resolve(FIRST)));
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private static LanguageServer server() {
    var versions = Map.of(FIRST.toString(), 1, SECOND.toString(), 1);
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("fileVersions") ? versions : method.invoke(fallback, args));
  }

  private static AeEditor open(EditorPanel panel, Path path) throws Exception {
    var opened = new CompletableFuture<AeEditor>();
    SwingUtilities.invokeAndWait(
        () -> panel.openForDrawing(path, () -> opened.complete(panel.selectedEditor())));
    return opened.get(5, TimeUnit.SECONDS);
  }

  private WorkspaceEditApplier.Applied apply(EditorPanel panel) throws Exception {
    var result = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var edit =
        new WorkspaceEdit(List.of(replace(FIRST, 1L), replace(SECOND, 1L), replace(CLOSED, null)));
    SwingUtilities.invokeAndWait(
        () -> panel.applyWorkspaceEdit(edit, "Replace shared text", result::complete));
    var outcome = result.get(5, TimeUnit.SECONDS);
    return assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome, outcome::toString);
  }

  private WorkspaceEdit.LocalFile replace(Path path, Long version) {
    return new WorkspaceEdit.LocalFile(
        root.resolve(path).toUri().toString(), version, BEFORE, BEFORE, AFTER);
  }

  private static void idle(SessionOperations operations) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  private static Optional<String> replay(EditorPanel panel, boolean redo) throws Exception {
    return edt(() -> panel.replayDesign(redo)).get(5, TimeUnit.SECONDS);
  }

  private static void assertNativeTyping(AeEditor editor) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = editor.area();
      assertEquals(AFTER + TYPED, area.getText());
      area.undoLastAction();
      assertEquals(AFTER, area.getText());
      area.redoLastAction();
      assertEquals(AFTER + TYPED, area.getText());
    });
  }

  private void assertDocuments(AeEditor first, AeEditor second, String open, String closed)
      throws Exception {
    assertEquals(open, edt(() -> first.area().getText()));
    assertEquals(open, edt(() -> second.area().getText()));
    assertEquals(closed, Files.readString(root.resolve(CLOSED)));
    assertEquals(BEFORE, Files.readString(root.resolve(FIRST)));
    assertEquals(BEFORE, Files.readString(root.resolve(SECOND)));
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
