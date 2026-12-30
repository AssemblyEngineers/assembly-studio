package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Which reads a retry may still run. None of them is the command.
class FollowUpReadsTest {
  private static final Path SITE = Path.of("/site");
  private static final List<Invocation> READS =
      List.of(
          new Invocation(Path.of("/bin/ae"), SITE, List.of("--json", "fetch", "snapshot")),
          new Invocation(Path.of("/bin/ae"), SITE, List.of("--json", "fetch", "registry")));

  private static State state(Phase phase, String snapshot) {
    var operation =
        new Operation(true, "sandbox", READS, List.of("r-000000000001"), Path.of("/bin/ae"), SITE);
    return new State(operation, phase, snapshot, List.of("r-000000000001"), "text");
  }

  @Test
  void retriesRetainTheReviewedWorldAcrossReopen(@TempDir Path site) throws Exception {
    site = site.toRealPath();
    Files.createFile(site.resolve("world.ae"));
    Files.createFile(Files.createDirectory(site.resolve("bay")).resolve("assembly.ae"));
    var format = Files.createDirectory(site.resolve(".ae-world")).resolve("format.json");
    var declaration = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
    Files.writeString(format, declaration);
    var point = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(site, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", point, point),
            null);
    var engine = new Engine(Path.of("/bin/ae"));
    var reads =
        FetchWorld.invocations(
                engine,
                site,
                site.resolve("servers.json"),
                "sandbox",
                "minecraft:overworld",
                "0,0,1,1")
            .stream()
            .map(read -> read.inWorld(world))
            .toList();
    var digest = "a".repeat(64);
    var operation =
        new Operation(
            false,
            "sandbox",
            reads,
            List.of("r-000000000001"),
            engine.executable(),
            site,
            null,
            null,
            new MutationReview.ReadTarget(digest, digest));
    var saved =
        OperationFollowThrough.encode(
            new State(operation, Phase.READ_FAILED, digest, List.of(), List.of(), "text"));
    var restored = OperationFollowThrough.decode(saved, site);
    assertTrue(
        restored.operation().reads().stream().allMatch(read -> world.sameScope(read.world())));
    assertEquals(digest, restored.snapshot());
    var file = Files.writeString(site.resolve("pending.json"), saved);
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("studio.test.classpath"),
                Restart.class.getName(),
                file.toString(),
                digest)
            .redirectErrorStream(true)
            .start();
    try {
      assertTrue(process.waitFor(15, TimeUnit.SECONDS));
      assertEquals(
          0,
          process.exitValue(),
          new String(
              process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    } finally {
      process.destroyForcibly();
    }
    Files.writeString(format, declaration.replace("hall", "yard"));
    assertEquals(null, OperationFollowThrough.decode(saved, site));
  }

  public static final class Restart {
    public static void main(String[] args) throws Exception {
      var file = Path.of(args[0]);
      var restored = OperationFollowThrough.decode(Files.readString(file), file.getParent());
      if (restored == null || !args[1].equals(restored.snapshot()))
        throw new AssertionError("The saved rollback snapshot did not survive a restart.");
    }
  }

  @Test
  void withNoFollowThroughNothingIsOutstanding() {
    assertFalse(FollowUpReads.Outstanding.of(null).any());
  }

  @Test
  void beforeASnapshotIsSavedEveryReviewedReadIsOutstanding() {
    var outstanding = FollowUpReads.Outstanding.of(state(Phase.READ_FAILED, null));
    assertEquals(READS, outstanding.reads());
    assertFalse(outstanding.blockListOnly());
  }

  @Test
  void onceTheSnapshotIsSavedOnlyTheBlockListIsOutstanding() {
    var outstanding = FollowUpReads.Outstanding.of(state(Phase.READ_FAILED, "a".repeat(64)));
    assertEquals(List.of(READS.getLast()), outstanding.reads());
    assertTrue(outstanding.blockListOnly());
  }

  @Test
  void onceTheReadsFinishedNothingIsOutstanding() {
    assertFalse(FollowUpReads.Outstanding.of(state(Phase.CHECK_FAILED, "a".repeat(64))).any());
  }

  @Test
  void noOutstandingReadIsTheCommandItself() {
    var outstanding = FollowUpReads.Outstanding.of(state(Phase.READ_FAILED, null));
    for (var read : outstanding.reads())
      assertFalse(read.preview().contains("apply") || read.preview().contains("rollback"));
  }
}
