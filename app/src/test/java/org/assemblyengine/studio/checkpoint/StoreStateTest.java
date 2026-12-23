package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreStateTest {
  @TempDir Path temp;

  private static Checkpoint checkpoint(long id) {
    return new Checkpoint(
        id,
        Instant.EPOCH,
        List.of("site.ae"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        Optional.empty(),
        Map.of("site.ae", "0".repeat(64)),
        false,
        Path.of("checkpoints", Long.toString(id)),
        true);
  }

  @Test
  void aCommitNeverMovesTheNextNumberBackAndForgetsTurnHistory() {
    var turn = StoreState.EMPTY.committed(checkpoint(1), null, null).tentative(checkpoint(2));

    var committed = turn.withNext(9).committed(checkpoint(3), checkpoint(2), null);

    assertEquals(checkpoint(3), committed.current());
    assertEquals(checkpoint(2), committed.previous());
    assertNull(committed.retainedCurrent());
    assertFalse(committed.tentative());
    assertEquals(9, committed.next());
    assertEquals(5, StoreState.EMPTY.committed(checkpoint(4), null, null).next());
  }

  @Test
  void aTurnRetainsTheHistoryItReplacesAndADiscardPutsItBack() {
    var accepted = StoreState.EMPTY.committed(checkpoint(2), checkpoint(1), null);

    var turn = accepted.tentative(checkpoint(3));

    assertTrue(turn.tentative());
    assertEquals(checkpoint(3), turn.current());
    assertNull(turn.previous());
    assertEquals(checkpoint(2), turn.retainedCurrent());
    assertEquals(checkpoint(1), turn.retainedPrevious());
    assertEquals(4, turn.next());
    for (var name : List.of("1", "2", "3")) assertTrue(turn.names(name), name);
    assertFalse(turn.names("4"));
    assertFalse(turn.names("03"));
    var discarded = turn.discarded();
    assertEquals(accepted.withNext(4), discarded);
    assertFalse(discarded.names("3"));
  }

  @Test
  void theStateTextIsTheFormatEarlierVersionsRead() throws Exception {
    var turn =
        StoreState.EMPTY.committed(checkpoint(2), checkpoint(1), null).tentative(checkpoint(5));

    assertEquals(
        "{\"current\":5,\"previous\":null,\"next\":6,\"tentative\":true,"
            + "\"retained_current\":2,\"retained_previous\":1}\n",
        turn.text());
    assertEquals(
        "{\"current\":null,\"previous\":null,\"next\":1,\"tentative\":false,"
            + "\"retained_current\":null,\"retained_previous\":null}\n",
        StoreState.EMPTY.text());
    var file = temp.resolve("state.json");
    Files.writeString(file, turn.text());
    assertEquals(new StoreState.Ids(6, 5L, null, true, 2L, 1L, null), StoreState.parse(file));
  }
}
