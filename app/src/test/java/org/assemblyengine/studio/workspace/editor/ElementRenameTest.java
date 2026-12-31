package org.assemblyengine.studio.workspace.editor;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ElementRenameTest {
  private static final Path DESIGN = Path.of("roads.ae");
  private static final Path USE = Path.of("use.ae");
  private static final String SOURCE = "road\n  old { grade = 0 }\n\ncells taken {}\n";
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

  @ParameterizedTest
  @EnumSource(
      value = EditorElementRename.Direction.class,
      names = {"UNDO", "REDO"})
  void anUndoOrRedoThatFailsWithoutAMessageStillSaysSo(EditorElementRename.Direction direction) {
    assertNotNull(EditorElementRename.refusal(new IOException(), direction).message());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aReplacementReadWhileOpeningCannotTakeOverTheRename(boolean identicalBytes)
      throws Exception {
    var operations = new SessionOperations();
    var site = DemoSite.openLocal(root);
    var replacement = identicalBytes ? SOURCE : SOURCE.replace("grade = 0", "grade = 1");
    var note = note("old", "An observation on the original declaration");
    var opened = new AtomicBoolean();
    var selected = new LinkedBlockingQueue<String>();
    var result = new CompletableFuture<WorkspaceEditApplier.Refused>();
    var panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor = new EditorPanel(site, ignored -> {}, file -> null, operations, server());
          editor.onStateChanged(() -> {
            if (editor.opening() && opened.compareAndSet(false, true)) {
              try {
                if (identicalBytes) {
                  var copy = Files.createTempFile(root, "replacement-", ".tmp");
                  Files.writeString(copy, SOURCE);
                  Files.setLastModifiedTime(copy, Files.getLastModifiedTime(root.resolve(DESIGN)));
                  Files.move(copy, root.resolve(DESIGN), StandardCopyOption.REPLACE_EXISTING);
                } else write(DESIGN, replacement);
              } catch (IOException failure) {
                throw new AssertionError(failure);
              }
            }
          });
          return editor;
        });
    try {
      SwingUtilities.invokeAndWait(() ->
          panel.renameElement(
              OLD, "new_road", (name, file) -> selected.add(name), result::complete));
      assertNotNull(result.get(5, TimeUnit.SECONDS));
      assertTrue(opened.get());
      assertTrue(selected.isEmpty());
      assertEquals(replacement, Files.readString(root.resolve(DESIGN)));
      assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
      assertEquals(Map.of(note, "old"), noteElements());
      assertData("old");
      assertEquals("No design edit to undo.", onEdt(() -> panel.designHistoryReason(false)));
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private enum OpeningChange {
    CONNECTION,
    SOURCE,
    VERSION,
    CHECK,
    POSITION,
    KIND,
    COMPONENT
  }

  @ParameterizedTest
  @EnumSource(OpeningChange.class)
  void aCheckOfTheOpenedTabCannotReplaceTheRetainedSubject(OpeningChange change) throws Exception {
    var note = note("old", "An observation on the original declaration");
    var binding = new CheckedOpen();
    try (var rename = startCheckedOpen(binding)) {
      assertFalse(rename.result().isDone());
      binding.replace(change);
      assertNotNull(rename.result().get(5, TimeUnit.SECONDS));
      assertNoRename(rename, binding, note);
    }
  }

  @Test
  void aDeclarationIsFoundThoughCarriageReturnsEndItsLines() throws Exception {
    var element = new LanguageServer.Element("pad", "box", "kernel", "site.ae", 1, 2, null);

    var name = ElementRename.declarationName("# a\rbox\rpad {\r}\r", element);

    assertEquals(new Position(2, 0), name.start());
    assertEquals(new Position(2, 3), name.end());
  }

  @Test
  void anUnchangedOpenCanCheckIntoANewBindingThenPublishSelectionAndUndo() throws Exception {
    var note = note("old", "An observation on the original declaration");
    var binding = new CheckedOpen();
    try (var rename = startCheckedOpen(binding)) {
      assertFalse(rename.result().isDone());
      SwingUtilities.invokeAndWait(() -> assertTrue(rename.panel().selectPath(USE)));
      binding.complete("opened binding");
      assertNull(rename.result().get(5, TimeUnit.SECONDS));
      assertEquals("new_road", rename.selected().poll());
      assertEquals(DESIGN, onEdt(rename.panel()::currentFile));
      assertEquals(1, binding.requests.get());
      awaitIdle(rename.operations());
      assertEquals(Map.of(note, "new_road"), noteElements());
      assertEquals(
          Optional.empty(),
          onEdt(() -> rename.panel().replayDesign(false)).get(5, TimeUnit.SECONDS));
      assertEquals("old", rename.selected().poll());
      assertEquals(Map.of(note, "old"), noteElements());
      assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    }
  }

  @Test
  void retiringTheEditorWhileTheOpenIsCheckingSettlesTheRequestWithoutWriting() throws Exception {
    var note = note("old", "An observation on the original declaration");
    var binding = new CheckedOpen();
    try (var rename = startCheckedOpen(binding)) {
      assertFalse(rename.result().isDone());
      SwingUtilities.invokeAndWait(rename.panel()::dispose);
      assertNotNull(rename.result().get(5, TimeUnit.SECONDS));
      binding.complete("late binding");
      SwingUtilities.invokeAndWait(() -> {});
      assertNoRename(rename, binding, note);
    }
  }

  @Test
  void aRebindDuringReferenceLookupCannotPublishFilesNotesOrHistory() throws Exception {
    var note = note("old", "An observation on the original declaration");
    var binding = new CheckedOpen();
    binding.beforeReferences = () -> binding.snapshot = "replacement binding";
    try (var rename = startCheckedOpen(binding)) {
      binding.complete("opened binding");
      assertNotNull(rename.result().get(5, TimeUnit.SECONDS));
      assertEquals(1, binding.requests.get());
      assertUnchanged(rename, note);
    }
  }

  private PendingRename startCheckedOpen(CheckedOpen binding) throws Exception {
    var operations = new SessionOperations();
    var site = DemoSite.openLocal(root);
    var selected = new LinkedBlockingQueue<String>();
    var result = new CompletableFuture<WorkspaceEditApplier.Refused>();
    var panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor =
              new EditorPanel(
                  site, ignored -> {}, file -> null, operations, server(null, null, binding));
          editor.open(USE);
          return editor;
        });
    awaitIdle(operations);
    SwingUtilities.invokeAndWait(() ->
        panel.renameElement(OLD, "new_road", (name, file) -> selected.add(name), result::complete));
    awaitIdle(operations);
    return new PendingRename(panel, operations, selected, result);
  }

  private record PendingRename(
      EditorPanel panel,
      SessionOperations operations,
      LinkedBlockingQueue<String> selected,
      CompletableFuture<WorkspaceEditApplier.Refused> result)
      implements AutoCloseable {
    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(panel::dispose);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError(failure);
      } catch (InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }

  private void assertNoRename(PendingRename rename, CheckedOpen binding, String note)
      throws Exception {
    assertEquals(0, binding.requests.get());
    assertUnchanged(rename, note);
  }

  private void assertUnchanged(PendingRename rename, String note) throws Exception {
    assertTrue(rename.selected().isEmpty());
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
    assertEquals(Map.of(note, "old"), noteElements());
    assertData("old");
    assertEquals("No design edit to undo.", onEdt(() -> rename.panel().designHistoryReason(false)));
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
        assertTrue(panel.textCommands().undo());
      });
      assertState(panel, "new_road", "old");

      SwingUtilities.invokeAndWait(() -> assertTrue(panel.textCommands().undo()));
      assertEquals("old", changedName.poll(5, TimeUnit.SECONDS));
      awaitIdle(operations);
      assertState(panel, "old", "new_road");
      assertEquals(Map.of(on, "old", stray, "new_road"), noteElements());

      SwingUtilities.invokeAndWait(() -> assertTrue(panel.textCommands().redo()));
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
    var undo = prepare(server(), "new_road");
    undo.commit(() -> {});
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
        assertThrows(IOException.class, () -> undo.replay(false, discard, () -> {}))
            .getMessage()
            .contains("example.road/new_road"));
    assertEquals(typed, Files.readString(root.resolve(DESIGN)));
    write(owned, "shape");

    undo.checkDiscard(discard);
    undo.replay(false, discard, () -> {});
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
    assertTrue(Files.exists(root.resolve("data/stores/example.road/old/shape")));
  }

  @Test
  void aReferenceChangedAfterPreflightRollsBackTheDeclarationAndNamedDataBeforeRetry()
      throws Exception {
    var note = note("old", "Keep this note on the original declaration");
    var annotations = Files.readAllBytes(Annotations.file(root));
    var later = REFERENCE + "# External edit\n";
    var prepared = prepare(server(), "new_road");
    var refusal = assertThrows(IOException.class, () -> prepared.commit(() -> write(USE, later)));
    assertTrue(refusal.getMessage().contains("use.ae"), refusal.getMessage());
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(later, Files.readString(root.resolve(USE)));
    assertData("old");
    assertFalse(Files.exists(root.resolve("data/solved/new_road.profile")));
    assertArrayEquals(annotations, Files.readAllBytes(Annotations.file(root)));

    write(USE, REFERENCE);
    prepare(server(), "new_road").commit(() -> {});
    assertEquals(Map.of(note, "new_road"), noteElements());
    assertData("new_road");
  }

  @Test
  void anUnreadableAnnotationFileRollsBackAllDesignAndDataWrites() throws Exception {
    var note = note("old", "Keep this note on the original declaration");
    var annotationFile = Annotations.file(root);
    var annotations = Files.readAllBytes(annotationFile);
    var malformed = "{invalid";
    Files.writeString(annotationFile, malformed);
    assertThrows(IOException.class, () -> prepare(server(), "new_road").commit(() -> {}));
    assertEquals(SOURCE, Files.readString(root.resolve(DESIGN)));
    assertEquals(REFERENCE, Files.readString(root.resolve(USE)));
    assertData("old");
    assertEquals(malformed, Files.readString(annotationFile));

    Files.write(annotationFile, annotations);
    prepare(server(), "new_road").commit(() -> {});
    assertEquals(Map.of(note, "new_road"), noteElements());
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
                    Map.of(),
                    0));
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
    var refusal = assertThrows(IOException.class, () -> prepare(server(), name).commit(() -> {}));
    assertTrue(refusal.getMessage().contains(reason), refusal.getMessage());
    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(root));
  }

  private void assertRefusal(String name, String reason) throws IOException {
    var refusal = assertThrows(IOException.class, () -> prepare(server(), name).commit(() -> {}));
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

  @Test
  void aWorldRefusesRenameBeforeOpeningAFileOrMovingData() throws Exception {
    ConvertedWorld.convert(root);
    write(Path.of(".ae-world/format.json"), WorldFormat.newDeclaration("hall", "hall"));
    write(Path.of("hall/roads.ae"), SOURCE);
    write(Path.of("hall/data/solved/old.profile"), "profile");
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("hall", "minecraft:overworld", point, point);
    var site =
        DemoSite.openWorld(
            new WorldInspection.World(WorldFormat.read(root, "hall", "hall"), assembly, null));
    var element =
        new LanguageServer.Element("hall.old", "road", "example.road", "hall/roads.ae", 0, 1, null);
    var before = TreeSnapshot.of(root);
    var panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              site, ignored -> {}, file -> null, new SessionOperations(), server());
        });
    try {
      var reason = onEdt(panel::elementRenameUnavailableReason);
      assertEquals("Renaming elements isn’t available in a world yet.", reason);
      var result = new CompletableFuture<WorkspaceEditApplier.Refused>();
      SwingUtilities.invokeAndWait(
          () -> panel.renameElement(element, "new_road", (name, file) -> {}, result::complete));
      assertEquals(reason, result.get(5, TimeUnit.SECONDS).message());
      assertTrue(onEdt(panel::openTabs).isEmpty());
      assertThrows(NewerWorld.Refused.class, () -> prepare(server(), "new_road"));
      assertThrows(
          NewerWorld.Refused.class,
          () -> ElementRename.observeDesign(root, Path.of("hall/assembly.ae")));
      assertEquals(before, TreeSnapshot.of(root));
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"old", "bay.old"})
  void aWorldDeclarationUsesTheActualSpellingForTheReferenceRequest(String spelling)
      throws Exception {
    var element =
        new LanguageServer.Element(
            "bay.old", "road", "example.road", "bay/parts/roads.ae", 0, 0, null);
    var name = ElementRename.declarationName("road " + spelling + " {}", element);
    assertEquals(new Position(0, 5), name.start());
    assertEquals(new Position(0, 5 + spelling.length()), name.end());
    assertThrows(
        IOException.class, () -> ElementRename.declarationName("road other.old {}", element));
    var outside =
        new LanguageServer.Element("bay.old", "road", "example.road", "other/roads.ae", 0, 0, null);
    assertThrows(
        IOException.class,
        () -> ElementRename.declarationName("road " + spelling + " {}", outside));
  }

  @Test
  void aRenamePreparedBeforeTheFolderWasConvertedWritesNothing() throws Exception {
    var prepared = prepare(server(), "new_road");
    ConvertedWorld.convert(root);
    var solved = root.resolve("data/solved");
    var untouched = FileTime.from(Instant.EPOCH);
    Files.setLastModifiedTime(solved, untouched);
    var before = TreeSnapshot.of(root);

    var refused = assertThrows(IOException.class, () -> prepared.commit(() -> {}));

    assertTrue(NewerWorld.stopped(refused), refused.getMessage());
    assertEquals(before, TreeSnapshot.of(root));
    assertEquals(untouched, Files.getLastModifiedTime(solved), "nothing moved, not even and back");
  }

  private void write(Path file, String text) throws IOException {
    var absolute = root.resolve(file);
    Files.createDirectories(absolute.getParent());
    Files.writeString(absolute, text);
  }

  private LanguageServer server() {
    return server(null, null);
  }

  private ElementRename prepare(LanguageServer lsp, String name) throws IOException {
    return ElementRename.prepare(root, lsp, OLD, name, Map.of(), lsp.connectionGeneration());
  }

  private LanguageServer server(RuntimeException failure) {
    return server(failure, null);
  }

  private LanguageServer server(List<Map<String, Object>> locations) {
    return server(null, locations);
  }

  private LanguageServer server(RuntimeException failure, List<Map<String, Object>> locations) {
    return server(failure, locations, null);
  }

  private LanguageServer server(
      RuntimeException failure, List<Map<String, Object>> locations, CheckedOpen binding) {
    var fallback = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) -> {
              if (binding != null) {
                switch (method.getName()) {
                  case "connectionGeneration":
                    return binding.connection;
                  case "designSourceRevision":
                    return binding.source;
                  case "designCheckRevision":
                    return binding.check;
                  case "fileVersions":
                    return binding.versions;
                  case "checkingDesign":
                    return binding.checking;
                  case "openDocument":
                    binding.open((Path) args[0]);
                    return null;
                  case "onChange":
                    return binding.observe((Runnable) args[0]);
                  default:
                    break;
                }
              }
              var subject = binding == null ? OLD : binding.subject;
              if (method.getName().equals("elements")) return List.of(subject, TAKEN);
              if (method.getName().equals("retainedTarget"))
                return "old".equals(args[0])
                    ? Optional.of(
                        new LanguageServer.ElementKey(
                            "roads.ae",
                            subject.first(),
                            subject.firstCharacter(),
                            binding == null ? "binding" : binding.snapshot))
                    : Optional.empty();
              if (!method.getName().equals("request") || args.length != 2)
                return method.isDefault()
                    ? InvocationHandler.invokeDefault(proxy, method, args)
                    : method.invoke(fallback, args);
              if (failure != null) throw failure;
              if (binding != null) {
                binding.requests.incrementAndGet();
                binding.beforeReferences.run();
              }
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

  private static final class CheckedOpen {
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final AtomicInteger requests = new AtomicInteger();
    private volatile long connection;
    private volatile long source;
    private volatile long check;
    private volatile Map<String, Integer> versions = Map.of();
    private volatile boolean checking;
    private volatile LanguageServer.Element subject = OLD;
    private volatile String snapshot = "original binding";
    private Runnable beforeReferences = () -> {};

    Runnable observe(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    void open(Path file) {
      if (DESIGN.equals(file)) {
        checking = true;
        versions = Map.of("use.ae", 1, "roads.ae", 1);
        check++;
      } else versions = Map.of("use.ae", 1);
    }

    void replace(OpeningChange change) {
      switch (change) {
        case CONNECTION -> connection++;
        case SOURCE -> source++;
        case VERSION -> versions = Map.of("use.ae", 1, "roads.ae", 2);
        case CHECK -> check++;
        case POSITION, KIND, COMPONENT ->
            subject =
                new LanguageServer.Element(
                    OLD.name(),
                    change == OpeningChange.KIND ? "route" : OLD.kind(),
                    change == OpeningChange.COMPONENT ? "example.other" : OLD.component(),
                    OLD.path(),
                    OLD.first(),
                    OLD.last(),
                    null,
                    change == OpeningChange.POSITION ? 1 : OLD.firstCharacter(),
                    OLD.endCharacter());
      }
      complete("replacement binding");
    }

    void complete(String checkedSnapshot) {
      snapshot = checkedSnapshot;
      checking = false;
      listeners.forEach(Runnable::run);
    }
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
