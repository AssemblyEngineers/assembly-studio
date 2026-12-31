package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataValuesTest {
  private static final String DIGEST = "a".repeat(64);

  @TempDir Path temporary;
  private Path site;
  private Path library;

  @BeforeEach
  void writeSite() throws IOException {
    site = Files.createDirectories(temporary.resolve("site"));
    library = site.resolve(".ae/libraries").resolve(DIGEST);
    Files.writeString(
        Files.createDirectories(site).resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + DIGEST + "\"}}\n");
    write(site, "data/kits/wall.aekit");
    write(site, "data/kits/arch.aekit");
    write(site, "data/heights/hill.png");
    write(site, "data/solved/road.aekit");
    write(site, "data/stores/held.aekit");
    write(site, "data/kits/Loud.aekit");
    write(library, "data/kits/deck.aekit");
    write(library, "data/notes.txt");
    write(temporary, "outside.aekit");
  }

  private static void write(Path folder, String file) throws IOException {
    var path = folder.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, "\n");
  }

  private DataValues values() {
    return new DataValues(site, Path.of("deck.ae"));
  }

  @Test
  void anAssemblyDesignNamesItsOwnDataAndLibrariesOfTheWorld() throws IOException {
    site = site.toRealPath();
    write(site, "world.ae");
    write(site, "bay/assembly.ae");
    write(site, "bay/data/kits/panel.aekit");
    Files.move(site.resolve("ae.lock"), site.resolve("world.lock"));
    Files.move(site.resolve(".ae"), site.resolve(".ae-world"));
    write(site, WorldFormat.FORMAT);
    Files.writeString(site.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    var world = new WorldInspection.World(WorldFormat.read(site, "hall", "bay"), assembly, null);
    var scope = new SiteScope(site, world);
    var values = new DataValues(scope, Path.of("bay/door.ae"), LibraryStore.folders(site, true));
    assertEquals(List.of("kits/panel.aekit", "fixture.halls:kits/deck.aekit"), values.list(true));
    var path = Path.of("bay/data/kits/panel.aekit");
    assertEquals(Optional.of(path), values.resolve("kits/panel.aekit", true).file());
    assertEquals(Optional.of("kits/panel.aekit"), values.name(site.resolve(path), true).value());
  }

  // Plant: a list that offers solver files, a file under another spelling or a library without
  // its id.
  @Test
  void listsTheSitesOwnFilesThenEachLibrarysAndLeavesOutWhatCannotBeNamed() throws Exception {
    Files.createSymbolicLink(
        site.resolve("data/kits/linked.aekit"), temporary.resolve("outside.aekit"));

    assertEquals(
        List.of("kits/arch.aekit", "kits/wall.aekit", "fixture.halls:kits/deck.aekit"),
        values().list(true));
    assertEquals(
        List.of(
            "heights/hill.png",
            "kits/arch.aekit",
            "kits/wall.aekit",
            "fixture.halls:kits/deck.aekit",
            "fixture.halls:notes.txt"),
        values().list(false));
  }

  // Plant: a walk that gives up whole when one folder can't be read, and lists nothing.
  @Test
  void aFolderThatCannotBeReadLeavesOutOnlyItself() throws Exception {
    var closed = Files.createDirectories(site.resolve("data/private"));
    write(site, "data/private/held.aekit");
    assumeTrue(closed.getFileSystem().supportedFileAttributeViews().contains("posix"));
    var before = Files.getPosixFilePermissions(closed);
    Files.setPosixFilePermissions(closed, Set.of());
    try {
      assumeFalse(Files.isReadable(closed), "this user reads every folder");
      assertEquals(
          List.of("kits/arch.aekit", "kits/wall.aekit", "fixture.halls:kits/deck.aekit"),
          values().list(true));
    } finally {
      Files.setPosixFilePermissions(closed, before);
    }
  }

  // Plant: a design file of a library that reads a path with no library from the site's data.
  @Test
  void aLibrarysDesignFileReadsAPlainPathUnderItsOwnData() throws Exception {
    var values = new DataValues(site, Path.of(".ae/libraries", DIGEST, "deck.ae"));

    assertEquals(List.of("kits/deck.aekit"), values.list(true));
    assertEquals(
        Optional.of(Path.of(".ae/libraries", DIGEST, "data/kits/deck.aekit")),
        values.resolve("kits/deck.aekit", true).file());
  }

  @Test
  void aValueLeadsToItsFile() {
    assertEquals(
        new DataValues.Target(Optional.of(Path.of("data/kits/wall.aekit")), Optional.empty()),
        values().resolve("kits/wall.aekit", true));
    assertEquals(
        Optional.of(Path.of(".ae/libraries", DIGEST, "data/kits/deck.aekit")),
        values().resolve("fixture.halls:kits/deck.aekit", true).file());
  }

  // Plant: a missing file or a kit setting's picture that passes as fine.
  @Test
  void saysWhatIsWrongWithAValue() throws Exception {
    assertProblem("No file at this path.", "kits/gone.aekit");
    assertProblem("No file at this path.", "kits");
    assertProblem("No file at this path.", "kits/loud.aekit");
    assertProblem("The site locks no library named fixture.roofs.", "fixture.roofs:kits/a.aekit");
    assertProblem(
        "A setting can’t name a file under data/solved or data/stores.", "solved/road.aekit");
    assertProblem(
        "A setting can’t name a file under data/solved or data/stores.", "stores/held.aekit");
    assertProblem("Not a data path. Write one such as kits/plain.aekit.", "../outside.aekit");
    assertProblem("Not a data path. Write one such as kits/plain.aekit.", "a:b:c.aekit");
    Files.createSymbolicLink(
        site.resolve("data/kits/linked.aekit"), temporary.resolve("outside.aekit"));
    assertProblem("No file at this path.", "kits/linked.aekit");
    // Nor is a file reached through a folder that is a link.
    Files.createSymbolicLink(site.resolve("data/elsewhere"), site.resolve("data/kits"));
    assertProblem("No file at this path.", "elsewhere/wall.aekit");

    var picture = values().resolve("heights/hill.png", true);
    assertEquals(Optional.of("A kit setting takes only a .aekit file."), picture.problem());
    assertTrue(picture.file().isPresent(), "the file is there to open");
    assertEquals(Optional.empty(), values().resolve("heights/hill.png", false).problem());
  }

  private void assertProblem(String problem, String value) {
    assertEquals(
        new DataValues.Target(Optional.empty(), Optional.of(problem)),
        values().resolve(value, true),
        value);
  }

  // Plant: a chooser whose answer outside the site is written, or copied in.
  @Test
  void aChosenFileHasAValueOnlyInsideASitesOrALibrarysData() throws Exception {
    assertEquals(
        Optional.of("kits/wall.aekit"),
        values().name(site.resolve("data/kits/wall.aekit"), true).value());
    assertEquals(
        Optional.of("fixture.halls:kits/deck.aekit"),
        values().name(library.resolve("data/kits/deck.aekit"), true).value());
    assertRefused(
        "That file is outside this site. Studio copies no file into a site, so put it under data/"
            + " first.",
        temporary.resolve("outside.aekit"));
    write(site, "spare.aekit");
    assertRefused(
        "A setting can name only a file under this site’s data folder.",
        site.resolve("spare.aekit"));
    assertRefused(
        "A setting can’t name a file under data/solved or data/stores.",
        site.resolve("data/solved/road.aekit"));
    assertRefused("A kit setting takes only a .aekit file.", site.resolve("data/heights/hill.png"));
    assertRefused(
        "Not a data path. Write one such as kits/plain.aekit.",
        site.resolve("data/kits/Loud.aekit"));
    var link = site.resolve("data/kits/linked.aekit");
    Files.createSymbolicLink(link, temporary.resolve("outside.aekit"));
    assertRefused(
        "That file is outside this site. Studio copies no file into a site, so put it under data/"
            + " first.",
        link);
    assertTrue(Files.isSymbolicLink(link), "nothing was copied over the link");
  }

  private void assertRefused(String reason, Path chosen) {
    assertEquals(
        new DataValues.Named(Optional.empty(), Optional.of(reason)),
        values().name(chosen, true),
        chosen.toString());
  }
}
