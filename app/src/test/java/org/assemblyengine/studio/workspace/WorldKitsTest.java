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
import org.assemblyengine.studio.documents.NewKitFile;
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
  void onlyVisibleUnlinkedKitsCanBeListedCopiedOrOpened() throws IOException {
    var scope = new SiteScope(site);
    var nested = Path.of("bay/data/kits/nested/panel.aekit");
    write(nested, "kit panel {}");
    var store = Path.of("bay/data/stores/fixture/held.aekit");
    write(store, "kit held {}");
    var hidden = Path.of("bay/data/.hidden/wall.aekit");
    var privateKit = DECK.resolveSibling(".private/wall.aekit");
    write(hidden, "kit hidden {}");
    write(privateKit, "kit hidden {}");
    var linked = WALL.resolveSibling("linked.aekit");
    Files.createSymbolicLink(root.resolve(linked), root.resolve(WALL));
    var alias = DECK.resolveSibling("alias.aekit");
    Files.createLink(root.resolve(alias), root.resolve(DECK));
    assertEquals(
        List.of(nested, WALL), KitFiles.list(scope).stream().map(KitFiles.Entry::file).toList());
    for (var file : List.of(store, hidden, privateKit, linked, alias, DECK)) {
      assertTrue(!DesignFiles.isKit(root, file, scope.dataOwner()), file.toString());
      assertThrows(IOException.class, () -> StudioDocument.openWorld(site, file));
    }
    assertTrue(DesignFiles.isKit(root, nested, scope.dataOwner()));
    assertEquals("kit panel {}", StudioDocument.openWorld(site, nested).text());
  }

  @Test
  void aLockedWorldLibraryDesignHasANameOnlyWhileItsLibraryIsLocked() throws IOException {
    var source = Path.of(".ae-world/libraries", DIGEST, "designs/deck.ae");
    write(source, "# deck");
    assertEquals("fixture.halls:designs/deck.ae", LibraryStore.shownPath(root, source));
    Files.delete(root.resolve("world.lock"));
    assertEquals(source.toString(), LibraryStore.shownPath(root, source));
  }

  @Test
  void theWorldStoreStaysLockedEvenWhenTheLockDisappears() throws IOException {
    assertTrue(LibraryStore.holds(root, root.resolve(DECK)));
    Files.delete(root.resolve("world.lock"));
    assertTrue(LibraryStore.holds(root, root.resolve(DECK)));
  }

  @Test
  void aNewKitIsCreatedBelowTheAssemblyAndCannotReplaceAFile() throws IOException {
    var world = site.world().orElseThrow();
    var file = Path.of("bay/data/kits/new/panel.aekit");
    assertEquals(new NewKitFile.Accepted(file), NewKitFile.check(world, "kits/new", "panel"));
    NewKitFile.create(world, file, "kit panel {}");
    assertEquals("kit panel {}", Files.readString(root.resolve(file)));
    assertTrue(Files.notExists(root.resolve("data/kits/new/panel.aekit")));
    assertThrows(IOException.class, () -> NewKitFile.create(world, file, "kit changed {}"));
    assertEquals("kit panel {}", Files.readString(root.resolve(file)));
    assertThrows(IOException.class, () -> NewKitFile.create(world, DECK, "kit changed {}"));
    assertThrows(
        IOException.class,
        () -> NewKitFile.create(world, Path.of("bay/data/solved/held.aekit"), "kit held {}"));
    Files.delete(root.resolve("bay/assembly.ae"));
    assertThrows(
        IOException.class,
        () -> NewKitFile.create(world, file.resolveSibling("stale.aekit"), "kit stale {}"));
    assertTrue(Files.notExists(root.resolve(file.resolveSibling("stale.aekit"))));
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
