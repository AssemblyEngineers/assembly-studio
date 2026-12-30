package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class NewerWorldTest {
  @TempDir Path directory;

  @Test
  void aConvertedFolderAndItsAssemblyFolderAreInTheNewerForm() throws IOException {
    var world = ConvertedWorld.convert(directory.resolve("hall"));

    assertTrue(NewerWorld.at(world));
    assertTrue(NewerWorld.at(world.resolve("hall")), "an assembly folder holds assembly.ae alone");
    assertTrue(NewerWorld.holds(world.resolve("data/kits/wall.aekit")));
    var refused = assertThrows(NewerWorld.Refused.class, () -> NewerWorld.requireOlderForm(world));
    assertEquals(
        "This world needs a newer Studio. It was made with a newer version of Assembly."
            + " Update Studio to open it. Your files are unchanged.",
        refused.getMessage());
  }

  @Test
  void eitherFileAloneIsEnough() throws IOException {
    var world = Files.createDirectory(directory.resolve("world"));
    Files.writeString(world.resolve("world.ae"), "world hall {\n}\n");
    var assembly = Files.createDirectory(directory.resolve("assembly"));
    Files.writeString(assembly.resolve("assembly.ae"), "assembly hall {\n}\n");

    assertTrue(NewerWorld.at(world));
    assertTrue(NewerWorld.at(assembly));
  }

  @Test
  void aSiteInTodaysFormAndAFolderWithNeitherFileAreNot() throws IOException {
    var site = Files.createDirectory(directory.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site hall {\n}\n");
    Files.writeString(site.resolve("world.ae"), "a design file that happens to have this name");
    var empty = Files.createDirectory(directory.resolve("empty"));
    var named = Files.createDirectory(directory.resolve("named"));
    Files.createDirectory(named.resolve("world.ae"));

    assertFalse(NewerWorld.at(site));
    assertFalse(NewerWorld.holds(site.resolve("data/kits/wall.aekit")));
    assertFalse(NewerWorld.at(empty));
    assertFalse(NewerWorld.at(named), "a folder of that name is not the file");
    assertFalse(NewerWorld.at(directory.resolve("gone")));
  }

  // Plant: a search that goes on above the site refuses a site for what an ancestor holds.
  @Test
  void aSiteInTodaysFormEndsTheSearchForAWorldAboveAFile() throws Exception {
    var world = ConvertedWorld.convert(directory.resolve("hall"));
    var site = Files.createDirectory(world.resolve("old"));
    Files.writeString(site.resolve("site.ae"), "site old {\n}\n");
    var design = Files.createDirectory(site.resolve("extra"));
    Files.writeString(
        design.resolve("assembly.ae"), "a design file that happens to have this name");

    assertFalse(NewerWorld.holds(site.resolve("servers.json")), "below a folder with world.ae");
    assertFalse(NewerWorld.holds(design.resolve("servers.json")), "beside a design of that name");
    assertTrue(NewerWorld.holds(world.resolve("data/servers.json")));
    var servers = design.resolve("servers.json");
    server(servers, site).write();
    assertTrue(Files.isRegularFile(servers));
  }

  @Test
  void anEnclosingSiteCannotClearANestedStoreOrConversionFence() throws Exception {
    Files.writeString(directory.resolve("site.ae"), SiteFile.starter("hall"));
    var nested = Files.createDirectory(directory.resolve("nested"));
    var target = nested.resolve("servers.json");
    var plan = server(target, directory);
    for (Path marker :
        List.of(
            nested.resolve(".ae-world"),
            nested.resolve(".ae-conversion"),
            directory.resolve(".nested.ae-conversion"),
            directory.resolve(".nested.ae-conversion.complete"))) {
      Files.createDirectory(marker);
      var before = TreeSnapshot.of(directory);
      assertTrue(NewerWorld.holds(target));
      assertThrows(NewerWorld.Refused.class, plan::write);
      assertEquals(before, TreeSnapshot.of(directory));
      Files.delete(marker);
    }
  }

  @Test
  void studiosOwnFolderBelongsToNoSite() throws Exception {
    var home = Files.createDirectory(directory.resolve("home"));
    Files.writeString(home.resolve("world.ae"), "a stray file");
    var servers = home.resolve(".config/assembly-studio/servers.json");
    Files.createDirectories(servers.getParent());
    var before = System.getProperty("user.home");
    System.setProperty("user.home", home.toString());
    try {
      assertFalse(NewerWorld.holds(servers));
      server(servers, home).write();
      assertTrue(Files.isRegularFile(servers));
    } finally {
      System.setProperty("user.home", before);
    }
  }

  // Plant: passing a refusal's sentence on as the failure denies what was written before it.
  @Test
  void onlyARefusalThatIsTheWholeFailureSaysTheFilesAreUnchanged() {
    var refused = new NewerWorld.Refused();

    var alone = NewerWorld.words(new CompletionException(refused), "Studio couldn’t save.", null);
    assertEquals(NewerWorld.TITLE, alone.headline());
    assertEquals(NewerWorld.TEXT, alone.reason());
    assertFalse(alone.again());

    var wrapped = new IOException("Studio couldn’t finish.", refused);
    for (var said :
        List.of(
            NewerWorld.words(wrapped, "Studio couldn’t save a.ae.", "b.ae was saved."),
            NewerWorld.afterWrite(refused, "Studio couldn’t save a.ae.", "b.ae was saved."))) {
      assertEquals("Studio couldn’t save a.ae.", said.headline());
      assertEquals("b.ae was saved. " + NewerWorld.ADVICE, said.reason());
      assertFalse(said.again());
    }

    // What a dialog is handed once the words are chosen reads the same, and offers no retry.
    assertEquals(alone, NewerWorld.words(alone.headline(), alone.reason()));
    assertEquals(alone, NewerWorld.words("Studio couldn’t save.", refused.getMessage()));
    assertFalse(NewerWorld.words("Studio couldn’t save.", NewerWorld.ADVICE).again());

    var other = NewerWorld.words(new IOException("disk full"), "Studio couldn’t save.", "Full.");
    assertEquals("Studio couldn’t save. Full.", other.line());
    assertTrue(other.again());
  }

  private static ServersFile.Plan server(Path file, Path site)
      throws IOException, ServerConfiguration.ReadException {
    return ServersFile.openOrNew(file)
        .add(
            new Server(
                "main",
                25575,
                false,
                List.of(site.toString()),
                new ServerKey("bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=")));
  }

  @Test
  void theSiteFileAndTheServerListAreNotWrittenIntoIt() throws Exception {
    var world = directory.resolve("hall");
    Files.createDirectories(world);
    var servers = world.resolve("servers.json");
    var plan = server(servers, world);
    ConvertedWorld.convert(world);
    var before = TreeSnapshot.of(world);

    assertThrows(
        NewerWorld.Refused.class,
        () -> SiteFile.replace(world.resolve("site.ae"), "site hall {\n}\n"));
    assertThrows(NewerWorld.Refused.class, plan::write);

    assertEquals(before, TreeSnapshot.of(world));
  }
}
