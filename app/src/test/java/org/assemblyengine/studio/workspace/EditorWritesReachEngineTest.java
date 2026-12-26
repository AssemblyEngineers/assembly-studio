package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.editor.RestoredFiles;
import org.assemblyengine.studio.workspace.editor.RestoredTabs;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the editor tells the engine of the files it writes itself, in the order it tells it. The
/// language service here only records: no site watcher runs, so every report is Studio's own.
class EditorWritesReachEngineTest {
  private static final Path OPEN = Path.of("other.ae");
  private static final Path SITE = Path.of("site.ae");
  private static final Path NOTES = Path.of("notes.ae");
  private static final Path PLATFORM = Path.of("platform.ae");
  private static final String BLOCK = "cells platform {\n}\n";
  private static final LanguageServer.Diagnostic FINDING =
      new LanguageServer.Diagnostic(
          "site.ae",
          2,
          0,
          5,
          1,
          "AE2002",
          "platform",
          "not_accepted",
          "A site file cannot hold a `cells` block.",
          null);

  @TempDir Path temporary;

  private Path root;
  private final List<String> heard = new CopyOnWriteArrayList<>();
  private final SessionOperations operations = new SessionOperations();
  private final LanguageServer lsp = language();
  private StandaloneEditorFixture editor;

  @BeforeEach
  void site() throws Exception {
    root = temporary.toRealPath();
    Files.writeString(root.resolve(OPEN), "# other\n");
    Files.writeString(root.resolve(SITE), "site sample {}\n");
  }

  @AfterEach
  void close() throws Exception {
    if (editor != null) editor.close();
  }

  @Test
  void anAppliedEditToAClosedFileIsReportedWhenItCompletes() throws Exception {
    Files.writeString(root.resolve(NOTES), "# before\n");
    open(OPEN);

    apply(replace(NOTES, "# before\n", "# after\n"));

    assertEquals(List.of("written [notes.ae]"), reports());
  }

  @Test
  void undoAndRedoOfAFileCreationReachTheEngine() throws Exception {
    open(OPEN);
    apply(replace(NOTES, null, "# made\n"));
    heard.clear();

    assertEquals(Optional.empty(), replay(false));
    assertFalse(Files.exists(root.resolve(NOTES)));
    assertEquals(List.of("written [notes.ae]"), reports(), "undo removed the file");

    heard.clear();
    assertEquals(Optional.empty(), replay(true));
    assertTrue(Files.exists(root.resolve(NOTES)));
    assertEquals(List.of("written [notes.ae]"), reports(), "redo made it again");
  }

  @Test
  void undoAndRedoOfAFileDeletionReachTheEngine() throws Exception {
    Files.writeString(root.resolve(NOTES), "# gone\n");
    open(OPEN);
    apply(replace(NOTES, "# gone\n", null));
    heard.clear();

    assertEquals(Optional.empty(), replay(false));
    assertTrue(Files.exists(root.resolve(NOTES)));
    assertEquals(List.of("written [notes.ae]"), reports(), "undo made the file again");

    heard.clear();
    assertEquals(Optional.empty(), replay(true));
    assertFalse(Files.exists(root.resolve(NOTES)));
    assertEquals(List.of("written [notes.ae]"), reports(), "redo removed it");
  }

  @Test
  void aRestoreIsReportedOnceForEveryFileAfterTheOpenTabReloads() throws Exception {
    Files.writeString(root.resolve(NOTES), "# before\n");
    open(SITE);
    Files.writeString(root.resolve(SITE), "site restored {}\n");
    Files.writeString(root.resolve(NOTES), "# restored\n");
    heard.clear();

    var done = new CompletableFuture<RestoredTabs>();
    SwingUtilities.invokeAndWait(() ->
        editor
            .panel()
            .syncAfterStartup(
                new RestoredFiles(
                    Map.of(SITE, () -> "site restored {}\n", NOTES, () -> "# restored\n"),
                    Set.of()),
                done::complete));
    assertEquals(List.of(), done.get(5, TimeUnit.SECONDS).unreadable());
    DesignEditUndoTest.awaitIdle(operations);

    assertEquals("site restored {}\n", onEdt(() -> editor.source().getText()));
    assertEquals(List.of("written [notes.ae, site.ae]"), reports());
    int reported = heard.indexOf("written [notes.ae, site.ae]");
    int reloaded = lastAbout(SITE);
    assertTrue(reloaded >= 0, "the open tab took the restored text: " + heard);
    assertTrue(reloaded < reported, "the engine hears after the tab reloads: " + heard);
  }

  @Test
  void aBlockMovedBetweenClosedFilesIsReportedOnceWithBothFiles() throws Exception {
    Files.writeString(root.resolve(SITE), "site sample {}\n\n" + BLOCK);
    Files.writeString(root.resolve(PLATFORM), "# Destination\n");
    open(OPEN);
    heard.clear();

    var outcome = new CompletableFuture<BlockMove.Outcome>();
    SwingUtilities.invokeAndWait(() -> {
      var panel = editor.panel();
      var offer = panel.offerMove(BlockMove.Finding.seen(FINDING, lsp), PLATFORM);
      panel.moveBlock(
          offer,
          new BlockMove.Destination(PLATFORM, BlockMove.DestinationKind.EXISTING),
          () -> null,
          outcome::complete);
    });
    assertInstanceOf(BlockMove.Outcome.Saved.class, outcome.get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);

    assertFalse(Files.readString(root.resolve(SITE)).contains(BLOCK));
    assertTrue(Files.readString(root.resolve(PLATFORM)).contains(BLOCK));
    assertEquals(
        List.of("written [platform.ae, site.ae]"),
        reports(),
        "the engine never hears of the block in both files");
  }

  private void open(Path file) throws Exception {
    editor = StandaloneEditorFixture.open(root, file, operations, lsp);
  }

  private void apply(WorkspaceEdit edit) throws Exception {
    var done = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    SwingUtilities.invokeAndWait(() -> editor.panel().applyWorkspaceEdit(edit, done::complete));
    assertInstanceOf(WorkspaceEditApplier.Applied.class, done.get(5, TimeUnit.SECONDS));
    DesignEditUndoTest.awaitIdle(operations);
  }

  private Optional<String> replay(boolean redo) throws Exception {
    var replayed = onEdt(() -> editor.panel().replayDesign(redo)).get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return replayed;
  }

  /// Creates the file when `before` is null and deletes it when `after` is null.
  private WorkspaceEdit replace(Path file, String before, String after) {
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.LocalFile(
                root.resolve(file).toUri().toString(), null, before, before, after)));
  }

  private List<String> reports() {
    return heard.stream().filter(event -> event.startsWith("written ")).toList();
  }

  private int lastAbout(Path file) {
    for (int i = heard.size() - 1; i >= 0; i--)
      if (!heard.get(i).startsWith("written ") && heard.get(i).endsWith(" " + file)) return i;
    return -1;
  }

  private LanguageServer language() {
    var offline = new UnavailableLanguageServer();
    var versions = new ConcurrentHashMap<String, Integer>();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "filesWritten" -> {
                  var files = new TreeSet<String>();
                  for (var file : (List<?>) args[0]) files.add(relative((Path) file));
                  heard.add("written " + files);
                  return null;
                }
                case "openDocument", "changeDocument", "saveDocument", "publishDocumentSave" ->
                    heard.add(method.getName() + " " + relative((Path) args[0]));
                default -> {}
              }
              return switch (method.getName()) {
                case "diagnostics" -> List.of(FINDING);
                case "fileVersions" -> Map.copyOf(versions);
                case "openDocument" -> versions.put(args[0].toString(), 1);
                case "changeDocument" -> versions.merge(args[0].toString(), 1, Integer::sum);
                case "closeDocument" -> versions.remove(args[0].toString());
                default -> method.invoke(offline, args);
              };
            });
  }

  private String relative(Path file) {
    return (file.isAbsolute() ? root.relativize(file) : file).toString();
  }
}
