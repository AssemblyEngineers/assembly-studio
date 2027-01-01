package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Point;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.LanguageLocation;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A kit open as text, against the engine Studio is pinned to.
class KitTextEngineTest {
  private static final Path KIT = Path.of("bay/data/kits/wall.aekit");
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

  private static final String NO_LIBRARIES = "{\"components\":{},\"libraries\":{}}\n";

  @TempDir Path temporary;

  private LanguageServer worldServer;

  private WorkspaceView worldView(Path root, String lock) throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    Files.writeString(root.resolve("ae.lock"), lock);
    WorldServeFixture.convert(ae, root);
    var world = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setEnginePath(ae);
    preferences.setSiteTrust(root, true);
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(world)
              .changeTheme(ignored -> {})
              .preferences(preferences)
              .build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
    worldServer = world.lsp();
    EngineWaits.awaitReady(worldServer);
    return view;
  }

  @Test
  void aBrokenInstalledKitIsNamedInFindingsAndOpensReadOnly() throws Exception {
    var root = design();
    var library =
        library(root, Map.of("data/kits/deck.aekit", LIBRARY_KIT.replace("t = top", "t = edge")));
    var view = worldView(root, library.lock());
    try {
      var path = Path.of(".ae-world/libraries", library.digest(), "data/kits/deck.aekit");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(path));
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.await(worldServer, () -> found(worldServer, "AE2602"), "library kit finding");
      SwingUtilities.invokeAndWait(() -> view.run("view.findings"));
      SwingTestSignals.awaitState(
          () -> findingLabel(view).contains("fixture.halls:kits/deck.aekit:7"),
          "a named library kit finding");
      var finding = onEdt(() -> view.allFindings().listed().getFirst());
      assertEquals("AE2602", finding.code());
      assertEquals(path.toString(), finding.diagnostic().file());
      assertTrue(finding.message().contains("Tell the library's author"));
      SwingUtilities.invokeAndWait(() -> view.goTo(finding.diagnostic()));
      WorkspaceTestSupport.awaitLoaded(view);
      assertEquals(path, onEdt(() -> view.editorPanel().currentFile()));
      assertFalse(onEdt(() -> view.editorPanel().selectedEditor().area().isEditable()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String findingLabel(WorkspaceView view) {
    return rowLabel((JList<?>) FindingsTestHooks.listFocusTarget(view.allFindings()));
  }

  private static <T> String rowLabel(JList<T> list) {
    if (list.getModel().getSize() == 0) return "";
    return list.getCellRenderer()
        .getListCellRendererComponent(list, list.getModel().getElementAt(0), 0, false, false)
        .getAccessibleContext()
        .getAccessibleName();
  }

  @Test
  void unlinkingAWorldLibraryClosesItsReadOnlySourceAndKitGrid() throws Exception {
    var root = design();
    var library = library(root, Map.of("data/kits/deck.aekit", TEXT, "deck.ae", "# deck\n"));
    var view = worldView(root, library.lock());
    try {
      var file = Path.of(".ae-world/libraries", library.digest(), "deck.ae");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
      WorkspaceTestSupport.awaitLoaded(view);
      assertEquals(file, onEdt(() -> view.editorPanel().currentFile()));
      assertFalse(onEdt(() -> view.editorPanel().selectedEditor().area().isEditable()));
      assertEquals("# deck\n", onEdt(() -> view.editorPanel().currentText()));
      EngineWaits.await(
          worldServer,
          () -> worldServer.fileVersions().containsKey(file.toString()),
          "the library source");
      EngineWaits.await(worldServer, worldServer::designCurrent, "the library check");
      var kit = file.getParent().resolve("data/kits/deck.aekit");
      onEdt(() -> view.kitPanes().openKit(kit, true))
          .get(15, java.util.concurrent.TimeUnit.SECONDS);
      SwingTestSignals.awaitState(() -> !view.kitPanes().editors().isEmpty(), "a library grid");
      assertEquals(
          "fixture.halls:kits/deck.aekit",
          onEdt(() -> view.kitPanes().editors().getFirst().shownPath()));
      assertTrue(onEdt(() -> view.editorPanel().hasTab(kit)));
      Files.writeString(root.resolve("world.lock"), "{\"components\":{},\"libraries\":{}}\n");
      SwingTestSignals.awaitState(
          () ->
              view.kitPanes().editors().isEmpty()
                  && !view.editorPanel().hasTab(kit)
                  && !view.editorPanel().hasTab(file),
          "the removed library to close");
      assertTrue(Files.isRegularFile(root.resolve(kit)));
      EngineWaits.await(
          worldServer,
          () ->
              !worldServer.fileVersions().containsKey(kit.toString())
                  && !worldServer.fileVersions().containsKey(file.toString()),
          "the library buffers to close");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{",
        "{\"libraries\":{}}",
        "{\"components\":{\"Bad-Id\":\"sha256:0000000000000000000000000000000000000000000000000000000000000000\"},\"libraries\":{}}"
      })
  void findingsExplainABrokenWorldLockAndClearAfterExternalRepair(String damaged) throws Exception {
    var root = design();
    var locked = "{\"components\":{},\"libraries\":{}}\n";
    var view = worldView(root, locked);
    try {
      var server = worldServer;
      var lock = root.resolve("world.lock");
      Files.writeString(lock, damaged);
      EngineWaits.await(server, () -> !server.diagnostics().isEmpty(), "bad world.lock");

      SwingUtilities.invokeAndWait(() -> view.run("view.findings"));
      SwingTestSignals.awaitState(
          () -> view.allFindings().listed().stream().anyMatch(f -> "AE8005".equals(f.code())),
          "the lock finding");
      var finding =
          onEdt(() ->
              view.allFindings().listed().stream()
                  .filter(f -> "AE8005".equals(f.code()))
                  .findFirst()
                  .orElseThrow());
      assertEquals("world.lock:1:1", finding.place());
      assertTrue(finding.message().contains("Fix `world.lock`"));
      assertTrue(finding.message().contains("`components` and `libraries`"));
      Files.writeString(lock, locked);
      EngineWaits.await(
          server,
          () -> server.diagnostics().isEmpty() && server.designCurrent(),
          "repaired world.lock");
      SwingTestSignals.awaitState(
          () -> view.allFindings().listed().isEmpty(), "the lock finding to clear");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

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
    // The broken word is what the engine is to report.
    var library =
        library(root, Map.of("data/kits/deck.aekit", LIBRARY_KIT.replace("t = top", "t = edge")));
    var file = library.inWorld("data/kits/deck.aekit");
    try (var kit = open(root, file, library.lock())) {
      EngineWaits.await(
          kit.server(),
          () ->
              kit.server().diagnostics().stream()
                  .anyMatch(finding ->
                      finding.code().equals("AE2602") && finding.file().equals(file.toString())),
          "the library kit's finding");
      assertFalse(found(kit.server(), "AE8007"), "the library loads");
    }
  }

  @Test
  void aKitNoMemberNamesStopsNoPlanOrSolveHoweverBrokenItIs() throws Exception {
    var spare = Path.of("bay/data/kits/spare.aekit");
    var root = design();
    write(
        root.resolve(Path.of("bay").relativize(spare)), LIBRARY_KIT.replace("t = top", "t = edge"));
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
    var root = design();
    convert(root, NO_LIBRARIES);
    var stray = Path.of("bay").resolve(path);
    // The conversion refuses a site that holds one among its solved files.
    write(root.resolve(stray), LIBRARY_KIT);
    try (var kit = openWorld(root, Path.of("bay/floor.ae"))) {
      var server = kit.server();
      var panel = kit.editor().panel();
      onEdt(() -> {
        panel.open(stray);
        return null;
      });
      SwingTestSignals.awaitState(() -> !panel.isBusy(), "the stray kit to be refused");
      assertFalse(server.fileVersions().containsKey(stray.toString().replace('\\', '/')));
      // The engine refuses the whole assembly over a stray file among the solved ones.
      if (path.startsWith("data/stores/"))
        EngineWaits.await(server, () -> server.designCurrent(), "a finished check");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/kits/deck.aekit", "deck.ae"})
  void aWorldLibrarysFileClosesWithItsLibraryAndOpensAgain(String inside) throws Exception {
    var root = design();
    var library = library(root, Map.of("data/kits/deck.aekit", LIBRARY_KIT, "deck.ae", "# deck\n"));
    var file = library.inWorld(inside);
    var lock = root.resolve("world.lock");
    try (var kit = open(root, file, library.lock())) {
      var server = kit.server();
      var panel = kit.editor().panel();
      EngineWaits.await(
          server, () -> server.fileVersions().size() == 1 && server.designCurrent(), "the check");
      assertEquals(List.of(), server.diagnostics(), "the library loads");

      relock(server, panel, lock, NO_LIBRARIES);
      long connection = server.connectionGeneration();
      server.restart();
      EngineWaits.awaitReplacement(server, connection);
      EngineWaits.await(server, () -> server.designCurrent(), "a check without the library");
      assertFalse(onEdt(() -> panel.hasTab(file)));

      relock(server, panel, lock, library.lock());
      reopen(kit, file);
    }
  }

  /// The same change in a folder with a site.ae, which Studio still opens with an older Engine. Its
  /// tab stays open there, as plain text while the library is gone.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/deck.aekit", "deck.ae"})
  void anOldSitesLibraryFileLeavesTheServerWithItsLibraryAndComesBack(String inside)
      throws Exception {
    var root = design();
    var files = new HashMap<>(Map.of("data/kits/deck.aekit", LIBRARY_KIT));
    files.put("deck.ae", "# deck\n");
    var library = library(root, files);
    var file = root.relativize(library.folder().resolve(inside));
    var lock = root.resolve("ae.lock");
    var locked = library.lock();
    Files.writeString(lock, locked);
    try (var kit = openLegacy(root, file)) {
      var server = kit.server();
      var panel = kit.editor().panel();
      EngineWaits.await(
          server, () -> server.fileVersions().size() == 1 && server.designCurrent(), "the check");
      assertEquals(List.of(), server.diagnostics(), "the library loads");

      relock(server, panel, lock, NO_LIBRARIES);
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

  @ParameterizedTest
  @ValueSource(
      strings = {
        // A component's id the engine refuses, and a lock without its components.
        "{\"components\":{\"Bad-Id\":\"sha256:%1$s\"},\"libraries\":{\"fixture.halls\":\"sha256:%1$s\"}}",
        "{\"libraries\":{\"fixture.halls\":\"sha256:%1$s\"}}"
      })
  void aLibraryTabOpenedUnderARefusedLockIsTakenOnceTheLockIsMended(String refused)
      throws Exception {
    var root = design();
    var library = library(root, Map.of("data/kits/deck.aekit", LIBRARY_KIT));
    var file = library.inWorld("data/kits/deck.aekit");
    var lock = root.resolve("world.lock");
    convert(root, library.lock());
    Files.writeString(lock, refused.formatted(library.digest()));
    try (var kit = openWorld(root, file)) {
      var server = kit.server();
      EngineWaits.await(
          server,
          () -> !server.diagnostics().isEmpty() && !server.checkingDesign(),
          "the refused lock");
      assertFalse(server.designCurrent());

      relock(server, kit.editor().panel(), lock, library.lock());

      EngineWaits.await(
          server,
          () -> server.designCurrent() && server.diagnostics().isEmpty(),
          "a check of the world with the library's kit");
      assertTrue(server.fileVersions().containsKey(file.toString().replace('\\', '/')));
    }
  }

  private static void reopen(Open kit, Path file) throws Exception {
    var panel = kit.editor().panel();
    onEdt(() -> {
      panel.open(file);
      return null;
    });
    EngineWaits.await(
        kit.server(),
        () -> kit.server().fileVersions().containsKey(file.toString().replace('\\', '/')),
        "the document again");
    assertEquals(file, onEdt(panel::currentFile));
    assertTrue(onEdt(panel::currentIsDesignFile));
  }

  /// A library in the site's store, in the folder named for what it holds.
  record Library(Path folder, String digest) {
    /// Where a file of the library is once its site has become a world.
    Path inWorld(String inside) {
      return Path.of(".ae-world/libraries", digest).resolve(inside);
    }

    String lock() {
      return "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + digest + "\"}}\n";
    }
  }

  static Library library(Path site, Map<String, String> files) throws Exception {
    var held = new TreeMap<>(files);
    held.put("library.json", "{\"uses\":[]}\n");
    // The engine's digest of a library: of the canonical list of its paths and their digests.
    var manifest =
        held.entrySet().stream()
            .map(file -> "[\"%s\",\"sha256:%s\"]".formatted(file.getKey(), sha256(file.getValue())))
            .collect(Collectors.joining(",", "[", "]"));
    var digest = sha256(manifest);
    var folder = site.resolve(".ae/libraries/" + digest);
    for (var file : held.entrySet()) write(folder.resolve(file.getKey()), file.getValue());
    return new Library(folder, digest);
  }

  private static String sha256(String text) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException missing) {
      throw new AssertionError(missing);
    }
  }

  private static void relock(LanguageServer server, EditorPanel panel, Path lock, String text)
      throws Exception {
    Files.writeString(lock, text);
    server.filesWritten(List.of(lock.getFileName()));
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

  private record Open(LanguageServer server, StandaloneEditorFixture editor)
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
    return open(root, file, NO_LIBRARIES);
  }

  private Open open(Path root, Path file, String lock) throws Exception {
    convert(root, lock);
    return openWorld(root, file);
  }

  private static void convert(Path root, String lock) throws Exception {
    Files.writeString(root.resolve("ae.lock"), lock);
    WorldServeFixture.convert(pinnedEngine(), root);
  }

  private static Open openWorld(Path root, Path file) throws Exception {
    var ae = pinnedEngine();
    var world = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    return open(world, file, WorldServeFixture.connect(ae, root));
  }

  private static Path pinnedEngine() {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    return ae;
  }

  // Runs on the last Engine that serves a site.ae root. The pinned Engine refuses such a root.
  private Open openLegacy(Path root, Path file) throws Exception {
    var ae = TestEngine.oldSiteRuntime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "run :app:installOldSiteEngine, no Engine at " + ae);
    return open(
        DemoSite.openLocal(root),
        file,
        new LiveLanguageServer(List.of(ae.toString(), "serve"), root));
  }

  private static Open open(DemoSite site, Path file, LanguageServer server) throws Exception {
    try {
      EngineWaits.awaitReady(server);
      return new Open(
          server, StandaloneEditorFixture.open(site, file, new SessionOperations(), server));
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
    write(root.resolve(Path.of("bay").relativize(KIT)), kit);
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
