package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementRenameTest {
  private static final Path DESIGN = Path.of("roads.ae");
  private static final Path USE = Path.of("use.ae");
  private static final String SOURCE = "road\n  old {}\n\ncells taken {}\n";
  // Two bare references and a string that only happens to spell the name.
  private static final String REFERENCE =
      "shadow follower { on = old next = old label = \"old\" }\n";
  private static final LanguageServer.Element OLD =
      new LanguageServer.Element("old", "road", "example.road", "roads.ae", 0, 1, null);
  private static final LanguageServer.Element TAKEN =
      new LanguageServer.Element("taken", "cells", "kernel", "roads.ae", 3, 3, null);

  @TempDir Path root;

  @BeforeEach
  void writeSite() throws IOException {
    root = root.toRealPath();
    write(Path.of("site.ae"), "site example {}\n");
    write(DESIGN, SOURCE);
    write(USE, REFERENCE);
    write(Path.of("data/solved/old.profile"), "profile");
    write(Path.of("data/solved/old.surface"), "surface");
    write(Path.of("data/stores/example.road/old/shape"), "shape");
    write(Path.of("data/stores/example.tool/old/detail"), "detail");
    write(Path.of("data/stores/example.road/global"), "shared");
  }

  private String note(String element, String text) throws IOException {
    return org.assemblyengine.studio.proposal.Annotations.appendAt(
            root,
            new org.assemblyengine.studio.proposal.Annotation.Position(15, 88, 100),
            text,
            java.util.Optional.of(
                new org.assemblyengine.studio.proposal.Annotations.Target(
                    element, java.util.Optional.of("roads.ae"), java.util.Optional.empty())))
        .note()
        .id();
  }

  private Map<String, String> noteElements() throws IOException {
    var elements = new java.util.HashMap<String, String>();
    for (var note : org.assemblyengine.studio.proposal.Annotations.read(root))
      elements.put(note.id(), note.element().orElse(""));
    return elements;
  }

  @Test
  void anUnexpectedRenameFailureKeepsDiagnosticsOutOfTheFormMessage() throws Exception {
    var ready = new CompletableFuture<EditorPanel>();
    var refused = new CompletableFuture<WorkspaceEditApplier.Refused>();
    var operations = new SessionOperations();
    var engineFailure = new IllegalStateException("unexpected reference reply");
    var site = DemoSite.openLocal(root);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new EditorPanel(site, ignored -> {}, file -> null, operations, server(engineFailure));
      panel.open(DESIGN);
      operations.whenIdle(() -> ready.complete(panel));
    });
    var panel = ready.get(5, TimeUnit.SECONDS);
    try {
      SwingUtilities.invokeAndWait(
          () -> panel.renameElement(OLD, "new_road", (name, file) -> {}, refused::complete));
      var result = refused.get(5, TimeUnit.SECONDS);
      assertNotNull(result);
      assertFalse(result.message().contains(engineFailure.getMessage()));
      assertTrue(result.details().contains(engineFailure.getMessage()));
      assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void normalEditorUndoAndRedoMoveTheSavedDesignReferencesAndDataTogether() throws Exception {
    var ready = new CompletableFuture<EditorPanel>();
    var changedName = new LinkedBlockingQueue<String>();
    var operations = new SessionOperations();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new EditorPanel(
              DemoSite.openLocal(root), ignored -> {}, file -> null, operations, server());
      panel.open(USE);
      panel.open(DESIGN);
      operations.whenIdle(() -> ready.complete(panel));
    });
    var panel = ready.get(5, TimeUnit.SECONDS);
    // Only a note attached to the renamed element follows it. A note that already uses the
    // destination name stays put.
    var on = note("old", "The awning sags here");
    var stray = note("new_road", "An older note on a name no element has");
    try {
      var renamed = new CompletableFuture<WorkspaceEditApplier.Refused>();
      SwingUtilities.invokeAndWait(() ->
          panel.renameElement(
              OLD, "new_road", (name, file) -> changedName.add(name), renamed::complete));
      assertNull(renamed.get(5, TimeUnit.SECONDS));
      assertEquals("new_road", changedName.poll(5, TimeUnit.SECONDS));
      awaitIdle(operations);
      assertState(panel, "new_road", "old");
      assertEquals(Map.of(on, "new_road", stray, "new_road"), noteElements());
      var renamedDesign = Files.readAllBytes(root.resolve(DESIGN));
      var renamedUse = Files.readAllBytes(root.resolve(USE));

      SwingUtilities.invokeAndWait(() -> {
        var area = panel.selectedEditor().area();
        area.insert("# note\n", 0);
        assertNotNull(panel.elementRenameUnavailableReason());
        assertTrue(panel.undoCurrent());
      });
      assertState(panel, "new_road", "old");

      SwingUtilities.invokeAndWait(() -> assertTrue(panel.undoCurrent()));
      assertEquals("old", changedName.poll(5, TimeUnit.SECONDS));
      awaitIdle(operations);
      assertState(panel, "old", "new_road");
      assertEquals(Map.of(on, "old", stray, "new_road"), noteElements());

      SwingUtilities.invokeAndWait(() -> assertTrue(panel.redoCurrent()));
      assertEquals("new_road", changedName.poll(5, TimeUnit.SECONDS));
      awaitIdle(operations);
      assertState(panel, "new_road", "old");
      assertArrayEquals(renamedDesign, Files.readAllBytes(root.resolve(DESIGN)));
      assertArrayEquals(renamedUse, Files.readAllBytes(root.resolve(USE)));
      assertEquals(Map.of(on, "new_road", stray, "new_road"), noteElements());
      var text =
          org.assemblyengine.studio.proposal.Annotations.read(root).stream()
              .filter(note -> note.id().equals(on))
              .findFirst()
              .orElseThrow();
      assertEquals("The awning sags here", text.note());
      assertEquals(
          java.util.Optional.of(
              new org.assemblyengine.studio.proposal.Annotation.Position(15, 88, 100)),
          text.at());
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void aConfirmedDiscardOnlyOverridesTheClosedDesignFile() throws Exception {
    var undo = ElementRename.prepare(root, server(), OLD, "new_road", Map.of());
    undo.apply(true);
    String typed = Files.readString(root.resolve(DESIGN)) + "# closed typing\n";
    String acceptedUse = Files.readString(root.resolve(USE));
    write(DESIGN, typed);
    var discard = new DesignHistory.Discard(DESIGN, typed);

    write(USE, acceptedUse + "# changed elsewhere\n");
    assertTrue(
        assertThrows(IOException.class, () -> undo.checkDiscard(discard))
            .getMessage()
            .contains("use.ae"));
    assertEquals(typed, Files.readString(root.resolve(DESIGN)));
    write(USE, acceptedUse);

    var owned = Path.of("data/stores/example.road/new_road/shape");
    write(owned, "updated shape");
    assertTrue(
        assertThrows(IOException.class, () -> undo.apply(false, discard))
            .getMessage()
            .contains("example.road/new_road"));
    assertEquals(typed, Files.readString(root.resolve(DESIGN)));
    write(owned, "shape");

    undo.checkDiscard(discard);
    undo.apply(false, discard);
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
    assertTrue(Files.exists(root.resolve("data/stores/example.road/old/shape")));
  }

  @Test
  void anUnconvertedDesignsQuotedReferencesAreRefusedWithTheConvertCommand() throws Exception {
    // The engine reports the whole string for a reference not yet converted to the bare word.
    String quoted = "shadow follower { on = \"old\" }\n";
    write(USE, quoted);
    int on = quoted.indexOf("\"old\"");
    var refusal =
        assertThrows(
            ElementRename.Refusal.class,
            () ->
                ElementRename.prepare(
                    root,
                    server(List.of(location(DESIGN, 1, 2, 5), location(USE, 0, on, on + 5))),
                    OLD,
                    "new_road",
                    Map.of()));
    assertEquals("ae fix", refusal.command());
    assertTrue(refusal.getMessage().contains("older quoted form"), refusal.getMessage());
    assertFalse(refusal.getMessage().contains("Submit Rename again."), refusal.getMessage());
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(quoted, Files.readString(root.resolve(USE)));
    assertData("old");
  }

  private static void awaitIdle(SessionOperations operations) throws Exception {
    var idle = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> operations.whenIdle(() -> idle.complete(null)));
    idle.get(5, TimeUnit.SECONDS);
  }

  @Test
  void aTakenOrInvalidNameLeavesEveryFileAlone() throws Exception {
    assertRefusal("taken", "An element named taken already exists.");
    assertRefusal("New-road", "Start with a lowercase letter.");
  }

  @Test
  void anExistingSolveTargetLeavesEveryFileAlone() throws Exception {
    var target = Path.of("data/solved/new_road.surface");
    write(target, "do not overwrite");
    assertRefusal("new_road", "new_road.surface already exists.");
    assertEquals("do not overwrite", Files.readString(root.resolve(target)));
    assertFalse(Files.exists(root.resolve("data/solved/new_road.profile")));
    assertFalse(Files.exists(root.resolve("data/stores/example.road/new_road")));
  }

  @Test
  void anExistingStoreTargetLeavesEveryFileAlone() throws Exception {
    var target = Path.of("data/stores/example.road/new_road/shape");
    write(target, "do not overwrite");
    assertRefusal("new_road", "new_road already exists.");
    assertEquals("do not overwrite", Files.readString(root.resolve(target)));
    assertFalse(Files.exists(root.resolve("data/solved/new_road.profile")));
    assertFalse(Files.exists(root.resolve("data/stores/example.tool/new_road")));
  }

  @Test
  void aSolvedFileThatIsALinkRefusesTheRename() throws Exception {
    var file = root.resolve("data/solved/old.profile");
    Files.delete(file);
    Files.createSymbolicLink(file, Path.of("old.surface"));
    assertLeavesSiteUnchanged("new_road", "Cannot safely access");
  }

  @Test
  void aSolvedTargetThatExistsAsALinkRefusesTheRename() throws Exception {
    Files.createSymbolicLink(
        root.resolve("data/solved/new_road.profile"), Path.of("does-not-exist"));
    assertLeavesSiteUnchanged("new_road", "new_road.profile already exists");
  }

  @Test
  void anOwnedStoreTargetThatIsALinkRefusesTheRename() throws Exception {
    Files.createSymbolicLink(
        root.resolve("data/stores/example.road/new_road"), Path.of("../example.tool/old"));
    assertLeavesSiteUnchanged("new_road", "Cannot safely access");
  }

  @Test
  void anOwnedStoreSourceThatIsALinkRefusesTheRename() throws Exception {
    var source = root.resolve("data/stores/example.road/old");
    Files.delete(source.resolve("shape"));
    Files.delete(source);
    Files.createSymbolicLink(source, Path.of("../example.tool/old"));
    assertLeavesSiteUnchanged("new_road", "Cannot safely access");
  }

  @Test
  void aStoreOwnerFolderThatIsALinkRefusesTheRename() throws Exception {
    var owner = root.resolve("data/stores/example.tool");
    var kept = Files.createDirectories(root.resolve("kept"));
    Files.move(owner, kept.resolve("example.tool"));
    Files.createSymbolicLink(owner, Path.of("../../kept/example.tool"));
    assertLeavesSiteUnchanged("new_road", "Cannot safely access");
  }

  @Test
  void aMoveThatNamesAFileAndAPathUnderItIsRefused() {
    var collision =
        assertThrows(
            IOException.class,
            () ->
                org.assemblyengine.studio.contracts.SitePath.requireNoFileDirectoryCollision(
                    List.of(
                        "data/stores/example.road/rail", "data/stores/example.road/rail/shape")));
    assertTrue(
        collision
            .getMessage()
            .startsWith("data/stores/example.road/rail would be both a file and a directory ("),
        collision.getMessage());
    assertDoesNotThrow(() ->
        org.assemblyengine.studio.contracts.SitePath.requireNoFileDirectoryCollision(
            List.of("rail", "rail_east/shape", "rails")));
  }

  private void assertLeavesSiteUnchanged(String name, String reason) throws Exception {
    var before = org.assemblyengine.studio.TreeSnapshot.of(root);
    var refusal =
        assertThrows(
            IOException.class,
            () -> ElementRename.prepare(root, server(), OLD, name, Map.of()).apply(true));
    assertTrue(refusal.getMessage().contains(reason), refusal.getMessage());
    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(root));
  }

  private void assertRefusal(String name, String reason) throws IOException {
    var refusal =
        assertThrows(
            IOException.class,
            () -> ElementRename.prepare(root, server(), OLD, name, Map.of()).apply(true));
    assertTrue(refusal.getMessage().contains(reason), refusal.getMessage());
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
    assertData("old");
  }

  private void assertState(EditorPanel panel, String name, String absent) throws Exception {
    String design = SOURCE.replace("old", name);
    String reference =
        REFERENCE.replace("on = old", "on = " + name).replace("next = old", "next = " + name);
    assertTrue(reference.contains("label = \"old\""), "a string is not a reference");
    assertEquals(design, Files.readString(root.resolve(DESIGN)));
    assertEquals(reference, Files.readString(root.resolve(USE)));
    assertData(name);
    assertFalse(Files.exists(root.resolve("data/solved/" + absent + ".profile")));
    assertFalse(Files.exists(root.resolve("data/solved/" + absent + ".surface")));
    assertFalse(Files.exists(root.resolve("data/stores/example.road/" + absent)));
    assertFalse(Files.exists(root.resolve("data/stores/example.tool/" + absent)));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(design, panel.openDesignText(DESIGN).orElseThrow());
      assertEquals(reference, panel.openDesignText(USE).orElseThrow());
      assertFalse(panel.hasUnsavedDesignFiles());
    });
  }

  private void assertData(String name) throws IOException {
    assertEquals("profile", Files.readString(root.resolve("data/solved/" + name + ".profile")));
    assertEquals("surface", Files.readString(root.resolve("data/solved/" + name + ".surface")));
    assertEquals(
        "shape", Files.readString(root.resolve("data/stores/example.road/" + name + "/shape")));
    assertEquals(
        "detail", Files.readString(root.resolve("data/stores/example.tool/" + name + "/detail")));
    assertEquals("shared", Files.readString(root.resolve("data/stores/example.road/global")));
  }

  private void write(Path file, String text) throws IOException {
    var absolute = root.resolve(file);
    Files.createDirectories(absolute.getParent());
    Files.writeString(absolute, text);
  }

  private LanguageServer server() {
    return server(null, null);
  }

  private LanguageServer server(RuntimeException failure) {
    return server(failure, null);
  }

  private LanguageServer server(List<Map<String, Object>> locations) {
    return server(null, locations);
  }

  private LanguageServer server(RuntimeException failure, List<Map<String, Object>> locations) {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (method.getName().equals("elements")) return List.of(OLD, TAKEN);
              if (!method.getName().equals("request")) return method.invoke(fallback, args);
              if (failure != null) throw failure;
              assertEquals("textDocument/references", args[0]);
              assertEquals(
                  Map.of(
                      "textDocument", Map.of("uri", root.resolve(DESIGN).toUri().toString()),
                      "position", Map.of("line", 1L, "character", 2L),
                      "context", Map.of("includeDeclaration", true)),
                  args[1]);
              int on = REFERENCE.indexOf("on = old") + "on = ".length();
              int next = REFERENCE.indexOf("next = old") + "next = ".length();
              if (locations != null) return CompletableFuture.completedFuture(locations);
              return CompletableFuture.completedFuture(
                  List.of(
                      location(DESIGN, 1, 2, 5),
                      location(USE, 0, on, on + 3),
                      location(USE, 0, next, next + 3)));
            });
  }

  private Map<String, Object> location(Path file, long line, long start, long end) {
    return Map.of(
        "uri", root.resolve(file).toUri().toString(),
        "range",
            Map.of(
                "start", Map.of("line", line, "character", start),
                "end", Map.of("line", line, "character", end)));
  }
}
