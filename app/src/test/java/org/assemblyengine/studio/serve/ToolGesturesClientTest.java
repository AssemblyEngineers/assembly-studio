package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;

class ToolGesturesClientTest {
  private static final Target TARGET = Target.of("piece.ae", new WorkspaceEdit.Position(0, 0));
  private static final Object EDIT =
      Json.object(StubChannel.recorded("tool.jsonl", "ae/tool/commit", Map.of("session", "1")))
          .get("edit");

  @Test
  void everyOverlayVariantAndSessionMessageUsesTheSameStrictSchema() {
    for (String line : ToolGestureFixtures.lines("overlays")) {
      if (line.startsWith("{\"id\":\"overlay-overflow\"")) {
        // The wire JSON reader refuses integers outside signed 64 bits before schema validation.
        assertThrows(NumberFormatException.class, () -> Json.parse(line));
        continue;
      }
      var fixture = Json.object(Json.parse(line));
      var input = Json.object(fixture.get("input"));
      var expected = Json.object(fixture.get("expected"));
      String operation = (String) input.get("method");
      var reply = new LinkedHashMap<String, Object>();
      reply.put("handles", List.of());
      if (input.containsKey("overlay")) reply.put("overlay", input.get("overlay"));
      if (List.of("begin", "scratch", "preview").contains(operation)) reply.put("session", "1");
      if (List.of("begin", "scratch", "pick", "range").contains(operation)) {
        reply.put("picks", List.of());
        reply.put("ranges", List.of());
      }
      if (operation.equals("preview")) reply.put("edit", EDIT);
      var channel = StubChannel.answering(reply);
      var client = new ToolClient(channel);
      String id = (String) fixture.get("id");
      if (operation.equals("preview")) {
        var accepted = new ArrayList<ToolClient.Preview>();
        var refused = new ArrayList<MalformedReply>();
        client.subscribePreview(accepted::add, refused::add);
        channel.listeners.forEach(listener -> listener.accept(reply));
        if (expected.containsKey("failure")) {
          assertEquals(1, refused.size(), id);
          assertTrue(accepted.isEmpty(), id);
        } else {
          assertTrue(refused.isEmpty(), id);
          assertEquals(
              Json.array(expected.get("overlay")).size(), accepted.getFirst().overlay().size(), id);
          assertInstanceOf(ToolClient.OverlayLine.class, accepted.getFirst().overlay().getFirst());
          assertEquals(
              new Point(-1, 0, 0),
              ((ToolClient.OverlayLine) accepted.getFirst().overlay().getFirst())
                  .points()
                  .getFirst());
        }
      } else {
        CompletableFuture<?> result =
            switch (operation) {
              case "begin" -> client.begin("fixture", "gesture", TARGET);
              case "scratch" ->
                  client.scratch("fixture", "gesture", "piece.ae", "route", "new_route");
              case "insert" -> client.insert("1", "points", 0, new Point(0, 0, 0));
              case "remove" -> client.remove("1", "points", 0);
              case "pick" -> client.pick("1", "targets", List.of("a"));
              case "range" -> client.range("1", "station", "0", "1");
              default -> throw new AssertionError(operation);
            };
        if (expected.containsKey("failure")) {
          assertInstanceOf(MalformedReply.class, failure(result));
        } else {
          Object value = result.join();
          var overlay =
              value instanceof ToolClient.Session begun
                  ? begun.overlay()
                  : ((ToolClient.State) value).overlay();
          assertEquals(Json.array(expected.get("overlay")).size(), overlay.size(), id);
          if (operation.equals("pick")) {
            assertEquals(ToolClient.OverlayStyle.GUIDE, overlay.getFirst().style());
            assertEquals(ToolClient.OverlayStyle.WARNING, overlay.getLast().style());
          }
        }
      }
    }
  }

  @Test
  void declarationsAreOrderedAndValidatedAndInitialSelectionsCanBeBelowMinimum() {
    for (var fixture : ToolGestureFixtures.cases("declarations")) {
      var expected = Json.object(fixture.get("expected"));
      var input = Json.object(fixture.get("input"));
      if (input.containsKey("legacy")) continue;
      Object picks = expected.containsKey("picks") ? expected.get("picks") : input.get("picks");
      Object ranges = expected.containsKey("ranges") ? expected.get("ranges") : input.get("ranges");
      var declarations = new ArrayList<Object>();
      for (Object raw : Json.array(picks)) {
        var declaration = new LinkedHashMap<>(Json.object(raw));
        declaration.remove("elements");
        declarations.add(declaration);
      }
      var rangeDeclarations =
          Json.array(ranges).stream()
              .map(raw -> Map.of("name", Json.object(raw).get("name")))
              .toList();
      var tool =
          Map.of(
              "component",
              "fixture",
              "name",
              "gesture",
              "kinds",
              List.of("route"),
              "handles",
              List.of(),
              "picks",
              declarations,
              "ranges",
              rangeDeclarations);
      var client = new ToolClient(StubChannel.answering(Map.of("tools", List.of(tool))));
      if (expected.containsKey("exception")) {
        assertInstanceOf(MalformedReply.class, failure(client.list()));
      } else {
        var listed = client.list().join().getFirst();
        assertEquals(
            Json.array(picks).stream().map(raw -> Json.object(raw).get("name")).toList(),
            listed.picks().stream().map(ToolClient.PickSpec::name).toList());
        var begun =
            Map.of(
                "session", "1", "handles", List.of(), "overlay", List.of(), "picks", picks,
                "ranges", ranges);
        var session =
            new ToolClient(StubChannel.answering(begun)).begin("fixture", "gesture", TARGET).join();
        assertTrue(session.picks().stream().allMatch(pick -> pick.elements().isEmpty()));
        assertTrue(session.ranges().stream().allMatch(range -> range.value().isEmpty()));
      }
    }
  }

  @Test
  void pickAndRangeKeepExactWireParametersAndReadAllReturnedState() {
    var fixture = ToolGestureFixtures.caseNamed("ranges", "range-fraction-decimal");
    var expected = new LinkedHashMap<>(Json.object(fixture.get("expected")));
    expected.remove("callback");
    var channel = StubChannel.answering(expected);
    var client = new ToolClient(channel);
    var state = client.range("1", "station", "2/12", "6.250").join();
    assertEquals(
        Map.of("session", "1", "range", "station", "from", "2/12", "to", "6.250"),
        channel.requests.getFirst().params());
    assertEquals(
        new ToolClient.RangeValue("1/6", "6.25"),
        state.ranges().orElseThrow().getFirst().value().orElseThrow());
    assertEquals(List.of("a"), state.picks().orElseThrow().getFirst().elements());
    client.pick("1", "targets", List.of("b", "a")).join();
    assertEquals(List.of("b", "a"), channel.requests.getLast().params().get("elements"));
  }

  @Test
  void allGestureRefusalsRemainTypedWithTheirOrderedErrorDetails() {
    for (String file : List.of("picks", "ranges")) {
      for (var fixture : ToolGestureFixtures.cases(file)) {
        var expected = Json.object(fixture.get("expected"));
        if (!expected.containsKey("error")) continue;
        var error = Json.object(expected.get("error"));
        var data =
            error.containsKey("data") ? Json.object(error.get("data")) : Map.<String, Object>of();
        var client =
            new ToolClient(
                StubChannel.failing(
                    new ServeRefusal(
                        (Long) error.get("code"), (String) error.get("message"), data)));
        var request =
            file.equals("picks")
                ? client.pick("1", "targets", List.of("a"))
                : client.range("1", "station", "0", "1");
        var refused = assertInstanceOf(ServeError.class, failure(request));
        assertEquals(error.get("code"), refused.code());
        assertEquals(error.get("message"), refused.getMessage());
        assertEquals(data, refused.data());
        if (((String) error.get("message")).startsWith("Unknown "))
          assertInstanceOf(ServeError.Unknown.class, refused);
      }
    }
  }

  @Test
  void pickAndRangeAreMoveCoalescingBarriers() {
    var reply =
        Map.of("handles", List.of(), "overlay", List.of(), "picks", List.of(), "ranges", List.of());
    var channel = StubChannel.answering(reply);
    var client = new ToolClient(channel);
    client.move("1", "points", 0, new Point(1, 0, 0));
    client.pick("1", "targets", List.of("a")).join();
    client.move("1", "points", 0, new Point(2, 0, 0));
    client.range("1", "station", "0", "1").join();
    client.move("1", "points", 0, new Point(3, 0, 0));
    assertEquals(
        3, channel.notifications.stream().map(StubChannel.Notified::key).distinct().count());
  }

  @Test
  void missingNewFieldsAndInvalidRangeStateNeverBecomeDefaults() {
    var begun =
        new LinkedHashMap<String, Object>(
            Map.of(
                "session", "1", "handles", List.of(), "overlay", List.of(), "picks", List.of(),
                "ranges", List.of()));
    for (String field : List.of("overlay", "picks", "ranges")) {
      var incomplete = new LinkedHashMap<>(begun);
      incomplete.remove(field);
      assertInstanceOf(
          MalformedReply.class,
          failure(
              new ToolClient(StubChannel.answering(incomplete))
                  .begin("fixture", "gesture", TARGET)));
    }
    for (var value :
        List.of(
            Map.of("from", "2/12", "to", "6.25"),
            Map.of("from", "2", "to", "1"),
            Map.of("from", "0", "to", "nan"))) {
      begun.put("ranges", List.of(Map.of("name", "station", "value", value)));
      assertInstanceOf(
          MalformedReply.class,
          failure(
              new ToolClient(StubChannel.answering(begun)).begin("fixture", "gesture", TARGET)));
    }
    var oldTool =
        Map.of(
            "component",
            "fixture",
            "name",
            "gesture",
            "kinds",
            List.of("route"),
            "handles",
            List.of());
    assertInstanceOf(
        MalformedReply.class,
        failure(new ToolClient(StubChannel.answering(Map.of("tools", List.of(oldTool)))).list()));
  }

  @Test
  void placementKeepsCellOrderAndCreatesOneMoveBarrier() {
    var p = new Point(Long.MAX_VALUE, -3, 1);
    var q = new Point(-2, 3, 1);
    var channel =
        StubChannel.answering(
            Map.of("session", "1", "handles", List.of(), "overlay", List.of(), "edit", EDIT));
    var client = new ToolClient(channel);
    client.move("1", "k", 0, p);
    client.place("1", new ToolClient.Box(), List.of(p, q)).join();
    assertEquals(
        Map.of(
            "session",
            "1",
            "gesture",
            Map.of("type", "box", "first", p.toJson(), "second", q.toJson())),
        channel.requests.getFirst().params());
    client.move("1", "k", 0, q);
    assertNotEquals(channel.notifications.getFirst().key(), channel.notifications.getLast().key());
    client.place("1", new ToolClient.Sequence(3, 3, true), List.of(p, q, p)).join();
    assertEquals(
        Map.of("type", "sequence", "points", List.of(p.toJson(), q.toJson(), p.toJson())),
        channel.requests.getLast().params().get("gesture"));
    for (var entry :
        List.of(
            Map.of("type", "box"),
            Map.of("type", "sequence", "min", 3L, "max", 6L, "closed", true),
            Map.of("type", "sequence", "min", 2L, "max", 6L, "closed", true))) {
      var tool =
          Map.of(
              "component",
              "fixture",
              "name",
              "draw",
              "kinds",
              List.of("piece"),
              "handles",
              List.of(),
              "picks",
              List.of(),
              "ranges",
              List.of(),
              "gesture",
              entry);
      var list = new ToolClient(StubChannel.answering(Map.of("tools", List.of(tool)))).list();
      if (Long.valueOf(2).equals(entry.get("min")))
        assertInstanceOf(MalformedReply.class, failure(list));
      else assertTrue(list.join().getFirst().gesture().isPresent());
    }
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(CompletionException.class, future::join).getCause();
  }
}
