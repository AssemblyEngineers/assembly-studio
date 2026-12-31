package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldDocumentsTest {
  private static final String INSPECTION =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],\
      "engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world",\
      "operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
      """;

  @TempDir Path temp;
  private Path root;
  private WorldInspection.World inspected;

  @BeforeEach
  void inspectAssembly() throws IOException {
    root = Files.createDirectory(temp.toRealPath().resolve("project"));
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,-1,0] max = [15,15,15] } }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    inspected =
        assertInstanceOf(
            WorldInspection.World.class,
            WorldInspection.read(root.resolve("bay"), INSPECTION.getBytes(StandardCharsets.UTF_8)));
  }

  private void write(String relative, String text) throws IOException {
    Path file = root.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Test
  void opensTheWorldFromItsAssemblyWithPhysicalPathsAndSeparateHeaders() throws IOException {
    for (var file :
        List.of(
            "bay/assembly_design_2.ae",
            "bay/parts/assembly.ae",
            "bay/world.ae",
            "bay/data/panel.aekit",
            "notes.txt",
            "bay/.hidden/secret.ae",
            "bay/data/solved/output.ae",
            "bay/data/stores/input.txt",
            "bay/.ae-world-private/hidden.ae",
            ".ae-world/studio/bay/tool/state.ae",
            ".ae-world/libraries/abc/library.ae",
            ".ae/jobs/job.txt",
            "world.lock",
            "ae.lock",
            "servers.json",
            "stray.ae",
            "other/ignored.ae")) write(file, file);
    var site = DemoSite.openWorld(inspected);
    assertFalse(site.isDemo());
    assertEquals(root, site.root());
    assertEquals("hall", site.name());
    assertEquals(inspected, site.world().orElseThrow());
    assertEquals(Path.of("world.ae"), site.initialFile());
    var designs =
        List.of(
            Path.of("bay/assembly_design_2.ae"),
            Path.of("bay/parts/assembly.ae"),
            Path.of("bay/world.ae"));
    assertEquals(designs, site.designFiles());
    assertEquals(
        List.of(
            Path.of("world.ae"),
            Path.of("bay/assembly.ae"),
            designs.get(0),
            designs.get(1),
            designs.get(2)),
        site.documentFiles());
    assertEquals(
        List.of(
            Path.of("world.ae"),
            Path.of("bay/assembly.ae"),
            designs.get(0),
            designs.get(1),
            designs.get(2),
            Path.of("bay/data/panel.aekit"),
            Path.of("notes.txt")),
        site.editorFiles());
    assertEquals("bay/assembly_design_2.ae", site.read(designs.getFirst()));
    assertTrue(site.read(Path.of("bay/assembly.ae")).startsWith("assembly bay"));
    for (var path :
        List.of(
            "assembly.ae",
            "bay/../world.ae",
            "bay/data/solved/output.ae",
            ".ae-world/format.json",
            "world.lock",
            "servers.json",
            "other/ignored.ae"))
      assertThrows(UncheckedIOException.class, () -> site.read(Path.of(path)));
    for (var folder : List.of(root, root.resolve("bay"))) {
      var refused = assertThrows(UncheckedIOException.class, () -> DemoSite.openLocal(folder));
      assertInstanceOf(NewerWorld.Refused.class, refused.getCause());
      assertThrows(UncheckedIOException.class, () -> DemoSite.scanFiles(folder));
    }
  }

  @Test
  void refreshesOnlyTheInspectedScopeAndKeepsNewerListings() throws IOException {
    var site = DemoSite.openWorld(inspected);
    assertTrue(site.designFiles().isEmpty());
    var old = site.discoverEditorFiles();
    write("bay/new.ae", "design");
    write("bay/notes.txt", "notes");
    site.publishDesignFiles(site.discoverEditorFiles());
    site.publishDesignFiles(old);
    assertEquals(List.of(Path.of("bay/new.ae")), site.designFiles());
    Files.delete(root.resolve("bay/new.ae"));
    site.publishDesignFiles(site.discoverDesignFiles());
    assertEquals(
        List.of(Path.of("world.ae"), Path.of("bay/assembly.ae"), Path.of("bay/notes.txt")),
        site.editorFiles());
    assertThrows(
        IllegalArgumentException.class, () -> site.addDesignFile(Path.of("bay/assembly.ae")));
    assertThrows(IllegalArgumentException.class, () -> site.addDesignFile(Path.of("other/new.ae")));
  }

  @Test
  void openingADesignBeforeTheScanKeepsItsPhysicalPathAndScope() throws IOException {
    var site = DemoSite.openWorld(inspected);
    var old = site.discoverDesignFiles();
    var file = Path.of("bay/parts/new.ae");
    write(file.toString(), "design");
    assertTrue(site.includeOpenedDesign(file));
    site.publishDesignFiles(old);
    assertEquals(List.of(file), site.designFiles());
    for (var path :
        List.of(
            "other/new.ae",
            "bay/assembly.ae",
            "bay/data/solved/new.ae",
            "bay/.private/new.ae",
            ".ae-world/libraries/abc/new.ae",
            "bay/notes.txt")) assertFalse(site.includeOpenedDesign(Path.of(path)), path);
    var renamed = file.resolveSibling("renamed.ae");
    Files.move(root.resolve(file), root.resolve(renamed));
    site.publishDesignFiles(site.discoverDesignFiles());
    assertEquals(List.of(renamed), site.designFiles());
  }

  @Test
  void stopsWhenEitherHeaderGoesMissingOrTheDeclarationChanges() throws IOException {
    var site = DemoSite.openWorld(inspected);
    for (var file : List.of("world.ae", "bay/assembly.ae", ".ae-world/format.json")) {
      var path = root.resolve(file);
      var text = Files.readString(path);
      Files.delete(path);
      var failure = assertThrows(UncheckedIOException.class, () -> DemoSite.openWorld(inspected));
      assertTrue(failure.getMessage().contains(path.toString()));
      assertThrows(UncheckedIOException.class, site::discoverEditorFiles);
      assertThrows(UncheckedIOException.class, site::discoverDesignFiles);
      assertThrows(UncheckedIOException.class, () -> site.read(Path.of("world.ae")));
      write(file, text);
    }
    write(".ae-world/format.json", "{\"features\":[],\"format\":3,\"world\":\"hall\"}");
    assertThrows(UncheckedIOException.class, site::discoverEditorFiles);
    assertThrows(UncheckedIOException.class, () -> DemoSite.openWorld(inspected));
  }

  @Test
  void refusesHardLinksToHeadersAndTheUndoArchiveEvenBeforeRescanning() throws IOException {
    write(".ae-world/undo.pack", "archive");
    var site = DemoSite.openWorld(inspected);
    var alias = Path.of("bay/alias.ae");
    for (var source : List.of("world.ae", "bay/assembly.ae", ".ae-world/undo.pack")) {
      Files.createLink(root.resolve(alias), root.resolve(source));
      assertThrows(UncheckedIOException.class, () -> site.read(alias));
      assertThrows(UncheckedIOException.class, () -> site.resolve(alias));
      assertThrows(UncheckedIOException.class, site::discoverDesignFiles);
      assertThrows(UncheckedIOException.class, site::discoverEditorFiles);
      assertThrows(UncheckedIOException.class, () -> DemoSite.openWorld(inspected));
      Files.delete(root.resolve(alias));
    }
  }

  @Test
  void refusesReadsThroughAnAssemblyFolderThatBecameANestedWorld() throws IOException {
    var design = Path.of("bay/inner/parts/door.ae");
    write("bay/inner/parts/door.ae", "door");
    var site = DemoSite.openWorld(inspected);
    assertEquals("door", site.read(design));
    Files.createDirectory(root.resolve("bay/inner/.ae-world"));
    assertThrows(UncheckedIOException.class, () -> site.read(design));
    assertThrows(UncheckedIOException.class, () -> site.resolve(design));
    assertThrows(UncheckedIOException.class, site::discoverEditorFiles);
  }

  @Test
  void refusesLinksAndCompetingLayoutsAfterInspection() throws IOException {
    var site = DemoSite.openWorld(inspected);
    var link = root.resolve("bay/alias.ae");
    Files.createSymbolicLink(link, root.resolve("world.ae"));
    assertThrows(UncheckedIOException.class, site::discoverEditorFiles);
    assertThrows(UncheckedIOException.class, () -> site.read(Path.of("bay/alias.ae")));
    Files.delete(link);
    for (var path : List.of("other/assembly.ae", "site.ae", ".ae-conversion")) {
      write(path, "changed");
      assertThrows(UncheckedIOException.class, () -> DemoSite.openWorld(inspected));
      Files.delete(root.resolve(path));
    }
    for (var path : List.of("index", "receipts", "bay/inner/.ae-world")) {
      Files.createDirectories(root.resolve(path));
      assertThrows(UncheckedIOException.class, () -> DemoSite.openWorld(inspected));
      Files.delete(root.resolve(path));
    }
  }
}
