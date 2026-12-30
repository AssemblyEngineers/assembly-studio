package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.ProposedEdits.Create;
import org.assemblyengine.studio.api.ProposedEdits.Delete;
import org.assemblyengine.studio.api.ProposedEdits.Proposal;
import org.assemblyengine.studio.api.ProposedEdits.Rename;
import org.assemblyengine.studio.api.ProposedEdits.Replace;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.drawing.ToolPanelHarness;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.extension.ExtensionEdits;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtensionEditsTest {
  @TempDir Path temp;
  private Path site;
  private WorkspaceView view;
  private ExtensionEdits edits;
  private final List<org.assemblyengine.studio.extensions.ExtensionCalls.Notice> notices =
      new ArrayList<>();
  private final AtomicBoolean ownsTool = new AtomicBoolean(true);
  private final AtomicReference<BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>>>
      host = new AtomicReference<>();

  @BeforeEach
  void open() throws Exception {
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    write("site.ae", "site example { language = 1 }\n");
    write("first.ae", "before\n");
    write("move.ae", "move me\n");
    write("delete.ae", "delete me\n");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var model = DemoSite.openLocal(site);
      view = WorkspaceView.of(model).changeTheme(theme -> {}).preferences(preferences).build();
      proposals(view.proposals())
          .cellsForTest(() -> {
            throw new IOException("No cells in this fixture.");
          });
      proposals(view.proposals()).confirmationForTest((plan, unsaved) -> true);
      proposals(view.proposals()).noticeForTest(message -> {});
      host.set(view::applyDesignEdit);
      edits =
          new ExtensionEdits(
              "example.component",
              site,
              model.lsp(),
              view.editorPanel(),
              view.proposals(),
              (edit, done) -> {
                assertTrue(SwingUtilities.isEventDispatchThread());
                host.get().accept(edit, done);
              },
              tool ->
                  ownsTool.get() && tool.equals("example.tool")
                      ? OptionalLong.of(1)
                      : OptionalLong.empty(),
              message -> {
                assertTrue(SwingUtilities.isEventDispatchThread());
                notices.add(message);
              });
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> ui(() -> proposals(view.proposals()).proposal()) != null);
  }

  @AfterEach
  void close() throws Exception {
    if (edits != null) SwingUtilities.invokeAndWait(edits::close);
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  private void write(String path, String text) throws IOException {
    Files.createDirectories(site.resolve(path).getParent());
    Files.writeString(site.resolve(path), text);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  private Proposal completeProposal() {
    return new Proposal(
        "Extension proposal",
        List.of(
            new Replace("first.ae", "before\n", "after\n"),
            new Create("new/added.ae", "created\n"),
            new Rename("move.ae", "renamed.ae", false),
            new Delete("delete.ae", "delete me\n")));
  }

  private void assertOriginalFiles() throws IOException {
    assertEquals("before\n", read("first.ae"));
    assertEquals("move me\n", read("move.ae"));
    assertEquals("delete me\n", read("delete.ae"));
    assertFalse(Files.exists(site.resolve("renamed.ae")));
    assertFalse(Files.exists(site.resolve("new/added.ae")));
  }

  @Test
  void aRefusedDraftCannotRestoreOverAnExternalSave() throws Exception {
    step("checkpoint.save");
    var release = queueReview();
    try {
      write("first.ae", "newer external save\n");
      write("unrelated.ae", "written during review\n");
    } finally {
      release.complete(null);
    }

    until(() -> ui(() -> !notices.isEmpty() && !proposals(view.proposals()).busy()));
    assertEquals("newer external save\n", read("first.ae"));
    assertEquals("written during review\n", read("unrelated.ae"));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().manualCheckpoint()));
    assertTrue(proposals(view.proposals()).proposal().savedCheckpoints().isEmpty());
    assertFalse(Files.exists(site.resolve("new/added.ae")));
  }

  @Test
  void unloadingTheExtensionWhileItsDraftIsQueuedDropsOnlyTheTentativeCheckpoint()
      throws Exception {
    step("checkpoint.save");
    var release = queueReview();
    try {
      SwingUtilities.invokeAndWait(edits::close);
    } finally {
      release.complete(null);
    }
    until(() -> ui(() -> !proposals(view.proposals()).busy()));
    assertOriginalFiles();
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().manualCheckpoint()));
    assertTrue(ui(notices::isEmpty), notices::toString);
  }

  @Test
  void closingWaitsForTheDraftCheckpointBeforeTheEditorStartsWriting() throws Exception {
    var release = new CompletableFuture<Void>();
    var cancelled = new AtomicBoolean();
    try {
      SwingUtilities.invokeAndWait(() -> {
        proposals(view.proposals()).holdWorkerForTest(release);
        edits.review(completeProposal());
      });
      until(() -> ui(() -> proposals(view.proposals()).busy()));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.editorPanel().isBusy());
        view.requestClose(() -> {}, () -> cancelled.set(true));
      });
      assertTrue(cancelled.get());
    } finally {
      release.complete(null);
    }
    until(() -> ui(() -> proposals(view.proposals()).review() != null || !notices.isEmpty()));
    assertTrue(ui(notices::isEmpty), notices::toString);
  }

  @Test
  void reviewDoesNotSaveTypingInOtherTabs() throws Exception {
    var editor = view.editorPanel();
    var original = read("site.ae");
    var release = queueReview();
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Path.of("site.ae"), editor.currentFile());
        editor.selectedEditor().area().append("# unsaved typing\n");
      });
    } finally {
      release.complete(null);
    }

    until(() -> ui(() -> proposals(view.proposals()).review() != null || !notices.isEmpty()));
    assertTrue(ui(notices::isEmpty), notices::toString);
    assertEquals("after\n", read("first.ae"));
    assertEquals(original, read("site.ae"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(editor.selectPath(Path.of("site.ae")));
      assertEquals(original + "# unsaved typing\n", editor.currentText());
      assertTrue(editor.currentDirty());
    });
  }

  private CompletableFuture<Void> queueReview() throws Exception {
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        view.editorPanel().siteIo(release::join, ignored -> {});
        edits.review(completeProposal());
      });
      until(() -> ui(() -> view.proposals().isOpen() || !notices.isEmpty()));
      assertTrue(ui(notices::isEmpty), notices::toString);
      return release;
    } catch (Exception | AssertionError failed) {
      release.complete(null);
      throw failed;
    }
  }

  @Test
  void reviewPreviewsAllOperationsAndRejectRestoresOriginalFiles() throws Exception {
    SwingUtilities.invokeAndWait(() -> edits.review(completeProposal()));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    assertTrue(ui(() -> view.proposals().isOpen()), "review must never silently accept");
    assertEquals("after\n", read("first.ae"));
    assertEquals("created\n", read("new/added.ae"));
    assertEquals("move me\n", read("renamed.ae"));
    assertFalse(Files.exists(site.resolve("move.ae")));
    assertFalse(Files.exists(site.resolve("delete.ae")));
    assertTrue(ui(() -> notices.isEmpty()));
    step(ReviewTestHooks.REJECT);
    assertOriginalFiles();
  }

  @Test
  void acceptedModuleProposalCanBeReopenedAndRejectedByUndoAccept() throws Exception {
    SwingUtilities.invokeAndWait(() -> edits.review(completeProposal()));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    step(ProposalController.ACCEPT);
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals("after\n", read("first.ae"));
    step(ReviewTestHooks.UNDO_ACCEPT);
    assertTrue(ui(() -> view.proposals().isOpen()));
    step(ReviewTestHooks.REJECT);
    assertOriginalFiles();
  }

  @Test
  void acceptWaitsForTheExtensionComparisonToPublish() throws Exception {
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var first = new AtomicBoolean(true);
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.stopWatchingSiteForTest();
        proposals(view.proposals())
            .cellsForTest(() -> {
              if (!first.getAndSet(false)) {
                reading.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
              }
              throw new IOException("No cells in this fixture.");
            });
        edits.review(completeProposal());
      });
      assertTrue(reading.await(10, TimeUnit.SECONDS));
      assertNull(ui(() -> proposals(view.proposals()).review()));
      assertEquals(
          "Wait for the comparison to appear in Review.",
          ui(() -> view.unavailableReason(ProposalController.ACCEPT)));
      SwingUtilities.invokeAndWait(() -> view.run(ProposalController.ACCEPT));
      assertFalse(ui(() -> proposals(view.proposals()).busy()));
    } finally {
      release.countDown();
    }
    until(() -> ui(() -> proposals(view.proposals()).review() != null));
    assertNull(ui(() -> view.unavailableReason(ProposalController.ACCEPT)));
  }

  @Test
  void externalSavesWhileAcceptWaitsForCellsDoNotEnterTheExtensionAcceptance() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      edits.review(
          new Proposal("Extension edit", List.of(new Replace("first.ae", "before\n", "after\n"))));
    });
    until(() -> ui(() -> proposals(view.proposals()).review() != null));
    var shown = ui(() -> proposals(view.proposals()).review());
    assertEquals(List.of("first.ae"), shown.files().stream().map(file -> file.path()).toList());
    var proposal = ui(() -> proposals(view.proposals()).proposal());
    long next = proposal.nextNumber();
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        proposals(view.proposals())
            .cellsForTest(() -> {
              reading.countDown();
              assertTrue(release.await(10, TimeUnit.SECONDS));
              throw new IOException("No cells in this fixture.");
            });
        view.run(ProposalController.ACCEPT);
      });
      assertTrue(reading.await(10, TimeUnit.SECONDS));
      write("move.ae", "external save\n");
      write("external.ae", "new file\n");
    } finally {
      release.countDown();
    }
    until(() -> !ui(() -> proposals(view.proposals()).busy()));
    assertTrue(proposal.isOpen(), "the unreviewed changes must not close the proposal");
    assertEquals(shown.checkpoint(), proposal.checkpoint().orElseThrow().id());
    assertEquals(next, proposal.nextNumber());
    assertNull(ui(() -> proposals(view.proposals()).lastAcceptanceForTest()));
    assertEquals(
        "The saved files don’t match this comparison. Refresh Review and try again.",
        ui(() -> view.statusBar().message()));
    assertEquals("after\n", read("first.ae"));
    assertEquals("external save\n", read("move.ae"));
    assertEquals("new file\n", read("external.ae"));

    step(ReviewTestHooks.REFRESH);
    var reviewed = List.of("external.ae", "first.ae", "move.ae");
    until(() ->
        ui(() ->
                proposals(view.proposals()).review().files().stream()
                    .map(file -> file.path())
                    .toList())
            .equals(reviewed));
    step(ProposalController.ACCEPT);
    assertFalse(proposal.isOpen());
    assertEquals(
        reviewed.stream().map(Path::of).toList(),
        ui(() -> proposals(view.proposals()).lastAcceptanceForTest().files));
  }

  private WorldInspection.World convertedWorld() throws IOException {
    Files.delete(site.resolve("site.ae"));
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    write("bay/assembly_design.ae", "old");
    write(
        ".ae-world/format.json",
        "{\"features\":[],\"format\":2,"
            + "\"legacy\":{\"acceptances\":0,\"archive\":\"sha256:"
            + "a".repeat(64)
            + "\",\"assembly\":\"bay\",\"design_paths\":{\"assembly.ae\":\"assembly_design.ae\"},"
            + "\"manifest\":null,\"plans\":{},\"receipts\":0},\"world\":\"hall\"}");
    return new WorldInspection.World(
        WorldFormat.read(site, "hall", "bay"),
        new WorldInspection.Assembly(
            "bay",
            "minecraft:overworld",
            new WorldInspection.Point(0, 0, 0),
            new WorldInspection.Point(1, 2, 3)),
        null);
  }

  @Test
  void worldEditsTargetTheMappedDesignAndRefuseTheHeaderAndForeignPaths() throws Exception {
    var world = convertedWorld();
    var requested = new CompletableFuture<WorkspaceEdit>();
    try (var server = new org.assemblyengine.studio.lsp.LanguageServerSession()) {
      SwingUtilities.invokeAndWait(() -> {
        edits.close();
        edits =
            new ExtensionEdits(
                "example.component",
                new SiteScope(site, world),
                server,
                view.editorPanel(),
                view.proposals(),
                (edit, done) -> {
                  requested.complete(edit);
                  done.accept(new WorkspaceEditApplier.Refused("Test host"));
                },
                tool -> OptionalLong.of(1),
                notices::add);
        for (var file :
            List.of(
                "site.ae",
                "assembly.ae",
                "assembly_design.ae",
                "../other/front.ae",
                ".ae/jobs/other.ae",
                "data/solved/shape.ae",
                "data/stores/example.component/file",
                "data/../shape.ae",
                "data//shape.ae"))
          edits.oneUndoStep(
              "example.tool", new Proposal("Create", List.of(new Create(file, "new"))));
        assertEquals(9, notices.size());
        edits.oneUndoStep(
            "example.tool",
            new Proposal(
                "Replace",
                List.of(
                    new Replace("assembly.ae", "old", "door { shape = \"shape.bin\" }"),
                    new Create("data/shape.bin", "data"))));
      });
      var proposal = requested.get(20, TimeUnit.SECONDS);
      var change = assertInstanceOf(WorkspaceEdit.LocalFile.class, proposal.changes().getFirst());
      assertEquals(site.resolve("bay/assembly_design.ae").toUri().toString(), change.uri());
      assertEquals("old", change.diskText());
      assertEquals("door { shape = \"shape.bin\" }", change.text());
      var data = assertInstanceOf(WorkspaceEdit.LocalFile.class, proposal.changes().getLast());
      assertEquals(site.resolve("bay/data/shape.bin").toUri().toString(), data.uri());
      var applier =
          new WorkspaceEditApplier(
              DemoSite.openWorld(world), path -> Optional.empty(), new HashSet<>());
      var applied = assertInstanceOf(WorkspaceEditApplier.Applied.class, applier.apply(proposal));
      assertEquals(change.text(), read("bay/assembly_design.ae"));
      assertEquals("data", read("bay/data/shape.bin"));
      assertTrue(applied.undo().isEmpty());
      assertEquals("old", read("bay/assembly_design.ae"));
      assertFalse(Files.exists(site.resolve("bay/data/shape.bin")));
      assertTrue(applied.redo().isEmpty());
      assertEquals(change.text(), read("bay/assembly_design.ae"));
      assertEquals("data", read("bay/data/shape.bin"));
      assertTrue(read("bay/assembly.ae").startsWith("assembly bay"));
    }
  }

  @Test
  void activeToolUsesTheHostsSingleUndoForTheCompleteEdit() throws Exception {
    var applied = new CompletableFuture<Void>();
    host.set((edit, done) ->
        view.applyDesignEdit(
            edit,
            outcome -> {
              done.accept(outcome);
              assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome);
              applied.complete(null);
            }));
    SwingUtilities.invokeAndWait(() -> edits.oneUndoStep("example.tool", completeProposal()));
    applied.get(20, TimeUnit.SECONDS);
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals("after\n", read("first.ae"));
    assertTrue(ui(view::undoDesignEdit).get(20, TimeUnit.SECONDS).isEmpty());
    assertOriginalFiles();
  }

  @Test
  void drawingAndItsFinishedListenersReplacementShareOneEditorUndo() throws Exception {
    var path = Path.of("first.ae");
    var model = DemoSite.openLocal(site);
    var server = languageWithOpenDesign(model.lsp());
    var panel =
        ui(() ->
            new EditorPanel(
                model, ignored -> {}, ignored -> null, new SessionOperations(), server));
    var module =
        ui(() ->
            new ExtensionEdits(
                "example.component",
                site,
                server,
                panel,
                view.proposals(),
                (edit, done) -> fail("A finished listener must join its drawing"),
                id -> ownsTool.get() ? OptionalLong.of(1) : OptionalLong.empty(),
                notices::add));
    try {
      SwingUtilities.invokeAndWait(() -> panel.open(path));
      until(() -> ui(() -> path.equals(panel.currentFile()) && !panel.isBusy()));
      var edit =
          new WorkspaceEdit(
              List.of(
                  new WorkspaceEdit.FileEdit(
                      site.resolve(path).toUri().toString(),
                      1L,
                      List.of(
                          new WorkspaceEdit.TextEdit(
                              new WorkspaceEdit.Range(
                                  new WorkspaceEdit.Position(0, 0),
                                  new WorkspaceEdit.Position(0, 6)),
                              "drawn")))));
      SwingUtilities.invokeAndWait(() ->
          panel.applyDrawing(
              edit,
              "Draw area",
              outcome -> {
                assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome);
                assertEquals("drawn\n", panel.currentText());
                module.oneUndoStep(
                    "example.tool",
                    new Proposal(
                        "Include the drawing",
                        List.of(
                            new Replace("first.ae", panel.currentText(), "drawn and linked\n"))));
                ownsTool.set(false);
              }));
      until(() -> ui(() -> "Undo Draw area".equals(panel.historyName(false, false))));
      assertTrue(notices.isEmpty(), notices.toString());
      assertEquals("drawn and linked\n", ui(panel::currentText));
      assertTrue(ui(panel.textCommands()::undo));
      until(() -> "before\n".equals(ui(panel::currentText)));
      assertEquals("before\n", read("first.ae"));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        module.close();
        panel.disposeNow();
      });
    }
  }

  @Test
  void wrongToolAndPathsAndOriginalContentAreRefusedWithoutChangingFiles() throws Exception {
    SwingUtilities.invokeAndWait(() -> edits.oneUndoStep("another.tool", completeProposal()));
    assertEquals(
        "Extension: example.component\nTool: another.tool", ui(() -> notices.getLast()).details());
    for (var path :
        List.of(
            "../outside.ae",
            site.resolve("absolute.ae").toString(),
            "folder/../outside.ae",
            "folder//bad.ae",
            ".ae/private.ae",
            "notes.txt")) {
      int before = ui(notices::size);
      SwingUtilities.invokeAndWait(() ->
          edits.oneUndoStep(
              "example.tool", new Proposal("Bad path", List.of(new Create(path, "bad")))));
      until(() -> ui(notices::size) > before);
    }
    int before = ui(notices::size);
    SwingUtilities.invokeAndWait(() ->
        edits.oneUndoStep(
            "example.tool",
            new Proposal("Stale", List.of(new Delete("delete.ae", "not the original")))));
    until(() -> ui(notices::size) > before);
    var issue = ui(notices::getLast);
    assertFalse(issue.message().contains("delete.ae"));
    assertTrue(issue.details().contains("delete.ae no longer matches"));
    assertOriginalFiles();
  }

  @Test
  void symlinksCannotRedirectCreateReplaceOrDeleteOutsideTheSite() throws Exception {
    var outside = Files.createDirectory(temp.resolve("outside"));
    Files.writeString(outside.resolve("outside.ae"), "untouched");
    Files.createSymbolicLink(site.resolve("link"), outside);
    int before = ui(notices::size);
    SwingUtilities.invokeAndWait(() ->
        edits.oneUndoStep(
            "example.tool",
            new Proposal("Linked", List.of(new Delete("link/outside.ae", "untouched")))));
    until(() -> ui(notices::size) > before);
    assertEquals("untouched", Files.readString(outside.resolve("outside.ae")));
  }

  @Test
  void ignoredRenamePreservesBothFilesAndTheRemainingChangesStillHaveOneUndo() throws Exception {
    write("taken.ae", "already here");
    var applied = new CompletableFuture<Void>();
    host.set((edit, done) ->
        view.applyDesignEdit(
            edit,
            outcome -> {
              done.accept(outcome);
              applied.complete(null);
            }));
    SwingUtilities.invokeAndWait(() ->
        edits.oneUndoStep(
            "example.tool",
            new Proposal(
                "Conditional",
                List.of(
                    new Rename("move.ae", "taken.ae", true),
                    new Replace("first.ae", "before\n", "after\n")))));
    applied.get(20, TimeUnit.SECONDS);
    assertEquals("move me\n", read("move.ae"));
    assertEquals("already here", read("taken.ae"));
    assertTrue(ui(view::undoDesignEdit).get(20, TimeUnit.SECONDS).isEmpty());
    assertOriginalFiles();
    assertEquals("already here", read("taken.ae"));
  }

  @Test
  void staleDiskBetweenPreparationAndHostApplyIsRefusedWhole() throws Exception {
    var offered = new CompletableFuture<WorkspaceEdit>();
    var completion = new AtomicReference<Consumer<WorkspaceEditApplier.Outcome>>();
    host.set((edit, done) -> {
      completion.set(done);
      offered.complete(edit);
    });
    SwingUtilities.invokeAndWait(() -> edits.oneUndoStep("example.tool", completeProposal()));
    var edit = offered.get(20, TimeUnit.SECONDS);
    write("first.ae", "external edit\n");
    SwingUtilities.invokeAndWait(() -> view.applyDesignEdit(edit, completion.get()));
    until(() -> ui(() -> !notices.isEmpty()));
    assertEquals("external edit\n", read("first.ae"));
    assertEquals("move me\n", read("move.ae"));
    assertEquals("delete me\n", read("delete.ae"));
    assertFalse(Files.exists(site.resolve("new/added.ae")));
  }

  @Test
  void namedDataCreationIsReviewedAndDeletedOnRejectButUnreferencedDataIsRefused()
      throws Exception {
    var withData =
        new Proposal(
            "Data",
            List.of(
                new Replace("first.ae", "before\n", "block one { source = \"new.bin\" }\n"),
                new Create("data/new.bin", "new data")));
    SwingUtilities.invokeAndWait(() -> edits.review(withData));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    assertEquals("new data", read("data/new.bin"));
    step(ReviewTestHooks.REJECT);
    assertFalse(Files.exists(site.resolve("data/new.bin")));
    int before = ui(notices::size);
    SwingUtilities.invokeAndWait(() ->
        edits.oneUndoStep(
            "example.tool",
            new Proposal("Unreferenced", List.of(new Create("data/orphan.bin", "orphan")))));
    until(() -> ui(notices::size) > before);
    assertFalse(Files.exists(site.resolve("data/orphan.bin")));
  }

  @Test
  void closedAdapterAndOffThreadCallsCannotStartEdits() throws Exception {
    assertThrows(IllegalStateException.class, () -> edits.review(completeProposal()));
    SwingUtilities.invokeAndWait(edits::close);
    var failure =
        ui(() ->
            assertThrows(
                IllegalStateException.class,
                () -> edits.oneUndoStep("example.tool", completeProposal())));
    assertTrue(failure.getMessage().contains("closed"));
    assertOriginalFiles();
  }

  @Test
  void reopeningTheSameToolDuringPreparationRefusesItsEarlierEdit() throws Exception {
    var recording =
        new RecordedServe(
            Path.of(System.getProperty("studio.root"))
                .resolve("fixtures/test-extension/recordings/api-tool-activation"));
    var start = new WorkspaceEdit.Position(0, 0);
    var members = new WorkspaceClient(recording).members("piece.ae", start).join();
    var model = DemoSite.openLocal(site);
    var server = languageWithOpenDesign(model.lsp());
    var panel =
        ui(() ->
            new EditorPanel(
                model, ignored -> {}, ignored -> null, new SessionOperations(), server));
    var path = Path.of("first.ae");
    try (var tools = ui(() -> new ToolPanelHarness(recording))) {
      SwingUtilities.invokeAndWait(() -> panel.open(path));
      until(() ->
          ui(() -> path.equals(panel.currentFile()) && !panel.isBusy() && !tools.panel.loading()));
      var outcome = new CompletableFuture<String>();
      var module =
          ui(() ->
              new ExtensionEdits(
                  "fixture.test",
                  site,
                  server,
                  panel,
                  view.proposals(),
                  (edit, done) ->
                      panel.applyWorkspaceEdit(
                          edit,
                          result -> {
                            done.accept(result);
                            outcome.complete(panel.currentText());
                          }),
                  id -> tools.panel.activeToolOwnership("fixture.test", id),
                  notice -> outcome.complete(notice.message())));
      try {
        SwingUtilities.invokeAndWait(() -> {
          tools.panel.select(
              InspectorTestHooks.memberSelection(
                  new WorkspaceClient.ElementTarget("piece.ae", start), members, false));
          var action =
              tools.actions.actions().stream()
                  .filter(candidate -> candidate.name().equals("Reshape"))
                  .findFirst()
                  .orElseThrow();
          tools.run(action.id());
          assertTrue(DrawingTestHooks.ownsActiveTool(tools.panel, "fixture.test", "reshape"));
          String firstSession = tools.panel.session().session();
          module.oneUndoStep(
              "reshape",
              new Proposal(
                  "Replace text", List.of(new Replace("first.ae", "before\n", "after\n"))));
          // Delivery waits for this event to return, regardless of when preparation finishes.
          tools.run("tools.cancel");
          assertNull(tools.panel.session().tool());
          tools.run(action.id());
          assertTrue(DrawingTestHooks.ownsActiveTool(tools.panel, "fixture.test", "reshape"));
          assertEquals(
              firstSession, tools.panel.session().session(), "The replay reuses worker ids");
        });
        assertEquals(
            "The active tool changed before Studio could apply the edit.",
            outcome.get(20, TimeUnit.SECONDS));
        assertEquals("before\n", ui(panel::currentText));
        assertOriginalFiles();
      } finally {
        SwingUtilities.invokeAndWait(module::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(panel::disposeNow);
    }
  }

  private static LanguageServer languageWithOpenDesign(LanguageServer fallback) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                method.getName().equals("fileVersions")
                    ? Map.of("first.ae", 1)
                    : method.invoke(fallback, args));
  }

  @Test
  void offeringSomethingThatIsNotAJobIdIsRefusedAndChangesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        assertThrows(IllegalArgumentException.class, () -> view.proposals().offerJob("invalid")));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertOriginalFiles();
  }

  @Test
  void rejectingNamedDataRenameAndDeletionRestoresBothOriginalDocuments() throws Exception {
    var design = "block one { source = \"old.bin\" other = \"remove.bin\" }\n";
    write("first.ae", design);
    write("data/old.bin", "old data");
    write("data/remove.bin", "remove data");
    SwingUtilities.invokeAndWait(() ->
        edits.review(
            new Proposal(
                "Data changes",
                List.of(
                    new Replace("first.ae", design, "block one { source = \"renamed.bin\" }\n"),
                    new Rename("data/old.bin", "data/renamed.bin", false),
                    new Delete("data/remove.bin", "remove data")))));
    until(() -> ui(() -> proposals(view.proposals()).review()) != null);
    assertEquals("old data", read("data/renamed.bin"));
    assertFalse(Files.exists(site.resolve("data/remove.bin")));
    step(ReviewTestHooks.REJECT);
    assertEquals(design, read("first.ae"));
    assertEquals("old data", read("data/old.bin"));
    assertEquals("remove data", read("data/remove.bin"));
    assertFalse(Files.exists(site.resolve("data/renamed.bin")));
  }

  private void step(String command) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(command));
    until(() -> !ui(() -> proposals(view.proposals()).busy()));
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private static void until(Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (!condition.holds()) {
      SwingUtilities.invokeAndWait(() -> {});
      if (System.nanoTime() > deadline)
        throw new AssertionError("Timed out waiting for edit result.");
      Thread.sleep(5);
    }
  }

  private static <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    return result.get();
  }
}
