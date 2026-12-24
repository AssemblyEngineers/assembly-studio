package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ToolClient.Axis;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.junit.jupiter.api.Test;

class ToolClientTest {
  private final RecordedServe serve = StubChannel.recordings();
  private final ToolClient client = new ToolClient(serve);
  private final Target target = Target.of("ends.ae", new Position(0, 0));

  private static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> get(future)).getCause();
  }

  @Test
  void theToolListHasTheHandlesAxesAndSnap() throws Exception {
    var tools = get(client.list());

    assertEquals(1, tools.size());
    var drag = tools.get(0);
    assertEquals("fixture.gate", drag.component());
    assertEquals("drag", drag.name());
    assertEquals(List.of("abutment"), drag.kinds());
    assertEquals(
        new ToolClient.HandleSpec("corner", List.of(Axis.X, Axis.Z), 500), drag.handles().get(0));
  }

  @Test
  void anEmptyListIsAnEmptyListAndAMalformedOneIsRejected() throws Exception {
    assertEquals(
        List.of(), get(new ToolClient(StubChannel.answering(Map.of("tools", List.of()))).list()));

    var badAxes =
        Json.parse(
            "{\"tools\":[{\"component\":\"c\",\"name\":\"t\",\"kinds\":[\"k\"],\"picks\":[],\"ranges\":[],"
                + "\"handles\":[{\"name\":\"h\",\"axes\":[\"z\",\"x\"],\"snap\":1}]}]}");
    assertInstanceOf(
        MalformedReply.class, failure(new ToolClient(StubChannel.answering(badAxes)).list()));
    var noSnap =
        Json.parse(
            "{\"tools\":[{\"component\":\"c\",\"name\":\"t\",\"kinds\":[\"k\"],\"picks\":[],\"ranges\":[],"
                + "\"handles\":[{\"name\":\"h\",\"axes\":[\"x\"],\"snap\":0}]}]}");
    assertInstanceOf(
        MalformedReply.class, failure(new ToolClient(StubChannel.answering(noSnap)).list()));
  }

  @Test
  void beginGivesTheSessionAndEveryPointOfEveryHandle() throws Exception {
    var session = get(client.begin("fixture.gate", "drag", target));

    assertEquals("1", session.session());
    assertEquals(2, session.handles().size());
    var first = session.handles().get(0);
    assertEquals("corner", first.handle());
    assertEquals(new Point(2000, 5000, 10000), first.position());
    assertEquals(
        Optional.of(new Span(new Point(0, 5000, 0), new Point(20000, 5000, 20000))), first.range());
    assertTrue(session.handles().get(1).range().isEmpty());
  }

  // Plant: not reading `lines` leaves both lists empty, and Studio says nothing about the line.
  @Test
  void aSessionNamesTheRangesThatHaveALine() throws Exception {
    var line = Map.of("range", "height", "start", 0L, "cells", List.of(List.of(1L, 2L, 3L)));
    var begun =
        Map.of(
            "session",
            "1",
            "handles",
            List.of(),
            "overlay",
            List.of(),
            "picks",
            List.of(),
            "ranges",
            List.of(),
            "lines",
            List.of(line));

    assertEquals(
        List.of(new ToolClient.RangeLine("height", 0, List.of(new Point(1, 2, 3)))),
        get(new ToolClient(StubChannel.answering(begun)).begin("fixture.gate", "drag", target))
            .lines());
    assertEquals(List.of(), get(client.begin("fixture.gate", "drag", target)).lines());
    var past = new LinkedHashMap<String, Object>(begun);
    past.put(
        "lines",
        List.of(
            Map.of(
                "range",
                "height",
                "start",
                Long.MAX_VALUE,
                "cells",
                List.of(List.of(1L, 2L, 3L), List.of(2L, 2L, 3L)))));
    assertInstanceOf(
        MalformedReply.class,
        failure(new ToolClient(StubChannel.answering(past)).begin("fixture.gate", "drag", target)),
        "a station past the last number");
    var twice = new LinkedHashMap<String, Object>(begun);
    twice.put("lines", List.of(line, line));
    assertInstanceOf(
        MalformedReply.class,
        failure(
            new ToolClient(StubChannel.answering(twice)).begin("fixture.gate", "drag", target)));
  }

  @Test
  void aSecondBeginIsRefusedAsSessionOpenWithTheOpenSession() {
    var open =
        assertInstanceOf(
            ServeError.SessionOpen.class,
            failure(
                client.begin("fixture.gate", "drag", Target.of("decks.ae", new Position(0, 0)))));
    assertEquals(Optional.of("1"), open.session());
  }

  @Test
  void aBeginForAnotherSnapshotIsContentModified() {
    assertInstanceOf(
        ServeError.ContentModified.class,
        failure(client.begin("fixture.gate", "drag", target.at("0".repeat(64)))));
  }

  @Test
  void insertRemoveCommitAndCancelReadTheirReplies() throws Exception {
    var inserted = get(client.insert("1", "corner", 1, new Point(2000, 5000, 6000)));
    assertEquals(2, inserted.handles().size());
    assertEquals(1, get(client.remove("1", "corner", 1)).handles().size());

    var edit = get(client.commit("1"));
    var change = (WorkspaceEdit.FileEdit) edit.changes().get(0);
    assertTrue(change.edits().get(0).newText().startsWith("abutment west_abut {"));
    assertNull(get(client.cancel("1")));

    var unknown = assertInstanceOf(ServeError.Unknown.class, failure(client.commit("9")));
    assertEquals("session", unknown.subject());
    assertEquals(Optional.of("9"), unknown.name());
  }

  @Test
  void aCancelWithAResultIsMalformed() {
    assertInstanceOf(
        MalformedReply.class,
        failure(new ToolClient(StubChannel.answering(Map.of("x", 1L))).cancel("1")));
  }

  @Test
  void aMoveIsANotificationWithOneKeyForOnePoint() {
    var stub = StubChannel.answering(null);
    var tools = new ToolClient(stub);

    assertTrue(tools.move("1", "corner", 0, new Point(3000, 5000, 10000)));
    assertTrue(tools.move("1", "corner", 0, new Point(3500, 5000, 10000)));
    assertTrue(tools.move("1", "corner", 1, new Point(3500, 5000, 10000)));

    assertEquals(3, stub.notifications.size());
    var first = stub.notifications.get(0);
    assertEquals("ae/tool/move", first.method());
    assertEquals(
        Map.of(
            "session",
            "1",
            "handle",
            "corner",
            "index",
            0L,
            "position",
            List.of(3000L, 5000L, 10000L)),
        first.params());
    assertEquals(first.key(), stub.notifications.get(1).key());
    assertNotEquals(first.key(), stub.notifications.get(2).key());
    assertTrue(stub.requests.isEmpty(), "a move waits for no reply");
  }

  @Test
  void aMoveAfterAnInsertOrRemoveDoesNotShareAKeyWithOneBefore() {
    var stub = StubChannel.answering(Map.of("handles", List.of(), "overlay", List.of()));
    var tools = new ToolClient(stub);

    tools.move("1", "corner", 0, new Point(1000, 0, 0));
    tools.insert("1", "corner", 0, new Point(0, 0, 0));
    tools.move("1", "corner", 0, new Point(2000, 0, 0));
    tools.remove("1", "corner", 0);
    tools.move("1", "corner", 0, new Point(3000, 0, 0));

    var keys = new ArrayList<>();
    stub.notifications.forEach(n -> keys.add(n.key()));
    assertEquals(3, keys.stream().distinct().count());
    // Another session numbers its points on its own.
    tools.move("2", "corner", 0, new Point(1000, 0, 0));
    assertEquals(4, stub.notifications.stream().map(n -> n.key()).distinct().count());
  }

  @Test
  void aPreviewReachesASubscriberAsAModel() {
    var previews = new ArrayList<ToolClient.Preview>();
    var malformed = new ArrayList<MalformedReply>();
    client.subscribePreview(previews::add, malformed::add);

    assertEquals(1, serve.replay("ae/tool/preview"));

    assertEquals(1, previews.size());
    var preview = previews.get(0);
    assertEquals("1", preview.session());
    assertEquals(new Point(3000, 5000, 10000), preview.handles().get(0).position());
    assertEquals(1, preview.edit().changes().size());
    assertTrue(malformed.isEmpty());
  }

  @Test
  void aPreviewThatBreaksTheSchemaGoesToTheMalformedListenerAndTheSubscriptionStays() {
    var stub = StubChannel.answering(null);
    var previews = new ArrayList<ToolClient.Preview>();
    var malformed = new ArrayList<MalformedReply>();
    var stop = new ToolClient(stub).subscribePreview(previews::add, malformed::add);

    var bad = new LinkedHashMap<String, Object>();
    bad.put("session", "0");
    bad.put("handles", List.of());
    bad.put("edit", Map.of("documentChanges", List.of()));
    stub.listeners.forEach(listener -> listener.accept(bad));

    assertTrue(previews.isEmpty());
    assertEquals(1, malformed.size());
    assertEquals("ae/tool/preview", malformed.get(0).method());
    assertEquals(1, stub.listeners.size());
    stop.run();
    assertTrue(stub.listeners.isEmpty());
  }
}
