package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
    assertTrue(NewerWorld.saidIn(refused.toString()));
    assertFalse(NewerWorld.saidIn("java.io.IOException: disk full"));
    assertFalse(NewerWorld.saidIn(null));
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

  @Test
  void theSiteFileAndTheServerListAreNotWrittenIntoIt() throws Exception {
    var world = directory.resolve("hall");
    Files.createDirectories(world);
    var servers = world.resolve("servers.json");
    var plan =
        ServersFile.openOrNew(servers)
            .add(
                new Server(
                    "main",
                    25575,
                    false,
                    List.of(world.toString()),
                    new ServerKey("bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=")));
    ConvertedWorld.convert(world);
    var before = TreeSnapshot.of(world);

    assertThrows(
        NewerWorld.Refused.class,
        () -> SiteFile.replace(world.resolve("site.ae"), "site hall {\n}\n"));
    assertThrows(NewerWorld.Refused.class, plan::write);

    assertEquals(before, TreeSnapshot.of(world));
  }
}
