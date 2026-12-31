package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.FakeAe;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The commands of the way from a server to a site, against a stand-in `ae` that prints the events
/// the Engine's contracts give.
class StartCommandsTest {
  @TempDir Path temp;

  private Path site() throws Exception {
    return Files.createDirectories(temp.resolve("site")).toRealPath();
  }

  @Test
  void infoListsTheDimensionsOfTheServer() throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    var servers = temp.resolve("servers.json");
    var invocation = ServerInfo.invocation(ae.executable(), site(), servers, "main");
    assertEquals(
        List.of("--json", "info", "--servers", servers.toString(), "--server", "main"),
        invocation.arguments());
    var outcome = new ServerInfo().run(invocation, null);
    var found = assertInstanceOf(EngineOutcome.Done.class, outcome);
    var info = (ServerInfo.Info) found.value();
    assertEquals("1.20.1", info.game());
    assertEquals("0.2.0", info.protocol());
    assertEquals(
        List.of(
            new ServerInfo.Dimension("minecraft:overworld", -64, 384),
            new ServerInfo.Dimension("minecraft:the_nether", 0, 256)),
        info.dimensions());
    assertEquals(1, ae.calls().size());
    assertTrue(ae.calls().get(0).startsWith(site().toString() + " --json info --servers"));
  }

  @Test
  void infoRejectsDimensionsThatCannotNameAnAssembly() throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    var invocation = ServerInfo.invocation(ae.executable(), site(), temp.resolve("s.json"), "main");
    for (var id : List.of("missing_namespace", "test:", "test:bad path", "a:" + "b".repeat(255))) {
      ae.info(id, "1.20.1");
      assertInstanceOf(EngineOutcome.Invalid.class, new ServerInfo().run(invocation, null));
    }
  }

  @Test
  void aSyncModThatIsTooOldIsARefusalWithTheEnginesFinding() throws Exception {
    var ae =
        new FakeAe(temp.resolve("bin"))
            .refuse(
                "info",
                "info",
                "AE6018",
                "too_old",
                "The sync mod does not speak the protocol of this engine: too_old.");
    var outcome =
        new ServerInfo()
            .run(
                ServerInfo.invocation(ae.executable(), site(), temp.resolve("s.json"), "main"),
                null);
    var refused = assertInstanceOf(EngineOutcome.Refused.class, outcome);
    assertTrue(refused.has("AE6018", "too_old"));
  }

  @Test
  void aServerThatCannotBeReachedIsAFailureThatNamesTheCause() throws Exception {
    var ae = new FakeAe(temp.resolve("bin")).unreachable("info", "info");
    var outcome =
        new ServerInfo()
            .run(
                ServerInfo.invocation(ae.executable(), site(), temp.resolve("s.json"), "main"),
                null);
    var failed = assertInstanceOf(EngineOutcome.Failed.class, outcome);
    assertEquals("io", failed.kind());
    assertTrue(failed.message().contains("ConnectException"));
  }

  @Test
  void aTiledFetchStreamsItsTilesAndEndsWithTheManifest() throws Exception {
    var ae = new FakeAe(temp.resolve("bin")).snapshot(3);
    var servers = temp.resolve("servers.json");
    var invocation =
        FetchTiles.snapshot(
            ae.executable(),
            site(),
            servers,
            "main",
            "minecraft:overworld",
            List.of("0,0,100,100", "-5,7,2,2"));
    assertEquals(
        List.of(
            "--json",
            "fetch",
            "snapshot",
            "--servers",
            servers.toString(),
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld",
            "--region",
            "0,0,100,100",
            "--region",
            "-5,7,2,2"),
        invocation.arguments());
    var outcome = new FetchTiles().runSnapshot(invocation, null);
    var done = assertInstanceOf(EngineOutcome.Done.class, outcome);
    assertEquals(".ae/manifests/" + FakeAe.MANIFEST + ".json", done.value());
    assertEquals(FakeAe.MANIFEST, FetchTiles.digest((String) done.value()));
  }

  @Test
  void aRegionIsFourWholeNumbersAndAFetchHasAtLeastOne() throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    for (var bad : List.of("1,2,3", "a,b,c,d", "1,2,3,4,5", "1,2,+3,4", "")) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              FetchTiles.snapshot(
                  ae.executable(), site(), temp.resolve("s.json"), "main", "x:y", List.of(bad)),
          bad);
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FetchTiles.snapshot(
                ae.executable(), site(), temp.resolve("s.json"), "main", "x:y", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FetchTiles.snapshot(
                ae.executable(),
                site(),
                Path.of("relative.json"),
                "main",
                "x:y",
                List.of("0,0,1,1")));
  }

  @Test
  void theRegistryFetchEndsWithTheDump() throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    var invocation =
        FetchRegistry.invocation(ae.executable(), site(), temp.resolve("s.json"), "main");
    var done =
        assertInstanceOf(EngineOutcome.Done.class, new FetchTiles().runRegistry(invocation, null));
    assertEquals(FakeAe.REGISTRY, FetchTiles.digest((String) done.value()));
  }

  @Test
  void assetsBuildNamesTheInputsAndTheArchive() throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    var out = temp.resolve("archive/1.20.1.zip");
    var invocation =
        AssetsBuild.invocation(
            ae.executable(),
            site(),
            "1.20.1",
            temp.resolve("client.jar"),
            out,
            temp.resolve("mods"));
    assertEquals(
        List.of(
            "--json",
            "assets",
            "build",
            "--game",
            "1.20.1",
            "--client",
            temp.resolve("client.jar").toString(),
            "--mods",
            temp.resolve("mods").toString(),
            "--out",
            out.toString()),
        invocation.arguments());
    Files.createDirectories(out.getParent());
    var done = assertInstanceOf(EngineOutcome.Done.class, new AssetsBuild().run(invocation, null));
    var built = (AssetsBuild.Built) done.value();
    assertEquals(9, built.entries());
    assertTrue(Files.isRegularFile(out), "the stand-in wrote the archive it was told to");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AssetsBuild.invocation(
                ae.executable(), site(), "1.20.1", Path.of("client.jar"), out, null));
  }

  @Test
  void eventsThatAreNotTheContractsAreInvalidAndACommandThatDoesNotStartIsNotRun()
      throws Exception {
    var ae = new FakeAe(temp.resolve("bin"));
    Files.writeString(temp.resolve("bin/info.out"), "not json\n");
    var invalid =
        new ServerInfo()
            .run(
                ServerInfo.invocation(ae.executable(), site(), temp.resolve("s.json"), "main"),
                null);
    assertInstanceOf(EngineOutcome.Invalid.class, invalid);
    var missing =
        new ServerInfo()
            .run(
                ServerInfo.invocation(
                    temp.resolve("nowhere"), site(), temp.resolve("s.json"), "main"),
                null);
    assertInstanceOf(EngineOutcome.NotRun.class, missing);
  }

  @Test
  void aTiledProgressEventIsAcceptedOnlyForATiledFetch() {
    var started = "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}\n";
    var tile =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"done\":1,\"event\":\"progress\","
            + "\"path\":\".ae/snapshots/"
            + "c".repeat(64)
            + ".json\",\"reused\":false,\"total\":1}\n";
    var manifest =
        "{\"event\":\"finished\",\"path\":\".ae/manifests/" + FakeAe.MANIFEST + ".json\"}\n";
    assertInstanceOf(
        FetchSnapshotEvents.Stored.class,
        FetchSnapshotEvents.parse(started + tile + manifest, 0, "main", true));
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class,
        FetchSnapshotEvents.parse(started + tile + manifest, 0, "main", false));
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class,
        FetchSnapshotEvents.parse(
            started + manifest.replace("manifests", "snapshots"), 0, "main", true));
  }
}
