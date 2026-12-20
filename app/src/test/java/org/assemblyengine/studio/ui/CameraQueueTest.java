package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;
import org.junit.jupiter.api.Test;

class CameraQueueTest {
  private final List<Camera> started = new ArrayList<>();
  private final List<Long> tickets = new ArrayList<>();
  private final CameraQueue queue =
      new CameraQueue((camera, ticket) -> {
        started.add(camera);
        tickets.add(ticket);
      });

  private static Camera orbit(int degrees) {
    return new Camera(degrees, 0, 100, new Position(0, 0, 0));
  }

  @Test
  void anIdleQueueStartsTheFirstRequestAtOnce() {
    queue.request(orbit(15));
    assertEquals(List.of(orbit(15)), started);
    assertTrue(queue.busy());
  }

  @Test
  void rapidRequestsLeaveOneRunningAndOneWaiting() {
    queue.request(orbit(15));
    for (int degrees = 30; degrees <= 300; degrees += 15) queue.request(orbit(degrees));
    assertEquals(List.of(orbit(15)), started);
    assertEquals(orbit(300), queue.newest());

    assertTrue(queue.finished(tickets.get(0), true));
    // The waiting camera is only the last one asked for.
    assertEquals(List.of(orbit(15), orbit(300)), started);
    assertTrue(queue.finished(tickets.get(1), true));
    assertFalse(queue.busy());
    assertNull(queue.newest());
  }

  @Test
  void aWaitingCameraEqualToTheDrawnOneDoesNotRunAgain() {
    queue.request(orbit(15));
    queue.request(orbit(30));
    queue.request(orbit(15));
    assertTrue(queue.finished(tickets.get(0), true));
    assertEquals(List.of(orbit(15)), started);
    assertFalse(queue.busy());
  }

  @Test
  void aFailureDropsTheWaitingCamera() {
    queue.request(orbit(15));
    queue.request(orbit(30));
    assertTrue(queue.finished(tickets.get(0), false));
    assertEquals(List.of(orbit(15)), started);
    assertFalse(queue.busy());
  }

  @Test
  void aResultAfterCancelIsStaleAndNeverCurrent() {
    queue.request(orbit(15));
    queue.request(orbit(30));
    long old = tickets.get(0);
    queue.cancel();
    assertFalse(queue.busy());
    assertNull(queue.newest());

    // A newer render has begun for the new selection. The old one ending must not touch it.
    queue.request(orbit(45));
    assertFalse(queue.finished(old, true));
    assertTrue(queue.busy());
    assertEquals(List.of(orbit(15), orbit(45)), started);
    assertTrue(queue.finished(tickets.get(1), true));
  }

  @Test
  void aTicketCannotFinishTwice() {
    queue.request(orbit(15));
    assertTrue(queue.finished(tickets.get(0), true));
    assertFalse(queue.finished(tickets.get(0), true));
  }

  @Test
  void anOlderRunEndingAfterALaterOneStartedIsStale() {
    queue.request(orbit(15));
    queue.request(orbit(30));
    long first = tickets.get(0);
    assertTrue(queue.finished(first, true));
    // The second run is now running under a new ticket.
    assertFalse(queue.finished(first, true));
    assertTrue(queue.busy());
  }
}
