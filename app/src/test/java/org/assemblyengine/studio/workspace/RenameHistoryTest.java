package org.assemblyengine.studio.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RenameHistoryTest {
  private static final Path DECLARATION = Path.of("roads.ae");
  private static final Path REFERENCE = Path.of("shadows.ae");
  private static final String FIRST = "old";
  private static final String SECOND = "middle_road";
  private static final String THIRD = "final_road";
  private static final String LATER = "# Later site notes\n";

  @TempDir Path root;
  private final SessionOperations operations = new SessionOperations();
  private final AtomicInteger prompts = new AtomicInteger();
  private volatile String boundName = FIRST;
  private EditorPanel editor;

  @BeforeEach
  void openDesign() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site example {}\n");
    Files.writeString(root.resolve(DECLARATION), declaration(FIRST));
    Files.writeString(root.resolve(REFERENCE), reference(FIRST));
    editor =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel =
              new EditorPanel(
                  DemoSite.openLocal(root), ignored -> {}, file -> null, operations, language());
          panel.onHistoryConfirmation(sheet -> {
            prompts.incrementAndGet();
            sheet.dismiss();
          });
          panel.open(REFERENCE);
          panel.open(DECLARATION);
          return panel;
        });
    DesignEditUndoTest.awaitIdle(operations);
  }

  @AfterEach
  void disposeEditor() throws Exception {
    if (editor != null) SwingUtilities.invokeAndWait(editor::dispose);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void previewReplaysBothRenamesAfterTheDeclarationCloses(boolean referenceOpen) throws Exception {
    renameTwiceAndCloseDeclaration();
    if (!referenceOpen) SwingUtilities.invokeAndWait(() -> assertTrue(editor.closeCurrent()));
    assertEquals(referenceOpen ? REFERENCE : null, onEdt(editor::currentFile));

    assertReplay(false, SECOND);
    assertReplay(false, FIRST);
    assertReplay(true, SECOND);
    assertReplay(true, THIRD);

    assertEquals(referenceOpen ? REFERENCE : null, onEdt(editor::currentFile));
    assertEquals(0, prompts.get());
  }

  @Test
  void previewRedoesBothRenamesAfterClosingTheDeclarationAtTheUndoneRevision() throws Exception {
    rename(FIRST, SECOND);
    rename(SECOND, THIRD);
    assertReplay(false, SECOND);
    assertReplay(false, FIRST);
    closeDeclaration();

    assertReplay(true, SECOND);
    assertReplay(true, THIRD);
    assertEquals(REFERENCE, onEdt(editor::currentFile));
    assertEquals(0, prompts.get());
  }

  @Test
  void diskChangesBetweenSuccessiveReplaysArePreservedInBothDirections() throws Exception {
    renameTwiceAndCloseDeclaration();
    assertReplay(false, SECOND);
    assertDiskChangeRefusesReplay(false);
    assertReplay(false, FIRST);
    assertReplay(true, SECOND);
    assertDiskChangeRefusesReplay(true);
    assertReplay(true, THIRD);
    assertEquals(0, prompts.get());
  }

  @Test
  void previewKeepsLaterTypingInAnOpenReferenceWhenUndoIsCanceled() throws Exception {
    renameTwiceAndCloseDeclaration();
    assertReplay(false, SECOND);
    SwingUtilities.invokeAndWait(() -> editor.selectedEditor().area().append(LATER));

    assertEquals(Optional.of(EditorPanel.UNDO_CANCELED), replay(false));
    assertEquals(1, prompts.get());
    assertEquals(reference(SECOND) + LATER, onEdt(editor::currentText));
    assertRevision(SECOND);
  }

  @Test
  void undoOfTheSecondRenamePreservesTextSavedAfterTheFirstRename() throws Exception {
    rename(FIRST, SECOND);
    var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
    SwingUtilities.invokeAndWait(() -> {
      editor.selectedEditor().area().append(LATER);
      editor.saveCurrent(saved::complete);
    });
    assertEquals(StudioDocument.SaveResult.SAVED, saved.get(5, TimeUnit.SECONDS).result());
    DesignEditUndoTest.awaitIdle(operations);
    rename(SECOND, THIRD);
    closeDeclaration();

    assertEquals(Optional.empty(), replay(false));
    assertBytes(DECLARATION, declaration(SECOND) + LATER);
    assertEquals(Optional.of(EditorPanel.UNDO_CANCELED), replay(false));
    assertEquals(1, prompts.get());
    assertBytes(DECLARATION, declaration(SECOND) + LATER);
    assertBytes(REFERENCE, reference(SECOND));
  }

  private void renameTwiceAndCloseDeclaration() throws Exception {
    rename(FIRST, SECOND);
    rename(SECOND, THIRD);
    assertRevision(THIRD);
    closeDeclaration();
  }

  private void closeDeclaration() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(DECLARATION, editor.currentFile());
      assertTrue(editor.closeCurrent());
    });
  }

  private void rename(String before, String after) throws Exception {
    var element = element(before);
    var done = new CompletableFuture<WorkspaceEditApplier.Refused>();
    SwingUtilities.invokeAndWait(() ->
        editor.renameElement(element, after, (name, file) -> boundName = name, done::complete));
    var refusal = done.get(5, TimeUnit.SECONDS);
    assertNull(refusal, () -> refusal.message() + " " + refusal.details());
    DesignEditUndoTest.awaitIdle(operations);
  }

  private Optional<String> replay(boolean redo) throws Exception {
    var result = onEdt(() -> editor.replayDesign(redo)).get(5, TimeUnit.SECONDS);
    DesignEditUndoTest.awaitIdle(operations);
    return result;
  }

  private void assertReplay(boolean redo, String name) throws Exception {
    assertEquals(Optional.empty(), replay(redo));
    assertRevision(name);
    if (REFERENCE.equals(onEdt(editor::currentFile)))
      assertEquals(reference(name), onEdt(editor::currentText));
  }

  private void assertDiskChangeRefusesReplay(boolean redo) throws Exception {
    var later = declaration(SECOND) + LATER;
    Files.writeString(root.resolve(DECLARATION), later);
    var refusal = replay(redo).orElseThrow();
    assertTrue(refusal.contains("roads.ae changed on disk"), refusal);
    assertBytes(DECLARATION, later);
    assertBytes(REFERENCE, reference(SECOND));
    assertEquals(reference(SECOND), onEdt(editor::currentText));
    Files.writeString(root.resolve(DECLARATION), declaration(SECOND));
  }

  private void assertRevision(String name) throws IOException {
    assertBytes(DECLARATION, declaration(name));
    assertBytes(REFERENCE, reference(name));
  }

  private void assertBytes(Path file, String expected) throws IOException {
    assertArrayEquals(expected.getBytes(UTF_8), Files.readAllBytes(root.resolve(file)));
  }

  private static String declaration(String name) {
    return "road " + name + " {}\n";
  }

  private static String reference(String name) {
    return "shadow follower { on = " + name + " }\n";
  }

  private static LanguageServer.Element element(String name) {
    return new LanguageServer.Element(name, "road", "example.road", "roads.ae", 0, 0, null);
  }

  private LanguageServer language() {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("elements")) return List.of(element(boundName));
              if (method.getName().equals("retainedTarget"))
                return boundName.equals(args[0])
                    ? Optional.of(new LanguageServer.ElementKey("roads.ae", 0, 0, boundName))
                    : Optional.empty();
              if (!method.getName().equals("request") || args.length != 2)
                return method.isDefault()
                    ? InvocationHandler.invokeDefault(proxy, method, args)
                    : method.invoke(fallback, args);
              assertEquals("textDocument/references", args[0]);
              String text = Files.readString(root.resolve(DECLARATION));
              String name = text.substring("road ".length(), text.indexOf(" {"));
              return CompletableFuture.completedFuture(
                  List.of(
                      referenceLocation(DECLARATION, "road ".length(), name),
                      referenceLocation(REFERENCE, "shadow follower { on = ".length(), name)));
            });
  }

  private Map<String, Object> referenceLocation(Path file, long start, String name) {
    return Map.of(
        "uri", root.resolve(file).toUri().toString(),
        "range",
            Map.of(
                "start", Map.of("line", 0L, "character", start),
                "end", Map.of("line", 0L, "character", start + name.length())));
  }
}
