package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class OperationReadRunnerTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String REGISTRY = "b".repeat(64);

  @Test
  void publishesThePairOnlyOnceAfterRetryingJustTheMissingRegistry(@TempDir Path folder)
      throws Exception {
    var site = Files.createDirectory(folder.resolve("site"));
    var executable = folder.resolve("ae");
    Files.writeString(
        executable,
        """
        #!/bin/sh
        echo "$3" >> calls
        case "$3" in
          snapshot) path=.ae/manifests/%s.json ;;
          registry)
            test -f ready || exit 1
            path=.ae/registry/%s.json ;;
          *) exit 2 ;;
        esac
        echo "{\\"event\\":\\"started\\",\\"command\\":\\"fetch $3\\",\\"server\\":\\"main\\"}"
        echo "{\\"event\\":\\"finished\\",\\"path\\":\\"$path\\"}"
        """
            .formatted(SNAPSHOT, REGISTRY));
    assertTrue(executable.toFile().setExecutable(true));
    var reads =
        FetchWorld.invocations(
            new Engine(executable),
            site,
            folder.resolve("servers.json"),
            "main",
            "minecraft:overworld",
            "0,0,10,10");
    var commands = new LocalCommandRuns();
    var claimed = new ArrayList<Long>();
    var published = new ArrayList<List<String>>();
    var runner =
        new OperationReadRunner(
            commands,
            claimed::add,
            (snapshot, registry) -> published.add(List.of(snapshot, registry)));

    var partial = read(runner, reads, null);
    assertEquals(new OperationFollowThrough.ReadResult(SNAPSHOT, false), partial);
    assertEquals(List.of(commands.history(site, "fetchWorld").getFirst().id), claimed);
    assertTrue(published.isEmpty());

    Files.createFile(site.resolve("ready"));
    var complete = read(runner, reads, partial.snapshot());
    assertEquals(new OperationFollowThrough.ReadResult(SNAPSHOT, true), complete);
    assertEquals(List.of(List.of(SNAPSHOT, REGISTRY)), published);
    assertEquals(
        List.of("snapshot", "registry", "registry"), Files.readAllLines(site.resolve("calls")));
  }

  private static OperationFollowThrough.ReadResult read(
      OperationReadRunner runner, List<Invocation> reads, String staged) throws Exception {
    var result = new CompletableFuture<OperationFollowThrough.ReadResult>();
    SwingUtilities.invokeAndWait(() -> runner.read(reads, staged, result::complete));
    return result.get(10, TimeUnit.SECONDS);
  }
}
