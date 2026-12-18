package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.Test;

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
