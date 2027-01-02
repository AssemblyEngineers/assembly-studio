package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.junit.jupiter.api.Test;

class JobClientTest {
  private static final String JOB =
      "3f5a0b8c2d9e41766b0c8a1d5e7f92a4c1b3d6e8f0a2c4e6b8d0f1a3c5e7b9d2";
  private static final String NOBODY = "0".repeat(64);
  private final RecordedServe serve = StubChannel.recordings();
  private final JobClient client = new JobClient(serve);

  private static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> get(future)).getCause();
  }

  @Test
  void readsEveryPendingFindingMemberAndRejectsUnknownMembers() throws Exception {
    var step = Map.of("text", "Choose a solver", "example", "ae solve trunk --solver lay");
    var finding =
        new java.util.LinkedHashMap<String, Object>(
            Map.of(
                "code",
                "AE8029",
                "cause",
                "ambiguous_solver",
                "message",
                "Choose a solver",
                "path",
                "bay/trunk.ae",
                "line",
                1L,
                "column",
                2L,
                "name",
                "bay.trunk",
                "steps",
                List.of(step, step)));
    var solve =
        Map.of(
            "element",
            "bay.trunk",
            "kind",
            "deck",
            "component",
            "fixture.gate",
            "solver",
            "lay",
            "finding",
            finding);
    var reply = Map.of("snapshot", NOBODY, "pending", List.of(solve), "refused", List.of(finding));
    var pending = new JobClient(StubChannel.answering(reply));
    var result = get(pending.pending());
    assertEquals(result.refused().getFirst(), result.solves().orElseThrow().getFirst().finding());
    assertEquals("bay.trunk", result.refused().getFirst().name());
    finding.put("extra", 1L);
    assertInstanceOf(MalformedReply.class, failure(pending.pending()));
  }

  @Test
  void theSolverListHasComponentNameAndKinds() throws Exception {
    assertEquals(
        List.of(new JobClient.Solver("fixture.gate", "profile", List.of("deck"))),
        get(client.list()));
    assertEquals(
        List.of(), get(new JobClient(StubChannel.answering(Map.of("jobs", List.of()))).list()));
    assertInstanceOf(
        MalformedReply.class,
        failure(
            new JobClient(
                    StubChannel.answering(
                        Json.parse(
                            "{\"jobs\":[{\"component\":\"c\",\"name\":\"Bad\",\"kinds\":[\"k\"]}]}")))
                .list()));
  }

  // A change heard while the engine is asked is later than the solve, so the time is taken first.
  @Test
  void aSolveForReviewIsTimedBeforeTheEngineIsAsked() throws Exception {
    var recorded = new ElementTarget("decks.ae", new Position(0, 0));
    var members =
        StubChannel.recorded("workspace.jsonl", "ae/workspace/members", recorded.toJson());
    var asked = new ArrayList<Long>();
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            asked.add(System.nanoTime());
            return CompletableFuture.completedFuture(
                method.equals("ae/job/start")
                    ? Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/")
                    : members);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
            return false;
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };

    var bound =
        get(
            new JobClient(channel)
                .startForReview(
                    "fixture.gate", "profile", Target.of("decks.ae", new Position(0, 0))));

    assertTrue(asked.getFirst() - bound.requestedAt() >= 0);
  }

  // The files are dated before the engine reads any, and the time is taken after, so no date is
  // later than the run it belongs to. A tool starts its solve on a pinned channel.
  @Test
  void aSolveForReviewDatesTheDesignFilesBeforeTheEngineIsAsked() throws Exception {
    var recorded = new ElementTarget("decks.ae", new Position(0, 0));
    var members =
        StubChannel.recorded("workspace.jsonl", "ae/workspace/members", recorded.toJson());
    var dated = new CompletableFuture<List<String>>();
    var asked = new ArrayList<String>();
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<List<String>> dateDesigns() {
            return dated;
          }

          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            asked.add(method);
            return CompletableFuture.completedFuture(
                method.equals("ae/job/start")
                    ? Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/")
                    : members);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
            return false;
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };

    var started =
        new JobClient(channel)
            .onConnection(0)
            .startForReview("fixture.gate", "profile", Target.of("decks.ae", new Position(0, 0)));
    assertEquals(List.of(), asked);
    long whileDating = System.nanoTime();
    dated.complete(List.of());

    assertTrue(get(started).requestedAt() - whileDating >= 0);
  }

  // A pin names the compile the caller read the element from, which a report of outside changes
  // replaces: it is kept when nothing was reported or the element's own file was, so that the
  // engine refuses it, and let go when only other files were.
  @Test
  void aPinnedSolveMovesOnlyWithAReportThatLeftItsElementAlone() throws Exception {
    var recorded = new ElementTarget("decks.ae", new Position(0, 0));
    var members =
        StubChannel.recorded("workspace.jsonl", "ae/workspace/members", recorded.toJson());
    var pin = "1".repeat(64);
    assertEquals(List.of(pin, pin), pins(members, pin, List.of()));
    assertEquals(Arrays.asList(pin, null), pins(members, pin, List.of("data/kits/spare.aekit")));
    assertEquals(List.of(pin, pin), pins(members, pin, List.of("decks.ae", "other.ae")));
  }

  /// The snapshot each request for the element's members named, for a solve pinned to `pin` whose
  /// dating reported `reported`.
  private static List<Object> pins(Object members, String pin, List<String> reported)
      throws Exception {
    var named = new ArrayList<>();
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<List<String>> dateDesigns() {
            return CompletableFuture.completedFuture(reported);
          }

          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            if (method.equals("ae/workspace/members")) named.add(params.get("snapshot"));
            return CompletableFuture.completedFuture(
                method.equals("ae/job/start")
                    ? Map.of("job", JOB, "directory", ".ae/jobs/" + JOB + "/")
                    : members);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
            return false;
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    get(
        new JobClient(channel)
            .startForReview(
                "fixture.gate", "profile", Target.of("decks.ae", new Position(0, 0)).at(pin)));
    return named;
  }

  @Test
  void startGivesTheJobAndItsDirectory() throws Exception {
    var started =
        get(client.start("fixture.gate", "profile", Target.of("decks.ae", new Position(0, 0))));

    assertEquals(JOB, started.job());
    assertEquals(".ae/jobs/" + JOB + "/", started.directory());
  }

  @Test
  void aStartWithAnotherJobsDirectoryIsMalformed() {
    var bad = Map.of("job", JOB, "directory", ".ae/jobs/elsewhere/");
    assertInstanceOf(
        MalformedReply.class,
        failure(
            new JobClient(StubChannel.answering(bad))
                .start("c", "s", Target.of("a.ae", new Position(0, 0)))));
  }

  @Test
  void aDoneResultGuardsTheSolvedFileWithoutEditingTheDesign() throws Exception {
    var result = get(client.result(JOB));

    assertEquals(JobClient.Outcome.DONE, result.outcome());
    assertEquals(List.of(".ae/jobs/" + JOB + "/solution"), result.files());
    assertEquals("Solved 2 of 2 spans.", result.report().summary());
    assertTrue(result.report().stops().isEmpty());
    assertTrue(result.refused().isEmpty());
    var changes = result.edit().orElseThrow().changes();
    assertEquals(1, changes.size());
    var solved = assertInstanceOf(WorkspaceEdit.SolvedFile.class, changes.getFirst());
    assertTrue(solved.newUri().endsWith("/data/solved/crossing.solution"));
    assertTrue(solved.designUri().endsWith("/decks.ae"));
    assertNull(solved.previousFingerprint());
    assertEquals(1L, solved.version());
  }

  @Test
  void storeChangeAndStoreRefusalUseDistinctWireShapes() throws Exception {
    var legacy =
        Json.object(StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB)));
    var changes = Json.array(Json.object(legacy.get("edit")).get("documentChanges"));
    var hash = "sha256:" + "1".repeat(64);
    var store =
        Map.of(
            "kind",
            "solverStore",
            "directory",
            "data/stores/org.test",
            "fingerprint",
            hash,
            "designFingerprint",
            hash,
            "solutionFingerprint",
            hash,
            "files",
            List.of(
                Map.of(
                    "path",
                    "rail/ground.bin",
                    "oldUri",
                    "file:///old",
                    "newUri",
                    "file:///new",
                    "fingerprint",
                    hash)));
    var reply = new java.util.LinkedHashMap<>(legacy);
    reply.put("edit", Map.of("documentChanges", List.of(changes.getFirst(), store)));
    var client = new JobClient(StubChannel.answering(reply));
    var result = get(client.result(JOB));
    var op =
        assertInstanceOf(
            WorkspaceEdit.SolverStore.class, result.edit().orElseThrow().changes().get(1));
    assertEquals("data/stores/org.test", op.directory());
    var noPath = new java.util.LinkedHashMap<>(store);
    noPath.put(
        "files",
        List.of(Map.of("oldUri", "file:///old", "newUri", "file:///new", "fingerprint", hash)));
    reply.put("edit", Map.of("documentChanges", List.of(changes.getFirst(), noPath)));
    assertInstanceOf(MalformedReply.class, failure(client.result(JOB)));
    assertEquals("rail/ground.bin", op.files().getFirst().path());
    assertEquals(hash, op.files().getFirst().fingerprint());
    reply.put(
        "edit", Map.of("documentChanges", List.of(store, changes.getFirst(), changes.getLast())));
    assertInstanceOf(MalformedReply.class, failure(client.result(JOB)));
    reply.put("edit", null);
    assertInstanceOf(
        MalformedReply.class, failure(client.result(JOB)), "A done job needs an offer or refusal");
    reply.put("refused", Map.of("reason", "store_modified"));
    assertEquals(JobClient.Refusal.STORE_MODIFIED, get(client.result(JOB)).refused().orElseThrow());
    reply.put("edit", legacy.get("edit"));
    assertInstanceOf(
        MalformedReply.class, failure(client.result(JOB)), "A refused result cannot offer changes");
  }

  // Plants: reading either kind as unsupported refuses every survey; skipping an unknown kind
  // would let the rest of the offer be applied without it.
  @Test
  void anOfferWithDesignAndDataFilesIsReadAndAnUnknownKindIsRefused() throws Exception {
    var reply =
        new java.util.LinkedHashMap<>(
            Json.object(StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB))));
    var changes = new ArrayList<Object>();
    for (var name : List.of("p1", "p2", "p3", "p4"))
      changes.add(
          Map.of(
              "kind",
              "dataFile",
              "oldUri",
              "file:///site/.ae/jobs/x/" + name,
              "newUri",
              "file:///site/data/" + name + ".solution",
              "fingerprint",
              "sha256:" + "1".repeat(64)));
    var created = new java.util.LinkedHashMap<String, Object>();
    created.put("kind", "designFile");
    created.put("uri", "file:///site/new%20road.ae");
    created.put("version", null);
    created.put("fingerprint", null);
    var start = Map.of("line", 0L, "character", 0L);
    created.put(
        "edits",
        List.of(Map.of("range", Map.of("start", start, "end", start), "newText", "road r {}")));
    changes.add(created);
    reply.put("edit", Map.of("documentChanges", changes));

    var edit = get(new JobClient(StubChannel.answering(reply)).result(JOB)).edit().orElseThrow();

    assertEquals(Optional.empty(), edit.unsupported());
    assertEquals(
        new WorkspaceEdit.DataFile(
            "file:///site/.ae/jobs/x/p1",
            "file:///site/data/p1.solution",
            "sha256:" + "1".repeat(64)),
        edit.changes().getFirst());
    var design = assertInstanceOf(WorkspaceEdit.DesignFile.class, edit.changes().getLast());
    assertEquals("file:///site/new%20road.ae", design.uri());
    assertNull(design.version());
    assertNull(design.fingerprint());
    assertEquals("road r {}", design.edits().getFirst().newText());

    changes.add(Map.of("kind", "folder", "uri", "file:///site/plots"));
    reply.put("edit", Map.of("documentChanges", changes));
    assertInstanceOf(
        MalformedReply.class, failure(new JobClient(StubChannel.answering(reply)).result(JOB)));
  }

  @Test
  void theListSeparatesSurveysFromSolvers() throws Exception {
    var listed =
        Json.parse(
            "{\"jobs\":[{\"component\":\"fixture.gate\",\"name\":\"profile\",\"kinds\":[\"deck\"]}],"
                + "\"surveys\":[{\"component\":\"fixture.gate\",\"name\":\"ridge\",\"settings\":[]}]}");
    var client = new JobClient(StubChannel.answering(listed));

    assertEquals(
        List.of(new JobClient.Survey("fixture.gate", "ridge", List.of())),
        get(client.offered()).surveys());
    assertEquals(1, get(client.list()).size());
    assertEquals(List.of(), get(this.client.offered()).surveys());
  }

  @Test
  void aSurveysSettingsAreReadWithTheFactsAGivenValueIsHeldTo() throws Exception {
    var listed =
        Json.parse(
            "{\"jobs\":[],\"surveys\":[{\"component\":\"fixture.gate\",\"name\":\"ridge\","
                + "\"settings\":[{\"name\":\"width\",\"type\":\"INTEGER\",\"presence\":\"required\",\"words\":null,\"label\":\"Ridge"
                + " width\",\"minimum\":1,\"maximum\":9},"
                + "{\"name\":\"edge\",\"type\":\"CHOICE\",\"presence\":\"optional\","
                + "\"words\":[\"open\",\"closed\"]}]}]}");
    var client = new JobClient(StubChannel.answering(listed));

    assertEquals(
        List.of(
            new JobClient.Setting("width", "INTEGER", true, List.of(), "Ridge width", 1L, 9L),
            new JobClient.Setting(
                "edge", "CHOICE", false, List.of("open", "closed"), "edge", null, null)),
        get(client.offered()).surveys().getFirst().settings());
  }

  @Test
  void stopPlacesUseTheReportIndexAndExactCapturedBytes() throws Exception {
    var source = "\uFEFF😀a\r\nbc";
    var hash = StopPlace.hash(source);
    var reply =
        Json.parse(
            """
            {"job":"%s","outcome":"stopped","files":[],"edit":null,
             "report":{"summary":"Stopped","stops":[
               {"reason":"Other","box":{"min":[0,0,0],"max":[1,1,1]}},
               {"reason":"Too wide","box":{"min":[0,0,0],"max":[1,1,1]},
                "subject":{"element":"sample","member":"rows","row":1,"field":"width"}}]},
             "stopPlaces":[{"index":1,"path":"piece.ae","start":[1,3],"end":[2,2],"hash":"%s"}]}
            """
                .formatted(JOB, hash));
    var stops = get(new JobClient(StubChannel.answering(reply)).result(JOB)).report().stops();
    assertTrue(stops.getFirst().place().isEmpty());
    var stop = stops.getLast();
    assertEquals("Too wide", stop.reason());
    var place = stop.place().orElseThrow();
    var range = place.checked(source).orElseThrow();
    assertEquals("a\r\nb", source.substring(range.offsetIn(source), range.endOffsetIn(source)));
    assertTrue(place.checked(source.replace("\r\n", "\n")).isEmpty());
    assertTrue(place.checked(source.substring(1)).isEmpty());
    var unsafe = Json.object(reply);
    Json.object(Json.array(unsafe.get("stopPlaces")).getFirst()).put("path", "../outside.ae");
    assertTrue(JobClient.Result.of(unsafe).report().stops().getLast().place().isEmpty());
  }

  @Test
  void aStoppedJobHasNoEditAndADoneJobMayBeRefused() throws Exception {
    var stopped =
        Json.parse(
            "{\"job\":\""
                + JOB
                + "\",\"outcome\":\"stopped\",\"files\":[],\"edit\":null,"
                + "\"report\":{\"summary\":\"Stopped\",\"stops\":[{\"reason\":\"no room\","
                + "\"box\":{\"min\":[0,0,0],\"max\":[1,1,1]}}]}}");
    var result = get(new JobClient(StubChannel.answering(stopped)).result(JOB));
    assertEquals(JobClient.Outcome.STOPPED, result.outcome());
    assertTrue(result.edit().isEmpty());
    assertEquals(
        new JobClient.Stop("no room", new Span(new Point(0, 0, 0), new Point(1, 1, 1))),
        result.report().stops().get(0));

    var withSubject = Json.object(stopped);
    var report = Json.object(withSubject.get("report"));
    var stop = Json.object(Json.array(report.get("stops")).getFirst());
    stop.put(
        "subject", Map.of("element", "crossing", "member", "pads", "row", 0L, "field", "level"));
    var addressed = get(new JobClient(StubChannel.answering(withSubject)).result(JOB));
    assertEquals(
        new org.assemblyengine.studio.api.Jobs.Subject(
            "crossing", "pads", java.util.OptionalInt.of(0), Optional.of("level")),
        addressed.report().stops().getFirst().subject().orElseThrow());
    stop.put("subject", Map.of("element", "crossing", "member", "pads", "field", "level"));
    assertInstanceOf(
        MalformedReply.class,
        failure(new JobClient(StubChannel.answering(withSubject)).result(JOB)));

    var refused =
        Json.parse(
            "{\"job\":\""
                + JOB
                + "\",\"outcome\":\"done\",\"files\":[],\"edit\":null,"
                + "\"refused\":{\"reason\":\"locked_library\"},"
                + "\"report\":{\"summary\":\"\",\"stops\":[]}}");
    var done = get(new JobClient(StubChannel.answering(refused)).result(JOB));
    assertEquals(Optional.of(JobClient.Refusal.LOCKED_LIBRARY), done.refused());

    var cancelledWithEdit =
        Json.parse(
            "{\"job\":\""
                + JOB
                + "\",\"outcome\":\"cancelled\",\"files\":[],"
                + "\"edit\":{\"documentChanges\":[]},\"report\":{\"summary\":\"\",\"stops\":[]}}");
    assertInstanceOf(
        MalformedReply.class,
        failure(new JobClient(StubChannel.answering(cancelledWithEdit)).result(JOB)));
  }

  @Test
  void onlyAMatchingTerminalResultCanEndAJobWithAnUnreadableReport() {
    var reply =
        Json.object(
            Json.parse(
                "{\"job\":\""
                    + JOB
                    + "\",\"outcome\":\"stopped\",\"files\":[],\"edit\":null,"
                    + "\"report\":{\"summary\":\"Stopped\",\"stops\":[],\"newField\":true}}"));
    var client = new JobClient(StubChannel.answering(reply));
    assertInstanceOf(JobClient.UnreadableResult.class, failure(client.result(JOB)));
    assertEquals(MalformedReply.class, failure(client.result(NOBODY)).getClass());
    reply.put("outcome", "running");
    assertEquals(MalformedReply.class, failure(client.result(JOB)).getClass());
    reply.put("outcome", "done");
    assertEquals(MalformedReply.class, failure(client.result(JOB)).getClass());
  }

  @Test
  void cancelAndDiscardAnswerNullAndAnUnknownJobIsRefused() throws Exception {
    assertNull(get(client.cancel(JOB)));
    assertNull(get(client.discard(JOB)));
    var unknown = assertInstanceOf(ServeError.Unknown.class, failure(client.result(NOBODY)));
    assertEquals("job", unknown.subject());
    assertEquals(Optional.of(NOBODY), unknown.name());
    assertInstanceOf(ServeError.Unknown.class, failure(client.cancel(NOBODY)));
    assertInstanceOf(ServeError.Unknown.class, failure(client.discard(NOBODY)));
  }

  @Test
  void progressReachesASubscriberWithAndWithoutATotal() {
    var progress = new ArrayList<JobClient.Progress>();
    var malformed = new ArrayList<MalformedReply>();
    client.subscribeProgress(progress::add, malformed::add);

    assertEquals(2, serve.replay("ae/job/progress"));

    assertEquals(
        List.of(
            new JobClient.Progress(JOB, 4, OptionalLong.of(10)),
            new JobClient.Progress(JOB, 10, OptionalLong.empty())),
        progress);
    assertTrue(malformed.isEmpty());
  }

  @Test
  void aProgressNotificationWithAnotherShapeIsMalformed() {
    var stub = StubChannel.answering(null);
    var progress = new ArrayList<JobClient.Progress>();
    var malformed = new ArrayList<MalformedReply>();
    new JobClient(stub).subscribeProgress(progress::add, malformed::add);

    stub.listeners.forEach(l -> l.accept(Map.of("job", JOB, "done", "3", "total", 4L)));
    stub.listeners.forEach(l -> l.accept(Map.of("job", "short", "done", 3L, "total", 4L)));

    assertTrue(progress.isEmpty());
    assertEquals(2, malformed.size());
  }
}
