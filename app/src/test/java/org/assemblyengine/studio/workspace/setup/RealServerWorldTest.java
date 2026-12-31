package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldInspect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Supply AE_WORLD_CREATE_RUNTIME and AE_WORLD_FIXTURES. The latter holds the synthetic info,
/// snapshot and registry replies for a 0,0,1,1 fetch in the End. The snapshot is a two-line stream
/// with solid stone through y=63, then air. The registry includes stone and glass.
class RealServerWorldTest {
  @Test
  void createsTheReviewedWorldBeforeFetchingFromTheLoopbackServer(@TempDir Path folder)
      throws Exception {
    var runtime = System.getenv("AE_WORLD_CREATE_RUNTIME");
    var fixtures = System.getenv("AE_WORLD_FIXTURES");
    assumeTrue(runtime != null && fixtures != null);
    var engine = Engine.of(Path.of(runtime));
    var requests = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    for (var endpoint : List.of("info", "snapshot", "registry")) {
      var body = Files.readAllBytes(Path.of(fixtures, endpoint + ".json"));
      server.createContext(
          "/v1/" + endpoint,
          exchange -> {
            requests.add(endpoint);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) {
              out.write(body);
            }
          });
    }
    server.start();
    try {
      var wizard = new StartHarness(folder, true);
      try {
        Files.writeString(
            wizard.servers,
            Files.readString(wizard.servers)
                .replace("25575", Integer.toString(server.getAddress().getPort())));
        StartHarness.onEdt(() -> wizard.useEngine(engine));
        StartHarness.onEdt(((ServerStep) wizard.wizard.step(0))::load);
        wizard.goTo(2);
        wizard.click("startRunInfo");
        wizard.await("the dimensions", () -> wizard.journey.dimension != null);
        StartHarness.onEdt(() -> wizard.list("startDimensions").setSelectedIndex(1));
        wizard.click("startNext");
        wizard.set("startRegionCountX", "1");
        wizard.set("startRegionCountZ", "1");
        wizard.click("startNext");
        wizard.click("startAssetsWithout");
        wizard.await("the fetch review", () -> wizard.wizard.index() == 5);
        assertFalse(Files.exists(wizard.site().resolve("world.ae")));
        assertTrue(wizard.text("startFetchPreview").contains("world create harbor"));
        wizard.click("startNext");
        wizard.await("the fetch", () -> !wizard.journey.running());
        assertEquals(
            "Open the world",
            wizard.wizardNextLabel(),
            () -> "Requests " + requests + ". " + wizard.journey.log.runs().getFirst().lines());
        verifyWorld(wizard, engine, requests);
        wizard.click("startNext");
        assertEquals(List.of(wizard.site()), wizard.opened);
      } finally {
        wizard.close();
      }
    } finally {
      server.stop(0);
    }
  }

  private static void verifyWorld(StartHarness wizard, Engine engine, List<String> requests)
      throws Exception {
    var inspected = new WorldInspect().read(engine, wizard.site());
    assertTrue(inspected instanceof World world && world.sameScope(wizard.journey.world));
    var assembly = wizard.journey.world.assembly();
    assertEquals("minecraft:the_end", assembly.dimension());
    assertEquals(new Point(0, 0, 0), assembly.min());
    assertEquals(new Point(15, 255, 15), assembly.max());
    assertFalse(Files.exists(wizard.site().resolve("site.ae")));
    assertTrue(requests.containsAll(List.of("info", "snapshot", "registry")));
    assertTrue(
        Files.isRegularFile(
            wizard
                .site()
                .resolve(".ae-world/manifests")
                .resolve(wizard.journey.fetchedSnapshot.digest() + ".json")));
    assertTrue(
        Files.isRegularFile(
            wizard
                .site()
                .resolve(".ae-world/registry")
                .resolve(wizard.journey.registry + ".json")));
    assertTrue(
        StartHarness.onEdt(
            () -> wizard.find(javax.swing.JButton.class, "startAddExample").isVisible()),
        () -> "The wizard did not offer the example. " + files(wizard));
    wizard.click("startAddExample");
    wizard.await("the example result", () -> !wizard.journey.running());
    assertTrue(wizard.text("startExampleNote").contains("Added"), wizard.text("startExampleNote"));
    assertTrue(Files.isRegularFile(wizard.site().resolve("main/plots/post.ae")));
  }

  private static String files(StartHarness wizard) {
    try (var paths = Files.walk(wizard.site())) {
      return paths.map(path -> path.getFileName().toString()).toList().toString();
    } catch (Exception failure) {
      return failure.toString();
    }
  }
}
