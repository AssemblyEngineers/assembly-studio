package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Applied;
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
