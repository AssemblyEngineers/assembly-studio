package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.LanguageLocation;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A kit open as text, against the engine Studio is pinned to.
class KitTextEngineTest {
  private static final Path KIT = Path.of("data/kits/wall.aekit");
  private static final String TEXT =
      """
      kit wall {
        version = 1
        roles = {
          deck = "minecraft:stone"
        }
        legend = {
          d = deck
        }
      }

      section deck {
        bay = 1
        at = [0, 0]
        rows = [
          "dd",
          "d."
        ]
      }

      part post {
        cells = [
          { at = [0, 0, 0] role = deck }
        ]
      }
      """;
  // A library Studio's lock can name without a component. The digest is of these two files.
  private static final String LIBRARY =
      "cd90cea9139a266e626f7cf3dae78e1f545ae0da27b060b862b8e541530e4050";
  private static final String LIBRARY_KIT =
      """
      kit deck {
        version = 1
        roles = {
          top = "minecraft:stone"
        }
        legend = {
          t = top
        }
      }
      """;

  @TempDir Path temporary;

  @Test
  void anUndeclaredRoleTypedIntoAPartIsFoundAtThatWord() throws Exception {
    try (var kit = open(site(TEXT), KIT)) {
      int at = TEXT.indexOf("role = deck") + "role = ".length();
      replace(kit, at, "deck", "edge");

      EngineWaits.await(
          kit.server(), () -> found(kit.server(), "AE2602"), "the undeclared role's finding");
      onEdt(() -> {
        var finding = kit.server().diagnostics().getFirst();
        assertEquals(KIT.toString(), finding.file());
        var range = finding.displayRange(kit.source().getText());
        assertEquals(at, range.offsetIn(kit.source().getText()));
        assertEquals("edge".length(), range.end() - range.start());
        kit.source().forceReparsing(0);
        var notice = kit.source().getParserNotices().getFirst();
        assertEquals(at, notice.getOffset());
        assertEquals("edge".length(), notice.getLength());
        return null;
      });

      replace(kit, at, "edge", "deck");
      EngineWaits.await(
          kit.server(), () -> !found(kit.server(), "AE2602"), "the finding to be withdrawn");
    }
  }

  @Test
  void formatDocumentKeepsOneGridRowToALine() throws Exception {
    var crowded = TEXT.replace("rows = [\n    \"dd\",\n    \"d.\"\n  ]", "rows = [\"dd\", \"d.\"]");
    try (var kit = open(site(crowded), KIT)) {
      SwingTestSignals.awaitText(
          kit.source(),
          text -> text.contains("  rows = [\n    \"dd\",\n    \"d.\"\n  ]\n"),
          () -> kit.editor().panel().formatDocument(),
          "the engine's canonical form");
    }
  }

  @Test
  void aKitTabAnswersDefinitionReferencesHoverAndCompletion() throws Exception {
    try (var kit = open(site(TEXT), KIT)) {
      int use = TEXT.indexOf("d = deck") + "d = ".length();
      int declared = TEXT.indexOf("deck = \"");
      var panel = kit.editor().panel();

      var references = new AtomicReference<List<LanguageLocation>>();
      onEdt(() -> {
        EditorTestHooks.languageLocationChoice(
            panel,
            choices -> {
              references.set(choices);
              return null;
            });
        kit.source().setCaretPosition(use);
        panel.references();
        return null;
      });
      SwingTestSignals.awaitState(() -> references.get() != null, "the references");
      assertEquals(3, references.get().size(), "the declaration, the legend and the part");

      var menu =
          onEdt(() -> {
            panel.bindActions(noActions());
            return panel.contextMenuAt(panel.selectedEditor(), use, new Point());
          });
      SwingTestSignals.awaitEnabled(item(menu, "go.hover"));

      onEdt(() -> {
        kit.source().setCaretPosition(use);
        panel.definition();
        return null;
      });
      SwingTestSignals.awaitState(
          () -> kit.source().getCaretPosition() == declared, "the declaration");

      var offered = new AtomicReference<LanguageServer.Completions>();
      onEdt(() -> {
        EditorTestHooks.completionDisplay(panel, (editor, result) -> offered.set(result));
        kit.source().setCaretPosition(TEXT.indexOf("role = deck") + "role = ".length());
        panel.complete();
        return null;
      });
      SwingTestSignals.awaitState(() -> offered.get() != null, "the completions");
      var items = offered.get().items();
      assertEquals(List.of("deck"), items.stream().map(item -> item.insert()).toList());
    }
  }

  @Test
  void aLockedLibrarysKitGetsFindingsAsItIsHeld() throws Exception {
    var root = site(TEXT);
    var folder = root.resolve(".ae/libraries/" + LIBRARY);
    var file = root.relativize(folder.resolve("data/kits/deck.aekit"));
    Files.createDirectories(root.resolve(file).getParent());
    Files.writeString(folder.resolve("library.json"), "{\"uses\":[]}\n");
    // The broken word is what the engine is to report. The lock no longer matches the folder once
    // it is there, which the engine reports too.
    Files.writeString(root.resolve(file), LIBRARY_KIT.replace("t = top", "t = edge"));
    Files.writeString(
        root.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + LIBRARY + "\"}}\n");
    try (var kit = open(root, file)) {
      EngineWaits.await(
          kit.server(),
          () ->
              kit.server().diagnostics().stream()
                  .anyMatch(finding ->
                      finding.code().equals("AE2602") && finding.file().equals(file.toString())),
          "the library kit's finding");
    }
  }

  @Test
  void aKitNoMemberNamesStopsNoPlanOrSolveHoweverBrokenItIs() throws Exception {
    var spare = Path.of("data/kits/spare.aekit");
    var root = design();
    write(root.resolve(spare), LIBRARY_KIT.replace("t = top", "t = edge"));
    try (var kit = open(root, spare)) {
      var server = kit.server();
      EngineWaits.await(
          server, () -> found(server, "AE2602") && server.designCurrent(), "the check of the kit");

      assertFalse(PlanSource.hasErrors(server));
      assertEquals(Optional.empty(), new DesignState(DesignState.site(server, false)).runReason());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/stores/fixture/a.aekit", "data/solved/a.aekit"})
  void aKitTheEngineRefusesDoesNotHoldTheCheckBack(String path) throws Exception {
    var file = Path.of(path);
    var root = design();
    write(root.resolve(file), LIBRARY_KIT);
    try (var kit = open(root, file)) {
      assertFalse(onEdt(kit.editor().panel()::currentIsDesignFile));
      assertEquals(Map.of(), kit.server().fileVersions());
      // The engine refuses the whole site over a stray file among the solved ones.
      if (path.startsWith("data/stores/"))
        EngineWaits.await(kit.server(), () -> kit.server().designCurrent(), "a finished check");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/kits/deck.aekit", "deck.ae"})
  void aLibrarysFileLeavesTheServerWithItsLibraryAndComesBack(String inside) throws Exception {
    var root = design();
    var folder = root.resolve(".ae/libraries/" + LIBRARY);
    write(folder.resolve("library.json"), "{\"uses\":[]}\n");
    write(folder.resolve("data/kits/deck.aekit"), LIBRARY_KIT);
    var file = root.relativize(folder.resolve(inside));
    if (inside.endsWith(".ae")) write(root.resolve(file), "# deck\n");
    var lock = root.resolve("ae.lock");
    var locked =
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + LIBRARY + "\"}}\n";
    Files.writeString(lock, locked);
    try (var kit = open(root, file)) {
      var server = kit.server();
      var panel = kit.editor().panel();
      EngineWaits.await(server, () -> server.fileVersions().size() == 1, "the open document");

      relock(server, panel, lock, "{\"components\":{},\"libraries\":{}}\n");
      long connection = server.connectionGeneration();
      server.restart();
      EngineWaits.awaitReplacement(server, connection);
      EngineWaits.await(server, () -> server.designCurrent(), "a check without the library");
      assertFalse(onEdt(panel::currentIsDesignFile));

      relock(server, panel, lock, locked);
      EngineWaits.await(
          server,
          () -> server.fileVersions().containsKey(file.toString().replace('\\', '/')),
          "the document again");
      assertTrue(onEdt(panel::currentIsDesignFile));
    }
  }

  private static void relock(LiveLanguageServer server, EditorPanel panel, Path lock, String text)
      throws Exception {
    Files.writeString(lock, text);
    server.filesWritten(List.of(Path.of("ae.lock")));
    // The window does this when the site's files change.
    onEdt(() -> {
      panel.followDisk();
      return null;
    });
  }

  private static void write(Path file, String text) throws Exception {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private Path design() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    var from =
        TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");
    Files.copy(from.resolve("site.ae"), root.resolve("site.ae"));
    Files.copy(from.resolve("floor.ae"), root.resolve("floor.ae"));
    return root;
  }

  private record Open(LiveLanguageServer server, StandaloneEditorFixture editor)
      implements AutoCloseable {
    org.fife.ui.rsyntaxtextarea.RSyntaxTextArea source() {
      return editor.source();
    }

    @Override
    public void close() {
      try {
        onEdt(() -> {
          editor.panel().dispose();
          return null;
        });
      } catch (Exception failure) {
        throw new AssertionError("The editor did not close", failure);
      } finally {
        server.close();
      }
    }
  }

  private Open open(Path root, Path file) throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root);
    try {
      EngineWaits.awaitReady(server);
      return new Open(
          server, StandaloneEditorFixture.open(root, file, new SessionOperations(), server));
    } catch (Exception | Error failure) {
      server.close();
      throw failure;
    }
  }

  private Path site(String kit) throws Exception {
    var root = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        """
        site kit_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    Files.createDirectories(root.resolve(KIT).getParent());
    Files.writeString(root.resolve(KIT), kit);
    return root;
  }

  private static void replace(Open kit, int at, String old, String next) throws Exception {
    onEdt(() -> {
      kit.source().replaceRange(next, at, at + old.length());
      return null;
    });
  }

  private static boolean found(LanguageServer server, String code) {
    return server.diagnostics().stream().anyMatch(finding -> code.equals(finding.code()));
  }

  private static ActionContext noActions() {
    return new ActionContext() {
      public void run(String id) {}

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}
    };
  }

  private static JMenuItem item(JPopupMenu menu, String id) {
    return Arrays.stream(menu.getComponents())
        .filter(JMenuItem.class::isInstance)
        .map(JMenuItem.class::cast)
        .filter(item -> id.equals(item.getClientProperty("studio.actionId")))
        .findFirst()
        .orElseThrow();
  }
}
