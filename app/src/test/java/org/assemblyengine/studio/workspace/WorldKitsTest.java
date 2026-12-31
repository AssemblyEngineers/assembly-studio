package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldKitsTest {
  private static final String DIGEST = "a".repeat(64);
  private static final Path WALL = Path.of("bay/data/kits/wall.aekit");
  private static final Path DECK = Path.of(".ae-world/libraries", DIGEST, "data/kits/deck.aekit");
  @TempDir Path temporary;
  private Path root;
  private DemoSite site;

  @BeforeEach
  void world() throws IOException {
    root = temporary.toRealPath();
    write(Path.of("world.ae"), "world hall { format = 2 language = 1 }");
    write(Path.of("bay/assembly.ae"), "assembly bay {}");
    write(Path.of(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    write(
        Path.of("world.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + DIGEST + "\"}}");
    write(WALL, "kit wall {}");
    write(DECK, "kit deck {}");
    write(Path.of("data/kits/old.aekit"), "kit old {}");
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    site =
        DemoSite.openWorld(
            new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), assembly, null));
  }

  private void write(Path relative, String text) throws IOException {
    var file = root.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Test
  void listsAndResolvesTheAssemblyAndLockedLibraryKits() throws IOException {
    var scope = new SiteScope(site);
    var entries = KitFiles.list(scope);
    assertEquals(List.of(WALL, DECK), entries.stream().map(KitFiles.Entry::file).toList());
    assertEquals("fixture.halls:kits/deck.aekit", entries.getLast().shownPath());
    assertEquals(WALL, KitFiles.named(scope, "kits/wall.aekit").orElseThrow().file());
    assertEquals(DECK, KitFiles.at(scope, "fixture.halls:kits/deck.aekit").orElseThrow());
    assertEquals("kits/wall.aekit", KitFiles.localName(scope, WALL).orElseThrow());
    assertTrue(DesignFiles.isKit(root, WALL, scope.dataOwner()));
    assertTrue(DesignFiles.isKit(root, DECK, scope.dataOwner()));
    assertTrue(!DesignFiles.isKit(root, Path.of("data/kits/old.aekit"), scope.dataOwner()));
    assertTrue(KitFiles.localName(scope, Path.of("data/kits/old.aekit")).isEmpty());
  }

  @Test
  void theWorldStoreStaysLockedEvenWhenTheLockDisappears() throws IOException {
    assertTrue(LibraryStore.holds(root, root.resolve(DECK)));
    Files.delete(root.resolve("world.lock"));
    assertTrue(LibraryStore.holds(root, root.resolve(DECK)));
  }

  @Test
  void anAssemblyKitCanBeSavedOnlyInTheInspectedWorld() throws IOException {
    var document = StudioDocument.openWorld(site, WALL);
    assertNull(document.readOnlyReason());
    document.setText("kit updated {}");
    assertTrue(document.trySave().isEmpty());
    assertEquals("kit updated {}", Files.readString(root.resolve(WALL)));
    Files.delete(root.resolve("bay/assembly.ae"));
    document.setText("kit stale {}");
    assertThrows(IOException.class, document::trySave);
    assertEquals("kit updated {}", Files.readString(root.resolve(WALL)));
  }

  @Test
  void aPrivateKitMustBelongToALockedLibrary() throws IOException {
    var other = Path.of(".ae-world/jobs/other.aekit");
    write(other, "kit other {}");
    assertThrows(IOException.class, () -> StudioDocument.openWorld(site, other));
    Files.delete(root.resolve("world.lock"));
    assertThrows(IOException.class, () -> StudioDocument.openWorld(site, DECK));
  }

  @Test
  void theTextOfALibraryKitOpensReadOnly() throws IOException {
    var document = StudioDocument.openWorld(site, DECK);
    assertEquals(
        "This kit is in the locked library fixture.halls, so Studio opens it read-only.",
        document.readOnlyReason());
    document.setText("kit changed {}");
    assertThrows(IOException.class, document::trySave);
    assertEquals("kit deck {}", Files.readString(root.resolve(DECK)));
  }
}
