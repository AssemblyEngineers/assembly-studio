package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.forms.DataFiles;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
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
    var site = site();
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
            finding("data/kits/other.aekit")));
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

  private static LanguageServer.Diagnostic finding(String file) {
    return new LanguageServer.Diagnostic(file, 0, 0, 1, 1, "AE2602", null, null, "A finding.");
  }

  // Plant: a value read once, so a kit mended in place keeps its old findings.
  @Test
  void aMendedKitIsReadAgain() throws Exception {
    var site = site();
    try (var server = serve(site)) {
      var latest = new AtomicReference<DataFiles.State>();
      var watch = new AtomicReference<DataFiles.Watch>();
      SwingUtilities.invokeAndWait(
          () -> watch.set(files(site, server).watch("kits/spare.aekit", true, latest::set)));
      await(latest, found -> found.problem().isPresent());

      Files.writeString(
          site.resolve("data/kits/spare.aekit"), GOOD.formatted("spare", "minecraft:stone"));
      SwingUtilities.invokeAndWait(() -> watch.get().refresh());

      await(latest, found -> found.equals(state("spare", null, true)));
      SwingUtilities.invokeAndWait(() -> watch.get().close());
    }
  }

  @Test
  void listsTheKitsWithTheNamesTheEngineReads() throws Exception {
    var site = site();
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
  void opensTheFileAValueNames() throws Exception {
    var site = site();
    try (var server = serve(site)) {
      var files = files(site, server);
      SwingUtilities.invokeAndWait(() -> {
        files.open(PLAIN);
        files.open("kits/yard.aekit");
        files.open("kits/gone.aekit");
      });

      assertEquals(2, opened.size(), () -> opened.toString());
      assertTrue(opened.getFirst().startsWith(".ae/libraries"), () -> opened.toString());
      assertTrue(opened.getFirst().endsWith("data/kits/plain.aekit"), () -> opened.toString());
      assertEquals(Path.of("data/kits/yard.aekit"), opened.getLast());
    }
  }

  @Test
  void aChosenFileGivesItsValueOrWhyNot() throws Exception {
    var site = site();
    var outside = Files.writeString(temporary.resolve("outside.aekit"), "\n");
    try (var server = serve(site)) {
      var files = files(site, server);
      chosen.set(site.resolve("data/kits/yard.aekit"));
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
      assertTrue(Files.notExists(site.resolve("data/outside.aekit")), "nothing was copied");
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

  private static LiveLanguageServer serve(Path site) throws Exception {
    var ae = LinkSite.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), site);
    server.openDocument(DESIGN, Files.readString(site.resolve(DESIGN)));
    // The broken kit is a finding of the check, so it never passes.
    EngineWaits.await(
        server,
        () -> server.status().map(status -> status.checks().get("source")).isPresent(),
        Duration.ofSeconds(60),
        () -> "the site was not checked: " + server.status());
    return server;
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
