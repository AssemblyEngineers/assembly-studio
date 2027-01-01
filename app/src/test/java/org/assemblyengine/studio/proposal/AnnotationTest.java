package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.DiskOrder;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnnotationTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path site;

  private void write(String text) throws IOException {
    Files.createDirectories(Annotations.file(site).getParent());
    Files.writeString(Annotations.file(site), text);
  }

  private Annotation append(Annotations.BeforeMove beforeMove) throws IOException {
    return Annotations.append(
        site,
        3,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        "Studio comment",
        beforeMove);
  }

  @Test
  void renamedAwningKeepsItsNoteThroughUndoRedoAndReopening() throws Exception {
    var file = "east/plots.ae";
    var target = new Annotations.Target("awning", Optional.of(file), Optional.empty());
    var point = new Annotation.Position(15, 88, 100);
    var note = Annotations.appendAt(site, point, "Check the edge", Optional.of(target)).note();
    var otherFile =
        new Annotations.Target("awning", Optional.of("west/plots.ae"), Optional.empty());
    var other =
        Annotations.appendAt(site, point, "Check the west plot", Optional.of(otherFile)).note();
    var legacyTarget = new Annotations.Target("awning", Optional.empty(), Optional.empty());
    var legacy =
        Annotations.appendAt(site, point, "Check the cover", Optional.of(legacyTarget)).note();

    var moved = Annotations.renameElement(site, file, "awning", "shelter", null);
    assertEquals(List.of(note.id(), legacy.id()), moved);
    var renamed = Annotations.read(site);
    assertEquals(Optional.of("shelter"), renamed.getFirst().element());
    assertEquals(other, renamed.get(1));
    assertEquals(Optional.of("shelter"), renamed.getLast().element());
    assertEquals(Optional.empty(), renamed.getLast().file());
    Annotations.renameElement(site, file, "shelter", "awning", moved);
    assertEquals(List.of(note, other, legacy), Annotations.read(site));
    Annotations.renameElement(site, file, "awning", "shelter", moved);
    assertEquals(renamed, Annotations.read(site.toRealPath()));
    var saved = renamed.getFirst();
    assertEquals(note.id(), saved.id());
    assertEquals(note.file(), saved.file());
    assertEquals(note.at(), saved.at());
    assertEquals(note.note(), saved.note());
    assertFalse(saved.lostAssociation());
  }

  @Test
  void lostLinksStayLostThroughNameReuseAndExplicitRelinkIsUndoable() throws Exception {
    var oldPart =
        new Annotation.MemberAddress(
            new org.assemblyengine.studio.shapes.ElementShapes.ShapeId("areas", 0, "box"),
            "Area 1");
    var target = new Annotations.Target("awning", Optional.of("a.ae"), Optional.of(oldPart));
    var original =
        Annotations.appendAt(
                site, new Annotation.Position(15, 88, 100), "Check the edge", Optional.of(target))
            .note();
    Annotations.markLost(site, List.of(original));
    var lost = Annotations.read(site).getFirst();
    assertTrue(lost.lostAssociation());
    assertTrue(Annotations.renameElement(site, "a.ae", "awning", "shelter", null).isEmpty());
    assertEquals("awning", Annotations.read(site).getFirst().element().orElseThrow());
    var newPart =
        new Annotation.MemberAddress(
            new org.assemblyengine.studio.shapes.ElementShapes.ShapeId("pads", 1, "box"), "Pad 2");
    var change =
        Annotations.relink(
            site,
            lost,
            new Annotations.Target("awning", Optional.of("b.ae"), Optional.of(newPart)));
    var linked = Annotations.read(site).getFirst();
    assertFalse(linked.lostAssociation());
    assertEquals(Optional.of(newPart), linked.memberAddress());
    assertEquals(original.at(), linked.at());
    assertEquals(original.note(), linked.note());
    change.replay(site, false);
    assertEquals(lost, Annotations.read(site).getFirst());
    change.replay(site, true);
    assertEquals(linked, Annotations.read(site).getFirst());
  }

  @Test
  void delayedMissingObservationDoesNotMarkAnExplicitlyMovedLink() throws Exception {
    var original =
        Annotations.appendAt(
                site,
                new Annotation.Position(1, 2, 3),
                "Check",
                Optional.of(
                    new Annotations.Target("awning", Optional.of("a.ae"), Optional.empty())))
            .note();
    Annotations.relink(
        site, original, new Annotations.Target("awning", Optional.of("b.ae"), Optional.empty()));
    Annotations.markLost(site, List.of(original));
    var saved = Annotations.read(site).getFirst();
    assertEquals(Optional.of("awning"), saved.element());
    assertEquals(Optional.of("b.ae"), saved.file());
    assertFalse(saved.lostAssociation());
  }

  @Test
  void publishedExamplesRoundTripThroughTheProductionReaderAndWriter() throws Exception {
    var schema = Json.object(Json.read(ROOT.resolve("contracts/annotations.schema.json")));
    for (var example : Json.array(schema.get("examples"))) {
      var text = Json.encode(example);
      var expected = Annotations.parse(text);
      write(text);
      assertEquals(expected, Annotations.read(site));
      var added = append(() -> {});
      var actual = Annotations.read(site);
      assertEquals(expected, actual.subList(0, expected.size()));
      assertEquals(added, actual.getLast());
      assertEquals("a2", added.id());
      assertEquals(Optional.of(new Annotation.Position(72, 68, 33)), actual.getFirst().at());
      assertEquals(Optional.of("sha256:7d10e4"), actual.getFirst().snapshot());
      assertEquals(Annotation.Status.DONE, actual.get(1).status());
      assertEquals(
          Optional.of(
              new Annotation.Box(
                  new Annotation.Position(120, 64, -40), new Annotation.Position(134, 70, -28))),
          actual.get(2).box());
      assertEquals(Optional.empty(), actual.get(2).at());
      var root = Json.object(Json.read(Annotations.file(site)));
      var review = Json.object(Json.array(root.get("annotations")).get(1));
      assertEquals(42L, Json.object(review.get("agent")).get("ticket"));
    }
    assertEquals("*\n", Files.readString(Annotations.file(site).getParent().resolve(".gitignore")));
  }

  @Test
  void invalidAndOldFilesAreRefusedByEveryOperationAndNeverRewritten() throws Exception {
    var valid = "{\"id\":\"a1\",\"note\":\"n\",\"status\":\"open\"}";
    var invalidEntries =
        List.of(
            "{}",
            "null",
            "7",
            "[]",
            valid.replace("\"a1\"", "1"),
            valid.replace("\"a1\"", "\"\""),
            valid.replace("\"n\"", "null"),
            valid.replace("\"n\"", "\"\""),
            valid.replace("\"open\"", "\"closed\""),
            valid.replace("\"status\":\"open\"", "\"status\":null"),
            valid.replace("\"note\":\"n\",", ""),
            valid.replace("}", ",\"at\":[1,2]}"),
            valid.replace("}", ",\"at\":[1,2,3,4]}"),
            valid.replace("}", ",\"at\":[1,2,2147483648]}"),
            valid.replace("}", ",\"at\":[1,2,3.5]}"),
            valid.replace("}", ",\"box\":{}}"),
            valid.replace("}", ",\"box\":{\"min\":[1,2,3]}}"),
            valid.replace("}", ",\"box\":{\"min\":[10,2,3],\"max\":[5,2,3]}}"),
            valid.replace("}", ",\"box\":{\"min\":[1,20,3],\"max\":[1,10,3]}}"),
            valid.replace("}", ",\"box\":{\"min\":[1,2,30],\"max\":[1,2,10]}}"),
            valid.replace("}", ",\"at\":[1,2,3],\"box\":{\"min\":[1,2,3],\"max\":[4,5,6]}}"),
            valid.replace("}", ",\"snapshot\":\"not-a-digest\"}"),
            valid.replace("}", ",\"proposal\":0}"),
            valid.replace("}", ",\"proposal\":\"3\"}"),
            valid.replace("}", ",\"created\":\"yesterday\"}"),
            valid.replace("}", ",\"file\":null}"),
            valid.replace("}", ",\"element\":false}"),
            valid.replace("}", ",\"line\":1}"),
            valid.replace("}", ",\"file\":\"gate.ae\",\"line\":0}"),
            valid.replace("}", ",\"file\":\"gate.ae\",\"line\":2147483648}"));
    var original = Annotations.parse("{\"version\":1,\"annotations\":[" + valid + "]}").getFirst();
    var files =
        new java.util.ArrayList<>(
            List.of(
                "{\"format\":1,\"annotations\":[]}",
                "{\"version\":2,\"annotations\":[]}",
                "{\"version\":1,\"format\":1,\"annotations\":[]}",
                "{\"version\":1}",
                "{\"version\":1,\"annotations\":null}",
                "{\"version\":1,\"annotations\":[" + valid + "," + valid + "]}",
                "not JSON",
                "null",
                "[]",
                "{\"version\":1,\"version\":1,\"annotations\":[]}"));
    for (var entry : invalidEntries) files.add("{\"version\":1,\"annotations\":[" + entry + "]}");
    for (var text : files) {
      write(text);
      var before = Files.readAllBytes(Annotations.file(site));
      assertThrows(IOException.class, () -> Annotations.parse(text), text);
      assertThrows(IOException.class, () -> Annotations.read(site), text);
      assertThrows(IOException.class, () -> append(() -> {}), text);
      assertThrows(IOException.class, () -> Annotations.remove(site, original), text);
      assertThrows(IOException.class, () -> Annotations.removeProposal(site, 3), text);
      assertThrows(
          IOException.class,
          () ->
              Annotations.appendAt(
                  site, new Annotation.Position(1, 2, 3), "note", Optional.empty()),
          text);
      assertThrows(
          IOException.class,
          () -> Annotations.setStatus(site, original, Annotation.Status.DONE),
          text);
      assertThrows(
          IOException.class,
          () -> Annotations.edit(site, original, Optional.empty(), "edit"),
          text);
      assertEquals(text, Files.readString(Annotations.file(site)));
      assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(Annotations.file(site))));
      assertFalse(Files.exists(Annotations.file(site).getParent().resolve(".gitignore")));
    }
  }

  @Test
  void malformedUtf8IsRefusedWithoutReplacingTheFile() throws Exception {
    write("");
    var bytes = new byte[] {(byte) 0xc3, (byte) 0x28};
    Files.write(Annotations.file(site), bytes);
    assertThrows(IOException.class, () -> Annotations.read(site));
    assertThrows(IOException.class, () -> append(() -> {}));
    assertTrue(java.util.Arrays.equals(bytes, Files.readAllBytes(Annotations.file(site))));
  }

  @Test
  void anInterleavedAgentWriteKeepsBothNotesAgentStatusAndUnknownMembers() throws Exception {
    write(
        "{\"version\":1,\"annotations\":[{\"id\":\"agent-note\",\"note\":\"task\",\"status\":\"open\"}]}");
    var calls = new AtomicInteger();
    var added =
        append(() -> {
          if (calls.getAndIncrement() == 0)
            write(
                """
                {"version":1,"agentRoot":{"keep":[null,1.25]},"annotations":[
                  {"id":"agent-note","note":"task","status":"done","agent":{"keep":[true,null]}},
                  {"id":"a1","note":"Agent's concurrent note","status":"open","confidence":0.75}
                ]}
                """);
        });

    assertEquals(2, calls.get());
    assertEquals("a2", added.id(), "the id is reallocated against the interleaved writer");
    var notes = Annotations.read(site);
    assertEquals(List.of("agent-note", "a1", "a2"), notes.stream().map(Annotation::id).toList());
    assertEquals(Annotation.Status.DONE, notes.getFirst().status());
    assertEquals("Agent's concurrent note", notes.get(1).note());
    var actual = Json.object(Json.read(Annotations.file(site)));
    assertEquals(Json.parse("{\"keep\":[null,1.25]}"), actual.get("agentRoot"));
    var entries = Json.array(actual.get("annotations"));
    assertEquals(
        Json.parse("{\"keep\":[true,null]}"), Json.object(entries.getFirst()).get("agent"));
    assertEquals(Json.parse("0.75"), Json.object(entries.get(1)).get("confidence"));
  }

  @Test
  void aModificationTimeChangeAloneAlsoRetries() throws Exception {
    write("{\"version\":1,\"annotations\":[]}");
    var calls = new AtomicInteger();
    append(() -> {
      if (calls.getAndIncrement() == 0) {
        var old = Files.getLastModifiedTime(Annotations.file(site));
        Files.setLastModifiedTime(
            Annotations.file(site), FileTime.fromMillis(old.toMillis() + 10_000));
      }
    });
    assertEquals(2, calls.get());
    assertEquals(1, Annotations.read(site).size());
  }

  @Test
  void constantExternalChangesStopAfterBoundedRetriesWithoutOverwritingThem() throws Exception {
    write("{\"version\":1,\"annotations\":[]}");
    var calls = new AtomicInteger();
    assertThrows(
        IOException.class,
        () ->
            append(() -> {
              int n = calls.incrementAndGet();
              write("{\"version\":1,\"agentRevision\":" + n + ",\"annotations\":[]}");
            }));
    assertEquals(5, calls.get());
    assertEquals(5L, Json.object(Json.read(Annotations.file(site))).get("agentRevision"));
    assertEquals(List.of(), Annotations.read(site));
    try (var paths = Files.list(Annotations.file(site).getParent())) {
      assertFalse(paths.anyMatch(path -> path.toString().endsWith(".tmp")));
    }
  }

  @Test
  void anInterleavedMalformedFileStopsTheRetryAndIsLeftUntouched() throws Exception {
    write("{\"version\":1,\"annotations\":[]}");
    assertThrows(IOException.class, () -> append(() -> write("broken external write")));
    assertEquals("broken external write", Files.readString(Annotations.file(site)));
  }

  @Test
  void absentFilesAreReadWithoutCreatingAnythingAndExistingIgnoreFilesAreKept() throws Exception {
    assertEquals(List.of(), Annotations.read(site));
    assertFalse(Files.exists(site.resolve(".ae")));
    write("{\"version\":1,\"annotations\":[]}");
    var ignore = Annotations.file(site).getParent().resolve(".gitignore");
    Files.writeString(ignore, "*\n# Agent owned\n");
    append(() -> {});
    assertEquals("*\n# Agent owned\n", Files.readString(ignore));
  }

  @Test
  void aSpatialNoteKeepsItsCoordinatesThroughDoneAndReopen() throws Exception {
    var position = new Annotation.Position(Integer.MIN_VALUE, 68, Integer.MAX_VALUE);
    var added =
        Annotations.appendAt(site, position, "Meet the upper road.", Optional.empty()).note();
    assertEquals("a1", added.id());
    assertEquals(Optional.of(position), added.at());
    assertEquals(Optional.empty(), added.proposal());
    assertEquals(Optional.empty(), added.snapshot());
    assertEquals(Annotation.Status.OPEN, added.status());
    assertTrue(added.created().isPresent());
    assertEquals(List.of(added), Annotations.read(site));
    assertEquals("*\n", Files.readString(Annotations.file(site).getParent().resolve(".gitignore")));

    Annotations.setStatus(site, added, Annotation.Status.DONE);
    var done = Annotations.read(site).getFirst();
    assertEquals(Annotation.Status.DONE, done.status());
    assertEquals(added.id(), done.id());
    assertEquals(added.at(), done.at());
    assertEquals(added.note(), done.note());
    assertEquals(added.created(), done.created());
    Annotations.setStatus(site, done, Annotation.Status.OPEN);
    assertEquals(List.of(added), Annotations.read(site));
  }

  @Test
  void aNoteWhoseElementIsGoneIsLinkedAgainOnlyByTheBuilderAndUndoPutsItBack() throws Exception {
    var position = new Annotation.Position(15, 88, 100);
    var part =
        new Annotation.MemberAddress(
            new org.assemblyengine.studio.shapes.ElementShapes.ShapeId("posts", 0, "box"),
            "Post 1");
    var lost =
        Annotations.appendAt(
                site,
                position,
                "Lower this post.",
                Optional.of(
                    new Annotations.Target("awning", Optional.of("a.ae"), Optional.of(part))))
            .note();
    var change =
        Annotations.relink(
            site, lost, new Annotations.Target("shelter", Optional.of("b.ae"), Optional.empty()));
    var linked = Annotations.read(site).getFirst();
    assertEquals(Optional.of("shelter"), linked.element());
    assertEquals(Optional.of("b.ae"), linked.file());
    assertEquals(Optional.empty(), linked.memberAddress(), "the old part named another element");
    assertEquals(lost.note(), linked.note());
    assertEquals(lost.at(), linked.at());
    assertEquals(lost.created(), linked.created());

    change.replay(site, false);
    assertEquals(List.of(lost), Annotations.read(site));
    change.replay(site, true);
    assertEquals(List.of(linked), Annotations.read(site));
  }

  @Test
  void addingASpatialNoteRetriesWithTheNextFreeId() throws Exception {
    var calls = new AtomicInteger();
    var position = new Annotation.Position(72, 68, 33);
    var added =
        Annotations.appendAt(
                site,
                position,
                "Studio spatial note",
                Optional.empty(),
                () -> {
                  if (calls.getAndIncrement() == 0)
                    write(
                        """
                        {"version":1,"annotations":[
                          {"id":"a1","note":"Agent spatial note","status":"open","at":[1,2,3],"owner":"agent"}
                        ]}
                        """);
                })
            .note();

    assertEquals(2, calls.get());
    assertEquals("a2", added.id());
    assertEquals(Optional.of(position), added.at());
    assertEquals(List.of("a1", "a2"), Annotations.read(site).stream().map(Annotation::id).toList());
    var entries = Json.array(Json.object(Json.read(Annotations.file(site))).get("annotations"));
    assertEquals("agent", Json.object(entries.getFirst()).get("owner"));
  }

  @Test
  void markingDoneMergesTheLatestAgentEditsAndPreservesOtherNotes() throws Exception {
    write(
        """
        {"version":1,"annotations":[{"id":"a1","note":"original","status":"open","at":[1,2,3]}]}
        """);
    var added = Annotations.read(site).getFirst();
    var calls = new AtomicInteger();
    Annotations.setStatus(
        site,
        added,
        Annotation.Status.DONE,
        () -> {
          if (calls.getAndIncrement() == 0)
            write(
                """
                {"version":1,"agentRoot":{"keep":null},"annotations":[
                  {"id":"a1","note":"Agent revised note","status":"open","at":[4,5,6],
                   "snapshot":"sha256:7d10e4","agent":{"keep":[true,null]}},
                  {"id":"other","note":"Keep this too","status":"done","owner":"agent"}
                ]}
                """);
        });

    assertEquals(2, calls.get());
    var notes = Annotations.read(site);
    assertEquals(List.of("a1", "other"), notes.stream().map(Annotation::id).toList());
    assertEquals(Annotation.Status.DONE, notes.getFirst().status());
    assertEquals("Agent revised note", notes.getFirst().note());
    assertEquals(Optional.of(new Annotation.Position(4, 5, 6)), notes.getFirst().at());
    assertEquals(Optional.of("sha256:7d10e4"), notes.getFirst().snapshot());
    assertEquals(Annotation.Status.DONE, notes.get(1).status());
    var root = Json.object(Json.read(Annotations.file(site)));
    assertEquals(Json.parse("{\"keep\":null}"), root.get("agentRoot"));
    var entries = Json.array(root.get("annotations"));
    assertEquals(
        Json.parse("{\"keep\":[true,null]}"), Json.object(entries.getFirst()).get("agent"));
    assertEquals("agent", Json.object(entries.get(1)).get("owner"));
  }

  @Test
  void markingAnAlreadyDoneNoteDoesNotRewriteAndAMissingIdIsReported() throws Exception {
    write(
        """
        {"version":1, "annotations":[{"id":"agent-note", "note":"done", "status":"done"}]}
        """);
    var before = Files.readString(Annotations.file(site));
    var modified = Files.getLastModifiedTime(Annotations.file(site));
    var done = Annotations.read(site).getFirst();
    assertFalse(Annotations.setStatus(site, done, Annotation.Status.DONE).changed());
    assertEquals(before, Files.readString(Annotations.file(site)));
    assertEquals(modified, Files.getLastModifiedTime(Annotations.file(site)));
    write("{\"version\":1,\"annotations\":[]}");
    assertThrows(
        IOException.class, () -> Annotations.setStatus(site, done, Annotation.Status.DONE));
    assertEquals(List.of(), Annotations.read(site));
  }

  @Test
  void markingDoneDoesNotResurrectANoteDeletedByAnInterleavedWriter() throws Exception {
    var original =
        Annotations.appendAt(site, new Annotation.Position(1, 2, 3), "original", Optional.empty())
            .note();
    assertThrows(
        IOException.class,
        () ->
            Annotations.setStatus(
                site,
                original,
                Annotation.Status.DONE,
                () -> write("{\"version\":1,\"annotations\":[]}")));
    assertEquals(List.of(), Annotations.read(site));
  }

  @Test
  void undoEditRetainsExternalStatusAndUndoRemoveRestoresUnknownMembersInPlace() throws Exception {
    write(
        """
        {"version":1,"annotations":[
          {"id":"agent-note","note":"original","status":"open","agent":{"keep":[null,1]}},
          {"id":"neighbor","note":"stay","status":"open"}
        ]}
        """);
    var original = Annotations.read(site).getFirst();
    var edit = Annotations.edit(site, original, original.at(), "updated");
    var latest = edit.note();
    Annotations.setStatus(site, latest, Annotation.Status.DONE);
    edit.replay(site, false);
    assertEquals("original", Annotations.read(site).getFirst().note());
    assertEquals(Annotation.Status.DONE, Annotations.read(site).getFirst().status());
    edit.replay(site, true);

    var remove = Annotations.remove(site, Annotations.read(site).getFirst());
    assertEquals(List.of("neighbor"), Annotations.read(site).stream().map(Annotation::id).toList());
    remove.replay(site, false);
    var entries = Json.array(Json.object(Json.read(Annotations.file(site))).get("annotations"));
    assertEquals("agent-note", Json.object(entries.getFirst()).get("id"));
    assertEquals(Json.parse("{\"keep\":[null,1]}"), Json.object(entries.getFirst()).get("agent"));
    remove.replay(site, true);
    assertEquals(List.of("neighbor"), Annotations.read(site).stream().map(Annotation::id).toList());
  }

  @Test
  void undoDoesNotOverwriteTheSameFieldOrReuseAnExistingId() throws Exception {
    var original =
        Annotations.appendAt(site, new Annotation.Position(1, 2, 3), "original", Optional.empty())
            .note();
    var edit = Annotations.edit(site, original, original.at(), "Studio edit");
    var external = Annotations.edit(site, edit.note(), original.at(), "Agent edit").note();
    assertThrows(Annotations.Conflict.class, () -> edit.replay(site, false));
    assertEquals(List.of(external), Annotations.read(site));

    var remove = Annotations.remove(site, external);
    var newNote =
        Annotations.appendAt(site, new Annotation.Position(4, 5, 6), "new note", Optional.empty())
            .note();
    assertEquals(external.id(), newNote.id());
    assertThrows(Annotations.Conflict.class, () -> remove.replay(site, false));
    assertEquals(List.of(newNote), Annotations.read(site));
  }

  @Test
  void aNoteIsForcedBeforeItReplacesTheFileAndTheFolderAfter() throws Exception {
    var order = DiskOrder.record(() -> append(() -> {}));

    var steps = order.of(Annotations.file(site));
    assertEquals(3, steps.size());
    assertTrue(steps.get(0).startsWith("forced ") && steps.get(0).contains("Studio comment"));
    assertEquals(List.of("moved", "synced"), steps.subList(1, 3));
  }

  @Test
  void boxAnnotationsPersistEditAndUndoCleanly() throws Exception {
    var box =
        new Annotation.Box(
            new Annotation.Position(10, 64, -30), new Annotation.Position(24, 70, -18));
    var added = Annotations.appendBox(site, box, "Build the station here.", Optional.empty());
    var saved = Annotations.read(site).getFirst();
    assertEquals("a1", saved.id());
    assertEquals(Optional.empty(), saved.at());
    assertEquals(Optional.of(box), saved.box());
    assertEquals(Optional.of(new Annotation.Position(17, 70, -24)), saved.anchor());
    assertTrue(saved.isSpatial());

    var resized =
        new Annotation.Box(
            new Annotation.Position(10, 64, -30), new Annotation.Position(28, 74, -18));
    var edit =
        Annotations.edit(site, saved, Optional.empty(), Optional.of(resized), "Expanded shed.");
    var updated = Annotations.read(site).getFirst();
    assertEquals(Optional.of(resized), updated.box());
    assertEquals("Expanded shed.", updated.note());

    edit.replay(site, false);
    assertEquals(saved, Annotations.read(site).getFirst());
    edit.replay(site, true);
    assertEquals(updated, Annotations.read(site).getFirst());
    edit.replay(site, false);
    assertEquals(saved, Annotations.read(site).getFirst());

    added.replay(site, false);
    assertTrue(Annotations.read(site).isEmpty());
    added.replay(site, true);
    assertEquals(saved, Annotations.read(site).getFirst());
  }

  @Test
  void noNoteIsWrittenIntoAConvertedFolder() throws Exception {
    var note = append(() -> {});
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    assertThrows(NewerWorld.Refused.class, () -> append(() -> {}));
    assertThrows(NewerWorld.Refused.class, () -> Annotations.remove(site, note));

    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void worldNotesRefuseLinksAndLayoutChangesEvenForUndo() throws Exception {
    site = site.toRealPath();
    var format = site.resolve(WorldFormat.FORMAT);
    Files.createDirectories(format.getParent());
    Files.writeString(format, WorldFormat.newDeclaration("hall", "bay"));
    Files.writeString(site.resolve("world.ae"), "world hall {}");
    Files.createDirectory(site.resolve("bay"));
    Files.writeString(site.resolve("bay/assembly.ae"), "assembly bay {}");
    var notes = new Annotations(site, WorldFormat.read(site, "hall", "bay"));
    var saved = notes.appendAt(new Annotation.Position(1, 2, 3), "Check it", Optional.empty());
    assertEquals(List.of(saved.note()), notes.read());
    assertFalse(Files.exists(Annotations.file(site)));
    var external = site.resolve("external");
    Files.move(notes.file(), external);
    Files.createSymbolicLink(notes.file(), external);
    assertThrows(IOException.class, notes::read);
    assertThrows(IOException.class, () -> saved.replay(false));
    Files.delete(notes.file());
    Files.createLink(notes.file(), external);
    assertThrows(IOException.class, notes::read);
    assertThrows(IOException.class, () -> saved.replay(false));
    Files.delete(notes.file());
    Files.move(external, notes.file());
    Files.writeString(format, WorldFormat.newDeclaration("other", "bay"));
    assertThrows(IOException.class, notes::read);
    assertThrows(IOException.class, () -> saved.replay(false));
    assertEquals(List.of(saved.note()), Annotations.parse(Files.readString(notes.file())));
  }

  @Test
  void conversionPreservesOriginalNoteBytesAndUndoRefusesChangedNotes() throws Exception {
    var fixture =
        EarthworksSite.copyTo(
            site.resolve("original"), EarthworksSite.Contents.SAVED_WITHOUT_STUDIO_STATE);
    var root = fixture.site();
    var original = Annotations.file(root);
    var note =
        Annotations.appendAt(
                root, new Annotation.Position(6, -60, 7), "Check the edge", Optional.empty())
            .note();
    var bytes = Files.readAllBytes(original);
    var projected = root.resolve(".ae-world/studio/bay/studio/annotations.json");
    WorldServeFixture.convert(fixture.engine(), root);
    assertArrayEquals(bytes, Files.readAllBytes(projected));
    assertFalse(Files.exists(original));
    var restored = WorldServeFixture.undo(fixture.engine(), root);
    assertEquals("restored", restored.report().orElseThrow().status());
    assertArrayEquals(bytes, Files.readAllBytes(original));

    WorldServeFixture.convert(fixture.engine(), root);
    var notes = new Annotations(root, WorldServeFixture.scope(fixture.engine(), root).world());
    assertEquals(projected, notes.file());
    assertEquals(List.of(note), notes.read());
    notes.edit(note, note.at(), note.box(), "Recheck the edge");
    var edited = Files.readAllBytes(projected);
    var refused = WorldServeFixture.undo(fixture.engine(), root);
    assertFalse(refused.refusals().isEmpty(), refused.toString());
    assertArrayEquals(edited, Files.readAllBytes(projected));
    assertFalse(Files.exists(original));
  }
}
