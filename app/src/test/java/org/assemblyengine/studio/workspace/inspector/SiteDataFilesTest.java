package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.artifacts.WorldPlanInputs;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.forms.DataFiles;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What Studio says of the files a setting names, against the engine Studio is pinned to.
class SiteDataFilesTest {
  private static final String PLAIN = "fixture.test:kits/plain.aekit";
  private static final Path DESIGN = Path.of("deck.ae");
  // The legend names a role the kit lacks.
  private static final String BROKEN =
      """
      kit %s {
        version = 1
        roles = { stone = "minecraft:stone" }
        legend = { s = stone q = quartz }
      }

      section low {
        bay = 1
        at = [0, 0]
        rows = [ "sss" ]
      }
      """;
  private static final String GOOD =
      """
      kit %s {
        version = 1
        roles = { stone = "%s" }
        legend = { s = stone }
      }

      section low {
        bay = 1
        at = [0, 0]
        rows = [ "sss" ]
      }
      """;

  @TempDir Path temporary;

  private final List<Path> opened = new ArrayList<>();
  private final AtomicReference<Path> chosen = new AtomicReference<>();

  // Plant: a kit with findings or a path with no file that reads like any other.
  @Test
  void namesAKitCountsItsFindingsAndSaysWhenThereIsNoFile() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var files = files(site, server);

      assertState(files, "kits/yard.aekit", state("yard", null, true));
      assertState(files, PLAIN, state("plain", null, true));
      assertState(
          files,
          "kits/gone.aekit",
          new DataFiles.State(Optional.empty(), Optional.of("No file at this path."), false));
      var one = "1 finding in this kit. Open it to see it.";
      assertState(files, "kits/broken.aekit", state(null, one, true));
      // No design names the spare kit, so the server holds no finding of it.
      assertState(files, "kits/spare.aekit", state(null, one, true));
    }
  }

  // Plant: a count that leaves out what only the design's check finds, such as a block the
  // world does not have.
  @Test
  void countsTheFindingsTheServerHoldsForAKit() throws Exception {
    var site = Files.createDirectories(temporary.resolve("fake"));
    var kit = Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit");
    // The stand-in engine reads this kit, so only the server's findings are against it.
    Files.writeString(kit, "stone=s\n[wall]\nleft |s| right\n");
    var engine = new FakeKitEngine();
    engine.diagnostics(
        List.of(
            finding("data/kits/wall.aekit"),
            finding("data/kits/wall.aekit"),
            finding("data/kits/other.aekit"),
            finding("library/data/kits/wall.aekit")));
    var latest = new AtomicReference<DataFiles.State>();

    SwingUtilities.invokeAndWait(
        () -> files(site, engine.server()).watch("kits/wall.aekit", true, latest::set));

    var two = "2 findings in this kit. Open it to see them.";
    await(latest, found -> found.problem().equals(Optional.of(two)));
  }

  // Plant: a value read once, so a finding the next check brings never shows, or a watch that
  // goes on listening after its row has gone.
  @Test
  void followsTheFindingsAsTheServerComesToHoldThem() throws Exception {
    var site = Files.createDirectories(temporary.resolve("fake"));
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit"),
        "stone=s\n[wall]\nleft |s| right\n");
    var engine = new FakeKitEngine();
    var latest = new AtomicReference<DataFiles.State>();
    var watch = new AtomicReference<DataFiles.Watch>();
    SwingUtilities.invokeAndWait(
        () -> watch.set(files(site, engine.server()).watch("kits/wall.aekit", true, latest::set)));
    await(latest, found -> found.problem().isEmpty() && found.openable());

    engine.diagnostics(List.of(finding("data/kits/wall.aekit")));
    engine.compiled("compile-2");

    var one = "1 finding in this kit. Open it to see it.";
    await(latest, found -> found.problem().equals(Optional.of(one)));
    SwingUtilities.invokeAndWait(() -> watch.get().close());
    assertEquals(0, engine.listening());
  }

  // Plant: a stopped engine that leaves a kit looking sound or its file unopenable.
  @Test
  void aStoppedEngineStillSaysWhetherTheFileIsThere() throws Exception {
    var site = Files.createDirectories(temporary.resolve("fake"));
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit"), "x\n");
    var engine = new FakeKitEngine();
    engine.state(LanguageServer.State.UNAVAILABLE);
    var files = files(site, engine.server());

    assertState(files, "kits/wall.aekit", state(null, null, true));
    assertState(
        files,
        "kits/gone.aekit",
        new DataFiles.State(Optional.empty(), Optional.of("No file at this path."), false));
  }

  // Plant: a typed path the rules would pass, or a lock read again on the event thread.
  @Test
  void refusesInBrowsesWordsFromTheLockAsLastRead() throws Exception {
    var site = site();
    Files.writeString(
        Files.createDirectories(site.resolve("data/tables")).resolve("rows.csv"), "a\n");
    var files = files(site, new FakeKitEngine().server());
    assertState(files, PLAIN, state(null, null, true));

    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          Optional.of("A kit setting takes only a .aekit file."),
          files.refusal("tables/rows.csv", true));
      assertEquals(Optional.empty(), files.refusal("tables/rows.csv", false));
      assertEquals(Optional.of("No file at this path."), files.refusal("kits/gone.aekit", true));
      assertEquals(Optional.empty(), files.refusal("kits/yard.aekit", true));
    });

    Files.delete(site.resolve("ae.lock"));
    SwingUtilities.invokeAndWait(
        () -> assertEquals(Optional.empty(), files.refusal(PLAIN, true), "no read here"));
    // The next look reads it.
    assertState(
        files,
        PLAIN,
        new DataFiles.State(
            Optional.empty(), Optional.of("The site locks no library named fixture.test."), false));
  }

  @Test
  void removingAndRestoringTheWorldLockRefreshesAnOpenKitSetting() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var latest = new AtomicReference<DataFiles.State>();
      var watch = new AtomicReference<DataFiles.Watch>();
      SwingUtilities.invokeAndWait(
          () -> watch.set(files(site, server).watch(PLAIN, true, latest::set)));
      try {
        await(latest, found -> found.equals(state("plain", null, true)));
        var lock = site.root().resolve("world.lock");
        var saved = Files.readString(lock);
        Files.delete(lock);
        await(
            latest,
            found ->
                found
                    .problem()
                    .equals(Optional.of("The site locks no library named fixture.test.")));
        Files.writeString(lock, saved);
        await(latest, found -> found.equals(state("plain", null, true)));
      } finally {
        SwingUtilities.invokeAndWait(() -> watch.get().close());
      }
    }
  }

  // Plant: a locked library's kit that has been edited and reads as fine.
  @Test
  void saysWhenALibraryKitsFilesDifferFromTheLock() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var latest = new AtomicReference<DataFiles.State>();
      var watch = new AtomicReference<DataFiles.Watch>();
      SwingUtilities.invokeAndWait(
          () -> watch.set(files(site, server).watch(PLAIN, true, latest::set)));
      await(latest, found -> found.equals(state("plain", null, true)));

      var kit = libraryKit(site.root());
      Files.writeString(kit, Files.readString(kit).replace("kit plain", "kit edited"));

      var changed = "The library fixture.test has changed since the site locked it.";
      await(latest, found -> found.problem().equals(Optional.of(changed)));
      SwingUtilities.invokeAndWait(() -> watch.get().close());
    }
  }

  // Plant: a note or a list that reads the disk while the kit is open with other text.
  @Test
  void readsAnOpenKitAsItIsBeingEdited() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      server.openDocument(
          Path.of("bay/data/kits/yard.aekit"), GOOD.formatted("edited", "minecraft:stone"));
      var files = files(site, server);
      assertState(files, "kits/yard.aekit", state("edited", null, true));

      var latest = new AtomicReference<List<DataFiles.Listed>>();
      SwingUtilities.invokeAndWait(() -> files.list(true, latest::set));
      await(latest, found -> found.contains(listed("kits/yard.aekit", "edited")));
    }
  }

  // Plant: an older answer about a kit that is shown over a newer one.
  @Test
  void anOlderAnswerThatArrivesLateIsDropped() throws Exception {
    var site = fake("! one\n");
    var engine = new FakeKitEngine();
    var latest = new AtomicReference<DataFiles.State>();
    var watch = new AtomicReference<DataFiles.Watch>();
    engine.hold();
    SwingUtilities.invokeAndWait(
        () -> watch.set(files(site, engine.server()).watch("kits/wall.aekit", true, latest::set)));
    waitFor(() -> engine.waiting() == 1);
    Files.writeString(site.resolve("data/kits/wall.aekit"), "! one\n! two\n");
    SwingUtilities.invokeAndWait(() -> watch.get().refresh());
    waitFor(() -> engine.waiting() == 2);

    engine.releaseNewestFirst();
    SwingUtilities.invokeAndWait(() -> {});

    var two = "2 findings in this kit. Open it to see them.";
    assertEquals(Optional.of(two), latest.get().problem());
  }

  // Plant: an older look at the disk that is shown over a newer one.
  @Test
  void anOlderLookAtTheDiskThatEndsLateIsDropped() throws Exception {
    var site = fake("x\n");
    var engine = new FakeKitEngine();
    engine.state(LanguageServer.State.UNAVAILABLE);
    var queued = new ArrayList<Runnable>();
    var latest = new AtomicReference<DataFiles.State>();
    var kit = site.resolve("data/kits/wall.aekit");
    SwingUtilities.invokeAndWait(() -> {
      var files =
          new SiteDataFiles(
              site, DESIGN, engine.server(), opened::add, queued::add, (parent, kits) -> null);
      var watch = files.watch("kits/wall.aekit", true, latest::set);
      watch.refresh();
    });
    // The read of the lock, then the two looks.
    assertEquals(3, queued.size());
    queued.get(0).run();
    queued.get(2).run();
    SwingUtilities.invokeAndWait(() -> {});
    Files.delete(kit);
    queued.get(1).run();
    SwingUtilities.invokeAndWait(() -> {});

    assertEquals(state(null, null, true), latest.get());
  }

  // Plant: a kit read on one connection and taken as read on the next.
  @Test
  void aNewConnectionReadsTheKitAgain() throws Exception {
    var site = fake("x\n! one\n");
    Files.writeString(site.resolve("data/kits/wall.aekit"), "! one\n");
    var engine = new FakeKitEngine();
    var latest = new AtomicReference<DataFiles.State>();
    SwingUtilities.invokeAndWait(
        () -> files(site, engine.server()).watch("kits/wall.aekit", true, latest::set));
    await(latest, found -> found.problem().isPresent());

    // The same text, which the engine on the new connection reads another way.
    engine.findsFault("two");
    engine.restart();

    var two = "2 findings in this kit. Open it to see them.";
    await(latest, found -> found.problem().equals(Optional.of(two)));
  }

  // Plant: a closed watch that still answers.
  @Test
  void aClosedWatchSaysNothingMore() throws Exception {
    var site = fake("! one\n");
    var engine = new FakeKitEngine();
    var told = new AtomicInteger();
    var watch = new AtomicReference<DataFiles.Watch>();
    engine.hold();
    SwingUtilities.invokeAndWait(() ->
        watch.set(
            files(site, engine.server())
                .watch("kits/wall.aekit", true, state -> told.incrementAndGet())));
    waitFor(() -> engine.waiting() == 1);

    SwingUtilities.invokeAndWait(() -> watch.get().close());
    engine.release();
    SwingUtilities.invokeAndWait(() -> {});

    assertEquals(0, told.get());
  }

  // Plant: a kit of any size read into the engine's request.
  @Test
  void aKitOverAMebibyteIsNotRead() throws Exception {
    var site = fake("! one\n" + "#\n".repeat(600_000));
    var files = files(site, new FakeKitEngine().server());

    assertState(files, "kits/wall.aekit", state(null, null, true));
  }

  private Path fake(String kit) throws Exception {
    var site = Files.createDirectories(temporary.resolve("fake"));
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit"), kit);
    return site;
  }

  private static Path libraryKit(Path site) throws Exception {
    try (var all = Files.walk(site.resolve(".ae-world/libraries"))) {
      return all.filter(file -> file.endsWith("data/kits/plain.aekit")).findFirst().orElseThrow();
    }
  }

  private static void waitFor(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "timed out");
      Thread.sleep(20);
    }
  }

  private static LanguageServer.Diagnostic finding(String file) {
    return new LanguageServer.Diagnostic(file, 0, 0, 1, 1, "AE2602", null, null, "A finding.");
  }

  // Plant: a value read once, so a kit mended in place keeps its old findings.
  @Test
  void aMendedKitIsReadAgain() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var latest = new AtomicReference<DataFiles.State>();
      var watch = new AtomicReference<DataFiles.Watch>();
      SwingUtilities.invokeAndWait(
          () -> watch.set(files(site, server).watch("kits/spare.aekit", true, latest::set)));
      await(latest, found -> found.problem().isPresent());

      Files.writeString(
          site.root().resolve("bay/data/kits/spare.aekit"),
          GOOD.formatted("spare", "minecraft:stone"));
      SwingUtilities.invokeAndWait(() -> watch.get().refresh());

      await(latest, found -> found.equals(state("spare", null, true)));
      SwingUtilities.invokeAndWait(() -> watch.get().close());
    }
  }

  @Test
  void listsTheKitsWithTheNamesTheEngineReads() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var latest = new AtomicReference<List<DataFiles.Listed>>();
      SwingUtilities.invokeAndWait(() -> files(site, server).list(true, latest::set));

      var expected =
          List.of(
              listed("kits/broken.aekit", null),
              listed("kits/spare.aekit", null),
              listed("kits/yard.aekit", "yard"),
              listed(PLAIN, "plain"));
      await(latest, expected::equals);
    }
  }

  @Test
  void aSecondHardLinkAfterInspectionDisablesBothAssemblyAndLibraryKits() throws Exception {
    var site = world();
    var documents = DemoSite.openWorld(site.inspection());
    var files = files(site, new FakeKitEngine().server());
    var own = site.root().resolve("bay/data/kits/yard.aekit");
    var locked = libraryKit(site.root());
    var names = List.of("kits/yard.aekit", PLAIN);
    var listed = new CompletableFuture<List<DataFiles.Listed>>();
    files.list(true, listed::complete);
    assertTrue(
        listed.get(30, TimeUnit.SECONDS).stream()
            .map(DataFiles.Listed::value)
            .toList()
            .containsAll(names));
    Files.createLink(temporary.resolve("yard.aekit"), own);
    Files.createLink(temporary.resolve("plain.aekit"), locked);
    for (var kit : List.of(own, locked))
      assertThrows(
          IOException.class,
          () -> StudioDocument.openWorld(documents, site.root().relativize(kit)));
    SwingUtilities.invokeAndWait(() -> names.forEach(files::open));
    assertTrue(opened.isEmpty());
    for (var kits : List.of(true, false)) {
      var result = new CompletableFuture<List<DataFiles.Listed>>();
      files.list(kits, result::complete);
      assertTrue(
          result.get(30, TimeUnit.SECONDS).stream()
              .noneMatch(entry -> names.contains(entry.value())));
    }
    for (var value : names)
      assertState(
          files,
          value,
          new DataFiles.State(Optional.empty(), Optional.of("No file at this path."), false));
  }

  @Test
  void libraryDataWithoutADocumentLoaderHasNoOpenAction() throws Exception {
    var site = world();
    var library = libraryKit(site.root()).getParent().getParent().getParent();
    var notes = Files.writeString(library.resolve("data/notes.txt"), "Notes");
    var documents = DemoSite.openWorld(site.inspection());
    assertThrows(
        IOException.class,
        () -> StudioDocument.openWorld(documents, site.root().relativize(notes)));
    var files = files(site, new FakeKitEngine().server());
    var latest = new AtomicReference<DataFiles.State>();
    var value = "fixture.test:notes.txt";
    var watch = new AtomicReference<DataFiles.Watch>();
    SwingUtilities.invokeAndWait(() -> watch.set(files.watch(value, false, latest::set)));
    try {
      await(latest, state -> state.problem().isEmpty());
      assertFalse(latest.get().openable());
      SwingUtilities.invokeAndWait(() -> files.open(value));
      assertTrue(opened.isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(() -> watch.get().close());
    }
  }

  @Test
  void opensTheFileAValueNames() throws Exception {
    var site = world();
    try (var server = serve(site)) {
      var files = files(site, server);
      // A library's file has a folder only once the lock is read, which every listing does first.
      var listed = new CompletableFuture<Void>();
      files.list(false, values -> listed.complete(null));
      listed.get(30, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        files.open(PLAIN);
        files.open("kits/yard.aekit");
        files.open("kits/gone.aekit");
      });

      assertEquals(2, opened.size(), () -> opened.toString());
      assertTrue(opened.getFirst().startsWith(".ae-world/libraries"), () -> opened.toString());
      assertTrue(opened.getFirst().endsWith("data/kits/plain.aekit"), () -> opened.toString());
      assertEquals(Path.of("bay/data/kits/yard.aekit"), opened.getLast());
      var library = opened.getFirst().subpath(0, 3);
      assertTrue(
          WorldPlanInputs.verifyLock(
                  site.world(), SitePath.observe(site.root(), Path.of("world.lock")))
              .contains(library));
      var documents = DemoSite.openWorld(site.inspection());
      assertNotNull(StudioDocument.openWorld(documents, opened.getFirst()).readOnlyReason());
      assertNull(StudioDocument.openWorld(documents, opened.getLast()).readOnlyReason());
    }
  }

  @Test
  void aChosenFileGivesItsValueOrWhyNot() throws Exception {
    var site = world();
    var outside = Files.writeString(temporary.resolve("outside.aekit"), "\n");
    try (var server = serve(site)) {
      var files = files(site, server);
      chosen.set(site.root().resolve("bay/data/kits/yard.aekit"));
      assertEquals(
          Optional.of(new DataFiles.Browsed.Value("kits/yard.aekit")),
          files.browse(new JPanel(), true));
      chosen.set(outside);
      assertTrue(
          files.browse(new JPanel(), true).orElseThrow()
                  instanceof DataFiles.Browsed.Refused refused
              && refused.reason().startsWith("That file is outside this site."));
      chosen.set(null);
      assertEquals(Optional.empty(), files.browse(new JPanel(), true));
      assertTrue(
          Files.notExists(site.root().resolve("bay/data/outside.aekit")), "nothing was copied");
    }
  }

  private Path site() throws Exception {
    var site =
        LinkSite.create(
            temporary.resolve("site"),
            """
            test_link unused {}
            """);
    var kits = Files.createDirectories(site.resolve("data/kits"));
    Files.writeString(kits.resolve("yard.aekit"), GOOD.formatted("yard", "minecraft:stone"));
    Files.writeString(kits.resolve("broken.aekit"), BROKEN.formatted("broken"));
    Files.writeString(kits.resolve("spare.aekit"), BROKEN.formatted("spare"));
    Files.writeString(
        site.resolve(DESIGN),
        """
        test_deck yard_deck {
          kit = "kits/yard.aekit"
        }

        test_deck broken_deck {
          kit = "kits/broken.aekit"
        }
        """);
    return site;
  }

  private SiteScope world() throws Exception {
    var ae = LinkSite.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    return WorldServeFixture.scope(ae, WorldServeFixture.convert(ae, site()));
  }

  private static LanguageServerSession serve(SiteScope site) throws Exception {
    var server = WorldServeFixture.connect(LinkSite.runtime().resolve("ae"), site.root());
    var design = site.dataOwner().resolve(DESIGN);
    server.openDocument(design, Files.readString(site.root().resolve(design)));
    // The broken kit is a finding of the check, so it never passes.
    EngineWaits.await(
        server,
        () -> server.completedDesignCheck().isPresent(),
        Duration.ofSeconds(60),
        () -> "the world was not checked: " + server.diagnostics());
    return server;
  }

  private SiteDataFiles files(SiteScope site, LanguageServer server) {
    return new SiteDataFiles(
        site,
        site.dataOwner().resolve(DESIGN),
        server,
        opened::add,
        work -> Thread.ofVirtual().start(work),
        (parent, kit) -> Optional.ofNullable(chosen.get()));
  }

  private SiteDataFiles files(Path site, LanguageServer server) {
    return new SiteDataFiles(
        site,
        DESIGN,
        server,
        opened::add,
        work -> Thread.ofVirtual().start(work),
        (parent, kit) -> Optional.ofNullable(chosen.get()));
  }

  private static DataFiles.State state(String kit, String problem, boolean openable) {
    return new DataFiles.State(Optional.ofNullable(kit), Optional.ofNullable(problem), openable);
  }

  private static DataFiles.Listed listed(String value, String kit) {
    return new DataFiles.Listed(value, Optional.ofNullable(kit));
  }

  private static void assertState(SiteDataFiles files, String value, DataFiles.State expected)
      throws Exception {
    var latest = new AtomicReference<DataFiles.State>();
    var watch = new AtomicReference<DataFiles.Watch>();
    SwingUtilities.invokeAndWait(() -> watch.set(files.watch(value, true, latest::set)));
    try {
      await(latest, expected::equals);
    } finally {
      SwingUtilities.invokeAndWait(() -> watch.get().close());
    }
  }

  private static <T> void await(AtomicReference<T> latest, Predicate<T> wanted) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (latest.get() == null || !wanted.test(latest.get())) {
      assertTrue(System.nanoTime() < deadline, () -> "last answer: " + latest.get());
      Thread.sleep(20);
    }
  }
}
