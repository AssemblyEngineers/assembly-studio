package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Applied;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.HeaderMove;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldWorkspaceEditsTest {
  @TempDir Path temp;
  private Path root;
  private Path declaration;
  private DemoSite site;
  private WorkspaceEditApplier applier;

  @BeforeEach
  void world() throws IOException {
    root = temp.toRealPath();
    Files.createDirectory(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    Files.writeString(root.resolve("bay/door.ae"), "old");
    declaration = Files.createDirectory(root.resolve(".ae-world")).resolve("format.json");
    Files.writeString(declaration, "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(0, 0, 0),
                new WorldInspection.Point(1, 2, 3)),
            null);
    site = DemoSite.openWorld(world);
    applier = new WorkspaceEditApplier(site, file -> Optional.empty(), new HashSet<>());
  }

  @Test
  void aLockedLibraryDesignIsReadOnlyAndOnlyAtItsExactPath() throws IOException {
    var digest = "c".repeat(64);
    var library = Path.of(".ae-world/libraries", digest);
    var source = library.resolve("designs/deck.ae");
    var lock = root.resolve("world.lock");
    Files.writeString(
        lock, "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + digest + "\"}}");
    Files.createDirectories(root.resolve(source).getParent());
    Files.writeString(root.resolve(source), "# library\n");

    var document = StudioDocument.openWorld(site, source);
    assertEquals("# library\n", document.text());
    assertTrue(document.readOnlyReason().contains("locked library fixture.halls"));
    document.setText("# changed\n");
    assertThrows(IOException.class, document::save);
    assertEquals("# library\n", Files.readString(root.resolve(source)));
    assertFalse(site.documentFiles().contains(source));

    var linked = library.resolve("link.ae");
    Files.createSymbolicLink(root.resolve(linked), root.resolve(source));
    assertThrows(IOException.class, () -> StudioDocument.openWorld(site, linked));
    var alias = library.resolve("alias.ae");
    Files.createLink(root.resolve(alias), root.resolve(source));
    assertThrows(IOException.class, () -> StudioDocument.openWorld(site, source));
    Files.delete(root.resolve(alias));
    assertThrows(
        IOException.class,
        () -> StudioDocument.openWorld(site, library.resolve("designs/Deck.ae")));
    Files.writeString(lock, "{\"components\":{},\"libraries\":{}}");
    assertThrows(IOException.class, () -> StudioDocument.openWorld(site, source));
  }

  @Test
  void aMoveRefusesAChangedHeaderEvenAfterTheDestinationWasSaved() throws IOException {
    var path = Path.of("bay/assembly.ae");
    var header = Files.readString(root.resolve(path));
    var block = "cells door {}";
    var before = header + "\n" + block;
    Files.writeString(root.resolve("bay/door.ae"), block);
    Files.writeString(root.resolve(path), before + "\n# changed elsewhere");
    assertInstanceOf(
        Refused.class,
        applier.removeMovedBlock(
            new HeaderMove(path, Path.of("bay/door.ae"), null, MovedBlock.at(before, 1, "cells"))));
    assertEquals(before + "\n# changed elsewhere", Files.readString(root.resolve(path)));
    assertEquals(block, Files.readString(root.resolve("bay/door.ae")));
    assertInstanceOf(
        Refused.class,
        applier.apply(
            new WorkspaceEdit(
                List.of(local(path.toString(), before + "\n# changed elsewhere", header)))));
    assertInstanceOf(
        Refused.class,
        applier.removeMovedBlock(
            new HeaderMove(
                Path.of("bay/door.ae"),
                Path.of("bay/door.ae"),
                null,
                MovedBlock.at(block, 0, "cells"))));
  }

  @Test
  void preflightRefusesASecondBlockAndAnAssemblyAddedSinceTheOffer() throws IOException {
    var file = Path.of("world.ae");
    var target = Path.of("bay/new.ae");
    var header = Files.readString(root.resolve(file));
    var block = "cells door {}\n";
    var before = header + "\n" + block;
    var offer = new HeaderMove(file, target, null, MovedBlock.at(before, 1, "cells"));
    Files.writeString(root.resolve(file), before);
    assertEquals(null, applier.preflightHeaderMove(offer));
    assertInstanceOf(Refused.class, applier.removeMovedBlock(offer), "the destination is absent");
    var two = before + "cells gate {}\n";
    Files.writeString(root.resolve(file), two);
    var incomplete = new HeaderMove(file, target, null, MovedBlock.at(two, 1, "cells"));
    assertInstanceOf(Refused.class, applier.preflightHeaderMove(incomplete));
    Files.writeString(root.resolve(file), before);
    Files.createDirectory(root.resolve("other"));
    Files.createFile(root.resolve("other/assembly.ae"));
    assertInstanceOf(Refused.class, applier.preflightHeaderMove(offer));
    assertEquals(before, Files.readString(root.resolve(file)));
    assertFalse(Files.exists(root.resolve(target)));
  }

  @Test
  void aMoveCannotSelectHeaderFieldsOrRemoveFromAClosedHeaderOnUndo() throws IOException {
    var file = Path.of("world.ae");
    var target = Path.of("bay/door.ae");
    var header = Files.readString(root.resolve(file));
    var before = header + "\ncells door {}\n";
    assertEquals(null, MovedBlock.at("world hall {\n uses = []\n}\ncells door {}", 1, "uses"));
    assertEquals(null, MovedBlock.at("world hall {\n uses = []\n}\ncells door {}", 1, "uses = []"));
    Files.writeString(root.resolve(file), before);
    Files.writeString(root.resolve(target), "cells door {}\n");
    var move = new HeaderMove(file, target, null, MovedBlock.at(before, 1, "cells"));
    var applied = assertInstanceOf(Applied.class, applier.removeMovedBlock(move));
    assertEquals("Reopen world.ae before undoing the move.", applied.undo().orElseThrow());
    assertEquals(move.block().after(), Files.readString(root.resolve(file)));
    assertEquals("cells door {}\n", Files.readString(root.resolve(target)));
  }

  private WorkspaceEdit.LocalFile local(String name, String before, String after) {
    return new WorkspaceEdit.LocalFile(
        root.resolve(name).toUri().toString(), null, before, before, after);
  }

  @Test
  void reviewedDraftAndHistoryUsePhysicalNamesAndCheckTheDeclarationAgain() throws IOException {
    var proposal =
        new WorkspaceEdit(
            List.of(
                local("bay/door.ae", "old", "draft"), local("bay/inner/plan.ae", null, "added")));
    var draft = applier.saveDraft(proposal, () -> true);
    assertTrue(draft.refusal().isEmpty(), draft.toString());
    assertEquals("draft", Files.readString(root.resolve("bay/door.ae")));
    assertEquals("added", Files.readString(root.resolve("bay/inner/plan.ae")));
    var edit =
        new WorkspaceEdit(
            List.of(local("bay/door.ae", "draft", "new"), local("bay/next.ae", null, "created")));
    var applied = assertInstanceOf(Applied.class, applier.apply(edit));
    assertTrue(applied.undo().isEmpty());
    assertFalse(Files.exists(root.resolve("bay/next.ae")));
    assertTrue(applied.redo().isEmpty());
    Files.writeString(declaration, Files.readString(declaration) + "\n");
    assertTrue(applied.undo().isPresent());
    assertEquals("new", Files.readString(root.resolve("bay/door.ae")));
    assertEquals("created", Files.readString(root.resolve("bay/next.ae")));
    assertInstanceOf(Refused.class, applier.apply(proposal));
  }

  @Test
  void redoRefusesToCreateDataAfterAnotherDesignDropsTheLastReference() throws IOException {
    var reference = root.resolve("bay/other.ae");
    Files.writeString(reference, "door { shape = \"shape.bin\" }");
    var edit =
        new WorkspaceEdit(
            List.of(
                local("bay/door.ae", "old", "changed"), local("bay/data/shape.bin", null, "new")));
    var applied = assertInstanceOf(Applied.class, applier.apply(edit));
    assertEquals("new", Files.readString(root.resolve("bay/data/shape.bin")));
    assertTrue(applied.undo().isEmpty());
    Files.writeString(reference, "door {}");
    assertTrue(applied.redo().isPresent());
    assertFalse(Files.exists(root.resolve("bay/data/shape.bin")));
    assertEquals("old", Files.readString(root.resolve("bay/door.ae")));
  }

  @Test
  void cancellingAMixedDraftRollsBackBothFilesUnderTheWorldLock() throws IOException {
    var data = Files.createDirectory(root.resolve("bay/data")).resolve("shape.bin");
    var edit =
        new WorkspaceEdit(
            List.of(
                local("bay/door.ae", "old", "door { shape = \"shape.bin\" }"),
                local("bay/data/shape.bin", null, "new"),
                local("bay/added.ae", null, "added")));
    var lock = new SiteWriteLock(root, site.world().orElseThrow().format());
    var draft =
        applier.saveDraft(
            edit,
            () -> {
              org.junit.jupiter.api.Assertions.assertThrows(
                  SiteWriteLock.Busy.class, () -> lock.locked(() -> null));
              return !Files.exists(data);
            });
    assertTrue(draft.refusal().isPresent());
    assertFalse(draft.changed());
    assertFalse(Files.exists(data));
    assertEquals("old", Files.readString(root.resolve("bay/door.ae")));
  }

  @Test
  void namedInputsShareTheDraftAndUndoWithTheDesign() throws IOException {
    var data = Files.createDirectory(root.resolve("bay/data"));
    var input = data.resolve("shape.bin");
    Files.writeString(input, "old");
    var design = "door { shape = \"shape.bin\" }";
    Files.writeString(root.resolve("bay/door.ae"), design);
    var edit =
        new WorkspaceEdit(
            List.of(
                local("bay/door.ae", design, "door { shape = \"new.bin\" }"),
                local("bay/data/shape.bin", "old", null),
                local("bay/data/new.bin", null, "new")));
    var applied = assertInstanceOf(Applied.class, applier.apply(edit));
    assertFalse(Files.exists(input));
    assertEquals("new", Files.readString(data.resolve("new.bin")));
    assertTrue(applied.undo().isEmpty());
    assertEquals("old", Files.readString(input));
    assertFalse(Files.exists(data.resolve("new.bin")));
    var replacement = new WorkspaceEdit(List.of(local("bay/data/shape.bin", "old", "changed")));
    assertTrue(applier.saveDraft(replacement, () -> true).refusal().isEmpty());
    assertEquals("changed", Files.readString(input));
    assertTrue(applied.redo().isPresent());
    assertEquals(design, Files.readString(root.resolve("bay/door.ae")));
  }

  @Test
  void dataPathsNeedLocalReferencesAndCannotReachManagedFiles() throws IOException {
    var data = Files.createDirectory(root.resolve("bay/data"));
    Files.createSymbolicLink(data.resolve("linked"), root.resolve("bay"));
    for (var path :
        List.of(
            "data/orphan.bin",
            "data/solved/front.shape",
            "data/stores/example/file",
            "data/linked/file",
            "data/Solved/file",
            ".ae-world/bindings/bay.json",
            "other/data/shape.bin")) {
      var target = path.startsWith("data/") ? "bay/" + path : path;
      var text =
          path.equals("data/orphan.bin")
              ? "door {}"
              : "door { shape = \"" + path.substring(5) + "\" }";
      var edit =
          new WorkspaceEdit(
              List.of(local("bay/door.ae", "old", text), local(target, null, "data")));
      assertInstanceOf(Refused.class, applier.apply(edit), target);
      assertTrue(applier.saveDraft(edit, () -> true).refusal().isPresent(), target);
      assertEquals("old", Files.readString(root.resolve("bay/door.ae")));
    }
  }

  @Test
  void engineTextEditsCannotChangeAnInputEvenWhenNamed() throws IOException {
    Files.writeString(root.resolve("bay/door.ae"), "door { shape = \"shape.bin\" }");
    var file = Files.createDirectory(root.resolve("bay/data")).resolve("shape.bin");
    Files.writeString(file, "old");
    var start = new WorkspaceEdit.Position(0, 0);
    var text = new WorkspaceEdit.TextEdit(new WorkspaceEdit.Range(start, start), "new");
    var edit =
        new WorkspaceEdit(
            List.of(new WorkspaceEdit.FileEdit(file.toUri().toString(), null, List.of(text))));
    assertInstanceOf(Refused.class, applier.apply(edit));
    assertEquals("old", Files.readString(file));
  }

  @Test
  void conflictingNewPathsAreRefusedBeforeApplyOrDraftWrites() throws IOException {
    for (var pair :
        List.of(
            List.of("bay/new.ae", "bay/NEW.ae"),
            List.of("bay/upper/one.ae", "bay/UPPER/two.ae"),
            List.of("bay/file.ae", "bay/file.ae/child.ae"))) {
      var edit =
          new WorkspaceEdit(
              List.of(
                  local("bay/door.ae", "old", "changed"),
                  local(pair.getFirst(), null, "one"),
                  local(pair.getLast(), null, "two")));
      var refused = assertInstanceOf(Refused.class, applier.apply(edit));
      assertTrue(refused.message().contains("conflicting design paths"), pair.toString());
      var draft =
          applier.saveDraft(
              edit,
              () -> {
                throw new AssertionError("A conflicting draft reached the write phase");
              });
      assertEquals(refused, draft.refusal().orElseThrow());
      assertEquals("old", Files.readString(root.resolve("bay/door.ae")));
      assertFalse(Files.exists(root.resolve(pair.getFirst())));
    }
  }

  @Test
  void textReplayAndDraftRefuseUnsafeTargetsBeforeAnyWrite() throws IOException {
    var replacement =
        new WorkspaceEdit.TextEdit(
            new WorkspaceEdit.Range(
                new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, 3)),
            "new");
    var edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.FileEdit(
                    root.resolve("bay/door.ae").toUri().toString(), null, List.of(replacement))));
    var applied = assertInstanceOf(Applied.class, applier.apply(edit));
    assertTrue(applied.replay(false, "Change door").refusal().isEmpty());
    assertEquals("old", Files.readString(root.resolve("bay/door.ae")));
    assertTrue(applied.replay(true, "Change door").refusal().isEmpty());
    Files.createSymbolicLink(root.resolve("bay/linked"), root.resolve("bay"));
    for (var unsafe :
        List.of(
            "world.ae",
            "bay/assembly.ae",
            "bay/data/cache.ae",
            "bay/linked/plan.ae",
            "bay/.private/hidden.ae",
            "bay/../bay/other.ae",
            "other/plan.ae",
            ".ae-world/state.ae",
            "bay/DOOR.ae")) {
      var proposal =
          new WorkspaceEdit(
              List.of(local("bay/door.ae", "new", "changed"), local(unsafe, null, "bad")));
      assertInstanceOf(Refused.class, applier.apply(proposal), unsafe);
      assertTrue(applier.saveDraft(proposal, () -> true).refusal().isPresent(), unsafe);
      assertEquals("new", Files.readString(root.resolve("bay/door.ae")));
    }
  }

  @Test
  void creationUsesTheAssemblyAndKeepsTheLegacyGuard() throws IOException {
    var names = new NewDesignFile.Names(site);
    assertInstanceOf(NewDesignFile.Refused.class, names.check("assembly.ae"));
    assertInstanceOf(NewDesignFile.Refused.class, names.check("../other.ae"));
    var file = assertInstanceOf(NewDesignFile.Accepted.class, names.check("inner/door")).file();
    assertEquals(Path.of("bay/inner/door.ae"), file);
    var created = names.create(file, "");
    assertTrue(Files.exists(root.resolve(file)));
    created.remove();
    assertFalse(Files.exists(root.resolve(file)));
    var legacy = new WorkspaceEditApplier(root, path -> Optional.empty());
    assertInstanceOf(
        Refused.class,
        legacy.apply(new WorkspaceEdit(List.of(local("bay/door.ae", "old", "new")))));
  }
}
