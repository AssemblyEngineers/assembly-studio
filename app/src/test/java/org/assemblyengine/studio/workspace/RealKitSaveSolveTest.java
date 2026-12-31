package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import javax.swing.JTabbedPane;
import org.assemblyengine.studio.KitSolveSite;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Two elements built from one kit, against the pinned engine: painting the kit and saving it
/// leaves both to solve, the status bar names the kit, and the action beside the message solves
/// them. No window opens.
class RealKitSaveSolveTest {
  private static final Path KIT = Path.of("bay").resolve(KitSolveSite.KIT);
  // A second kit of the site, which no element here names.
  private static final Path SPARE = Path.of("bay/data/kits/spare.aekit");

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServer engine;

  @AfterEach
  void dispose() throws Exception {
    if (view != null)
      edt(() -> {
        view.dispose();
        return null;
      });
  }

  @Test
  void savingAKitNamesItAndSolveStaleSolvesBothElements() throws Exception {
    var site =
        open(
            "test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n\n"
                + "test_panel south {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    // Solved first, as the builder would have done: an element never solved is not out of date.
    until("know the site's elements", () -> engine.elements().size() == 2);
    solve();
    until("both solved", () -> pending() == 0);

    var north = site.resolve("bay/data/solved/north.solution");
    var south = site.resolve("bay/data/solved/south.solution");
    var fitted = List.of(Files.readAllBytes(north), Files.readAllBytes(south));
    var grid = openGrid(KIT);
    until("say who uses the kit", () -> titles().contains("Kit plateau_stone.aekit · 2 elements"));
    until("title the tab", () -> tabTitled(view, "Kit plateau_stone.aekit · 2 elements"));
    assertEquals("", edt(this::notice), "opening the kit changed nothing");

    edt(() -> {
      grid.chooseFill("edge");
      grid.moveTo(1, 0);
      grid.paintCell();
      return null;
    });
    until("count the painted kit", () -> pending() == 2);
    assertEquals("", edt(this::notice), "nothing is said before the save");

    var unpainted = Files.readString(site.resolve(KIT));
    edt(() -> view.kitPanes().save(grid)).get(30, TimeUnit.SECONDS);
    assertNotEquals(unpainted, Files.readString(site.resolve(KIT)));
    until("name the kit", () -> notice().equals("Saved plateau_stone.aekit · 2 elements to solve"));
    assertEquals("Solve all", edt(() -> status().actionLabel("solve.out-of-date")));
    var saved = Files.readString(site.resolve(KIT));

    edt(() -> {
      status().runAction("solve.out-of-date");
      return null;
    });
    until("list the set", () -> SolvePreviewSteps.showing(view).isPresent());
    accept();
    until("both current", () -> pending() == 0);
    assertEquals(saved, Files.readString(site.resolve(KIT)));
    assertFalse(Arrays.equals(fitted.get(0), Files.readAllBytes(north)), "north is solved again");
    assertFalse(Arrays.equals(fitted.get(1), Files.readAllBytes(south)), "south is solved again");
    assertEquals("", edt(this::notice), "the notice goes once the count falls");
  }

  @Test
  void savingAKitsTextNamesItToo() throws Exception {
    open("test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's element", () -> engine.elements().size() == 1);
    solve();
    until("solved", () -> pending() == 0);
    openGrid(KIT);
    // The count to compare with is the one answered for the opened kit, before it is typed in.
    until("say who uses the kit", () -> titles().contains("Kit plateau_stone.aekit · 1 element"));
    var panel = view.editorPanel();
    edt(() -> {
      panel.selectPath(KIT);
      var editor = ExtensionUiFixture.currentEditor(panel);
      editor.setText(editor.getText().replace("\"efffe\"", "\"eefee\""));
      return null;
    });
    until("count the typed kit", () -> pending() == 1);

    edt(() -> {
      view.run("file.save");
      return null;
    });

    until("name the kit", () -> notice().equals("Saved plateau_stone.aekit · 1 element to solve"));
  }

  @Test
  void anotherKitsUnsavedPaintingDoesNotHoldBackTheNotice() throws Exception {
    var site = open("test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's element", () -> engine.elements().size() == 1);
    solve();
    until("solved", () -> pending() == 0);
    var spare = openGrid(SPARE);
    paint(spare);
    var grid = openGrid(KIT);
    until("say who uses the kit", () -> titles().contains("Kit plateau_stone.aekit · 1 element"));
    paint(grid);
    until("count the painted kit", () -> pending() == 1);

    edt(() -> view.kitPanes().save(grid)).get(30, TimeUnit.SECONDS);

    until("name the kit", () -> notice().equals("Saved plateau_stone.aekit · 1 element to solve"));
  }

  // The engine reports nothing to solve while the kit has an error, so mending it is no news.
  @Test
  void aKitSavedBrokenAndMendedIsNotAnnouncedAgain() throws Exception {
    var site = open("test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's element", () -> engine.elements().size() == 1);
    solve();
    until("solved", () -> pending() == 0);
    openGrid(KIT);
    until("say who uses the kit", () -> titles().contains("Kit plateau_stone.aekit · 1 element"));
    type(text -> text.replace("\"efffe\"", "\"eefee\""));
    until("count the typed kit", () -> pending() == 1);
    save();
    until("name the kit", () -> notice().equals("Saved plateau_stone.aekit · 1 element to solve"));
    var sound = Files.readString(site.resolve(KIT));
    edt(() -> {
      status().message(null);
      return null;
    });

    type(text -> text.replace("version = 1", "version = "));
    until("find the error", () -> pending() == 0);
    save();
    type(text -> sound);
    until("count the mended kit", () -> pending() == 1);
    save();

    // A notice follows the member replies, so give a wrong one the time to show.
    Thread.sleep(3000);
    assertEquals("", edt(this::notice));
  }

  @Test
  void aGridOpenedOverTheKitsTextSaysWhoUsesTheKit() throws Exception {
    var site = open("test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's element", () -> engine.elements().size() == 1);
    edt(() -> {
      view.editorPanel().open(KIT, 1, 1);
      return null;
    });
    // Nothing the engine says changes once the text is open, so the pane has to ask.
    until(
        "check the opened kit",
        () -> engine.buffer(KIT).isPresent() && engine.answeredCompile().isPresent());

    openGrid(KIT);

    until("say who uses the kit", () -> titles().contains("Kit plateau_stone.aekit · 1 element"));
  }

  @Test
  void anElementThatTakesTheComponentsKitByDefaultIsCountedForIt() throws Exception {
    var site =
        open(
            "test_panel north {}\n\ntest_panel south {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's elements", () -> engine.elements().size() == 2);
    var plain = library(site);
    edt(() -> view.kitPanes().openKit(site.relativize(plain), true)).get(30, TimeUnit.SECONDS);
    until("count the default", () -> titles().contains("Kit plain.aekit · 1 element"));
  }

  @Test
  void aSolveAskedAtOnceAfterAnOutsideSaveOfTheKitReadsTheSavedText() throws Exception {
    var site = solvedNorth();
    var kit = site.resolve(KIT);
    var fresh = Files.readString(kit).replace("\"efffe\"", "\"effee\"");
    Files.writeString(kit, fresh);

    solveOneAndAccept(site.resolve("bay/data/solved/north.solution"), fresh);
  }

  /// A removal can't be judged by what is solved: the engine solves an element whose kit is gone
  /// with the text it last read, also once it has said that the file is gone.
  @Test
  void aKitMadeAgainOutsideIsKnownToASolveAskedAtOnce() throws Exception {
    var site = solvedNorth();
    var kit = site.resolve(KIT);
    var fresh = Files.readString(kit).replace("\"efffe\"", "\"effee\"");
    Files.delete(kit);
    until(
        "say that the kit is gone",
        () -> engine.diagnostics().stream().anyMatch(found -> "AE2340".equals(found.code())));

    Files.writeString(kit, fresh);
    solveOneAndAccept(site.resolve("bay/data/solved/north.solution"), fresh);
  }

  /// A site of one element, solved, with the watcher's notices of that solve over.
  private Path solvedNorth() throws Exception {
    var site = open("test_panel north {\n  kit = \"kits/plateau_stone.aekit\"\n}\n");
    until("know the site's element", () -> engine.elements().size() == 1);
    solve();
    until("solved", () -> pending() == 0);
    Thread.sleep(6000);
    return site;
  }

  private CompletableFuture<JobClient.BoundStart> askForOne() {
    var jobs = new JobClient(ServeChannel.over((LanguageServerSession) engine));
    var target = new Target("bay/panels.ae", new WorkspaceEdit.Position(0, 0), Optional.empty());
    return jobs.startForReview("fixture.kits", "panel", target);
  }

  /// Solves the one element as a module does, waits out the watcher's notice of the file that was
  /// saved, and accepts. The `panel` solver writes the bytes of the kit it read, which end the file
  /// after the job data's own header.
  private void solveOneAndAccept(Path solved, String kit) throws Exception {
    var start = askForOne().get(60, TimeUnit.SECONDS);
    var job = start.started().job();
    edt(() -> {
      view.proposals().jobStarted(job, "fixture.kits", start.binding(), start.requestedAt());
      return null;
    });
    until("offer the result", () -> view.unavailableReason("job.preview-result") == null);
    edt(() -> {
      proposals(view.proposals()).jobChoiceForTest(suggested -> Optional.of(job));
      view.run("job.preview-result");
      return null;
    });
    until("open the review", () -> view.proposals().isOpen());
    Thread.sleep(6000);
    assertEquals(null, edt(() -> view.unavailableReason("proposal.accept")));
    edt(() -> {
      view.run("proposal.accept");
      return null;
    });
    until("close the review", () -> !view.proposals().isOpen());
    var written = Files.readString(solved);
    assertTrue(written.endsWith(kit), written);
  }

  private static void paint(KitEditor grid) throws Exception {
    edt(() -> {
      grid.chooseFill("edge");
      grid.moveTo(1, 0);
      grid.paintCell();
      return null;
    });
  }

  private void type(UnaryOperator<String> change) throws Exception {
    var panel = view.editorPanel();
    edt(() -> {
      panel.selectPath(KIT);
      var editor = ExtensionUiFixture.currentEditor(panel);
      editor.setText(change.apply(editor.getText()));
      return null;
    });
  }

  /// Saves the file in front, and waits for the engine to answer for the save.
  private void save() throws Exception {
    until("be checked", () -> engine.answeredCompile().isPresent());
    long before = engine.answeredCompile().orElseThrow();
    edt(() -> {
      view.run("file.save");
      return null;
    });
    until("check the save", () -> engine.answeredCompile().orElse(before) > before);
  }

  private static boolean tabTitled(Container root, String title) {
    if (root instanceof JTabbedPane tabs && tabs.indexOfTab(title) >= 0) return true;
    return Arrays.stream(root.getComponents())
        .anyMatch(child -> child instanceof Container nested && tabTitled(nested, title));
  }

  private static Path library(Path site) throws Exception {
    try (var walk = Files.walk(site.resolve(".ae-world/libraries"))) {
      return walk.filter(file -> file.endsWith("data/kits/plain.aekit")).findFirst().orElseThrow();
    }
  }

  private Path open(String panels) throws Exception {
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var site =
        KitSolveSite.create(
            temporary.resolve("site"), Files.createDirectories(temporary.resolve("build")), panels);
    Files.writeString(
        site.resolve(SPARE), Files.readString(site.resolve(KIT)).replace("plateau_stone", "spare"));
    var model = DemoSite.openWorld(WorldServeFixture.scope(ae, site).inspection());
    engine = model.lsp();
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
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
    return site;
  }

  private KitEditor openGrid(Path kit) throws Exception {
    edt(() -> view.kitPanes().openKit(kit, true)).get(30, TimeUnit.SECONDS);
    var name = kit.getFileName().toString();
    Callable<Optional<KitEditor>> grid =
        () ->
            view.kitPanes().editors().stream()
                .filter(editor -> editor.shownPath().endsWith(name))
                .findFirst();
    until("the kit's grid", () -> grid.call().isPresent());
    return edt(grid).orElseThrow();
  }

  private void solve() throws Exception {
    until("the solve is available", () -> view.unavailableReason("solve.out-of-date") == null);
    edt(() -> {
      view.run("solve.out-of-date");
      return null;
    });
    until("list the set", () -> SolvePreviewSteps.showing(view).isPresent());
    accept();
  }

  private void accept() throws Exception {
    SolvePreviewSteps.start(view);
    until("open the set for review", () -> view.unavailableReason("proposal.accept") == null);
    edt(() -> {
      view.run("proposal.accept");
      return null;
    });
    // The window opens no file while it still writes the accepted results.
    until("accept the set", () -> named(view, "solveAcceptanceComplete") != null);
  }

  private int pending() {
    return engine.pendingSolveCount().orElse(-1);
  }

  private StatusBar status() {
    return view.statusBar();
  }

  /// The notice of a kit save, or nothing. Call it on the event thread.
  private String notice() {
    var text = status().message();
    return text.startsWith("Saved ") && text.contains(" to solve") ? text : "";
  }

  private List<String> titles() {
    return view.extensionPanes().panes().stream()
        .map(PaneSpec::title)
        .filter(title -> title.startsWith("Kit "))
        .toList();
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (!edt(condition)) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "Timed out waiting to "
                + what
                + ". Pending "
                + pending()
                + ", status "
                + edt(() -> status().message())
                + ", accept "
                + edt(() -> view.unavailableReason("proposal.accept"))
                + ", titles "
                + edt(this::titles)
                + ", findings "
                + engine.diagnostics());
      Thread.sleep(50);
    }
  }
}
