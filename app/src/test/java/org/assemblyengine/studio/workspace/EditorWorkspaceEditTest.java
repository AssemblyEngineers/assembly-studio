package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorWorkspaceEditTest {
  private static final Path OPEN = Path.of("site.ae");
  private static final Path CLOSED = Path.of("other.ae");
  private static final int EDIT_VERSION = 3;
  @TempDir Path directory;

  @Test
  void anOpenTabAndAClosedFileChangeTogetherAndOneUndoRevertsBoth() throws Exception {
    var root = directory.toRealPath();
    Files.writeString(root.resolve(OPEN), "alpha beta\n");
    Files.writeString(root.resolve(CLOSED), "other\n");
    var version = new AtomicInteger(EDIT_VERSION);
    var edit = replaceWords(root);
    var editor =
        StandaloneEditorFixture.open(root, OPEN, new SessionOperations(), versionedServer(version));
    try {
      version.incrementAndGet();
      var stale = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> editor.panel().applyWorkspaceEdit(edit, stale::complete));
      assertInstanceOf(WorkspaceEditApplier.Refused.class, stale.get(5, TimeUnit.SECONDS));
      assertFiles(editor, root, "alpha beta\n", "other\n");

      version.set(EDIT_VERSION);
      var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> {
        EditorCompositionTest.composeAt(editor.panel().selectedEditor(), 6);
        editor.panel().applyPrintedEdit(edit, "Change value", applied::complete);
      });
      var result =
          assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertFiles(editor, root, "alpha BETA\n", "OTHER\n");
      assertEquals("alpha beta\n", Files.readString(root.resolve(OPEN)), "the tab is unsaved");

      assertTrue(result.undo().isEmpty());
      assertFiles(editor, root, "alpha beta\n", "other\n");

      assertTrue(result.redo().isEmpty());
      assertFiles(editor, root, "alpha BETA\n", "OTHER\n");
    } finally {
      editor.close();
    }
  }

  @Test
  void findingFixLeavesTheNewSettingsFileOnDiskWhenItsBlockBecomesEmpty() throws Exception {
    var root = directory.toRealPath();
    Files.writeString(root.resolve(OPEN), "site sample {}\n");
    var operations = new SessionOperations();
    var editor =
        StandaloneEditorFixture.open(
            root, OPEN, operations, versionedServer(new AtomicInteger(EDIT_VERSION)));
    try {
      var panel = editor.panel();
      var uri = root.resolve(CLOSED).toUri().toString();
      var original = "settings sample { value = 1 }";
      var create =
          new WorkspaceEdit(List.of(new WorkspaceEdit.LocalFile(uri, null, null, null, original)));
      var created = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> panel.applyWorkspaceEdit(create, created::complete));
      assertInstanceOf(WorkspaceEditApplier.Applied.class, created.get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> panel.open(CLOSED));
      DesignEditUndoTest.awaitIdle(operations);
      var replacement = replace(0, 18, 27, "");
      var fix = new FindingFix("Remove value", replacement.range(), uri, List.of(replacement));
      var disk = FindingFix.readSaved(root, CLOSED);
      var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      SwingUtilities.invokeAndWait(() -> {
        var target =
            new EditorPanel.FindingFixTarget(
                CLOSED, original, disk, EDIT_VERSION, panel.sourceRevision());
        panel.applyWorkspaceEdit(fix, target, () -> true, applied::complete);
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(original, Files.readString(root.resolve(CLOSED)));
      assertEquals("settings sample {  }", onEdt(() -> panel.selectedEditor().area().getText()));
    } finally {
      editor.close();
    }
  }

  @Test
  void aFixForAClosedTabNamesTheFileItCouldNotUse() throws Exception {
    var root = directory.toRealPath();
    Files.writeString(root.resolve(OPEN), "alpha beta\n");
    var editor =
        StandaloneEditorFixture.open(
            root, OPEN, new SessionOperations(), versionedServer(new AtomicInteger(EDIT_VERSION)));
    try {
      var told = new CompletableFuture<WorkspaceEditApplier.Outcome>();
      var target = new EditorPanel.FindingFixTarget(CLOSED, "other\n", null, 1, null);
      SwingUtilities.invokeAndWait(
          () -> editor.panel().applyWorkspaceEdit(null, target, () -> true, told::complete));
      var refused =
          assertInstanceOf(WorkspaceEditApplier.Refused.class, told.get(5, TimeUnit.SECONDS));
      assertEquals(
          "other.ae isn’t open and ready for this fix. Open it and try again.", refused.message());
    } finally {
      editor.close();
    }
  }

  private static void assertFiles(
      StandaloneEditorFixture editor, Path root, String buffer, String closedText)
      throws Exception {
    assertEquals(buffer, onEdt(editor.source()::getText), "text in the open tab");
    assertEquals(closedText, Files.readString(root.resolve(CLOSED)), "text in the closed file");
  }

  private static WorkspaceEdit replaceWords(Path root) {
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.FileEdit(
                root.resolve(OPEN).toUri().toString(),
                (long) EDIT_VERSION,
                List.of(replace(0, 6, 10, "BETA"))),
            new WorkspaceEdit.FileEdit(
                root.resolve(CLOSED).toUri().toString(),
                null,
                List.of(replace(0, 0, 5, "OTHER")))));
  }

  private static WorkspaceEdit.TextEdit replace(int line, int from, int to, String text) {
    return new WorkspaceEdit.TextEdit(
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(line, from), new WorkspaceEdit.Position(line, to)),
        text);
  }

  private static LanguageServer versionedServer(AtomicInteger version) {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("fileVersions")
                    ? Map.of(OPEN.toString(), version.get(), CLOSED.toString(), version.get())
                    : method.invoke(fallback, args));
  }
}
