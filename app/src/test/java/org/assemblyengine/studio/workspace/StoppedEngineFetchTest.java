package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What a site with a plan says it uses while no engine has accepted a world snapshot: after a
/// fetch made with the engine stopped, and after a restarted engine refused the stored file.
class StoppedEngineFetchTest {
  // The snapshot the fixture's plan records as `info.snapshot`.
  private static final String MADE_FROM =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String PLAN = "p-49bcd844612d72ac";
  private static final String FETCHED = "c".repeat(64);
  private static final String FETCHED_LIST = "5".repeat(64);
  private static final String OLDER_SNAPSHOT =
      ". This plan was made from an older world snapshot and a different block list than the site"
          + " uses now.";
  private static final String OTHER_LIST =
      ". This plan was made from a different block list than the site uses now.";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private Engine installed;
  private final MutationRuns mutations = new MutationRuns();
  private final LocalCommandRuns runs = new LocalCommandRuns(mutations.ownership());

  @BeforeEach
  void setUp() throws Exception {
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    // The plan is newer than the design, so only its snapshot and block list can date it.
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(java.time.Instant.now().plusSeconds(60)));
    Files.setLastModifiedTime(
        site.resolve(".ae/snapshots").resolve(MADE_FROM + ".json"), FileTime.fromMillis(100_000));
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    installed =
        StandInServe.install(
            preferences.runtimesDirectory().resolve("one"), temp, temp.resolve("received.jsonl"));
  }

  /// The site follows the newest fetch and its engine is stopped when Fetch world runs. The fetch
  /// waits for the next engine, and the plan made from the earlier snapshot is out of date from
  /// then on: it is not called current until a restart shows otherwise.
  @Test
  void aFetchMadeWhileTheEngineIsStoppedPutsThePlanOutOfDateAtOnce() throws Exception {
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> uses(local, MADE_FROM));
      await(() -> onEventThread(() -> view.usesSnapshot(MADE_FROM)));
      assertFalse(rowName(view).contains("than the site uses now"), rowName(view));

      ((LanguageServerSession) local.lsp()).disconnect();
      await(() -> local.lsp().context().isEmpty());
      assertTrue(onEventThread(() -> view.usesSnapshot(MADE_FROM)), "the choice is kept");

      fetch();

      await(() -> rowName(view).endsWith(OLDER_SNAPSHOT));
      assertTrue(local.lsp().context().isEmpty(), "no engine has taken the fetch yet");
      assertTrue(onEventThread(() -> view.usesSnapshot(FETCHED)));
      assertFalse(onEventThread(() -> view.usesSnapshot(MADE_FROM)));

      // The next engine is given the fetch, and the plan reads as it did before the restart.
      SwingUtilities.invokeAndWait(() -> view.run("language.restart"));
      await(() -> uses(local, FETCHED));
      assertTrue(rowName(view).endsWith(OLDER_SNAPSHOT), rowName(view));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A restarted engine takes the files the last one had before it is asked for the fetch that
  /// waited. Between the two it has accepted the earlier snapshot and not yet the fetched one. The
  /// plan made from the earlier snapshot is out of date all through, and Apply is not offered for
  /// that moment.
  @Test
  void theFetchStandsWhileARestartedEngineHasOnlyTheEarlierFiles() throws Exception {
    var local = DemoSite.openLocal(site);
    var view = open(local);
    Path hold = temp.resolve("received.jsonl.hold-c");
    try {
      await(() -> uses(local, MADE_FROM));
      await(() -> onEventThread(() -> view.usesSnapshot(MADE_FROM)));
      ((LanguageServerSession) local.lsp()).disconnect();
      await(() -> local.lsp().context().isEmpty());
      fetch();
      await(() -> rowName(view).endsWith(OLDER_SNAPSHOT));
      var offered = onEventThread(view::toolbarCommands);

      // The stand-in reads the request for the fetched snapshot and does not answer it.
      Files.writeString(hold, "");
      SwingUtilities.invokeAndWait(() -> view.run("language.restart"));
      await(() -> askedFor(FETCHED));
      // Whatever the window did on the way here is done.
      onEventThread(() -> null);

      assertTrue(uses(local, MADE_FROM), "the engine has the earlier snapshot and no other");
      assertTrue(onEventThread(() -> view.usesSnapshot(FETCHED)), "the fetch still stands");
      assertFalse(onEventThread(() -> view.usesSnapshot(MADE_FROM)));
      assertTrue(rowName(view).endsWith(OLDER_SNAPSHOT), rowName(view));
      assertEquals(List.of(), offered, "nothing to run with the engine stopped");
      assertEquals(
          List.of("plan.again"),
          onEventThread(view::toolbarCommands),
          "Create plan is offered, and Apply is not");

      Files.delete(hold);
      await(() -> uses(local, FETCHED));
      onEventThread(() -> null);
      assertTrue(onEventThread(() -> view.usesSnapshot(FETCHED)));
      assertTrue(rowName(view).endsWith(OLDER_SNAPSHOT), rowName(view));
    } finally {
      Files.deleteIfExists(hold);
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The plan's summary says to create a new plan after a fetch, and with the engine stopped that
  /// cannot be done. It says so, and the button under it starts the engine. Once the engine runs
  /// the button is Create plan again.
  @Test
  void theSummaryOfAnOutOfDatePlanOffersToRestartAStoppedEngine() throws Exception {
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> uses(local, MADE_FROM));
      SwingUtilities.invokeAndWait(() -> view.run("go.newest-plan"));
      await(() -> !summary(view).isEmpty());
      assertFalse(summaryButton(view).getParent().isVisible(), "nothing is out of date");

      ((LanguageServerSession) local.lsp()).disconnect();
      await(() -> local.lsp().context().isEmpty());
      fetch();

      await(() -> summaryButton(view).getParent().isVisible());
      assertTrue(summary(view).endsWith(" " + PlanTestHooks.PLAN_NEEDS_ENGINE), summary(view));
      assertEquals("Restart engine", onEventThread(() -> summaryButton(view).getText()));
      assertTrue(onEventThread(() -> Buttons.acts(summaryButton(view))));
      assertEquals(
          "language.restart",
          onEventThread(() -> summaryButton(view).getClientProperty("studio.actionId")));

      SwingUtilities.invokeAndWait(() -> summaryButton(view).doClick(0));
      await(() -> uses(local, FETCHED));
      await(() -> "Create plan…".equals(onEventThread(() -> summaryButton(view).getText())));
      assertTrue(onEventThread(() -> summaryButton(view).getParent().isVisible()));
      assertFalse(summary(view).contains("The engine is stopped"), summary(view));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String summary(WorkspaceView view) {
    return onEventThread(() ->
        find(view, "selectedPlanSnapshotLine") instanceof javax.swing.text.JTextComponent line
                && line.isVisible()
            ? line.getText()
            : "");
  }

  private static javax.swing.JButton summaryButton(WorkspaceView view) {
    return (javax.swing.JButton) find(view, "selectedPlanAgain");
  }

  /// Whether the newest engine has been sent a request to use the snapshot.
  private boolean askedFor(String snapshot) {
    try {
      var lines = Files.readAllLines(temp.resolve("received.jsonl"));
      int started = 0;
      for (int index = 0; index < lines.size(); index++)
        if (lines.get(index).contains("\"started\"")) started = index;
      for (var line : lines.subList(started, lines.size()))
        if (line.contains("ae/setContext") && line.contains(snapshot)) return true;
      return false;
    } catch (java.io.IOException failure) {
      return false;
    }
  }

  /// A snapshot the user chose for the site is kept through a fetch, stopped engine or not. Only
  /// the block list, which nobody chose, follows the fetch.
  @Test
  void aSnapshotTheUserChoseIsStillTheOneInUseAfterAFetchWithTheEngineStopped() throws Exception {
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> uses(local, MADE_FROM));
      var inUse = CommandTestHooks.newestSnapshot(StoredInputs.list(site)).orElseThrow();
      SwingUtilities.invokeAndWait(() -> view.chooseSnapshot(inUse));
      await(() ->
          preferences
              .siteContext(site)
              .map(chosen -> MADE_FROM.equals(chosen.snapshot()))
              .orElse(false));

      ((LanguageServerSession) local.lsp()).disconnect();
      await(() -> local.lsp().context().isEmpty());
      fetch();

      await(() -> rowName(view).endsWith(OTHER_LIST));
      assertTrue(onEventThread(() -> view.usesSnapshot(MADE_FROM)));
      assertFalse(onEventThread(() -> view.usesSnapshot(FETCHED)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A restarted engine refuses the stored snapshot the last one had, so it checks the site against
  /// none. The site is not said to use the refused file, which would call its plan current.
  @Test
  void aSnapshotARestartedEngineRefusedIsNotSaidToBeInUse() throws Exception {
    // The stand-in refuses a digest that starts with d once the file beside its log says so.
    var gone = "d".repeat(64);
    Files.move(
        site.resolve(".ae/snapshots").resolve(MADE_FROM + ".json"),
        site.resolve(".ae/snapshots").resolve(gone + ".json"));
    Path manifest = site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json");
    var modified = Files.getLastModifiedTime(manifest);
    Files.writeString(manifest, Files.readString(manifest).replace(MADE_FROM, gone));
    Files.setLastModifiedTime(manifest, modified);

    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      var session = (LanguageServerSession) local.lsp();
      await(() -> uses(local, gone));
      await(() -> onEventThread(() -> view.usesSnapshot(gone)));

      Files.writeString(temp.resolve("received.jsonl.refuse-d"), "");
      SwingUtilities.invokeAndWait(() -> view.run("language.restart"));

      await(() -> session.savedInputFailure().isPresent());
      assertFalse(onEventThread(() -> view.usesSnapshot(gone)));
      assertEquals(
          PlanTestHooks.SITE_INPUTS_UNKNOWN,
          PlanTestHooks.currentReason(
              new CommandFlow.Inputs(gone, FETCHED_LIST),
              onEventThread(view::usedInputsForTest),
              true),
          "Studio says it does not know what the site uses, not that the plan is current");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static boolean uses(DemoSite local, String snapshot) {
    return local
        .lsp()
        .context()
        .map(context -> context.snapshot())
        .map(input -> snapshot.equals(input.selector()))
        .orElse(false);
  }

  /// What the plan's row in the Site pane says, read as a screen reader would.
  private static String rowName(WorkspaceView view) {
    return onEventThread(() -> {
      var rows = (javax.swing.JList<?>) find(view, "planRecords");
      if (rows == null || rows.getModel().getSize() == 0) return "";
      return rows.getAccessibleContext()
          .getAccessibleChild(0)
          .getAccessibleContext()
          .getAccessibleName();
    });
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private WorkspaceView open(DemoSite local) {
    return onEventThread(() -> {
      StudioTheme.install(Theme.DARK);
      var view =
          WorkspaceView.of(local)
              .preferences(preferences)
              .mutationRuns(mutations)
              .commandRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.fixed(installed))
              .build();
      view.setSize(1440, 900);
      return view;
    });
  }

  /// Runs **Fetch world** to its end, storing a newer snapshot and another block list.
  private void fetch() throws Exception {
    var commands =
        FetchWorld.invocations(
            installed,
            site,
            temp.resolve("servers.json"),
            "main",
            "minecraft:overworld",
            "0,0,2,1");
    var entry =
        CommandTestHooks.submitBatch(
            runs,
            "fetchWorld",
            commands,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return commands;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                write(".ae/manifests/" + FETCHED + ".json");
                write(".ae/registry/" + FETCHED_LIST + ".json");
                return new RenderBatch.Result(
                    List.of(
                        child(commands.get(0), ".ae/manifests/" + FETCHED + ".json"),
                        child(commands.get(1), ".ae/registry/" + FETCHED_LIST + ".json")),
                    false,
                    false);
              }

              public void cancel() {}
            },
            60_000,
            () -> null);
    await(() -> !entry.running());
  }

  private void write(String file) {
    try {
      var path = site.resolve(file);
      Files.createDirectories(path.getParent());
      Files.writeString(path, "{}");
      Files.setLastModifiedTime(path, FileTime.fromMillis(300_000));
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static RenderBatch.Child child(Invocation invocation, String path) {
    return new RenderBatch.Child(
        invocation,
        RenderBatch.Status.RENDERED,
        new CommandReport(
            "Saved: " + path,
            "",
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            CommandReport.Fetch.stored(path)));
  }

  private static <T> T onEventThread(java.util.function.Supplier<T> read) {
    var result = new AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    return result.get();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail("Timed out waiting");
      Thread.sleep(20);
    }
  }
}
