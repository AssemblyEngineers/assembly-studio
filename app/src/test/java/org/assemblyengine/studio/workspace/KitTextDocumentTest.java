package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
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
  private final List<String> asked = new ArrayList<>();
  private Map<String, Integer> versions = Map.of();
  private String lock = "{\"libraries\":{\"fixture.halls\":\"sha256:" + LOCKED + "\"}}";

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

  @Test
  void aKitTabClosedOnItsOwnIsClosedWithTheServer() throws Exception {
    var file = Path.of("data/kits/wall.aekit");
    var editor = open(file);
    try {
      assertTrue(onEdt(editor.panel()::closeCurrent));

      assertEquals(List.of("openDocument " + file + " " + TEXT, "closeDocument " + file), told);
    } finally {
      editor.close();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {".ae/libraries/locked/data/kits/deck.aekit", ".ae/libraries/locked/deck.ae"})
  void aLibrarysFileIsADocumentOnlyWhileTheLockNamesItsLibrary(String path) throws Exception {
    var file = Path.of(path.replace("locked", LOCKED));
    var editor = open(file);
    try {
      var lock = temporary.resolve("site/ae.lock");
      var locked = Files.readString(lock);
      var opened = "openDocument " + file + " " + TEXT;

      Files.writeString(lock, "{\"libraries\":{}}");
      onEdt(() -> {
        editor.panel().followDisk();
        assertFalse(editor.panel().currentIsDesignFile());
        assertEquals(
            "Text file " + file, editor.source().getAccessibleContext().getAccessibleName());
        return null;
      });
      assertEquals(List.of(opened, "closeDocument " + file), told);

      Files.writeString(lock, locked);
      onEdt(() -> {
        editor.panel().refresh(false);
        assertTrue(editor.panel().currentIsDesignFile());
        return null;
      });
      assertEquals(List.of(opened, "closeDocument " + file, opened), told);
    } finally {
      editor.close();
    }
  }

  @Test
  void aLibraryTabAnswersHoverOnlyWhileItIsADocument() throws Exception {
    var file = Path.of(".ae/libraries/" + LOCKED + "/data/kits/deck.aekit");
    var locked = lock;
    lock = "{\"libraries\":{}}";
    var editor = open(file);
    try {
      var written = temporary.resolve("site/ae.lock");

      hover(editor);
      assertEquals(List.of(), asked);

      Files.writeString(written, locked);
      onEdt(() -> {
        editor.panel().followDisk();
        return null;
      });
      hover(editor);
      assertEquals(List.of("textDocument/hover"), asked);

      Files.writeString(written, "{\"libraries\":{}}");
      onEdt(() -> {
        editor.panel().followDisk();
        return null;
      });
      hover(editor);
      assertEquals(List.of("textDocument/hover"), asked);
    } finally {
      editor.close();
    }
  }

  private static void hover(StandaloneEditorFixture editor) throws Exception {
    onEdt(() -> {
      editor.panel().selectedEditor().showDocumentation(1);
      return null;
    });
  }

  @Test
  void aRemovalThatIsRolledBackTellsTheServerOfNoPlainTextFile() throws Exception {
    var rooms = Path.of("data/rooms.txt");
    var held = Files.createDirectories(temporary.resolve("site/data/held"));
    Files.writeString(held.resolve("other.txt"), TEXT);
    var editor = open(rooms);
    var writable = Files.getPosixFilePermissions(held);
    try {
      Files.setPosixFilePermissions(held, PosixFilePermissions.fromString("r-xr-xr-x"));
      assumeFalse(Files.isWritable(held), "this user writes to folders that refuse it");
      var root = temporary.resolve("site").toRealPath();
      // An open file is only removed under a version the server gives for it.
      versions = Map.of("data/rooms.txt", 1);
      var edit =
          new WorkspaceEdit(
              List.of(
                  removal(root.resolve(rooms), 1L),
                  removal(root.resolve("data/held/other.txt"), null)));
      var outcome = new CompletableFuture<WorkspaceEditApplier.Outcome>();

      onEdt(() -> {
        editor.panel().applyWorkspaceEdit(edit, outcome::complete);
        return null;
      });

      assertInstanceOf(WorkspaceEditApplier.Refused.class, outcome.get(10, TimeUnit.SECONDS));
      assertTrue(Files.exists(root.resolve(rooms)), "the removed file is put back");
      assertEquals(List.of("closeDocument " + rooms), told);
    } finally {
      Files.setPosixFilePermissions(held, writable);
      editor.close();
    }
  }

  private static WorkspaceEdit.LocalFile removal(Path file, Long version) {
    return new WorkspaceEdit.LocalFile(file.toUri().toString(), version, TEXT, TEXT, null);
  }

  @Test
  void aDesignFileNamedInAnotherCaseIsPlainText() throws Exception {
    var root = Files.createDirectories(temporary.resolve("site"));
    Files.writeString(root.resolve("floor.ae"), TEXT);
    assumeTrue(Files.exists(root.resolve("Floor.ae")), "this disk tells the two names apart");

    var editor = openWritten(Path.of("Floor.ae"));
    try {
      assertFalse(onEdt(editor.panel()::currentIsDesignFile));
    } finally {
      editor.close();
    }

    assertEquals(List.of(), told);
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/kits/wall.aekit", "plots/wall.ae"})
  void everyChangeOfTheTextIsSentOnceAndAChangeOfColorIsNot(String path) throws Exception {
    var file = Path.of(path);
    var editor = open(file);
    try {
      onEdt(() -> {
        var area = editor.source();

        assertSent(file, () -> area.insert("# a\n", 0), "# a\n" + TEXT);
        assertSent(file, () -> area.replaceRange("", 0, 4), TEXT);
        // A replacement is a removal and then an insertion, and each is sent.
        told.clear();
        area.replaceRange("KIT", 0, 3);
        assertEquals("changeDocument " + file + " KIT wall {}\n", told.getLast());
        told.clear();
        area.undoLastAction();
        assertEquals("changeDocument " + file + " " + TEXT, told.getLast());
        area.redoLastAction();
        assertEquals("changeDocument " + file + " KIT wall {}\n", told.getLast());

        told.clear();
        area.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_NONE);
        area.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
        assertEquals(List.of(), told);
        return null;
      });
    } finally {
      editor.close();
    }
  }

  private void assertSent(Path file, Runnable edit, String text) {
    told.clear();
    edit.run();
    assertEquals(List.of("changeDocument " + file + " " + text), told);
  }

  @Test
  void aLinkToAKitIsPlainText() throws Exception {
    var real = Files.createDirectories(temporary.resolve("site/data/kits"));
    Files.writeString(real.resolve("real.aekit"), TEXT);
    Files.createSymbolicLink(real.resolve("link.aekit"), Path.of("real.aekit"));

    var editor = openWritten(Path.of("data/kits/link.aekit"));
    try {
      assertFalse(onEdt(editor.panel()::currentIsDesignFile));
    } finally {
      editor.close();
    }

    assertEquals(List.of(), told);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "kits/wall.aekit",
        "database/wall.aekit",
        "data/stores/fixture/a.aekit",
        "data/solved/a.aekit",
        "data/Solved/a.aekit",
        ".ae/libraries/unlocked/data/a.aekit",
        ".ae/libraries/locked/data/solved/a.aekit",
        ".ae/libraries/unlocked/deck.ae",
        ".ae/libraries/locked/.drafts/deck.ae",
        ".claude/deck.ae"
      })
  void aFileTheEngineWouldNotTakeIsPlainText(String path) throws Exception {
    var file = Path.of(path.replace("unlocked", UNLOCKED).replace("locked", LOCKED));
    var editor = open(file);
    try {
      assertFalse(onEdt(editor.panel()::currentIsDesignFile));
    } finally {
      editor.close();
    }

    assertEquals(List.of(), told);
  }

  private StandaloneEditorFixture open(Path file) throws Exception {
    var target = temporary.resolve("site").resolve(file);
    Files.createDirectories(target.getParent());
    Files.writeString(target, TEXT);
    return openWritten(file);
  }

  private StandaloneEditorFixture openWritten(Path file) throws Exception {
    var root = temporary.resolve("site").toRealPath();
    Files.writeString(root.resolve("site.ae"), "# site\n");
    Files.writeString(root.resolve("ae.lock"), lock);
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
              else if (name.equals("request") && args.length == 2) asked.add((String) args[0]);
              if (name.equals("fileVersions")) return versions;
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
