package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.assemblyengine.studio.SharedEngine;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeProcessTree;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the Engine clients against an installed Engine in a copy of the demo site.
@SharedEngine.OwnProcess
class RealServeClientsTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  @TempDir Path temp;

  private Path site() throws IOException {
    assumeTrue(Files.isExecutable(AE), "runtime candidate not present at " + AE);
    var source = StubChannel.root().resolve("demo/sites/neotrains-east");
    var copy = temp.resolve("neotrains-east");
    // The demo's example receipts are display fixtures without the original requests.
    Files.createDirectory(copy);
    for (String name : List.of("site.ae", "ae.lock"))
      Files.copy(source.resolve(name), copy.resolve(name));
    try (Stream<Path> files = Files.walk(source.resolve("plots"))) {
      for (Path file : (Iterable<Path>) files::iterator) {
        var target = copy.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    return copy;
  }

  private static void await(BooleanSupplier condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(90),
        () -> {
          while (!condition.getAsBoolean()) Thread.sleep(50);
        });
  }

  /// The demo site pins components whose jars are not in the copy, so the compile finds AE8006,
  /// binds nothing, and the contract has every namespace request answer `Content modified`. That is
  /// the answer the clients must type, and it is what Studio meets when it connects to a site whose
  /// components are missing.
  @Test
  void aSiteWhoseComponentsAreMissingIsAnsweredWithContentModified() throws Exception {
    var site = site();
    var world = WorldServeFixture.convert(AE, site);
    var processes = new ServeProcessTree();
    try (var server = processes.connectWorld(AE, world, temp)) {
      server.openDocument(Path.of("world.ae"), Files.readString(world.resolve("world.ae")));
      await(() -> !server.diagnostics().isEmpty());
      assertEquals("AE8006", server.diagnostics().get(0).code());
      var channel = ServeChannel.over(server);

      assertInstanceOf(ServeError.ContentModified.class, failure(new ToolClient(channel).list()));
      assertInstanceOf(ServeError.ContentModified.class, failure(new JobClient(channel).list()));
      assertInstanceOf(
          ServeError.ContentModified.class, failure(new WorkspaceClient(channel).settings()));
      processes.observeDescendants();
    }
    assertTrue(LiveLanguageServer.awaitSite(world, Duration.ofSeconds(30)));
    processes.assertStopped();
  }

  /// The same copy with no component pinned and its design written in the kernel's own words, which
  /// binds, so the lists are empty, and the settings have no groups.
  @Test
  void aSiteThatBindsHasEmptyListsNoSettingsGroupsAndTheKernelsMembers() throws Exception {
    var site = site();
    Files.writeString(
        site.resolve("ae.lock"), "{\n  \"components\": {},\n  \"libraries\": {}\n}\n");
    var design =
        """
        site neotrains_east {
          language = 1
          dimension = "minecraft:overworld"
          bounds = {
            min = [64, 40, -96]
            max = [191, 120, 31]
          }
          uses = []
        }
        """;
    Files.writeString(site.resolve("site.ae"), design);
    // The demo site's plots use kinds of the components that are no longer pinned, so they go.
    try (Stream<Path> plots = Files.walk(site.resolve("plots"))) {
      for (Path file : plots.sorted(java.util.Comparator.reverseOrder()).toList())
        Files.delete(file);
    }
    Files.writeString(
        site.resolve("marker.ae"),
        """
        cells marker {
          box = {
            min = [64, 40, -96]
            max = [64, 40, -96]
          }
          block = "minecraft:stone"
        }
        """);
    var world = WorldServeFixture.convert(AE, site);
    var processes = new ServeProcessTree();
    try (var server = processes.connectWorld(AE, world, temp)) {
      server.openDocument(Path.of("world.ae"), Files.readString(world.resolve("world.ae")));
      await(() ->
          server.designCurrent()
              && server.completedDesignCheck().filter(LanguageServer.DesignCheck::bound).isPresent()
              && server.elementVersions().equals(Map.of("world.ae", 1)));
      var channel = ServeChannel.over(server);

      assertEquals(List.of(), new ToolClient(channel).list().get(120, TimeUnit.SECONDS));
      assertEquals(List.of(), new JobClient(channel).list().get(120, TimeUnit.SECONDS));
      var settings = new WorkspaceClient(channel).settings().get(120, TimeUnit.SECONDS);
      assertEquals(List.of(), settings.groups());
      assertTrue(settings.retained().compile() >= 1);
      assertEquals(64, settings.retained().snapshot().length());

      var members =
          new WorkspaceClient(channel)
              .members("bay/marker.ae", new WorkspaceEdit.Position(0, 0))
              .get(120, TimeUnit.SECONDS);
      assertEquals("kernel", members.element().component());
      assertEquals("bay.marker", members.element().name());
      assertEquals(
          List.of("box", "block", "adopt", "properties"),
          members.members().stream().map(Member::name).toList());
      assertEquals(
          new MemberValue.TextValue("minecraft:stone"),
          members.members().get(1).written().orElseThrow().value());

      // Use the open world.ae buffer so the request reaches tool lookup. A closed target buffer
      // returns Content modified before the runtime checks the tool name.
      var unknown =
          assertInstanceOf(
              ServeError.Unknown.class,
              failure(
                  new ToolClient(channel)
                      .begin(
                          "kernel",
                          "nothing",
                          Target.of("world.ae", new WorkspaceEdit.Position(0, 0)))));
      assertEquals("tool", unknown.subject());
      processes.observeDescendants();
    }
    assertTrue(LiveLanguageServer.awaitSite(world, Duration.ofSeconds(30)));
    processes.assertStopped();
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> future.get(120, TimeUnit.SECONDS))
        .getCause();
  }
}
