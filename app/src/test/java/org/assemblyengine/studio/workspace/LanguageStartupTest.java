package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.SharedEngine;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineLocator;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.SiteContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.engine.LanguageConnectionPanel;
import org.assemblyengine.studio.workspace.engine.LanguageStartup;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Opening a site with nothing to set up: the engine is found, the site's trust is asked once and
/// remembered, and the stored files are chosen, all against a stand-in `ae serve` that a stand-in
/// engine launches.
@SharedEngine.OwnProcess
class LanguageStartupTest {
  private static final String OLD_SNAPSHOT = "1".repeat(64);
  private static final String NEW_SNAPSHOT = "2".repeat(64);
  private static final String MANIFEST = "3".repeat(64);
  private static final String OLD_REGISTRY = "4".repeat(64);
  private static final String NEW_REGISTRY = "5".repeat(64);

  @TempDir Path temp;
  private Path site;
  private Path log;
  private Path runtimes;
  private StudioPreferences preferences;
  private final ExecutorService foreground = Executors.newSingleThreadExecutor();
  private final List<LanguageServerSession> sessions = new ArrayList<>();
  private final List<LanguageStartup> startups = new ArrayList<>();
  private final List<String> messages = new ArrayList<>();
  private final AtomicInteger asked = new AtomicInteger();
  private final AtomicInteger searched = new AtomicInteger();
  private final AtomicBoolean answer = new AtomicBoolean(true);
  // What the engine chooser answers, as a person picking a folder would.
  private volatile Path chosen;

  @Test
  void snapshotDatesUseTheOneInterfaceDateInLabelsAndPickers() {
    var saved = java.time.Instant.parse("2026-11-17T15:30:00Z");
    var expected = "File modified " + org.assemblyengine.studio.ui.Dates.format(saved);
    assertEquals(expected, EngineTestHooks.savedDate(saved));
    assertFalse(EngineTestHooks.savedDate(saved).contains("\u202f"));
    assertFalse(EngineTestHooks.savedDate(saved).contains("\u00a0"));
    assertEquals("World snapshot · " + expected, EngineTestHooks.snapshotLabel(saved));
  }

  @BeforeEach
  void setUp() throws Exception {
    site = Files.createDirectories(temp.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    log = temp.resolve("received.jsonl");
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    runtimes = preferences.runtimesDirectory();
  }

  @AfterEach
  void tearDown() throws Exception {
    for (var startup : startups) startup.close();
    for (var session : sessions) session.close();
    foreground.shutdown();
    // The stand-ins end when asked to, and write to the temporary folder until they do.
    await(() ->
        ProcessHandle.current()
            .descendants()
            .noneMatch(process ->
                process
                    .info()
                    .arguments()
                    .map(arguments -> String.join(" ", arguments))
                    .orElse("")
                    .contains(temp.toString())));
  }

  /// An engine whose `ae` runs the stand-in serve, in the runtimes folder.
  private Path installRuntime(String name) throws Exception {
    return StandInServe.install(runtimes.resolve(name), temp, log).executable().getParent();
  }

  /// The engine of one window, which looks where the preferences say and never on the `PATH`, so an
  /// `ae` installed on the machine running the tests cannot change them.
  private WorkspaceEngine engines() {
    var remembering = preferences;
    return new WorkspaceEngine(
        remembering,
        () -> {
          searched.incrementAndGet();
          return EngineLocator.locate(null, runtimes, null);
        },
        () -> java.util.Optional.ofNullable(chosen),
        messages::add,
        messages::add,
        Runnable::run,
        foreground);
  }

  private LanguageServerSession session() {
    var session = new LanguageServerSession();
    sessions.add(session);
    return session;
  }

  private LanguageStartup startup(LanguageServerSession session) {
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> {
              assertEquals(site, path);
              asked.incrementAndGet();
              reply.accept(answer.get());
            },
            Runnable::run,
            foreground,
            messages::add);
    startups.add(startup);
    return startup;
  }

  private void onForeground(Runnable task) throws Exception {
    foreground.submit(task).get();
  }

  /// Begins and waits for what beginning queued, since a discovery answers on the foreground.
  private void begin(LanguageStartup startup) throws Exception {
    onForeground(startup::begin);
    onForeground(() -> {});
  }

  private static boolean running(LanguageServerSession session) {
    return session.connected()
        && (session.state() == LanguageServer.State.READY
            || session.state() == LanguageServer.State.PAUSED);
  }

  private List<Map<String, Object>> received() {
    try {
      if (!Files.exists(log)) return List.of();
      return Files.readAllLines(log).stream().map(line -> Json.object(Json.parse(line))).toList();
    } catch (IOException unreadable) {
      throw new java.io.UncheckedIOException(unreadable);
    }
  }

  private List<Map<String, Object>> contextRequests() {
    return received().stream()
        .filter(message -> "ae/setContext".equals(message.get("method")))
        .map(message -> Json.object(message.get("params")))
        .toList();
  }

  private void store(String folder, String digest, long modifiedSeconds) throws IOException {
    var directory = Files.createDirectories(site.resolve(".ae").resolve(folder));
    var file = directory.resolve(digest + ".json");
    Files.writeString(file, "{}");
    Files.setLastModifiedTime(file, FileTime.fromMillis(modifiedSeconds * 1000));
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail("Timed out waiting");
      Thread.sleep(10);
    }
  }

  /// Sends a choice as the engine dialog and the toolbar do, from the startup's own thread.
  private java.util.concurrent.CompletableFuture<LanguageContext> choose(
      LanguageStartup startup, LanguageContext.Change snapshot, LanguageContext.Change registry) {
    return java.util.concurrent.CompletableFuture.supplyAsync(
            () -> startup.choose(snapshot, registry), foreground)
        .thenCompose(sent -> sent);
  }

  private String summary(LanguageStartup startup) {
    try {
      return foreground.submit(startup::snapshotSummary).get();
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }

  @Test
  void anUntrustedSiteStartsNothing() throws Exception {
    installRuntime("one");
    var session = session();
    var startup = startup(session);
    // Nobody can answer, as in a window with no display.
    var silent =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> asked.incrementAndGet(),
            Runnable::run,
            foreground,
            messages::add);
    startups.add(silent);

    begin(silent);

    assertEquals(1, asked.get());
    assertEquals(LanguageStartup.Phase.UNTRUSTED, silent.phase());
    assertFalse(silent.trusted());
    assertFalse(session.connected());
    assertEquals(0, searched.get());
    assertFalse(Files.exists(log));
    assertNotNull(summary(startup));
  }

  @Test
  void theQuestionIsAskedOnceAndTheAnswerIsRemembered() throws Exception {
    installRuntime("one");
    var first = session();
    begin(startup(first));
    await(() -> running(first));
    assertEquals(1, asked.get());
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, preferences.siteTrust(site));
    first.close();

    // The next window of the same site, even after Studio restarts.
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    var second = session();
    begin(startup(second));
    await(() -> running(second));

    assertEquals(1, asked.get());
  }

  @Test
  void aDeclinedSiteStaysClosedUntilTheUserTrustsItLater() throws Exception {
    installRuntime("one");
    answer.set(false);
    var first = session();
    begin(startup(first));
    assertEquals(StudioPreferences.SiteTrust.DECLINED, preferences.siteTrust(site));
    assertFalse(first.connected());

    var second = session();
    var again = startup(second);
    begin(again);
    assertEquals(1, asked.get());
    assertEquals(LanguageStartup.Phase.UNTRUSTED, again.phase());
    assertFalse(second.connected());
    assertEquals(0, searched.get());

    answer.set(true);
    onForeground(() -> EngineTestHooks.trust(again));
    await(() -> running(second));
    assertEquals(2, asked.get());
    assertTrue(again.trusted());
  }

  @Test
  void forgettingTrustStopsTheServiceAndTheSiteIsAskedAboutAgain() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> running(session));
    assertEquals(0, asked.get());

    onForeground(() -> EngineTestHooks.forgetTrust(startup));

    assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(site));
    assertFalse(session.connected());
    assertEquals(LanguageStartup.Phase.UNTRUSTED, startup.phase());
    answer.set(false);
    var next = session();
    begin(startup(next));
    assertEquals(1, asked.get());
    assertFalse(next.connected());
  }

  @Test
  void aSiteWithNoEngineIsLeftForEditing() throws Exception {
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);

    begin(startup);

    assertEquals(1, searched.get());
    assertEquals(LanguageStartup.Phase.NO_ENGINE, startup.phase());
    assertFalse(session.connected());
  }

  @Test
  void aFolderWithNoAeThatRunsIsNotAnEngine() throws Exception {
    var installed = installRuntime("one");
    assertTrue(installed.resolve("ae").toFile().setExecutable(false));
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);

    begin(startup);

    assertEquals(LanguageStartup.Phase.NO_ENGINE, startup.phase());
    assertFalse(session.connected());
    assertFalse(Files.exists(log));
  }

  @Test
  void aTrustedSiteStartsTheEngineItFindsWithTheCleanEnvironment() throws Exception {
    var installed = installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);

    begin(startup);
    await(() -> running(session));

    assertEquals(List.of(installed.resolve("ae").toString(), "serve"), session.command());
    assertTrue(preferences.enginePath().isEmpty(), "Discovery does not set a program override");
    assertEquals(LanguageStartup.Phase.RUNNING, startup.phase());
    await(() -> !received().isEmpty());
    var launched = received().getFirst();
    assertEquals("UTC", launched.get("tz"));
    assertEquals(Boolean.FALSE, launched.get("home"), "the ambient environment is replaced");
    assertEquals("No world snapshot saved", waitForSummary(startup));
  }

  @Test
  void theRememberedEngineIsUsedBeforeOneInTheRuntimesFolder() throws Exception {
    installRuntime("one");
    var mine = StandInServe.install(temp.resolve("mine"), temp, log);
    preferences.setEnginePath(mine.executable());
    preferences.setSiteTrust(site, true);
    var session = session();

    begin(startup(session));
    await(() -> running(session));

    assertEquals(List.of(mine.executable().toString(), "serve"), session.command());
  }

  private String waitForSummary(LanguageStartup startup) throws Exception {
    await(() -> summary(startup) != null && summary(startup).contains("No world snapshot saved"));
    return summary(startup);
  }

  @Test
  void theNewestStoredFilesAreChosenWhenNothingIsRemembered() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    // A manifest covers the site rather than one arbitrarily chosen tile.
    store("manifests", MANIFEST, 300);
    store("registry", OLD_REGISTRY, 100);
    store("registry", NEW_REGISTRY, 200);
    var session = session();
    var startup = startup(session);

    begin(startup);
    await(() -> session.context().isPresent());

    var requests = contextRequests();
    assertEquals(1, requests.size());
    assertEquals(MANIFEST, requests.getFirst().get("snapshot"));
    assertEquals(NEW_REGISTRY, requests.getFirst().get("registry"));
    var expected =
        "Whole site · " + EngineTestHooks.savedDate(java.time.Instant.ofEpochSecond(300));
    await(() -> expected.equals(summary(startup)));
    // What Studio chose itself is not a choice of the user's, so nothing is remembered.
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  /// A pending lookup must not report an empty site before the saved snapshot is selected.
  @Test
  void initialDiscoveryWaitsForRestorationAndTheEngineToAcceptTheSelection() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var held = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
    var session = session();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> reply.accept(true),
            held::add,
            foreground,
            messages::add);
    startups.add(startup);

    var restored = new CompletableFuture<Void>();
    onForeground(() -> startup.bindSavedOperation(restored, () -> null));
    begin(startup);
    await(() -> running(session));
    onForeground(() -> {
      assertTrue(session.context().isEmpty());
      assertTrue(held.isEmpty(), "Discovery must wait for verification progress");
      assertTrue(startup.choosingSnapshot());
    });
    restored.complete(null);
    await(() -> !held.isEmpty());
    onForeground(() -> {
      assertTrue(session.context().isEmpty());
      assertTrue(startup.choosingSnapshot(), "the saved files are still being read");
    });
    held.take().run();
    await(() -> session.context().isPresent());
    onForeground(() -> assertFalse(startup.choosingSnapshot(), "the engine has its snapshot"));
  }

  @Test
  void anEngineThatStopsWhileTheSnapshotIsBeingChosenEndsTheChoice() throws Exception {
    var engine = installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var held = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
    var session = session();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> reply.accept(true),
            held::add,
            foreground,
            messages::add);
    startups.add(startup);

    begin(startup);
    await(() -> running(session) && !held.isEmpty());
    onForeground(() -> assertTrue(startup.choosingSnapshot()));
    // The engine dies before the saved files are read and cannot start again, so no snapshot can
    // reach it, and Studio stops saying it is reading one: the view and the toolbar show the
    // stopped engine instead.
    Files.writeString(engine.resolve("ae"), "#!/bin/sh\nexit 1\n");
    ProcessHandle.current()
        .descendants()
        .filter(process ->
            process
                .info()
                .arguments()
                .map(arguments -> String.join(" ", arguments))
                .orElse("")
                .contains(temp.toString()))
        .forEach(ProcessHandle::destroyForcibly);
    await(() -> session.state() == LanguageServer.State.STOPPED);
    onForeground(() -> assertFalse(startup.choosingSnapshot(), "the engine stopped"));
    held.take().run();
    onForeground(() -> {});
    onForeground(() -> assertFalse(startup.choosingSnapshot(), "the engine stopped"));
  }

  @Test
  void aSiteWithNoSavedSnapshotIsNotChoosingOne() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> running(session));
    assertEquals("No world snapshot saved", waitForSummary(startup));
    onForeground(() -> assertFalse(startup.choosingSnapshot()));
  }

  @Test
  void aSoleStagedSnapshotIsSavedWithoutBeingChosen() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 100);
    var session = session();
    var startup = startup(session);
    var settled = new CountDownLatch(1);
    startup.onChange(() -> {
      if (running(session) && !startup.choosingSnapshot()) settled.countDown();
    });
    onForeground(() ->
        startup.bindSavedOperation(CompletableFuture.completedFuture(null), () -> NEW_SNAPSHOT));

    begin(startup);

    assertTrue(settled.await(5, TimeUnit.SECONDS));
    assertTrue(session.context().isEmpty());
    assertTrue(contextRequests().isEmpty());
    assertEquals("No world snapshot chosen", summary(startup));
  }

  @Test
  void aSiteNobodyPickedForKeepsFollowingTheNewestStoredFiles() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 100);
    var first = session();
    begin(startup(first));
    await(() -> first.context().isPresent());
    assertEquals(OLD_SNAPSHOT, contextRequests().getFirst().get("snapshot"));
    first.close();

    store("snapshots", NEW_SNAPSHOT, 200);
    var second = session();
    begin(startup(second));
    await(() -> second.context().isPresent());

    assertEquals(NEW_SNAPSHOT, contextRequests().getLast().get("snapshot"));
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  @Test
  void aManifestIsUsedWhenNoSnapshotIsStored() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("manifests", MANIFEST, 300);
    var session = session();

    begin(startup(session));
    await(() -> session.context().isPresent());

    var request = contextRequests().getFirst();
    assertEquals(MANIFEST, request.get("snapshot"));
    assertFalse(request.containsKey("registry"));
  }

  @Test
  void theFilesRememberedForTheSiteBeatNewerOnesWhileTheyStillExist() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, OLD_SNAPSHOT, OLD_REGISTRY);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", OLD_REGISTRY, 100);
    store("registry", NEW_REGISTRY, 200);
    var session = session();

    begin(startup(session));
    await(() -> session.context().isPresent());

    var request = contextRequests().getFirst();
    assertEquals(OLD_SNAPSHOT, request.get("snapshot"));
    assertEquals(OLD_REGISTRY, request.get("registry"));
  }

  @Test
  void theManifestOfATiledFetchRememberedForTheSiteBeatsTheTilesItLists() throws Exception {
    // A tile is a stored snapshot, so a tiled fetch leaves snapshots that the newest-first choice
    // would pick over the manifest. A manifest the user chose stays chosen over them.
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, MANIFEST, NEW_REGISTRY);
    store("snapshots", OLD_SNAPSHOT, 200);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    var session = session();

    begin(startup(session));
    await(() -> session.context().isPresent());

    var request = contextRequests().getFirst();
    assertEquals(MANIFEST, request.get("snapshot"));
    assertEquals(NEW_REGISTRY, request.get("registry"));
  }

  @Test
  void aRememberedFileThatIsGoneGivesWayToTheNewestOne() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, OLD_SNAPSHOT, OLD_REGISTRY);
    store("snapshots", NEW_SNAPSHOT, 200);
    // The remembered registry dump still exists, so only the snapshot falls back.
    store("registry", OLD_REGISTRY, 100);
    store("registry", NEW_REGISTRY, 200);
    var session = session();

    begin(startup(session));
    await(() -> session.context().isPresent());

    var request = contextRequests().getFirst();
    assertEquals(NEW_SNAPSHOT, request.get("snapshot"));
    assertEquals(OLD_REGISTRY, request.get("registry"));
  }

  @Test
  void aChoiceMadeInTheDialogIsRememberedForTheSite() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> session.context().isPresent());

    // What the dialog's Use selected files button sends.
    choose(startup, LanguageContext.Change.select(OLD_SNAPSHOT), LanguageContext.Change.KEEP).get();

    await(() ->
        preferences
            .siteContext(site)
            .map(context -> OLD_SNAPSHOT.equals(context.snapshot()))
            .orElse(false));
    var file = temp.resolve("config/preferences.properties");
    await(() -> {
      try {
        return Files.readString(file).contains(OLD_SNAPSHOT);
      } catch (java.io.IOException notWritten) {
        return false;
      }
    });
    var reopened = new StudioPreferences(file);
    assertEquals(OLD_SNAPSHOT, reopened.siteContext(site).orElseThrow().snapshot());
  }

  @Test
  void aTrustSaveFailureKeepsThisWindowTrustedAndCanBeRetried() throws Exception {
    var blocked = temp.resolve("blocked-config");
    Files.createFile(blocked);
    preferences = new StudioPreferences(blocked.resolve("preferences.properties"));
    var startup = startup(session());
    begin(startup);
    await(() -> EngineTestHooks.canRetryPreferences(startup));
    assertTrue(startup.trusted());
    assertNotNull(EngineTestHooks.problem(startup).details());
    Files.delete(blocked);
    onForeground(() -> EngineTestHooks.retryPreferences(startup));
    await(() -> EngineTestHooks.problem(startup) == null);
    var reopened = new StudioPreferences(blocked.resolve("preferences.properties"));
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, reopened.siteTrust(site));
  }

  @Test
  void aSiteWithNoStoredFilesSetsNoContextAndShowsTheMissingSnapshot() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);

    begin(startup);
    await(() -> running(session));

    assertEquals("No world snapshot saved", waitForSummary(startup));
    assertTrue(contextRequests().isEmpty());
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  private LocalScene.Kind gate(LanguageServerSession session) {
    return PreviewTestHooks.gate(session, java.util.Optional.empty()).kind();
  }

  private String selected(LanguageServerSession session, boolean snapshot) {
    return session
        .context()
        .map(context -> snapshot ? context.snapshot() : context.registry())
        .map(LanguageContext.Input::selector)
        .orElse(null);
  }

  /// With no engine to take it, a fetch waits. It already changes what the site will use, so the
  /// startup says what that is and tells its listeners, who have no change of the session's to go
  /// by. An input the user chose for the site is kept, as it is when an engine takes the fetch.
  @Test
  void aFetchThatWaitsForAnEngineIsToldAndNamesWhatTheSiteWillUse() throws Exception {
    var session = session();
    var startup = startup(session);
    var told = new AtomicInteger();
    startup.onChange(told::incrementAndGet);
    var chosen = new StudioPreferences.SiteContext(OLD_SNAPSHOT, OLD_REGISTRY);
    assertEquals(chosen, EngineTestHooks.afterPendingFetch(startup, chosen));

    onForeground(() -> startup.fetched(MANIFEST, null));

    assertEquals(1, told.get());
    assertEquals(
        new StudioPreferences.SiteContext(MANIFEST, OLD_REGISTRY),
        EngineTestHooks.afterPendingFetch(startup, chosen));
    onForeground(() -> startup.fetched(null, NEW_REGISTRY));
    assertEquals(
        new StudioPreferences.SiteContext(MANIFEST, NEW_REGISTRY),
        EngineTestHooks.afterPendingFetch(startup, chosen),
        "a later fetch of the block list alone keeps the snapshot that waits");

    // The user chose the snapshot in use for this site, so only the block list follows.
    preferences.setSiteContext(site, OLD_SNAPSHOT, null);
    assertEquals(
        new StudioPreferences.SiteContext(OLD_SNAPSHOT, NEW_REGISTRY),
        EngineTestHooks.afterPendingFetch(startup, chosen));
    // With none chosen in this window, the next engine takes the remembered file if it is still
    // stored and the fetch if not, which is not known until it looks.
    assertEquals(
        new StudioPreferences.SiteContext(null, NEW_REGISTRY),
        EngineTestHooks.afterPendingFetch(startup, new StudioPreferences.SiteContext(null, null)));
  }

  @Test
  void aFetchIntoASiteWithNothingStoredIsShownWithoutReopening() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> running(session));
    assertEquals("No world snapshot saved", waitForSummary(startup));
    assertEquals(LocalScene.Kind.NO_SNAPSHOT, gate(session));

    // A tiled fetch stores tiles beside the manifest that lists them.
    store("snapshots", OLD_SNAPSHOT, 400);
    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));

    await(() -> session.context().isPresent());
    var request = contextRequests().getLast();
    assertEquals(MANIFEST, request.get("snapshot"));
    assertEquals(NEW_REGISTRY, request.get("registry"));
    await(() -> gate(session) == LocalScene.Kind.READY);
    assertEquals(MANIFEST, PreviewTestHooks.gate(session, java.util.Optional.empty()).snapshot());
    var expected =
        "Whole site · " + EngineTestHooks.savedDate(java.time.Instant.ofEpochSecond(300));
    await(() -> expected.equals(summary(startup)));
    // Studio chose it, so the site keeps following the newest fetch.
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  @Test
  void aSiteNobodyPickedForFollowsTheFileAFetchStoredEvenWhenItIsOlderOnDisk() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));

    // A fetch that finds the box unchanged stores nothing new, so the date says nothing.
    store("snapshots", OLD_SNAPSHOT, 100);
    onForeground(() -> startup.fetched(OLD_SNAPSHOT, null));

    await(() -> OLD_SNAPSHOT.equals(selected(session, true)));
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  @Test
  void aCompletedPairSupersedesAnEarlierFollowNewestLookup() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 200);
    store("registry", OLD_REGISTRY, 200);
    var held = new LinkedBlockingQueue<Runnable>();
    var holdRead = new AtomicBoolean();
    var session = session();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> fail("This site already has a trust choice"),
            task -> {
              if (holdRead.getAndSet(false)) held.add(task);
              else task.run();
            },
            foreground,
            messages::add);
    startups.add(startup);
    begin(startup);
    await(() -> OLD_REGISTRY.equals(selected(session, false)));
    onForeground(() -> {
      holdRead.set(true);
      startup.followNewest(true, true);
    });
    var discovery = held.poll(5, TimeUnit.SECONDS);
    assertNotNull(discovery);

    // A fetch can reuse both files without writing them again or changing their dates.
    store("snapshots", NEW_SNAPSHOT, 100);
    store("registry", NEW_REGISTRY, 100);
    onForeground(() -> startup.fetched(NEW_SNAPSHOT, NEW_REGISTRY));
    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    discovery.run();

    var expected = new SiteContext(NEW_SNAPSHOT, NEW_REGISTRY);
    onForeground(() -> {
      var current = new SiteContext(selected(session, true), selected(session, false));
      assertEquals(expected, EngineTestHooks.afterPendingFetch(startup, current));
    });
    assertEquals(
        List.of(
            Map.of("snapshot", OLD_SNAPSHOT, "registry", OLD_REGISTRY),
            Map.of("snapshot", NEW_SNAPSHOT, "registry", NEW_REGISTRY)),
        contextRequests());
  }

  @Test
  void aSnapshotTheUserChoseStaysAfterAFetchAndTheBlockListFollowsIt() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    // Studio chooses this block list on opening; choosing a snapshot must not pin it.
    store("registry", OLD_REGISTRY, 100);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    assertEquals(OLD_REGISTRY, selected(session, false));
    // What choosing a snapshot by hand sends.
    choose(startup, LanguageContext.Change.select(OLD_SNAPSHOT), LanguageContext.Change.KEEP).get();
    await(() ->
        preferences
            .siteContext(site)
            .map(context -> OLD_SNAPSHOT.equals(context.snapshot()))
            .orElse(false));

    onForeground(() -> {});
    assertNull(preferences.siteContext(site).orElseThrow().registry());

    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));

    // Nobody chose a block list, so the fetched one is used; the chosen snapshot is kept.
    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    assertEquals(OLD_SNAPSHOT, selected(session, true));
    // The kept snapshot is not sent at all, so a choice made meanwhile could not be undone.
    assertFalse(contextRequests().getLast().containsKey("snapshot"));
    onForeground(() -> {});
    var remembered = preferences.siteContext(site).orElseThrow();
    assertEquals(OLD_SNAPSHOT, remembered.snapshot());
    assertNull(remembered.registry());
  }

  // The stand-in takes a while to load a digest that starts with 8 or 9, and refuses one that
  // starts
  // with e.
  private static final String SLOW = "9".repeat(64);
  private static final String SLOWER = "8".repeat(64);
  private static final String REFUSED = "e".repeat(64);

  @Test
  void twoFetchesThatEndCloseTogetherAreBothStudiosChoice() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));

    // The second is sent while the first is still loading, and each answer comes back on its own.
    onForeground(() -> startup.fetched(SLOW, null));
    onForeground(() -> startup.fetched(SLOWER, null));

    await(() -> SLOWER.equals(selected(session, true)));
    assertEquals(
        List.of(SLOW, SLOWER),
        contextRequests().stream().skip(1).map(request -> request.get("snapshot")).toList());
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty(), "neither is the user's choice");
  }

  @Test
  void aFetchWaitsForASnapshotTheUserIsChoosingAndKeepsIt() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));

    // The user's choice is still loading when the fetch ends.
    var choosing =
        choose(startup, LanguageContext.Change.select(SLOW), LanguageContext.Change.KEEP);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));
    choosing.get();

    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    assertEquals(SLOW, selected(session, true));
    assertFalse(
        contextRequests().stream().anyMatch(request -> MANIFEST.equals(request.get("snapshot"))));
    onForeground(() -> {});
    assertEquals(SLOW, preferences.siteContext(site).orElseThrow().snapshot());
  }

  @Test
  void theFileInUseCanBeChosenToKeepItThroughTheNextFetch() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", OLD_REGISTRY, 100);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    assertFalse(chosen(startup, true), "Studio chose it, so it follows the newest fetch");

    // The engine answers with the context it had, and the choice is the user's all the same.
    choose(startup, LanguageContext.Change.select(NEW_SNAPSHOT), LanguageContext.Change.KEEP).get();

    assertTrue(chosen(startup, true));
    assertFalse(chosen(startup, false), "the block list was left as it was");
    assertEquals(
        new StudioPreferences.SiteContext(NEW_SNAPSHOT, null),
        preferences.siteContext(site).orElseThrow());

    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));

    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    assertEquals(NEW_SNAPSHOT, selected(session, true), "the fetch left the chosen file in use");
  }

  @Test
  void reopeningTheEngineDialogKeepsTheConfirmedChoice() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    var panel = openEngineDialog(session, startup);
    try {
      await(() -> onEdt(() -> allText(panel).contains("follows the newest fetch")));
      var fixed = List.of("Keep current choice", "Follow the newest fetch", "None");
      await(() ->
          onEdt(() -> {
            var chooser = combo(panel, "World snapshot");
            for (int i = 0; i < chooser.getItemCount(); i++)
              if (!fixed.contains(chooser.getItemAt(i).toString())) return true;
            return false;
          }));

      SwingUtilities.invokeAndWait(() -> {
        // The only stored snapshot, which is the one in use.
        var chooser = combo(panel, "World snapshot");
        for (int i = 0; i < chooser.getItemCount(); i++)
          if (!fixed.contains(chooser.getItemAt(i).toString())) chooser.setSelectedIndex(i);
        button(panel, "Use selected files").doClick();
      });

      await(() -> onEdt(() -> allText(panel).contains("chosen for this site")));
      assertEquals(NEW_SNAPSHOT, preferences.siteContext(site).orElseThrow().snapshot());
    } finally {
      SwingUtilities.invokeAndWait(() -> EngineTestHooks.close(panel));
    }

    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));
    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    int requests = contextRequests().size();
    var reopened = openEngineDialog(session, startup);
    try {
      await(() -> onEdt(() -> allText(reopened).contains(", chosen for this site")));
      assertEquals(
          "Keep current choice",
          onEdt(() -> combo(reopened, "World snapshot").getSelectedItem().toString()));
      assertEquals(NEW_SNAPSHOT, selected(session, true));
      assertEquals(requests, contextRequests().size());
    } finally {
      SwingUtilities.invokeAndWait(() -> EngineTestHooks.close(reopened));
    }
  }

  private LanguageConnectionPanel openEngineDialog(
      LanguageServerSession session, LanguageStartup startup) {
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          EngineTestHooks.connectionPanel(
              site,
              session,
              WorkspaceEngine.none(),
              new LanguageConnectionPanel.AssetArchive(
                  java.util.Optional::empty, () -> {}, () -> {}),
              new LanguageConnectionPanel.SiteTrust(() -> true, () -> {}));
      panel.following(
          EngineTestHooks.following(
              snapshot -> chosen(startup, snapshot),
              (snapshot, registry) ->
                  foreground.execute(() -> startup.followNewest(snapshot, registry)),
              (snapshot, registry) -> choose(startup, snapshot, registry)));
      return panel;
    });
  }

  /// Studio's own request for an earlier fetch is answered while the user's choice still loads. The
  /// waiting fetch counts only the user's requests, so that answer does not let it through.
  @Test
  void aWaitingFetchDoesNotOvertakeTheUsersChoiceWhenAnEarlierFetchIsAnswered() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));

    onForeground(() -> startup.fetched(SLOW, null));
    var choosing =
        choose(startup, LanguageContext.Change.select(SLOWER), LanguageContext.Change.KEEP);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));
    choosing.get();

    await(() -> NEW_REGISTRY.equals(selected(session, false)));
    assertEquals(SLOWER, selected(session, true));
    assertEquals(
        java.util.Arrays.asList(SLOW, SLOWER, null),
        contextRequests().stream().skip(1).map(request -> request.get("snapshot")).toList());
    onForeground(() -> {});
    assertEquals(
        new StudioPreferences.SiteContext(SLOWER, null),
        preferences.siteContext(site).orElseThrow());
  }

  /// The engine restarts and refuses the snapshot the last one had, so no context is handed over
  /// for the fetch to wait for. The fetch is used all the same, with the block list as it was.
  @Test
  void aFetchIsUsedAfterARestartThatRefusedTheFilesTheLastEngineHad() throws Exception {
    var gone = "d".repeat(64);
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", gone, 200);
    store("registry", OLD_REGISTRY, 100);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> gone.equals(selected(session, true)));
    long before = session.connectionGeneration();
    Files.writeString(Path.of(log + ".refuse-d"), "");

    store("manifests", MANIFEST, 300);
    onForeground(session::restart);
    onForeground(() -> startup.fetched(MANIFEST, null));

    await(
        () -> session.connectionGeneration() != before && MANIFEST.equals(selected(session, true)));
    assertEquals(OLD_REGISTRY, selected(session, false));
    assertTrue(session.savedInputFailure().isEmpty(), "nothing is left refused");
  }

  /// The restarted engine refuses the block list the last one had. Sent again beside the fetched
  /// snapshot it would have the snapshot refused too, so it is left out.
  @Test
  void aFetchedSnapshotIsUsedWithoutTheBlockListTheRestartedEngineRefused() throws Exception {
    var gone = "d".repeat(64);
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", gone, 100);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> gone.equals(selected(session, false)));
    long before = session.connectionGeneration();
    Files.writeString(Path.of(log + ".refuse-d"), "");

    store("manifests", MANIFEST, 300);
    onForeground(session::restart);
    onForeground(() -> startup.fetched(MANIFEST, null));

    await(
        () -> session.connectionGeneration() != before && MANIFEST.equals(selected(session, true)));
    assertNull(selected(session, false));
    var request = contextRequests().getLast();
    assertEquals(MANIFEST, request.get("snapshot"));
    assertFalse(request.containsKey("registry"), "the refused block list is not sent again");
    assertNull(EngineTestHooks.problem(startup));
  }

  /// The user cleared both inputs, so a restart has nothing to choose again, yet the session still
  /// holds the files of an earlier connection. A fetched snapshot is used without that block list.
  @Test
  void aFetchAfterARestartDoesNotBringBackABlockListTheUserCleared() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", OLD_REGISTRY, 100);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> OLD_REGISTRY.equals(selected(session, false)));
    // Stopping and starting the engine leaves these files with the session for the next engine.
    onForeground(session::disconnect);
    onForeground(startup::restart);
    await(() -> running(session) && OLD_REGISTRY.equals(selected(session, false)));
    choose(startup, LanguageContext.Change.CLEAR, LanguageContext.Change.CLEAR).get();
    assertNull(selected(session, false));
    long before = session.connectionGeneration();

    store("manifests", MANIFEST, 300);
    onForeground(session::restart);
    onForeground(() -> startup.fetched(MANIFEST, null));

    await(
        () -> session.connectionGeneration() != before && MANIFEST.equals(selected(session, true)));
    var request = contextRequests().getLast();
    assertEquals(MANIFEST, request.get("snapshot"));
    assertFalse(request.containsKey("registry"), "a cleared block list stays cleared");
    assertNull(selected(session, false));
  }

  /// A site with nothing stored has no context. The user's choice is refused while a fetch waits
  /// for it, and the fetch is then used as on opening the site.
  @Test
  void aFetchIsUsedWhenAChoiceItWaitedForIsRefusedOnASiteWithNothingStored() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> running(session));
    assertEquals("No world snapshot saved", waitForSummary(startup));

    store("manifests", MANIFEST, 300);
    store("registry", NEW_REGISTRY, 300);
    var refused = new AtomicReference<java.util.concurrent.CompletableFuture<LanguageContext>>();
    onForeground(() -> {
      refused.set(
          startup.choose(LanguageContext.Change.select(REFUSED), LanguageContext.Change.KEEP));
      startup.fetched(MANIFEST, NEW_REGISTRY);
    });

    await(() -> MANIFEST.equals(selected(session, true)));
    assertEquals(NEW_REGISTRY, selected(session, false));
    assertTrue(refused.get().isCompletedExceptionally());
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty(), "a refused choice is not remembered");
  }

  @Test
  void aFetchTheEngineRestartsDuringIsChosenByTheNextOne() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    long before = session.connectionGeneration();

    // The fetched file is still loading when the engine restarts.
    onForeground(() -> startup.fetched(SLOW, null));
    await(
        () -> contextRequests().stream().anyMatch(request -> SLOW.equals(request.get("snapshot"))));
    onForeground(session::restart);

    await(() -> session.connectionGeneration() != before && SLOW.equals(selected(session, true)));
    onForeground(() -> {});
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  /// Opens a site on a stored snapshot and fetches one the engine refuses.
  private LanguageStartup refusedFetch(LanguageServerSession session) throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    var startup = startup(session);
    begin(startup);
    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    onForeground(() -> startup.fetched(REFUSED, null));
    await(() -> EngineTestHooks.problem(startup) != null);
    return startup;
  }

  @Test
  void aFetchedFileTheEngineRefusesSaysSoAndOffersAnotherSnapshot() throws Exception {
    var session = session();
    var startup = refusedFetch(session);

    var problem = EngineTestHooks.problem(startup);
    assertEquals("The engine couldn’t use the selected world snapshot.", problem.headline());
    assertEquals("The fetched files are saved. Choose one to use it.", problem.reason());
    assertEquals("engine.change-snapshot", problem.actionId());
    assertEquals("Change world snapshot…", problem.actionLabel());
    assertNotNull(problem.details());
    assertEquals(NEW_SNAPSHOT, selected(session, true), "the snapshot in use stays");
    assertTrue(preferences.siteContext(site).isEmpty());
  }

  @Test
  void aRefusedFetchIsNoLongerReportedOnceTheEngineRestarts() throws Exception {
    var session = session();
    var startup = refusedFetch(session);

    onForeground(session::restart);

    await(() -> EngineTestHooks.problem(startup) == null);
  }

  @Test
  void aRefusedFetchIsNoLongerReportedOnceTrustIsRemoved() throws Exception {
    var session = session();
    var startup = refusedFetch(session);

    onForeground(() -> EngineTestHooks.forgetTrust(startup));

    assertNull(EngineTestHooks.problem(startup));
  }

  /// A site whose user chose an older snapshot and block list, open on them.
  private LanguageServerSession pinnedSite(LanguageStartup[] opened) throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, OLD_SNAPSHOT, OLD_REGISTRY);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", OLD_REGISTRY, 100);
    store("registry", NEW_REGISTRY, 200);
    var session = session();
    opened[0] = startup(session);
    begin(opened[0]);
    await(() -> OLD_SNAPSHOT.equals(selected(session, true)));
    return session;
  }

  private boolean chosen(LanguageStartup startup, boolean snapshot) {
    try {
      return foreground.submit(() -> startup.chosen(snapshot)).get();
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }

  @Test
  void followingTheNewestFetchForgetsOnlyThatChoiceAndStaysForgotten() throws Exception {
    var opened = new LanguageStartup[1];
    var session = pinnedSite(opened);
    var startup = opened[0];
    assertTrue(chosen(startup, true));
    assertTrue(chosen(startup, false));

    onForeground(() -> startup.followNewest(true, false));

    await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
    assertEquals(OLD_REGISTRY, selected(session, false), "the block list stays chosen");
    onForeground(() -> {});
    assertEquals(
        new StudioPreferences.SiteContext(null, OLD_REGISTRY),
        preferences.siteContext(site).orElseThrow());
    assertFalse(chosen(startup, true));
    assertTrue(chosen(startup, false));

    // The next fetch is followed for the snapshot only.
    store("manifests", MANIFEST, 50);
    onForeground(() -> startup.fetched(MANIFEST, NEW_REGISTRY));
    await(() -> MANIFEST.equals(selected(session, true)));
    assertEquals(OLD_REGISTRY, selected(session, false));
    session.close();

    // And after the site is opened again, by a Studio that reads the saved preferences.
    var file = temp.resolve("config/preferences.properties");
    await(() -> {
      try {
        return !Files.readString(file).contains(OLD_SNAPSHOT);
      } catch (IOException notWritten) {
        return false;
      }
    });
    preferences = new StudioPreferences(file);
    var reopened = session();
    begin(startup(reopened));
    await(() -> reopened.context().isPresent());
    assertEquals(MANIFEST, selected(reopened, true), "the newest stored, not the old choice");
    assertEquals(OLD_REGISTRY, selected(reopened, false));
  }

  @Test
  void theEngineDialogSaysWhatIsChosenAndOffersToFollowTheNewestFetch() throws Exception {
    var opened = new LanguageStartup[1];
    var session = pinnedSite(opened);
    var startup = opened[0];
    var panel = new AtomicReference<LanguageConnectionPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(
          EngineTestHooks.connectionPanel(
              site,
              session,
              WorkspaceEngine.none(),
              new LanguageConnectionPanel.AssetArchive(
                  java.util.Optional::empty, () -> {}, () -> {}),
              new LanguageConnectionPanel.SiteTrust(() -> true, () -> {})));
      panel
          .get()
          .following(
              EngineTestHooks.following(
                  snapshot -> chosen(startup, snapshot),
                  (snapshot, registry) ->
                      foreground.execute(() -> startup.followNewest(snapshot, registry)),
                  (snapshot, registry) -> choose(startup, snapshot, registry)));
    });
    try {
      await(() -> onEdt(() -> allText(panel.get()).contains("chosen for this site")));
      assertTrue(
          onEdt(() -> allText(panel.get()).contains("Block list chosen for this site.")),
          onEdt(() -> allText(panel.get())));

      SwingUtilities.invokeAndWait(() -> {
        var chooser = combo(panel.get(), "World snapshot");
        for (int i = 0; i < chooser.getItemCount(); i++)
          if (chooser.getItemAt(i).toString().equals("Follow the newest fetch"))
            chooser.setSelectedIndex(i);
        assertEquals("Follow the newest fetch", chooser.getSelectedItem().toString());
        button(panel.get(), "Use selected files").doClick();
      });

      await(() -> NEW_SNAPSHOT.equals(selected(session, true)));
      await(() -> onEdt(() -> allText(panel.get()).contains("follows the newest fetch")));
      assertTrue(onEdt(() -> allText(panel.get()).contains("Block list chosen for this site.")));
      assertEquals(OLD_REGISTRY, preferences.siteContext(site).orElseThrow().registry());
      assertNull(preferences.siteContext(site).orElseThrow().snapshot());
    } finally {
      SwingUtilities.invokeAndWait(() -> EngineTestHooks.close(panel.get()));
    }
  }

  private static <T> T onEdt(java.util.function.Supplier<T> read) {
    var result = new AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    return result.get();
  }

  @SuppressWarnings("unchecked")
  private static javax.swing.JComboBox<Object> combo(Component root, String name) {
    if (root instanceof javax.swing.JComboBox<?> box
        && name.equals(box.getAccessibleContext().getAccessibleName()))
      return (javax.swing.JComboBox<Object>) box;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = combo(child, name);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void aFetchThatEndsBeforeTheEngineRunsIsChosenWhenItStarts() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", OLD_SNAPSHOT, 100);
    store("snapshots", NEW_SNAPSHOT, 200);
    var session = session();
    var startup = startup(session);
    onForeground(() -> startup.fetched(OLD_SNAPSHOT, null));

    begin(startup);
    await(() -> session.context().isPresent());

    assertEquals(1, contextRequests().size());
    assertEquals(OLD_SNAPSHOT, selected(session, true));
  }

  @Test
  void anEngineTheUserChoosesStartsTheServiceAndIsRememberedForTheNextSite() throws Exception {
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    assertEquals(LanguageStartup.Phase.NO_ENGINE, startup.phase());

    // The user chose an engine outside the runtimes folder, which a later site should still find.
    var mine = StandInServe.install(temp.resolve("mine"), temp, log);
    chosen = mine.executable().getParent();
    onForeground(() -> EngineTestHooks.chooseEngine(startup));
    await(() -> running(session));

    assertEquals(List.of(mine.executable().toString(), "serve"), session.command());
    assertEquals(mine.executable(), preferences.enginePath().orElseThrow());
    assertEquals(LanguageStartup.Phase.RUNNING, startup.phase());
    session.close();

    var next = session();
    begin(startup(next));
    await(() -> running(next));
    assertEquals(List.of(mine.executable().toString(), "serve"), next.command());
  }

  @Test
  void failedStoredInputDispatchEndsTheDefaultSelectionWithAnExplanation() throws Exception {
    var installation = new Engine(installRuntime("normal").resolve("ae"));
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            WorkspaceEngine.fixed(installation),
            (path, reply) -> fail("This site already has a trust choice."),
            task -> {
              throw new java.util.concurrent.RejectedExecutionException();
            },
            foreground,
            messages::add);
    startups.add(startup);
    var terminal = new java.util.concurrent.CountDownLatch(1);
    startup.onChange(() -> {
      if (EngineTestHooks.canRetryContext(startup)) terminal.countDown();
    });
    begin(startup);
    assertTrue(terminal.await(5, TimeUnit.SECONDS));
    assertTrue(running(session));
    assertTrue(contextRequests().isEmpty());
    assertNotNull(EngineTestHooks.problem(startup).details());
    assertEquals("language.retry-saved-files", EngineTestHooks.problem(startup).actionId());
  }

  @Test
  void whatIsNotAnEngineIsRefusedWithTheReason() throws Exception {
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);

    chosen = Files.createDirectories(temp.resolve("empty"));
    onForeground(() -> EngineTestHooks.chooseEngine(startup));
    onForeground(() -> {});

    assertEquals(LanguageStartup.Phase.NO_ENGINE, startup.phase());
    assertTrue(preferences.enginePath().isEmpty());
    assertTrue(messages.getLast().contains("There is no ae file in"), messages.toString());
  }

  @Test
  void theTrustBannerDoesNotOpenAnotherPendingConfirmation() throws Exception {
    var session = session();
    var pending = new AtomicReference<Consumer<Boolean>>();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            preferences,
            engines(),
            (path, reply) -> {
              asked.incrementAndGet();
              assertTrue(pending.compareAndSet(null, reply));
            },
            Runnable::run,
            foreground,
            messages::add);
    startups.add(startup);
    begin(startup);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var banners = EngineTestHooks.banners(session, diagnostic -> {}, false, startup);
      var banner = banners.bannerFor(Path.of("site.ae"));
      var trust = button(banner, "Trust this site…");
      assertNotNull(trust);
      trust.doClick();
      assertEquals(1, asked.get(), "The startup confirmation is still open.");
      pending.getAndSet(null).accept(false);
      trust.doClick();
      assertEquals(2, asked.get(), "Cancel leaves a later invitation to trust.");
      pending.getAndSet(null).accept(true);
      trust.doClick();
      assertEquals(2, asked.get(), "A confirmed site does not ask again.");
    });
    onForeground(() -> {});

    assertTrue(startup.trusted());
  }

  @Test
  void aSiteWithNoEngineSaysWhatIsMissingAndItsButtonChoosesOne() throws Exception {
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    var installed = installRuntime("chosen");
    chosen = installed;

    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var banners = EngineTestHooks.banners(session, diagnostic -> {}, false, startup);
        var shown = banners.bannerFor(Path.of("site.ae"));
        var text = allText(shown);
        assertTrue(text.contains("No engine found."), text);
        assertTrue(text.contains("check designs and show the preview"), text);
        var choose = button(shown, "Choose engine…");
        assertNotNull(choose);
        assertTrue(choose.isEnabled());
        var host = new javax.swing.JPanel(new java.awt.BorderLayout());
        host.add(shown, java.awt.BorderLayout.NORTH);
        StudioTheme.bg(host, "surface-editor");
        host.setSize(720, 360);
        layoutBanner(host);
        var image =
            new java.awt.image.BufferedImage(
                host.getWidth(), host.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        host.printAll(graphics);
        graphics.dispose();
        try {
          javax.imageio.ImageIO.write(
              image, "png", output.resolve("no-engine-" + theme.id() + ".png").toFile());
        } catch (IOException failure) {
          throw new java.io.UncheckedIOException(failure);
        }
      });
    }
    SwingUtilities.invokeAndWait(() ->
        button(
                EngineTestHooks.banners(session, diagnostic -> {}, false, startup)
                    .bannerFor(Path.of("site.ae")),
                "Choose engine…")
            .doClick());
    await(() -> running(session));

    assertEquals(List.of(installed.resolve("ae").toString(), "serve"), session.command());
    assertEquals(LanguageStartup.Phase.RUNNING, startup.phase());
    SwingUtilities.invokeAndWait(() ->
        assertNull(
            EngineTestHooks.banners(session, diagnostic -> {}, false, startup)
                .bannerFor(Path.of("site.ae"))));
  }

  private static void layoutBanner(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) layoutBanner(nested);
    }
  }

  @Test
  void acceptedSnapshotDateFollowsTheSavedFile() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    store("snapshots", NEW_SNAPSHOT, 200);
    store("registry", NEW_REGISTRY, 200);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> session.context().isPresent());
    var expected =
        "File modified "
            + org.assemblyengine.studio.ui.Dates.format(java.time.Instant.ofEpochSecond(200));
    await(() -> expected.equals(summary(startup)));
    assertFalse(summary(startup).contains(NEW_SNAPSHOT.substring(0, 8)));
  }

  @Test
  void restartingAfterAnIntentionalStopLaunchesTheRememberedEngine() throws Exception {
    installRuntime("one");
    preferences.setSiteTrust(site, true);
    var session = session();
    var startup = startup(session);
    begin(startup);
    await(() -> running(session));
    onForeground(session::disconnect);
    assertFalse(session.connected());
    onForeground(startup::restart);
    await(() -> running(session));
    assertEquals(LanguageStartup.Phase.RUNNING, startup.phase());
  }

  private static JButton button(Component root, String text) {
    if (root instanceof JButton button && text.equals(button.getText())) return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = button(child, text);
        if (found != null) return found;
      }
    return null;
  }

  private static String allText(Component root) {
    var text = new StringBuilder();
    if (root instanceof JLabel label && label.getText() != null) text.append(label.getText());
    if (root instanceof javax.swing.text.JTextComponent field) text.append(field.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(' ').append(allText(child));
    return text.toString();
  }

  @Test
  void worldLaunchWaitsForRecoveryAndInspectsEvenWhenTheSiteWasTrusted() throws Exception {
    installRuntime("one");
    site = site.toRealPath();
    Files.delete(site.resolve("site.ae"));
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        Files.createDirectory(site.resolve("bay")).resolve("assembly.ae"), "assembly bay {}");
    Files.writeString(
        Files.createDirectory(site.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var origin = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(site, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", origin, origin),
            new WorldInspection.Pending(
                ".ae-world/ownership/pending.json", "index", "ae world settle"));
    var session = session();
    var startup = startup(session);
    var ready = new AtomicBoolean();
    var scope = new SiteScope(site, world);
    startup.bindWorld(scope, ready::get);
    preferences.setSiteTrust(site, true);
    begin(startup);
    onForeground(startup::restart);
    assertFalse(session.connected());
    assertEquals(0, searched.get());
    assertEquals("hall · bay", scope.label());
    assertTrue(scope.settlementReason(session).contains("ae world settle"));
    ready.set(true);
    begin(startup);
    // The legacy stand-in does not implement inspect. It must never be used for serve.
    await(() -> session.refusal().isPresent());
    assertTrue(session.world().isEmpty());
    assertTrue(received().stream().noneMatch(event -> "initialize".equals(event.get("method"))));
  }
}
