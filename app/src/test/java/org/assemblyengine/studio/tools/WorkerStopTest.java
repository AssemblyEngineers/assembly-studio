package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.tools.WorkerNotifications.WorkerStop;
import org.junit.jupiter.api.Test;

class WorkerStopTest {
  @Test
  void aStopThatFollowsTheContractKeepsItsReasonAndIds() {
    var stop =
        WorkerStop.parse(
            Map.of("reason", "exited", "sessions", List.of("1", "2"), "jobs", List.of("j")));
    assertEquals(new WorkerStop("exited", List.of("1", "2"), List.of("j")), stop.orElseThrow());
  }

  @Test
  void anUnknownReasonIsRefused() {
    assertTrue(
        WorkerStop.parse(Map.of("reason", "tired", "sessions", List.of(), "jobs", List.of()))
            .isEmpty());
  }

  @Test
  void aSessionIdThatIsNotAStringIsRefused() {
    assertTrue(
        WorkerStop.parse(Map.of("reason", "exited", "sessions", List.of(1L), "jobs", List.of()))
            .isEmpty());
  }

  @Test
  void missingJobsAreRefused() {
    assertTrue(WorkerStop.parse(Map.of("reason", "exited", "sessions", List.of())).isEmpty());
  }
}
