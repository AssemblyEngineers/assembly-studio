package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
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
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site opened with no world snapshot shows the world that **Fetch world** brings in, without
/// being opened again.
class WorkspaceFetchedWorldTest {
  private static final String MANIFEST = "3".repeat(64);
  private static final String TILE = "6".repeat(64);
  private static final String REGISTRY = "5".repeat(64);

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private Engine installed;
  private final MutationRuns mutations = new MutationRuns();
  private final LocalCommandRuns runs = new LocalCommandRuns(mutations.ownership());

  @BeforeEach
  void setUp() throws Exception {
    site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    installed =
        StandInServe.install(
            preferences.runtimesDirectory().resolve("one"), temp, temp.resolve("received.jsonl"));
  }

  private WorkspaceView open(DemoSite local) {
    return onEventThread(() -> {
      StudioTheme.install(Theme.DARK);
      return WorkspaceView.of(local)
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
    });
  }

  /// Runs **Fetch world** to its end, storing `manifest` written at `modifiedSeconds`.
  private void fetch(String manifest, long modifiedSeconds) throws Exception {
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
            stored(site, commands, manifest, modifiedSeconds),
            60_000,
            () -> null);
    await(() -> !entry.running());
  }

  @Test
  void theWorldAFetchStoresIsDrawnInTheOpenSite() throws Exception {
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> local.lsp().state() == LanguageServer.State.PAUSED);
      // The engine runs and has looked for stored files; there are none yet.
      await(() -> onEventThread(() -> gate(local.lsp()).kind() == LocalScene.Kind.NO_SNAPSHOT));

      fetch(MANIFEST, 300);

      await(() -> onEventThread(() -> gate(local.lsp()).kind() == LocalScene.Kind.READY));
      assertEquals(MANIFEST, onEventThread(() -> gate(local.lsp()).snapshot()));
      assertEquals(
          REGISTRY,
          local.lsp().context().orElseThrow().registry().selector(),
          "the block list fetched with it is used too");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aFetchThatEndedBeforeTheWindowOpenedIsLeftToTheSitesOwnChoice() throws Exception {
    // A fetch ran and ended with the site closed, and a newer manifest is stored since.
    var earlier = "7".repeat(64);
    fetch(earlier, 100);
    var newer = "a".repeat(64);
    write(site, ".ae/manifests/" + newer + ".json", 200);

    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> newer.equals(onEventThread(() -> gate(local.lsp()).snapshot())));

      // A later fetch is followed, which also shows the earlier one was passed over.
      var later = "b".repeat(64);
      fetch(later, 50);
      await(() -> later.equals(onEventThread(() -> gate(local.lsp()).snapshot())));
      var requests = Files.readString(temp.resolve("received.jsonl"));
      assertFalse(requests.contains(earlier), requests);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The snapshot in use follows the newest fetch until the user picks it from the toolbar, which
  /// the engine answers with the context it already had.
  @Test
  void aSnapshotInUsePickedFromTheToolbarIsKeptThroughTheNextFetch() throws Exception {
    var first = "7".repeat(64);
    write(site, ".ae/manifests/" + first + ".json", 100);
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> first.equals(onEventThread(() -> gate(local.lsp()).snapshot())));
      var inUse = CommandTestHooks.newestSnapshot(StoredInputs.list(site)).orElseThrow();
      assertEquals(first, inUse.digest());

      SwingUtilities.invokeAndWait(() -> view.chooseSnapshot(inUse));
      await(() ->
          preferences
              .siteContext(site)
              .map(chosen -> first.equals(chosen.snapshot()))
              .orElse(false));

      fetch("b".repeat(64), 300);
      await(() ->
          local
              .lsp()
              .context()
              .map(context -> context.registry())
              .map(registry -> REGISTRY.equals(registry.selector()))
              .orElse(false));
      assertEquals(first, onEventThread(() -> gate(local.lsp()).snapshot()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The engine stopped before it started the fetch, as a launcher that cannot find `HOME` does. It
  /// stored nothing, so the window says the engine stopped and sends the engine no choice, and the
  /// next fetch that stores a world is still followed.
  @Test
  void aFetchThatStoppedBeforeItStartedStoresNothingAndIsNotFollowed() throws Exception {
    var first = "7".repeat(64);
    write(site, ".ae/manifests/" + first + ".json", 100);
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> first.equals(onEventThread(() -> gate(local.lsp()).snapshot())));
      // A newer manifest lies in the store, which following this fetch by date would pick up.
      var unfetched = "a".repeat(64);
      write(site, ".ae/manifests/" + unfetched + ".json", 200);

      var script = Files.createDirectories(temp.resolve("stopped")).resolve("ae");
      Files.writeString(
          script, "#!/bin/sh\necho 'bin/ae: line 4: HOME: unbound variable' >&2\nexit 1\n");
      assertTrue(script.toFile().setExecutable(true));
      var commands =
          FetchWorld.invocations(
              new Engine(script.toRealPath()),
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
                  return new FetchWorld(commands).run();
                }

                public void cancel() {}
              },
              60_000,
              () -> null);
      await(() -> !entry.running());

      var children = entry.batchReport().children();
      assertEquals(new CommandReport.Stopped(1), children.get(0).report().observation());
      assertEquals(RenderBatch.Status.STOPPED, children.get(0).status());
      assertEquals(RenderBatch.Status.NOT_STARTED, children.get(1).status());
      assertEquals(
          "The world snapshot fetch stopped with an error before it started. Nothing was fetched."
              + " Open Details for its exit code and error output.",
          CommandTestHooks.friendlyResult("fetchWorld", entry, digest -> false));

      // A later fetch is followed, and by then the stopped one would have been too.
      var later = "b".repeat(64);
      fetch(later, 50);
      await(() -> later.equals(onEventThread(() -> gate(local.lsp()).snapshot())));
      var requests = Files.readString(temp.resolve("received.jsonl"));
      assertFalse(requests.contains(unfetched), requests);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// The snapshot fetch stores its manifest, then the engine stops before it starts the block list
  /// fetch. The status line says which step stopped and that the snapshot was saved, and the site
  /// follows the snapshot alone, with the block list it had.
  @Test
  void aFetchWhoseBlockListStepStoppedSaysTheSnapshotWasSavedAndTheSiteFollowsIt()
      throws Exception {
    var first = "7".repeat(64);
    var blockList = "4".repeat(64);
    write(site, ".ae/manifests/" + first + ".json", 100);
    write(site, ".ae/registry/" + blockList + ".json", 100);
    var local = DemoSite.openLocal(site);
    var view = open(local);
    try {
      await(() -> first.equals(onEventThread(() -> gate(local.lsp()).snapshot())));

      var fetched = "b".repeat(64);
      var script = Files.createDirectories(temp.resolve("half")).resolve("ae");
      Files.writeString(
          script,
          """
          #!/bin/sh
          if [ "$3" = snapshot ]; then
            echo '{}' > .ae/manifests/%1$s.json
            echo '{"event":"started","command":"fetch snapshot","server":"main"}'
            echo '{"event":"finished","path":".ae/manifests/%1$s.json"}'
            exit 0
          fi
          echo 'bin/ae: line 4: HOME: unbound variable' >&2
          exit 1
          """
              .formatted(fetched));
      assertTrue(script.toFile().setExecutable(true));
      var commands =
          FetchWorld.invocations(
              new Engine(script.toRealPath()),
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
                  return new FetchWorld(commands).run();
                }

                public void cancel() {}
              },
              60_000,
              () -> null);
      await(() -> !entry.running());

      var children = entry.batchReport().children();
      assertEquals(RenderBatch.Status.RENDERED, children.get(0).status());
      assertEquals(new CommandReport.Stopped(1), children.get(1).report().observation());
      // Where nothing says what the site uses, as for a site with no engine, the line claims
      // only that the snapshot was saved.
      assertEquals(
          "The block list fetch stopped with an error before it started. The world snapshot was"
              + " saved. Open Details for its exit code and error output.",
          CommandTestHooks.friendlyResult("fetchWorld", entry, digest -> false));

      await(() -> fetched.equals(onEventThread(() -> gate(local.lsp()).snapshot())));
      assertEquals(
          "The block list fetch stopped with an error before it started. The world snapshot was"
              + " saved and the site uses it. Open Details for its exit code and error output.",
          onEventThread(
              () -> CommandTestHooks.friendlyResult("fetchWorld", entry, view::usesSnapshot)));
      assertFalse(onEventThread(() -> view.usesSnapshot(first)));
      assertEquals(
          blockList,
          local.lsp().context().orElseThrow().registry().selector(),
          "the block list in use stays");
      var requests = Files.readAllLines(temp.resolve("received.jsonl"));
      var last =
          requests.stream().filter(line -> line.contains("ae/setContext")).reduce((a, b) -> b);
      assertTrue(last.orElseThrow().contains(fetched), last.toString());
      assertFalse(last.orElseThrow().contains("registry"), "only the snapshot is sent");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static LocalScene.Gate gate(LanguageServer lsp) {
    return PreviewTestHooks.gate(lsp, Optional.empty());
  }

  private static void write(Path site, String file, long modifiedSeconds) {
    try {
      var path = site.resolve(file);
      Files.createDirectories(path.getParent());
      Files.writeString(path, "{}");
      Files.setLastModifiedTime(path, FileTime.fromMillis(modifiedSeconds * 1000));
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  /// A fetch that stores a tile, the manifest that lists it and a registry dump, as the engine's
  /// fetch does, and reports the paths the engine names.
  private static LocalCommandRuns.BatchRun stored(
      Path site, List<Invocation> commands, String manifest, long modifiedSeconds) {
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return commands;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        for (var file :
            List.of(
                ".ae/snapshots/" + TILE + ".json",
                ".ae/manifests/" + manifest + ".json",
                ".ae/registry/" + REGISTRY + ".json")) write(site, file, modifiedSeconds);
        return new RenderBatch.Result(
            List.of(
                child(commands.get(0), ".ae/manifests/" + manifest + ".json"),
                child(commands.get(1), ".ae/registry/" + REGISTRY + ".json")),
            false,
            false);
      }

      public void cancel() {}
    };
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
