package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Which text tabs are documents of the language server. The engine reads an `.aekit` as a kit only
/// in the data folder of the site or of a locked library, and any other as a design file
/// (R-LSP-178), so only the first kind is opened with it.
class KitTextDocumentTest {
  private static final String LOCKED = "c".repeat(64);
  private static final String UNLOCKED = "d".repeat(64);
  private static final String TEXT = "kit wall {}\n";

  @TempDir Path temporary;

  private final List<String> told = new ArrayList<>();

  @Test
  void aKitOfTheSiteIsADocumentFromOpeningToClosing() throws Exception {
    var file = Path.of("data/kits/wall.aekit");
    var editor = open(file);
    try {
      onEdt(() -> {
        editor.source().append("# more\n");
        assertEquals(
            "Kit file " + file, editor.source().getAccessibleContext().getAccessibleName());
        assertTrue(editor.panel().currentIsDesignFile());
        assertTrue(editor.panel().hasUnsavedDesignFiles(), "the engine plans from saved files");
        return null;
      });
    } finally {
      editor.close();
    }

    assertEquals("openDocument " + file + " " + TEXT, told.getFirst());
    assertTrue(told.contains("changeDocument " + file + " " + TEXT + "# more\n"), told::toString);
    assertEquals("closeDocument " + file, told.getLast());
  }

  @Test
  void aLockedLibrarysKitIsADocumentAndTakesNoTyping() throws Exception {
    var file = Path.of(".ae/libraries/" + LOCKED + "/data/kits/deck.aekit");
    var editor = open(file);
    try {
      assertFalse(onEdt(editor.source()::isEditable));
      assertFalse(onEdt(editor.panel()::canFormatDocument));
    } finally {
      editor.close();
    }

    assertEquals(List.of("openDocument " + file + " " + TEXT, "closeDocument " + file), told);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"kits/wall.aekit", "database/wall.aekit", ".ae/libraries/unlocked/data/a.aekit"})
  void aKitTheEngineWouldReadAsADesignFileIsPlainText(String path) throws Exception {
    var file = Path.of(path.replace("unlocked", UNLOCKED));
    var editor = open(file);
    try {
      assertFalse(onEdt(editor.panel()::currentIsDesignFile));
    } finally {
      editor.close();
    }

    assertEquals(List.of(), told);
  }

  private StandaloneEditorFixture open(Path file) throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(root.resolve("site.ae"), "# site\n");
    Files.writeString(
        root.resolve("ae.lock"), "{\"libraries\":{\"fixture.halls\":\"sha256:" + LOCKED + "\"}}");
    var target = root.resolve(file);
    Files.createDirectories(target.getParent());
    Files.writeString(target, TEXT);
    return StandaloneEditorFixture.open(root, file, new SessionOperations(), server());
  }

  /// A server that writes down each document it is told of, on the event thread.
  private LanguageServer server() {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              var name = method.getName();
              if (name.equals("openDocument") || name.equals("changeDocument"))
                record(name + " " + args[0] + " " + args[1]);
              else if (name.equals("closeDocument")) record(name + " " + args[0]);
              return method.isDefault()
                  ? InvocationHandler.invokeDefault(proxy, method, args)
                  : method.invoke(fallback, args);
            });
  }

  private void record(String event) {
    assertTrue(SwingUtilities.isEventDispatchThread(), event);
    told.add(event);
  }
}
