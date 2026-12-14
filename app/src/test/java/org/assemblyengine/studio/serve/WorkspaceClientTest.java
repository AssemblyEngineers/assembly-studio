package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.GroupTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.junit.jupiter.api.Test;

class WorkspaceClientTest {
  private static final String NOTHING = "0".repeat(64);
  private final WorkspaceClient client = new WorkspaceClient(StubChannel.recordings());

  private static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> get(future)).getCause();
  }

  private static Member member(WorkspaceClient.Members members, String name) {
    return members.members().stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow();
  }

  private static MemberValue value(WorkspaceClient.Members members, String name) {
    return member(members, name).written().orElseThrow().value();
  }

  @Test
  void membersParseTheRecordedReplyWithEachValueInItsDeclaredType() throws Exception {
    var members = get(client.members("decks.ae", new Position(0, 0)));

    assertEquals(
        new WorkspaceClient.ElementRef("crossing", "deck", "fixture.gate"), members.element());
    assertEquals(1, members.retained().compile());
    assertFalse(members.retained().stale());
    assertEquals(64, members.retained().snapshot().length());
    assertTrue(member(members, "span").required());
    assertEquals(
        new MemberValue.BoxValue(new Span(new Point(3, 5, 1), new Point(8, 5, 6))),
        value(members, "span"));
    assertEquals(
        new WorkspaceEdit.Range(new Position(1, 9), new Position(4, 3)),
        member(members, "span").written().orElseThrow().range());
    assertEquals(
        new MemberValue.PositionsValue(List.of(new Point(3, 6, 1), new Point(8, 6, 6))),
        value(members, "waypoints"));
    assertEquals(List.of("surface", "tunnel", "viaduct"), member(members, "mode").words());
    var piers = member(members, "piers");
    assertEquals(
        List.of("at", "height", "style"), piers.fields().stream().map(Member.Field::name).toList());
    var rows = ((MemberValue.RecordsValue) value(members, "piers")).rows();
    assertEquals(new MemberValue.IntegerValue(4), rows.get(0).get("at"));
    assertEquals(new MemberValue.TextValue("ribbed"), rows.get(1).get("style"));
  }

  @Test
  void absentPresentationUsesHumanisedNamesWithoutInventingFacts() throws Exception {
    var reply = get(client.members("decks.ae", new Position(0, 0)));
    var provider = MemberPresentation.from(reply);
    assertTrue(reply.presentation().isEmpty());
    assertTrue(provider.groups().isEmpty());
    var piers = provider.member(member(reply, "piers"));
    assertEquals(MemberPresentation.fallback("piers"), piers);
    assertEquals("Pier 1", piers.rowName(0));
    assertEquals(MemberPresentation.fallback("height"), piers.field("height"));
  }

  @Test
  void recordedKernelCellsUseTheEngineLabelsAndHelp() throws Exception {
    for (var reply :
        List.of(
            get(client.members("decks.ae", new Position(36, 0))),
            get(client.members("plots/east.ae", new Position(1, 0))))) {
      var provider = MemberPresentation.from(reply);
      var adoption = provider.member(member(reply, "adopt"));
      assertEquals("Adoption", adoption.label());
      assertEquals("In place", adoption.choices().getFirst().label());
      assertEquals(
          Optional.of("Adopt matching blocks without replacing them."),
          adoption.choices().getFirst().description());
      assertTrue(member(reply, "adopt").written().isEmpty());
    }
  }

  @Test
  void recordedPresentationResolvesMemberAndFieldFactsIndependently() throws Exception {
    var reply =
        get(
            new WorkspaceClient(StubChannel.answering(profilePresentationReply()))
                .members("profiles.ae", new Position(0, 0)));
    var provider = MemberPresentation.from(reply);
    assertEquals(
        List.of(
            new MemberPresentation.Group("style", "Style"),
            new MemberPresentation.Group("shape", "Shape")),
        provider.groups());
    assertProfileControls(reply, provider);

    var rows = provider.member(member(reply, "rows"));
    assertProfileRows(rows);
    var shapes = new ElementShapes();
    shapes.rebuild(reply);
    assertEquals(rows.rowName(0), shapes.shapes().getFirst().name());
  }

  private static Object profilePresentationReply() {
    // From the engine recording, with labelled rows and a description-only choice.
    return Json.parse(
        """
        {
          "compile":1,"snapshot":"399b1ce3dca0215746327de92eccead3e660b5bf456896ab63dcaaadcb7be914",
          "element":{"component":"fixture.presentation","kind":"profile","name":"unset"},
          "stale":false,"versions":{},
          "groups":[{"id":"style","label":"Style"},{"id":"shape","label":"Shape"}],
          "members":[
            {"name":"height","type":"INTEGER","presence":"optional","fields":null,"words":null,
             "range":null,"value":null,"default":3,"description":"Height above the row origin.",
             "group":"shape","label":"Height","minimum":0,"maximum":10,"unit":"blocks"},
            {"name":"grade","type":"NUMBER","presence":"optional","fields":null,"words":null,
             "range":null,"value":null,"default":"3/2","minimum":"1/2","maximum":"5/2"},
            {"name":"mode","type":"CHOICE","presence":"optional","fields":null,
             "words":["change","hold","match"],"range":null,"value":null,"group":"style",
             "default":"hold","choices":[{"word":"change","label":"Use the proposal"},
               {"word":"hold","description":"Keep the existing profile."}]},
            {"name":"rows","type":"RECORDS","presence":"required","words":null,
             "range":{"start":{"line":1,"character":9},"end":{"line":1,"character":57}},
             "value":[{"area":{"min":[0,0,0],"max":[0,0,0]}}],
             "label":"Profile sections","singular":"Section",
             "fields":[{"name":"area","type":"BOX","words":null,"label":"Build area"},
               {"name":"rise","type":"INTEGER","words":null,"presence":"optional",
                "label":"Rise at origin","unit":"blocks","description":"Rise at the row origin.",
                "minimum":0,"maximum":6,"default":1,"group":"shape"},
               {"name":"slope","type":"NUMBER","presence":"optional","words":null,"default":"5/2"},
               {"name":"edge","type":"CHOICE","presence":"optional","words":["closed","open"],
                "default":"open","choices":[{"word":"open","label":"Leave open"}]},
               {"name":"material_id","type":"RESOURCE_ID","presence":"optional","words":null}]}
          ]
        }
        """);
  }

  private static void assertProfileControls(
      WorkspaceClient.Members reply, MemberPresentation.Provider provider) {
    var height = provider.member(member(reply, "height"));
    assertEquals("Height", height.label());
    assertEquals(Optional.of("Height above the row origin."), height.description());
    assertEquals(Optional.of("blocks"), height.unit());
    assertEquals(Optional.of("shape"), height.group());
    assertEquals(Optional.of(new MemberValue.IntegerValue(3)), height.defaultValue());
    assertEquals(Optional.of(new MemberValue.IntegerValue(0)), height.minimum());
    assertEquals(Optional.of(new MemberValue.IntegerValue(10)), height.maximum());

    var grade = provider.member(member(reply, "grade"));
    assertEquals("Grade", grade.label());
    assertTrue(grade.description().isEmpty());
    assertEquals(Optional.of(new MemberValue.NumberValue("3/2")), grade.defaultValue());
    assertEquals(Optional.of(new MemberValue.NumberValue("1/2")), grade.minimum());
    assertEquals(Optional.of(new MemberValue.NumberValue("5/2")), grade.maximum());
    var modeMember = member(reply, "mode");
    assertEquals(List.of("change", "hold", "match"), modeMember.words());
    assertTrue(modeMember.written().isEmpty(), "A presentation default is not a written value");
    var mode = provider.member(modeMember);
    assertEquals("Mode", mode.label());
    assertEquals(Optional.of(new MemberValue.TextValue("hold")), mode.defaultValue());
    assertEquals(
        List.of(
            new MemberPresentation.Choice("change", "Use the proposal", Optional.empty()),
            new MemberPresentation.Choice(
                "hold", "Hold", Optional.of("Keep the existing profile."))),
        mode.choices());
  }

  private static void assertProfileRows(MemberPresentation rows) {
    assertEquals("Profile sections", rows.label());
    assertEquals("Section 1", rows.rowName(0));
    assertEquals("Build area", rows.field("area").label());
    var rise = rows.field("rise");
    assertEquals("Rise at origin", rise.label());
    assertEquals(Optional.of("Rise at the row origin."), rise.description());
    assertEquals(Optional.of("blocks"), rise.unit());
    assertEquals(Optional.of("shape"), rise.group());
    assertEquals(Optional.of(new MemberValue.IntegerValue(1)), rise.defaultValue());
    assertEquals(Optional.of(new MemberValue.IntegerValue(0)), rise.minimum());
    assertEquals(Optional.of(new MemberValue.IntegerValue(6)), rise.maximum());
    assertEquals(
        Optional.of(new MemberValue.NumberValue("5/2")), rows.field("slope").defaultValue());
    assertEquals("Leave open", rows.field("edge").choices().getFirst().label());
    assertEquals(MemberPresentation.fallback("material_id"), rows.field("material_id"));
  }

  @Test
  void membersKeepTheFourEngineFactsSeparateFromWritableMembers() throws Exception {
    var target = new ElementTarget("decks.ae", new Position(0, 0));
    var reply =
        new LinkedHashMap<>(
            Json.object(
                StubChannel.recorded("workspace.jsonl", "ae/workspace/members", target.toJson())));
    reply.put(
        "solved",
        Map.of("first", "absent", "second", "current", "third", "stale", "fourth", "invalid"));
    var members =
        get(
            new WorkspaceClient(StubChannel.answering(reply))
                .members(target.path(), target.start()));
    assertEquals(
        Map.of(
            "first", SolveState.ABSENT,
            "second", SolveState.CURRENT,
            "third", SolveState.STALE,
            "fourth", SolveState.INVALID),
        members.solved());
    assertFalse(members.members().stream().anyMatch(m -> members.solved().containsKey(m.name())));
    assertThrows(UnsupportedOperationException.class, () -> members.solved().clear());
    assertTrue(get(client.members("decks.ae", new Position(36, 0))).solved().isEmpty());
  }

  @Test
  void membersRejectMalformedSolvedFacts() {
    var target = new ElementTarget("decks.ae", new Position(0, 0));
    var reply =
        new LinkedHashMap<>(
            Json.object(
                StubChannel.recorded("workspace.jsonl", "ae/workspace/members", target.toJson())));
    for (var invalid : List.of(Map.of(), Map.of("X", "current"), Map.of("grade", "missing"))) {
      reply.put("solved", invalid);
      assertInstanceOf(
          MalformedReply.class,
          failure(
              new WorkspaceClient(StubChannel.answering(reply))
                  .members(target.path(), target.start())));
    }
  }

  @Test
  void earthworksAreasAcceptsABoxInsideARecordList() throws Exception {
    var records =
        new WorkspaceClient(
            new RecordedServe(StubChannel.root().resolve("fixtures/record-fields")));
    var areas = member(get(records.members("grade.ae", new Position(0, 0))), "areas");
    assertTrue(areas.fields().getFirst().required());
    assertEquals(
        new MemberValue.RecordsValue(
            List.of(
                Map.of(
                    "box",
                    new MemberValue.BoxValue(
                        new Span(new Point(4, -64, 4), new Point(10, -56, 10)))))),
        areas.written().orElseThrow().value());
  }

  @Test
  void recordFieldsRoundTripWithoutAddingAbsentKeysOrChangingNumberTokens() throws Exception {
    var recording = new RecordedServe(StubChannel.root().resolve("fixtures/record-fields"));
    var records = new WorkspaceClient(recording);
    var target = new ElementTarget("valid.ae", new Position(1, 0));
    var rows = member(get(records.members(target.path(), target.start())), "rows");
    assertEquals(
        List.of(true, true, false, false, false, false),
        rows.fields().stream().map(Member.Field::required).toList());
    var value = (MemberValue.RecordsValue) rows.written().orElseThrow().value();
    assertEquals(new MemberValue.NumberValue("1/3"), value.rows().getFirst().get("slope"));
    assertEquals(new MemberValue.TextValue("west"), value.rows().getFirst().get("face"));
    assertEquals(List.of("box", "step", "shape"), List.copyOf(value.rows().getLast().keySet()));
    var reply = Json.object(get(recording.request("ae/workspace/members", target.toJson())));
    var expected = Json.object(Json.array(reply.get("members")).getFirst()).get("value");
    assertEquals(expected, PrintRequest.set(target, "rows", value).toJson().get("value"));

    var empty = get(records.members("all-optional.ae", new Position(0, 0)));
    assertEquals(List.of(Map.of()), value(empty, "rows").toJson());
  }

  @Test
  void recordsRejectMissingRequiredUnknownNullAndWronglyTypedFields() throws Exception {
    var recording = new RecordedServe(StubChannel.root().resolve("fixtures/record-fields"));
    var target = new ElementTarget("valid.ae", new Position(1, 0));
    var reply = Json.object(get(recording.request("ae/workspace/members", target.toJson())));
    var member = new LinkedHashMap<>(Json.object(Json.array(reply.get("members")).getFirst()));
    var box = Json.object(Json.array(member.get("value")).getFirst()).get("box");
    var badReply = new LinkedHashMap<>(reply);
    badReply.put("members", List.of(member));
    for (var invalid :
        List.of(
            Map.of("box", box),
            Map.of("box", box, "step", "4", "other", "face"),
            Map.of("box", box, "step", 4L),
            Map.of("box", box, "step", "1/0"),
            Map.of("box", box, "step", "4", "face", 7L),
            Json.object(
                Json.parse(
                    "{\"box\":{\"min\":[0,0,0],\"max\":[2,3,4]},\"step\":\"4\",\"face\":null}")))) {
      member.put("value", List.of(invalid));
      assertInstanceOf(
          MalformedReply.class,
          failure(
              new WorkspaceClient(StubChannel.answering(badReply))
                  .members(target.path(), target.start())));
    }
  }

  @Test
  void aNumberKeepsTheSpellingTheEngineGaveAndIsNeverADouble() throws Exception {
    var members = get(client.members("decks.ae", new Position(0, 0)));
    assertEquals(new MemberValue.NumberValue("6.25"), value(members, "grade"));
    assertEquals(new MemberValue.NumberValue("1/2"), value(members, "lift"));
    var steep = get(client.members("decks.ae", new Position(26, 0)));
    assertEquals(new MemberValue.NumberValue("19/2"), value(steep, "grade"));
    assertTrue(member(steep, "lift").written().isEmpty());

    var printed =
        get(
            client.print(
                PrintRequest.set(
                    new GroupTarget("corridor"), "slope", new MemberValue.NumberValue("3.0"))));
    assertEquals(Optional.of("3.0"), printed.text());
  }

  @Test
  void aNumberGoesOutAsTheStringItIs() {
    var stub = StubChannel.answering(null);
    for (String spelling : List.of("1/6", "0.50", "3.0"))
      new WorkspaceClient(stub)
          .print(
              PrintRequest.set(
                  new GroupTarget("corridor"), "slope", new MemberValue.NumberValue(spelling)));

    assertEquals(
        List.of("1/6", "0.50", "3.0"),
        stub.requests.stream().map(sent -> sent.params().get("value")).toList());
  }

  @Test
  void aJsonNumberForANumberMemberIsRejectedAsMalformed() {
    var reply =
        Json.object(
            StubChannel.recorded(
                "workspace.jsonl",
                "ae/workspace/members",
                Json.object(
                    Json.parse("{\"path\":\"decks.ae\",\"start\":{\"character\":0,\"line\":0}}"))));
    var members = new ArrayList<Object>();
    for (Object item : Json.array(reply.get("members"))) {
      var copy = new LinkedHashMap<>(Json.object(item));
      if ("grade".equals(copy.get("name"))) copy.put("value", 6L);
      members.add(copy);
    }
    var bad = new LinkedHashMap<>(reply);
    bad.put("members", members);

    var malformed =
        assertInstanceOf(
            MalformedReply.class,
            failure(
                new WorkspaceClient(StubChannel.answering(bad))
                    .members("decks.ae", new Position(0, 0))));
    assertEquals("ae/workspace/members", malformed.method());
    assertTrue(malformed.getMessage().contains("NUMBER"), malformed.getMessage());
  }

  @Test
  void aReplyThatBreaksTheSchemaIsMalformed() {
    var reply =
        new LinkedHashMap<>(
            Json.object(
                StubChannel.recorded(
                    "workspace.jsonl", "ae/workspace/settings", Map.of("effective", true))));
    reply.remove("stale");
    assertInstanceOf(
        MalformedReply.class,
        failure(new WorkspaceClient(StubChannel.answering(reply)).settings()));

    reply.put("stale", "no");
    assertInstanceOf(
        MalformedReply.class,
        failure(new WorkspaceClient(StubChannel.answering(reply)).settings()));
    assertInstanceOf(
        MalformedReply.class, failure(new WorkspaceClient(StubChannel.answering(null)).settings()));
  }

  @Test
  void settingsGiveEachGroupWithAndWithoutABlock() throws Exception {
    var settings = get(client.settings());

    assertEquals(
        List.of("corridor", "transport"),
        settings.groups().stream().map(WorkspaceClient.SettingsGroup::group).toList());
    var corridor = settings.groups().get(0);
    assertEquals("settings.ae", corridor.block().orElseThrow().path());
    var transport = settings.groups().get(1);
    assertTrue(transport.block().isEmpty());
    assertTrue(transport.members().stream().allMatch(m -> m.written().isEmpty()));
  }

  @Test
  void printGivesTheTextAndTheEditThatWritesIt() throws Exception {
    var printed =
        get(
            client.print(
                PrintRequest.set(
                    new ElementTarget("decks.ae", new Position(0, 0)),
                    "span",
                    new MemberValue.BoxValue(new Span(new Point(3, 5, 1), new Point(8, 6, 6))))));

    assertTrue(printed.text().isPresent());
    var edit = (WorkspaceEdit.FileEdit) printed.edit().changes().get(0);
    assertTrue(edit.uri().startsWith("file:"));
    assertEquals(1L, edit.version(), "the recording was made with decks.ae open at version 1");
    assertEquals(1, edit.edits().size());
    assertTrue(edit.edits().get(0).newText().startsWith("deck crossing {"));
  }

  @Test
  void aRefusalFailsTheFutureWithItsType() {
    assertInstanceOf(
        ServeError.ContentModified.class,
        failure(client.members("decks.ae", new Position(0, 0), NOTHING)));
    var unknown =
        assertInstanceOf(
            ServeError.Unknown.class, failure(client.members("decks.ae", new Position(1, 2))));
    assertEquals("element", unknown.subject());

    var locked =
        assertInstanceOf(
            ServeError.LockedLibrary.class,
            failure(
                client.print(
                    PrintRequest.set(
                        new ElementTarget(
                            ".ae/libraries/7d726a35c7755d04b8a8ba6bb9e976447e6e04055962d68d498d8429e6afa287/walls.ae",
                            new Position(0, 0)),
                        "nothing",
                        new MemberValue.IntegerValue(1)))));
    assertTrue(locked.path().orElseThrow().endsWith("walls.ae"));

    var required =
        assertInstanceOf(
            ServeError.Rejected.class,
            failure(
                client.print(
                    PrintRequest.remove(
                        new ElementTarget("decks.ae", new Position(0, 0)), "grade"))));
    assertEquals(Optional.of("grade"), required.detail("member"));
    assertEquals("Required member", required.getMessage());
  }

  @Test
  void aRequestWithNoRecordingFailsInsteadOfInventingAReply() {
    var missing =
        assertInstanceOf(
            RecordedServe.MissingRecording.class,
            failure(client.members("nowhere.ae", new Position(7, 7))));
    assertEquals("ae/workspace/members", missing.details());
  }
}
