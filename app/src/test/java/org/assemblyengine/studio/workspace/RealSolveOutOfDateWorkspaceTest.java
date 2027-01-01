package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Solve everything out of date in a real window against the pinned engine: the command runs
/// through `ae solve --stale`, each result is bound to its element through `ae serve`, Accept saves
/// the set, and a second run finds nothing. Cancel solve and closing the workspace stop a running
/// solve with its worker, and the status bar follows the run's events while it runs.
class RealSolveOutOfDateWorkspaceTest {
  private static final String SOLVE = "solve.out-of-date";
  private static final String ACCEPT = "proposal.accept";
  private static final String UPPER =
      "\nearthwork upper {\n  areas = [\n    { box = { min = [11, -64, 11] max = [14, -56, 15] } }\n"
          + "  ]\n  replant = none\n}\n";

  @TempDir Path temporary;
  private WorkspaceView view;
  private DemoSite model;
  private LanguageServerSession engine;

  @AfterEach
  void dispose() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  // Plants: a binding that names the element's kind members instead of asking ae serve leaves
  // the set unacceptable; accepting only the first result of the set leaves upper unsolved, so
  // the second run is not empty.
  @Test
  void anEditedEarthworksSiteIsSolvedAcceptedAndASecondRunChangesNothing() throws Exception {
    var fixture = EarthworksSite.copyRequiredTo(temporary.resolve("site"));
    var site = fixture.site();
    var ae = fixture.engine();
    // An earthwork with no solved file lowers to nothing and is never out of date, so upper is
    // added and solved first, as the builder would have done. Each earthwork's solve depends on
    // the others in the site, so grade is solved again for upper before upper can be solved.
    Files.writeString(site.resolve("upper.ae"), UPPER.strip() + "\n");
    var pins = pins(site);
    WorldServeFixture.convert(ae, site);
    var world = WorldServeFixture.scope(ae, site).inspection();
    solveAndAccept(ae, world, "grade");
    solveAndAccept(ae, world, "upper");
    open(DemoSite.openWorld(world), ae, pins, "earthworks", "bay.upper");
    byte[] grade = Files.readAllBytes(site.resolve("bay/data/solved/grade.solved"));
    byte[] upper = Files.readAllBytes(site.resolve("bay/data/solved/upper.solved"));

    // The builder edits both earthworks in the editor, saves, and closes each file.
    edit(site, "bay/grade.ae", "level = -60", "level = -61");
    edit(site, "bay/upper.ae", "max = [14, -56, 15]", "max = [14, -56, 14]");
    until(
        "the engine sees both edits",
        () ->
            engine.diagnostics().stream()
                    .filter(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed())
                    .count()
                == 2);

    runWhenAvailable(SOLVE);
    var preview = listed(2);
    assertEquals(List.of("bay.grade", "bay.upper"), preview.elements().stream().sorted().toList());
    assertEquals(2, preview.reasons().size(), preview.toString());
    assertTrue(
        preview.command().startsWith("ae --json solve --stale --assembly bay --snapshot "),
        preview.command());
    assertTrue(preview.command().contains(" --registry "), preview.command());
    assertArrayEquals(grade, Files.readAllBytes(site.resolve("bay/data/solved/grade.solved")));
    assertNull(staleCommand(), "the preview runs nothing");
    SolvePreviewSteps.start(view);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    var review = paneText();
    assertTrue(review.contains("Solves of 2 elements"), review);
    assertEquals(List.of("1. bay.grade", "2. bay.upper"), setElements(), review);
    assertEquals(
        setElements().stream().map(row -> row.substring(row.indexOf(' ') + 1)).toList(),
        preview.elements(),
        "the preview showed the order the run reports");
    assertArrayEquals(grade, Files.readAllBytes(site.resolve("bay/data/solved/grade.solved")));
    assertArrayEquals(upper, Files.readAllBytes(site.resolve("bay/data/solved/upper.solved")));

    runWhenAvailable(ACCEPT);
    until("accept the set", () -> statusText().contains("Solve accepted."));
    assertFalse(
        java.util.Arrays.equals(
            grade, Files.readAllBytes(site.resolve("bay/data/solved/grade.solved"))),
        "grade was solved again for its new level");
    assertFalse(
        java.util.Arrays.equals(
            upper, Files.readAllBytes(site.resolve("bay/data/solved/upper.solved"))),
        "upper was solved again for its new area");
    var accepted = files(site);

    until(
        "list nothing out of date",
        () ->
            engine.diagnostics().stream()
                .noneMatch(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed()));
    startSolve();
    until(
        "find nothing out of date",
        () -> statusText().contains("Nothing is out of date. No files changed."));
    assertEquals(accepted, files(site));
  }

  // Plants: sending the version of an open tab to the Engine, which these offers can't name. Accept
  // then refuses every set while a design is open.
  @Test
  void aSetIsAcceptedWhileTheDesignsItSolvesAreOpen() throws Exception {
    var site = openWorldLinks("test_link b {\n  from = a\n}\n\ntest_link a {}\n", "b");
    var second = "bay/more.ae";
    Files.writeString(site.resolve(second), "test_link d {\n  from = b\n}\n");
    until("list d", () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.d")));
    editAndKeepOpen(site, second, "from = b", "from = a");
    editAndKeepOpen(site, "bay/links.ae", "test_link a {}", "test_link a {\n}");
    solveAndAcceptSet(List.of("bay.a", "bay.b", "bay.d"));
    for (var element : List.of("a", "b", "d"))
      assertTrue(Files.isRegularFile(site.resolve("bay/data/solved/" + element + ".solution")));

    editAndKeepOpen(site, second, "from = a", "from = b");
    solveAndAcceptSet(List.of("bay.d"));
    for (var file : List.of("bay/links.ae", second))
      assertTrue(edt(() -> view.editorPanel().hasTab(Path.of(file))), file);
  }

  // Plants: leaving Accept on offer after a design of the set has new text in its tab.
  @Test
  void acceptIsWithdrawnOnceADesignOfTheSetHasUnsavedText() throws Exception {
    var site = openWorldLinks("test_link b {\n  from = a\n}\n\ntest_link a {}\n", "b");
    editAndKeepOpen(site, "bay/links.ae", "test_link a {}", "test_link a {\n}");
    runWhenAvailable(SOLVE);
    listed(2);
    SolvePreviewSteps.start(view);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    type("bay/links.ae", "from = a", "from = a\n  hold = 1");
    until("withdraw Accept", () -> reason(ACCEPT) != null);
    assertFalse(Files.exists(site.resolve("bay/data/solved/a.solution")));
  }

  private void solveAndAcceptSet(List<String> elements) throws Exception {
    until(
        "list what is out of date",
        () ->
            engine.diagnostics().stream()
                    .filter(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed())
                    .count()
                == elements.size());
    runWhenAvailable(SOLVE);
    assertEquals(elements, listed(elements.size()).elements().stream().sorted().toList());
    SolvePreviewSteps.start(view);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    runWhenAvailable(ACCEPT);
    until("finish accepting", () -> !busy() && reason(ACCEPT) != null);
    var said = statusText() + paneText();
    assertTrue(said.contains("Solve accepted."), said);
  }

  // Plants: a binding that reads its solved member names from the kind rather than ae serve
  // binds solution under the wrong name, and Accept refuses the set; a preview in the order of the
  // engine's findings, which names c first.
  @Test
  void aChainOfLinksIsSolvedThroughTheWorkspaceInOrder() throws Exception {
    var site =
        openWorldLinks(
            "test_link c {\n  from = b\n}\n\ntest_link a {}\n\ntest_link b {\n  from = a\n}\n",
            "c");
    until(
        "list the chain",
        () ->
            engine.diagnostics().stream()
                    .filter(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed())
                    .count()
                == 3);
    runWhenAvailable(SOLVE);
    var preview = listed(3);
    assertEquals(List.of("bay.a", "bay.b", "bay.c"), preview.elements());
    assertTrue(preview.command().contains("--assembly bay"), preview.command());
    SolvePreviewSteps.start(view);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    var review = paneText();
    assertTrue(
        review.indexOf("Linked a") < review.indexOf("Linked b")
            && review.indexOf("Linked b") < review.indexOf("Linked c"),
        review);
    runWhenAvailable(ACCEPT);
    until("accept the set", () -> statusText().contains("Solve accepted."));
    for (var element : List.of("a", "b", "c"))
      assertTrue(Files.isRegularFile(site.resolve("bay/data/solved/" + element + ".solution")));
    startSolve();
    until(
        "find nothing out of date",
        () -> statusText().contains("Nothing is out of date. No files changed."));

    edit(site, "bay/links.ae", "from = b", "from = a");
    until(
        "the edit makes c stale",
        () ->
            engine.diagnostics().stream()
                .anyMatch(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed()));
    runWhenAvailable(SOLVE);
    assertEquals(List.of("bay.c"), listed(1).elements());
    SolvePreviewSteps.start(view);
    until("review the new solution", () -> reason(ACCEPT) == null && !busy());
    assertTrue(paneText().contains("Linked c"), paneText());
  }

  @Test
  void aSelectionPublishedWhileThePreviewClosesCannotChangeTheConfirmedCommand() throws Exception {
    openWorldLinks("test_link a {}\n", "a");
    until("offer the solve", () -> reason(SOLVE) == null);
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    var launched = new AtomicReference<String>();
    var bindings = new CommandBindings();
    var onClose = new AtomicReference<Runnable>(() -> {});
    // Use the live session with a separate preview so closing the card can deterministically
    // publish the next selection before the solve callback runs.
    var preview =
        edt(() ->
            new SolvePreview(
                new JPanel(), () -> false, listener -> () -> {}, () -> onClose.get().run()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        proposals(view.proposals())
            .staleSolveForTest(invocation -> {
              launched.set(StaleSolve.shown(invocation));
              return new StaleSolveEvents.ReviewSet(List.of());
            });
        var commands =
            new SolveCommands(
                model,
                null,
                new SolveAvailability(
                    engine,
                    null,
                    null,
                    null,
                    () -> null,
                    () -> ExtensionWorkspace.SolveEngine.READY,
                    () -> null,
                    () -> false),
                () -> null,
                WorkspaceEngine.fixed(Engine.of(ae)),
                view.proposals(),
                new StatusBar(),
                null,
                preview,
                new SolveOrder(model.lsp(), preview::refresh),
                () -> null);
        commands.bind(bindings);
        assertNull(bindings.dispatch(SOLVE, null, null));
      });
      var shown =
          ui(() -> SolvePreviewSteps.command(SolvePreviewSteps.showing(preview).orElseThrow()));
      assertTrue(shown.contains("--snapshot "), shown);
      onClose.set(() ->
          engine
              .setContext(LanguageContext.Change.CLEAR, LanguageContext.Change.KEEP)
              .orTimeout(10, TimeUnit.SECONDS)
              .join());
      SolvePreviewSteps.start(preview);
      until("hand the command to review", () -> launched.get() != null);
      assertEquals(shown, launched.get());
    } finally {
      SwingUtilities.invokeAndWait(preview::dispose);
    }
  }

  @Test
  void aSecondAssemblyDisablesTheSolveBeforeLaunch() throws Exception {
    var site = openWorldLinks("test_link a {}\n", "a");
    until("offer the solve", () -> reason(SOLVE) == null);
    var other = Files.createDirectory(site.resolve("pier"));
    Files.copy(site.resolve("bay/assembly.ae"), other.resolve("assembly.ae"));
    var refusal = reason(SOLVE);
    assertNotNull(refusal);
    assertTrue(refusal.contains("assembly"), refusal);
    SwingUtilities.invokeAndWait(() -> view.run(SOLVE));
    assertNull(staleCommand());
    assertTrue(ui(() -> SolvePreviewSteps.showing(view).isEmpty()));
  }

  @Test
  void pendingPublicationDisablesTheSolveBeforeLaunch() throws Exception {
    var site = openWorldLinks("test_link a {}\n", "a");
    until("offer the solve", () -> reason(SOLVE) == null);
    Files.createFile(site.resolve(".ae-world/.publish-pending"));
    var refusal = reason(SOLVE);
    assertNotNull(refusal);
    assertTrue(refusal.contains("pending"), refusal);
    SwingUtilities.invokeAndWait(() -> view.run(SOLVE));
    assertNull(staleCommand());
    assertTrue(ui(() -> SolvePreviewSteps.showing(view).isEmpty()));
  }

  @Test
  void theWorldPreviewShowsTheExactCommandThatRuns() throws Exception {
    openWorldLinks("test_link a {\n  hold = 60\n}\n", "a");
    runWhenAvailable(SOLVE);
    var command = listed(1).command();
    SolvePreviewSteps.start(view);
    until("start the worker", () -> statusText().contains("1 of 60 done."));
    try {
      var process = staleRun().getFirst();
      // The runtime launcher may replace itself with Java, which has its own options.
      var args = List.of(process.info().arguments().orElseThrow());
      assertEquals(
          command, "ae " + String.join(" ", args.subList(args.indexOf("--json"), args.size())));
    } finally {
      SwingUtilities.invokeAndWait(() -> view.run("solve.cancel"));
    }
    until("stop the worker", () -> !busy());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void openedDesignCanBeSolvedAndAcceptedWithoutTyping(boolean addedAfterInspection)
      throws Exception {
    var source = "test_link a {\n  guard = { min = [10, 4, 2] max = [14, 6, 5] }\n}\n";
    var site =
        openWorldLinks(
            addedAfterInspection ? "test_link b {}\n" : source, addedAfterInspection ? "b" : "a");
    var file = Path.of(addedAfterInspection ? "bay/other.ae" : "bay/links.ae");
    if (addedAfterInspection) {
      Files.writeString(site.resolve("bay/extra.ae"), "test_link c {}\n");
      Files.writeString(site.resolve(file), source);
    }
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    until(
        "open the saved design",
        () -> ui(() -> file.equals(editor.currentFile()) && !editor.opening()));
    until(
        "publish the declaration",
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.a")));
    assertTrue(edt(editor::currentIsDesignFile));
    assertNull(edt(editor::currentReadOnlyReason));
    assertEquals(source, edt(() -> editor.editBuffer(file).orElseThrow().text()));
    assertTrue(edt(editor::solveBuffers).containsKey(file.toString()));
    until("select the declaration", () -> ui(() -> "bay.a".equals(view.selectedElementForTest())));
    until("show the design in the world tree", () -> reason("file.show-in-site-tree") == null);
    if (addedAfterInspection)
      until("list both new designs", () -> model.designFiles().contains(Path.of("bay/extra.ae")));
    var job = new AtomicReference<Jobs.OwnedJob>();
    until("read the selected element", () -> ui(() -> !view.extensionHost().solveElementLoading()));
    SwingUtilities.invokeAndWait(() -> {
      var module = view.extensionSession().loadedModules().getFirst().context();
      var selected = module.selection().current();
      assertEquals("a", selected.elements().getFirst().id());
      assertEquals(
          file.getFileName().toString(), selected.elements().getFirst().file().orElseThrow());
      module.action(
          new Contributions.Action(
              "solve-a",
              "Solve a",
              "Propose a protection.",
              Optional.empty(),
              Optional.empty(),
              Optional::empty,
              () -> job.set(module.jobs().start(Jobs.Request.forElement("link", "a")))));
      module.publishSolveStatus(
          Optional.of(
              new Contributions.SolveStatus(
                  "a",
                  Contributions.SolveStanding.NEEDS_SOLVE,
                  Optional.of("solve-a"),
                  Optional.empty(),
                  Optional.empty())));
      module.refreshActionAvailability();
    });
    var solve = edt(() -> (JButton) named(view, "workspaceSolve"));
    until(
        "offer Solve for the selected declaration",
        () ->
            ui(() ->
                solve.isEnabled()
                    && "extension.fixture.test.action.solve-a"
                        .equals(solve.getClientProperty("studio.actionId"))));
    SwingUtilities.invokeAndWait(() -> solve.doClick(0));
    until("start the module solve", () -> job.get() != null);
    SolvePreviewSteps.start(view);
    until("solve", () -> ui(() -> job.get().current().state()).equals("done"));
    until("review the result", () -> reason(ACCEPT) == null && !busy());
    assertEquals(source, Files.readString(site.resolve(file)));
    runWhenAvailable(ACCEPT);
    // Accept writes the design after the solution, so the solution's file is not the end of it.
    until("accept the solution", () -> statusText().contains("Solve accepted."));
    assertTrue(Files.exists(site.resolve("bay/data/solved/a.solution")));
    assertTrue(Files.readString(site.resolve(file)).contains("protection a_guard {"));
  }

  @Test
  void refreshingAfterAnExternalRenameWithdrawsTheOpenDesignButKeepsItsText() throws Exception {
    var source = "test_link a {}\n";
    var site = openWorldLinks(source, "a");
    var file = Path.of("bay/links.ae");
    var moved = Path.of("bay/renamed.ae");
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    until(
        "open the design", () -> ui(() -> file.equals(editor.currentFile()) && !editor.opening()));
    assertTrue(engine.fileVersions().containsKey("bay/links.ae"));
    Files.move(site.resolve(file), site.resolve(moved));
    runWhenAvailable("file.refresh-site");
    until(
        "withdraw the missing file",
        () ->
            !engine.fileVersions().containsKey("bay/links.ae")
                && reason("file.show-in-site-tree") != null
                && model.designFiles().contains(moved));
    assertFalse(model.designFiles().contains(file));
    assertFalse(edt(editor::solveBuffers).containsKey("bay/links.ae"));
    assertEquals(source, edt(editor::currentText));
    SwingUtilities.invokeAndWait(() -> editor.open(moved));
    until("serve the renamed design", () -> engine.fileVersions().containsKey("bay/renamed.ae"));
    assertTrue(edt(editor::solveBuffers).containsKey("bay/renamed.ae"));
  }

  private Path openWorldLinks(String links, String element) throws Exception {
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assertTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var site = LinkSite.create(temporary.resolve("links"), links);
    openWorld(site, ae, "fixture.test", element);
    return site;
  }

  private void openWorld(Path site, Path ae, String component, String element) throws Exception {
    var pins = pins(site);
    WorldServeFixture.convert(ae, site);
    open(
        DemoSite.openWorld(WorldServeFixture.scope(ae, site).inspection()),
        ae,
        pins,
        component,
        element == null ? null : "bay." + element);
  }

  // Plants: the preview keeps the order it was opened with while the design moves under it; one
  // opened again shows the last answer instead of asking.
  @Test
  void aDesignChangedUnderThePreviewIsAskedAboutAgain() throws Exception {
    var site = openWorldLinks("test_link b {\n  from = a\n}\n\ntest_link a {}\n", "b");
    runWhenAvailable(SOLVE);
    assertEquals(List.of("bay.a", "bay.b"), listed(2).elements());
    Files.writeString(
        site.resolve("bay/links.ae"),
        "test_link c {\n  from = b\n}\n\ntest_link b {\n  from = a\n}\n\ntest_link a {}\n");
    assertEquals(List.of("bay.a", "bay.b", "bay.c"), listed(3).elements());

    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("bay/links.ae"), 1, 1));
    // Another file's tab may be there first, and the edit must not go into it.
    until(
        "type a link into links.ae",
        () ->
            ui(() -> {
              var source = ExtensionUiFixture.currentEditor(view.editorPanel());
              if (source == null
                  || !view.editorPanel().hasTab(Path.of("bay/links.ae"))
                  || !source.getText().contains("test_link c {")) return false;
              source.insert("test_link d {\n  from = c\n}\n\n", 0);
              return true;
            }));
    assertEquals(List.of("bay.a", "bay.b", "bay.c", "bay.d"), listed(4).elements());

    SolvePreviewSteps.close(view);
    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    until("save", () -> !ui(() -> view.editorPanel().dirty()));
    until("see the saved file", () -> reason(SOLVE) == null);
    runWhenAvailable(SOLVE);
    assertEquals(List.of("bay.a", "bay.b", "bay.c", "bay.d"), listed(4).elements());
    SolvePreviewSteps.close(view);
    // Read on the event thread before any reply can reach it, so only a kept answer could show.
    var reopened =
        ui(() -> {
          view.run(SOLVE);
          var card = SolvePreviewSteps.showing(view).orElseThrow();
          return SolvePreviewSteps.labels(card, "solvePreviewElement");
        });
    assertEquals(List.of(), reopened, "a preview opened again asks again");
    assertEquals(List.of("bay.a", "bay.b", "bay.c", "bay.d"), listed(4).elements());
    SolvePreviewSteps.close(view);
  }

  // Plant: a cycle is listed as a run that can start.
  @Test
  void aCycleShowsTheEnginesFindingAndTheSolveCannotStart() throws Exception {
    openWorldLinks("test_link a {\n  from = b\n}\n\ntest_link b {\n  from = a\n}\n", "b");
    runWhenAvailable(SOLVE);
    until(
        "show what stops the run",
        () ->
            ui(() ->
                !SolvePreviewSteps.showing(view).map(card -> said(card)).orElse("").isEmpty()));
    assertEquals(List.of(), preview().elements());
    var shown = ui(() -> said(SolvePreviewSteps.showing(view).orElseThrow()));
    assertTrue(shown.contains("cycle"), shown);
    assertTrue(enterLeavesTheCard(), "Solve is blocked");
    assertNull(staleCommand(), "nothing runs");
  }

  // Plants: an edit that keeps the design from binding leaves the older design's elements listed
  // with Solve on, under the open card or once it is opened again; the card keeps the errors after
  // they are fixed.
  @Test
  void aDesignThatStopsBindingShowsItsErrorsUntilItBindsAgain() throws Exception {
    var links = "test_link b {\n  from = a\n}\n\ntest_link a {}\n";
    var site = openWorldLinks(links, "b");
    runWhenAvailable(SOLVE);
    assertEquals(List.of("bay.a", "bay.b"), listed(2).elements());

    Files.writeString(site.resolve("bay/links.ae"), links + "\ntest_link b {}\n");
    assertEquals(List.of(), showsErrors("More than one block is named").elements());
    assertTrue(enterLeavesTheCard(), "Solve is blocked");
    assertNull(staleCommand(), "nothing runs");

    Files.writeString(site.resolve("bay/links.ae"), links);
    assertEquals(List.of("bay.a", "bay.b"), listed(2).elements());
    SolvePreviewSteps.close(view);

    // A saved edit with a new element and a brace left open.
    Files.writeString(site.resolve("bay/links.ae"), links + "\ntest_link c {\n  from = b\n");
    until(
        "see the file fail to bind",
        () ->
            engine.completedDesignCheck().isPresent()
                && !engine.completedDesignCheck().orElseThrow().bound()
                && reason(SOLVE) == null);
    runWhenAvailable(SOLVE);
    assertEquals(List.of(), showsErrors("AE1001").elements());
    assertTrue(enterLeavesTheCard(), "Solve is blocked");
  }

  // Plant: a site that never bound is asked for its order, which the engine refuses as if the site
  // had changed under the question.
  @Test
  void aSiteThatHasNeverBoundShowsItsErrorsAndTheSolveCannotStart() throws Exception {
    openWorldLinks("test_link b {\n  from = a\n", null);
    runWhenAvailable(SOLVE);
    assertEquals(List.of(), showsErrors("AE1001").elements());
    assertTrue(enterLeavesTheCard(), "Solve is blocked");
    assertNull(staleCommand(), "nothing runs");
  }

  // Plants: a module solve that reaches the engine before the builder answers, and a shown
  // command the engine's own command line would refuse.
  @Test
  void aModulesSolveOfOneElementShowsACommandTheEngineAcceptsAndWaitsForEnter() throws Exception {
    var site = openWorldLinks("test_link a {}\n", "a");
    var job = startModuleSolve("link", "a");
    until("show the preview", () -> ui(() -> SolvePreviewSteps.showing(view).isPresent()));
    var preview = preview();
    assertEquals(List.of("bay.a"), preview.elements());
    assertTrue(
        preview.command().startsWith("ae solve bay.a --component fixture.test --solver link "),
        preview.command());
    assertEquals("pending", ui(() -> job.current().state()));
    assertEquals(List.of(), jobs(site), "nothing runs before Enter");

    SolvePreviewSteps.close(view);
    assertEquals("cancelled", ui(() -> job.current().state()));
    assertEquals(List.of(), jobs(site), "Esc runs nothing");

    var accepted = startModuleSolve("link", "a");
    SolvePreviewSteps.start(view);
    until("solve a", () -> ui(() -> accepted.current().state()).equals("done"));

    var words = new java.util.ArrayList<>(List.of(preview.command().split(" ")));
    words.set(0, LinkSite.runtime().resolve("ae").toAbsolutePath().normalize().toString());
    var process =
        new ProcessBuilder(words)
            .directory(site.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      assertTrue(process.waitFor(180, TimeUnit.SECONDS));
    } finally {
      process.destroyForcibly();
    }
    assertEquals(0, process.exitValue(), preview.command());
  }

  // Plants: a solve.cancel that only cancels the wait for the design check leaves the run going;
  // progress read only when the run ends never shows the step.
  @Test
  void cancelSolveStopsTheRunningSolveAfterShowingItsProgress() throws Exception {
    var site = openWorldLinks("test_link a {\n  hold = 60\n}\n", "a");
    assertEquals("No solve is running or waiting for the design check.", reason("solve.cancel"));
    startSolve();
    until(
        "show the run's progress",
        () -> statusText().contains("Solving bay.a (element 1). 1 of 60 done."));
    var running = staleRun();
    assertNull(reason("solve.cancel"));
    SwingUtilities.invokeAndWait(() -> view.run("solve.cancel"));
    until(
        "say the run was cancelled",
        () ->
            statusText()
                .contains(
                    "Solve cancelled. No files changed. The unfinished solve of bay.a stays in .ae-world/jobs."));
    for (var process : running)
      assertNotNull(process.onExit().get(10, TimeUnit.SECONDS), process.info().toString());
    assertNotNull(reason(ACCEPT), "a cancelled run opens no review");
    assertFalse(Files.exists(site.resolve("bay/data/solved/a.solution")));
    assertEquals("No solve is running or waiting for the design check.", reason("solve.cancel"));
  }

  // Plant: a close that neither cancels the run nor interrupts the thread waiting on it keeps the
  // command and its worker solving. Either one alone stops it, through the runner's same stop.
  @Test
  void closingTheWorkspaceStopsTheRunningSolve() throws Exception {
    openWorldLinks("test_link a {\n  hold = 60\n}\n", "a");
    startSolve();
    until("show the run's progress", () -> statusText().contains("1 of 60 done."));
    var running = staleRun();
    SwingUtilities.invokeAndWait(view::dispose);
    view = null;
    for (var process : running)
      assertNotNull(process.onExit().get(10, TimeUnit.SECONDS), process.info().toString());
  }

  // Plants: the engine hears of a followed link's file only after it is asked to solve, so the
  // result holds the digest of the link as it was.
  @Test
  void aSingleSolveReadsAFollowedLinkSavedOutsideJustBeforeIt() throws Exception {
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assertTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var site = LinkSite.create(temporary.resolve("links"), "test_link a {\n  from = b\n}\n");
    Files.writeString(site.resolve("other.ae"), "test_link b {}\n");
    openWorld(site, ae, "fixture.test", "b");
    var other = site.resolve("bay/other.ae");
    var solved = site.resolve("bay/data/solved/a.solution");
    acceptJob(startModuleSolve("link", "a"));
    until("write the first result", () -> Files.exists(solved));
    var before = Files.readAllBytes(solved);
    Thread.sleep(6000);

    // Asked at once, without the card, so that nothing gives the watcher time to tell the engine.
    var jobs = new JobClient(ServeChannel.over(engine));
    Files.writeString(other, "test_link b {\n  hold = 1\n}\n");
    var start =
        jobs.startForReview(
                "fixture.test",
                "link",
                new Target("bay/links.ae", new WorkspaceEdit.Position(0, 0), Optional.empty()))
            .get(60, TimeUnit.SECONDS);
    var job = start.started().job();
    SwingUtilities.invokeAndWait(() ->
        view.proposals().jobStarted(job, "fixture.test", start.binding(), start.requestedAt()));
    until("offer the result", () -> ui(() -> view.unavailableReason("job.preview-result") == null));
    acceptOffered(suggested -> Optional.of(job));

    until("write the second result", () -> !Arrays.equals(before, Files.readAllBytes(solved)));
  }

  /// Starts the previewed solve and accepts its result.
  private void acceptJob(Jobs.OwnedJob job) throws Exception {
    until("show the preview", () -> ui(() -> SolvePreviewSteps.showing(view).isPresent()));
    SolvePreviewSteps.start(view);
    until("solve", () -> ui(() -> job.current().state()).equals("done"));
    until("offer the result", () -> ui(() -> view.unavailableReason("job.preview-result") == null));
    acceptOffered(Optional::of);
  }

  private void acceptOffered(Function<String, Optional<String>> choice) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals()).jobChoiceForTest(choice::apply);
      view.run("job.preview-result");
    });
    until("open the review", () -> ui(() -> view.proposals().isOpen()));
    Thread.sleep(6000);
    assertEquals(null, ui(() -> view.unavailableReason("proposal.accept")));
    SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
    until("close the review", () -> ui(() -> !view.proposals().isOpen()));
  }

  // ---- helpers ----

  private static Map<String, Object> pins(Path site) throws Exception {
    return Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
  }

  private void open(
      DemoSite model, Path ae, Map<String, Object> pins, String component, String element)
      throws Exception {
    this.model = model;
    var site = model.root();
    engine = (LanguageServerSession) model.lsp();
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get(component)).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    until(
        "start the engine",
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED);
    engine
        .setContext(
            LanguageContext.Change.select(LinkSite.SNAPSHOT.substring(0, 12)),
            LanguageContext.Change.select(LinkSite.REGISTRY.substring(0, 12)))
        .get(60, TimeUnit.SECONDS);
    if (element == null)
      until(
          "finish the first check",
          () -> engine.completedDesignCheck().isPresent() && !engine.checkingDesign());
    else
      until(
          "publish " + element,
          () ->
              engine.elements().stream().anyMatch(e -> e.name().equals(element))
                  && engine.retainedTarget(element).isPresent());
  }

  /// The solve jobs the engine has written for the site. `ae serve` keeps a directory of its own
  /// there from the start, which is not a job.
  private static List<Path> jobs(Path site) throws Exception {
    var directory = site.resolve(".ae-world/jobs");
    if (!Files.isDirectory(directory)) return List.of();
    try (var entries = Files.list(directory)) {
      return entries.filter(e -> !e.getFileName().toString().startsWith("serve-")).toList();
    }
  }

  private Jobs.OwnedJob startModuleSolve(String solver, String element) throws Exception {
    return ui(() ->
        view.extensionSession()
            .loadedModules()
            .getFirst()
            .context()
            .jobs()
            .start(Jobs.Request.forElement(solver, element)));
  }

  /// Asks for the solve and answers the preview with Enter.
  private void startSolve() throws Exception {
    runWhenAvailable(SOLVE);
    SolvePreviewSteps.start(view);
  }

  /// The preview once the engine has listed `count` elements in it. The card is read once, since a
  /// check that begins empties it again at any moment.
  private Preview listed(int count) throws Exception {
    var shown = new AtomicReference<Preview>();
    until(
        "list " + count + " elements",
        () -> {
          shown.set(preview());
          return shown.get().elements().size() == count;
        });
    return shown.get();
  }

  /// The preview once it shows errors of the design that include `said`, with Solve blocked for
  /// them.
  private Preview showsErrors(String said) throws Exception {
    var shown = new AtomicReference<Preview>();
    until(
        "show the errors saying " + said,
        () ->
            ui(() -> {
              var card = SolvePreviewSteps.showing(view).orElse(null);
              if (card == null) return false;
              var reason = SolvePreviewSteps.find(card, "solvePreviewReason");
              var words = new ArrayList<String>(SolvePreviewSteps.labels(card, null));
              words.add(said(card));
              if (!((javax.swing.text.JTextComponent) reason)
                      .getText()
                      .equals("The design has errors to fix.")
                  || words.stream().noneMatch(w -> w.contains(said))) return false;
              shown.set(read(card));
              return true;
            }));
    return shown.get();
  }

  /// Presses Enter once and says whether the card stayed.
  private boolean enterLeavesTheCard() throws Exception {
    return ui(() -> {
      var card = SolvePreviewSteps.showing(view).orElseThrow();
      SolvePreviewSteps.press(card, KeyEvent.VK_ENTER);
      return card.isVisible();
    });
  }

  /// What the card says the engine would refuse with.
  private static String said(Component card) {
    var finding = SolvePreviewSteps.find(card, "solvePreviewFinding");
    return finding instanceof javax.swing.text.JTextComponent text ? text.getText() : "";
  }

  private record Preview(List<String> elements, List<String> reasons, String command) {}

  private Preview preview() throws Exception {
    return ui(() -> read(SolvePreviewSteps.showing(view).orElseThrow()));
  }

  private static Preview read(Component card) {
    return new Preview(
        SolvePreviewSteps.labels(card, "solvePreviewElement"),
        SolvePreviewSteps.labels(card, "solvePreviewElementReason"),
        SolvePreviewSteps.command(card));
  }

  private static ProcessHandle staleCommand() {
    return ProcessHandle.current()
        .descendants()
        .filter(p -> p.info().commandLine().orElse("").contains("--stale"))
        .findFirst()
        .orElse(null);
  }

  /// The running `ae solve --stale` command and everything it started.
  private static List<ProcessHandle> staleRun() {
    var command =
        ProcessHandle.current()
            .descendants()
            .filter(p -> p.info().commandLine().orElse("").contains("--stale"))
            .toList();
    assertEquals(1, command.size(), "one solve command runs");
    var all = new java.util.ArrayList<>(command);
    all.addAll(command.getFirst().descendants().toList());
    assertTrue(all.size() >= 2, "the command and its worker: " + all);
    return all;
  }

  /// Opens a design file, makes one edit, saves it and closes it, as Accept needs.
  private void edit(Path site, String file, String from, String to) throws Exception {
    editAndKeepOpen(site, file, from, to);
    SwingUtilities.invokeAndWait(() -> view.run("file.close-tab"));
    until("close " + file, () -> !ui(() -> view.editorPanel().hasTab(Path.of(file))));
  }

  private void editAndKeepOpen(Path site, String file, String from, String to) throws Exception {
    type(file, from, to);
    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    until(
        "save " + file,
        () ->
            Files.readString(site.resolve(file)).contains(to)
                && !ui(() -> view.editorPanel().dirty()));
  }

  /// Opens `file` and changes its text in the editor, without saving.
  private void type(String file, String from, String to) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of(file), 1, 1));
    until(
        "open " + file,
        () ->
            ui(() -> {
              var source = ExtensionUiFixture.currentEditor(view.editorPanel());
              return source != null
                  && view.editorPanel().hasTab(Path.of(file))
                  && source.getText().contains(from);
            }));
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(from);
      source.replaceRange(to, at, at + from.length());
    });
  }

  /// Solves one element with the real command and accepts its result with Studio's acceptance.
  private void solveAndAccept(Path ae, WorldInspection.World world, String element)
      throws Exception {
    var site = world.format().root();
    var process =
        new ProcessBuilder(
                ae.toString(),
                "--json",
                "solve",
                "bay." + element,
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                "--snapshot",
                LinkSite.SNAPSHOT.substring(0, 8),
                "--registry",
                LinkSite.REGISTRY.substring(0, 8))
            .directory(site.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    String output;
    try {
      output = new String(process.getInputStream().readAllBytes());
      assertTrue(process.waitFor(180, TimeUnit.SECONDS));
    } finally {
      process.destroyForcibly();
    }
    var last = Json.object(Json.parse(output.strip().lines().reduce((a, b) -> b).orElseThrow()));
    assertEquals("finished", last.get("event"), output);
    var result = org.assemblyengine.studio.serve.JobClient.Result.ofStandalone(last.get("result"));
    var proposal =
        org.assemblyengine.studio.proposal.Proposal.open(
            temporary.resolve("setup-" + element), world.format());
    var check =
        CheckSolve.invocation(
            Engine.of(ae),
            site,
            LinkSite.SNAPSHOT.substring(0, 8),
            LinkSite.REGISTRY.substring(0, 8));
    new org.assemblyengine.studio.proposal.SolverAcceptance(world.format())
        .accept(
            new org.assemblyengine.studio.proposal.SolverOffer.Request(
                result.job(),
                "earthworks",
                new org.assemblyengine.studio.serve.JobClient.Binding(
                    "bay/" + element + ".ae", "bay." + element, java.util.Set.of("solved")),
                result,
                null,
                check),
            new org.assemblyengine.studio.proposal.SolverAcceptance.Host() {
              public org.assemblyengine.studio.proposal.Proposal worldProposal() {
                return proposal;
              }

              public org.assemblyengine.studio.cli.Invocation checkInvocation() {
                return check;
              }

              public Map<String, org.assemblyengine.studio.proposal.SolverAcceptance.Buffer>
                  openBuffers() {
                return Map.of();
              }

              public boolean current() {
                return true;
              }

              public org.assemblyengine.studio.proposal.SolverAcceptance.Buffer buffer(Path p) {
                return null;
              }

              public String checkpoint() throws java.io.IOException {
                return proposal.checkpointBeforeSolve();
              }

              public void checkpointRolledBack(String before) throws java.io.IOException {
                proposal.checkpointRolledBack(before);
              }

              public void checkpointAccepted(
                  List<org.assemblyengine.studio.proposal.SolverOffer> accepted)
                  throws java.io.IOException {
                proposal.checkpointAcceptedSolve(accepted);
              }
            });
    assertTrue(Files.isRegularFile(site.resolve("bay/data/solved/" + element + ".solved")));
  }

  private static Map<String, String> files(Path site) throws Exception {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.filter(Files::isRegularFile).toList()) {
        var name = site.relativize(p).toString();
        if (!name.startsWith(".ae-world/jobs/"))
          state.put(name, java.util.HexFormat.of().formatHex(Files.readAllBytes(p)));
      }
    }
    return state;
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(String stage, Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (!condition.holds()) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "Timed out waiting to "
                + stage
                + ". Status: "
                + statusText()
                + ". Solve: "
                + reason(SOLVE)
                + ". Accept: "
                + reason(ACCEPT)
                + ". Diagnostics: "
                + engine.diagnostics());
      Thread.sleep(20);
    }
  }

  private <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private boolean busy() throws Exception {
    return ui(() -> proposals(view.proposals()).busy());
  }

  private String reason(String id) throws Exception {
    return view == null ? null : ui(() -> view.unavailableReason(id));
  }

  private void runWhenAvailable(String id) throws Exception {
    until(
        "run " + id,
        () ->
            ui(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }));
  }

  private String statusText() throws Exception {
    if (view == null) return "";
    return ui(() -> {
      var text = new StringBuilder();
      collect(view.statusBar(), text);
      return text.toString();
    });
  }

  private String paneText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      collect(proposals(view.proposals()).pane().component(), text);
      return text.toString();
    });
  }

  /// The elements the open review set lists, in its order.
  private List<String> setElements() throws Exception {
    return ui(() -> {
      var found = new java.util.ArrayList<String>();
      setElements(proposals(view.proposals()).pane().component(), found);
      return found;
    });
  }

  private static void setElements(Component root, List<String> found) {
    if ("reviewSetElement".equals(root.getName()) && root instanceof JLabel label)
      found.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) setElements(child, found);
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof javax.swing.text.JTextComponent area && !area.getText().isEmpty())
      text.append(area.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }
}
