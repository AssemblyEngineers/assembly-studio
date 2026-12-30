package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.contracts.DiskOrder;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.workspace.editor.RestoreSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CheckpointStoreTest {
  private static final String CELLS_PATH = ".ae/scene/cells/" + "ab".repeat(32) + ".json";
  private static final String CELLS =
      """
      {"region":{"max":[15,15,15],"min":[0,0,0]},"runs":[\
      {"block":"minecraft:stone","held":false,"in_place":false,"length":4,"owner":"floor",\
      "properties":{},"role":"write","x":0,"y":0,"z":0},\
      {"elements":["floor","wall"],"length":2,"role":"conflict","x":4,"y":0,"z":0}]}
      """;

  @TempDir Path temp;
  private Path home;
  private Path cache;
  private Path site;

  @BeforeEach
  void layOutASite() throws IOException {
    home = temp.resolve("home");
    cache = temp.resolve("cache");
    site = temp.resolve("harbor");
    write(home.resolve(".config/assembly-studio/preferences.properties"), "format=1\n");
    write(site.resolve("site.ae"), "site harbor {\n  language = 1\n}\n");
    write(site.resolve("floor.ae"), "block floor {\n  box = [0, 0, 0]\n}\n");
    write(
        site.resolve("plots/east.ae"),
        """
        # a comment naming "data/ignored.txt"
        road curve {
          source = "roads/curve.txt"
          tags = ["roads/other.txt"]
        }
        """);
    write(site.resolve("data/roads/curve.txt"), "curve v1\n");
    write(site.resolve("data/roads/other.txt"), "in a list, so not named\n");
    write(site.resolve("data/loose.txt"), "named by nothing\n");
    write(site.resolve(".hidden/skipped.ae"), "skipped\n");
    write(site.resolve(".ae/snapshots/one.json"), "{}\n");
    // The first restore can create the shared lock. Start tree comparisons with it present.
    write(site.resolve(SiteWriteLock.LOCK), "");
    write(site.resolve("ae.lock"), "{}\n");
    write(site.resolve("data/not_design.ae"), "under data, so a data file\n");
    write(site.resolve(CELLS_PATH), CELLS);
  }

  private CheckpointStore open() throws IOException {
    return CheckpointStore.open(cache, site);
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path), StandardCharsets.UTF_8);
  }

  /// Every regular file under `root` with its text, for comparing a tree before and after.
  private static TreeMap<String, String> tree(Path root) throws IOException {
    var all = new TreeMap<String, String>();
    if (!Files.exists(root)) return all;
    try (Stream<Path> walk = Files.walk(root)) {
      for (var file : walk.filter(Files::isRegularFile).toList())
        all.put(
            root.relativize(file).toString(), Files.readString(file, StandardCharsets.ISO_8859_1));
    }
    return all;
  }

  @Test
  void lookingAtASiteWithAWorldDesignDoesNotCreateMetadata() throws IOException {
    var plain = Files.createDirectory(temp.resolve("plain"));
    write(plain.resolve("site.ae"), "site harbor {}");
    write(plain.resolve("world.ae"), "solid front {}");
    var store = CheckpointStore.open(cache, plain);
    store.create(Optional.empty());
    write(plain.resolve("world.ae"), "edited");
    CheckpointStore.open(cache, plain).pendingRestore();
    assertFalse(Files.exists(plain.resolve(".ae")));
    store.restore();
    assertEquals("solid front {}", Files.readString(plain.resolve("world.ae")));
    assertTrue(Files.isRegularFile(plain.resolve(SiteWriteLock.LOCK)));
  }

  @Test
  void anOpenLegacyStoreCannotRestoreAcrossConversion() throws IOException {
    var store = open();
    store.create(Optional.empty());
    Files.delete(site.resolve("site.ae"));
    write(site.resolve("world.ae"), "world");
    write(site.resolve("bay/assembly.ae"), "assembly");
    write(site.resolve(".ae-world/format.json"), "{}");
    var before = tree(site);
    assertThrows(IOException.class, store::restore);
    assertThrows(IOException.class, store::pendingRestore);
    assertThrows(IOException.class, this::open);
    assertEquals(before, tree(site));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void aLegacyRestoreWaitsForTheConversionLockBeforePublishingItsJournal() throws IOException {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "other");
    try (var channel =
            FileChannel.open(site.resolve(SiteWriteLock.LOCK), StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      assertThrows(IOException.class, store::restore);
      assertEquals("other", read("floor.ae"));
      assertFalse(Files.exists(store.directory().resolve("restore.json")));
    }
    assertEquals(List.of("floor.ae"), store.restore().written());
  }

  @Test
  void aCheckpointHoldsDesignFilesAndTheDataTheyNameAndNothingTheEngineOwns() throws Exception {
    var store = open();

    var checkpoint = store.create(Optional.empty());

    assertEquals(List.of("floor.ae", "plots/east.ae", "site.ae"), checkpoint.designFiles());
    assertEquals(List.of("data/roads/curve.txt"), checkpoint.dataFiles());
    assertEquals(
        List.of(
            "data/loose.txt", "data/not_design.ae", "data/roads/curve.txt", "data/roads/other.txt"),
        checkpoint.knownData());
    assertEquals("curve v1\n", checkpoint.text("data/roads/curve.txt"));
    assertEquals(read("plots/east.ae"), checkpoint.text("plots/east.ae"));
    assertFalse(checkpoint.contains(".hidden/skipped.ae"));
    assertFalse(checkpoint.contains("ae.lock"));
    assertThrows(IllegalArgumentException.class, () -> checkpoint.stored("data/loose.txt"));
    assertTrue(checkpoint.designCells().isEmpty());
    assertEquals(Optional.of(checkpoint), store.current());
    assertEquals(Optional.empty(), store.previous());
  }

  @Test
  void aCheckpointCopiesAndRestoresOnlyItsDeclaredStoreSubtreesAsData() throws Exception {
    var store = open();
    var roots = List.of(".ae/earthworks", ".ae/earthworks/intact", ".ae/new-store");
    store.setStorePaths(List.of(roots.get(2), roots.get(1), roots.get(0), roots.get(0)));
    var changed = ".ae/earthworks/intact/changed.ae";
    var deleted = ".ae/earthworks/intact/removed.bin";
    var added = ".ae/earthworks/fresh/created.bin";
    var newRootFile = ".ae/new-store/later.bin";
    var siblings =
        List.of(
            ".ae/earthworks-copy/state.bin",
            ".ae/components/locked.jar",
            ".ae/other/state.bin",
            ".ae/snapshots/one.json");
    write(site.resolve(changed), "original");
    write(site.resolve(deleted), "restore me");

    var checkpoint = store.create(Optional.empty());

    assertEquals(roots, checkpoint.storePaths());
    assertEquals(List.of(changed, deleted), checkpoint.storeFiles());
    assertEquals("original", checkpoint.text(changed));
    assertFalse(checkpoint.designFiles().contains(changed));
    assertFalse(checkpoint.dataFiles().contains(changed));
    for (var sibling : siblings) assertFalse(checkpoint.contains(sibling));

    store.setStorePaths(List.of(".ae/other"));
    write(site.resolve(changed), "edited");
    Files.delete(site.resolve(deleted));
    write(site.resolve(added), "new file");
    write(site.resolve(newRootFile), "new file under a previously missing root");
    for (var sibling : siblings) write(site.resolve(sibling), "leave alone");

    assertEquals(
        List.of(
            new FileChange(added, FileChange.Kind.ADDED, true),
            new FileChange(changed, FileChange.Kind.CHANGED, true),
            new FileChange(deleted, FileChange.Kind.DELETED, true),
            new FileChange(newRootFile, FileChange.Kind.ADDED, true)),
        store.changes());
    assertEquals(
        new CheckpointStore.Restoration(List.of(changed, deleted), List.of(added, newRootFile)),
        store.restore());
    assertEquals("original", read(changed));
    assertEquals("restore me", read(deleted));
    assertFalse(Files.exists(site.resolve(".ae/earthworks/fresh")));
    assertFalse(Files.exists(site.resolve(newRootFile)));
    assertTrue(Files.isDirectory(site.resolve(".ae/new-store")));
    for (var sibling : siblings) assertEquals("leave alone", read(sibling));
    assertEquals(List.of(), store.changes());
  }

  @Test
  void newSnapshotsUseActiveDeclarationsAndLegacyManifestsHaveNoDeclaredStores() throws Exception {
    var store = open();
    var checkpoint = store.create(Optional.empty());
    var manifest = checkpoint.directory().resolve("manifest.json");
    var legacy =
        Files.readString(manifest)
            .replace("\"format\":3", "\"format\":1")
            .replace(",\"store_paths\":[],\"store\":[]", "");
    write(manifest, legacy);
    var path = ".ae/earthworks/state.json";
    write(site.resolve(path), "after the legacy checkpoint");
    write(site.resolve("floor.ae"), "changed");

    var reopened = open();
    reopened.setStorePaths(List.of(".ae/earthworks"));

    assertEquals(List.of(), reopened.current().orElseThrow().storePaths());
    assertEquals(List.of("floor.ae"), reopened.restore().written());
    assertEquals("after the legacy checkpoint", read(path));
    var accepted = reopened.accept(Optional.empty());
    assertEquals(List.of(path), accepted.storeFiles());
    assertEquals("after the legacy checkpoint", accepted.text(path));
    assertEquals(List.of(), reopened.undoAccept().storePaths());
  }

  /// Formatting rewrites every kit under data, whether or not a design names it.
  @Test
  void everyKitUnderDataIsKeptAndRestoredThoughNoDesignNamesIt() throws Exception {
    var changed = "data/kits/wall.aekit";
    var deleted = "data/kits/nested/Old-Kit.aekit";
    var added = "data/kits/new.aekit";
    write(site.resolve(changed), "wall v1\n");
    write(site.resolve(deleted), "old v1\n");
    write(site.resolve("spare.aekit"), "not under data\n");
    var store = open();

    var checkpoint = store.create(Optional.empty());

    assertEquals(
        List.of(deleted, changed, "data/roads/curve.txt"),
        checkpoint.dataFiles().stream().filter(path -> !path.endsWith(".ae")).toList());
    assertFalse(checkpoint.contains("spare.aekit"));
    assertFalse(checkpoint.contains("data/loose.txt"));
    assertEquals(Optional.of(checkpoint), open().current(), "any kit name reads back");
    write(site.resolve(changed), "wall v2\n");
    Files.delete(site.resolve(deleted));
    Files.delete(site.resolve(deleted).getParent());
    write(site.resolve(added), "new\n");
    assertEquals(
        List.of(
            new FileChange(deleted, FileChange.Kind.DELETED, true),
            new FileChange(added, FileChange.Kind.ADDED, true),
            new FileChange(changed, FileChange.Kind.CHANGED, true)),
        store.changes());

    store.restore();

    assertEquals("wall v1\n", read(changed));
    assertEquals("old v1\n", read(deleted));
    assertFalse(Files.exists(site.resolve(added)));
    assertEquals("not under data\n", read("spare.aekit"));
    assertEquals(List.of(), store.changes());
  }

  /// A link is neither followed nor copied, so a library's kits stay as the library has them.
  @Test
  void kitsBehindALinkAndInALibraryAreLeftOut() throws Exception {
    var library = site.resolve(".ae/libraries/abc/data/kits/hall.aekit");
    write(library, "library\n");
    var outside = temp.resolve("outside");
    write(outside.resolve("far.aekit"), "outside\n");
    Files.createSymbolicLink(site.resolve("data/shared"), outside);
    Files.createDirectories(site.resolve("data/kits"));
    Files.createSymbolicLink(
        site.resolve("data/kits/hall.aekit"),
        Path.of("../../.ae/libraries/abc/data/kits/hall.aekit"));
    var store = open();

    var checkpoint = store.create(Optional.empty());

    assertEquals(
        List.of(), checkpoint.digests().keySet().stream().filter(p -> p.endsWith("kit")).toList());
    write(library, "changed\n");
    write(outside.resolve("far.aekit"), "changed\n");
    assertEquals(List.of(), store.changes());
  }

  /// A checkpoint copies a data file of any size, and a kit is one. Studio's 1 MiB limit is on
  /// painting a kit.
  @Test
  void aKitTooLargeToPaintIsKeptWhole() throws Exception {
    var kit = "data/kits/large.aekit";
    var large = "#".repeat((1 << 20) + 1);
    write(site.resolve(kit), large);
    var store = open();
    store.create(Optional.empty());
    write(site.resolve(kit), "short\n");

    assertEquals(List.of(new FileChange(kit, FileChange.Kind.CHANGED, true)), store.changes());
    store.restore();

    assertEquals(large, read(kit));
  }

  @Test
  void aKitDeeperThanACheckpointLooksIsLeftAloneAndNamed() throws Exception {
    var deepest = "data/a/b/c/d/e/f/seven.aekit";
    var tooDeep = "data/a/b/c/d/e/f/g/eight.aekit";
    write(site.resolve(deepest), "kit\n");
    write(site.resolve(tooDeep), "deep\n");
    var store = open();

    var checkpoint = store.create(Optional.empty());

    assertTrue(checkpoint.contains(deepest));
    assertFalse(checkpoint.contains(tooDeep));
    write(site.resolve(deepest), "changed\n");
    var added = "data/a/b/c/d/e/f/g/nine.aekit";
    write(site.resolve(added), "new and deep\n");
    var compared = store.compare();
    assertEquals(
        List.of(new FileChange(deepest, FileChange.Kind.CHANGED, true)), compared.changes());
    assertEquals(
        List.of(
            new LeftAlone(tooDeep, "it is too many folders deep"),
            new LeftAlone(added, "it is too many folders deep")),
        compared.leftAlone().stream().sorted(Comparator.comparing(LeftAlone::path)).toList());
    store.restore();
    assertEquals("kit\n", read(deepest));
    assertEquals("new and deep\n", read(added));
    assertEquals("deep\n", read(tooDeep));
  }

  /// A kit the checkpoint did not hold may have been moved to where it could be held.
  @Test
  void aKitMovedOutOfAPlaceTheCheckpointCouldNotHoldItIsNotDeleted() throws Exception {
    var tooDeep = "data/a/b/c/d/e/f/g/eight.aekit";
    write(site.resolve(tooDeep), "deep\n");
    var store = open();
    store.create(Optional.empty());
    Files.move(site.resolve(tooDeep), site.resolve("data/eight.aekit"));
    write(site.resolve("data/later.aekit"), "later\n");

    store.restore();

    assertEquals("deep\n", read("data/eight.aekit"));
    assertEquals("later\n", read("data/later.aekit"), "either may be the moved kit");
    assertEquals(
        List.of("data/a/b/c/d/e/f/g/eight.aekit", "data/eight.aekit", "data/later.aekit"),
        store.compare().leftAlone().stream().map(LeftAlone::path).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"link", "folder", "behind a link", "unreadable"})
  void aHeldKitThatCanNoLongerBeWrittenIsNamedAndTheRestAreRestored(String now) throws Exception {
    var kit = "data/kits/wall.aekit";
    write(site.resolve(kit), "wall\n");
    write(site.resolve("data/other.aekit"), "other\n");
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("data/other.aekit"), "changed\n");
    var outside = temp.resolve("outside");
    write(outside.resolve("wall.aekit"), "outside\n");
    var reason =
        switch (now) {
          case "link" -> {
            Files.delete(site.resolve(kit));
            Files.createSymbolicLink(site.resolve(kit), outside.resolve("wall.aekit"));
            yield "it is a link";
          }
          case "folder" -> {
            Files.delete(site.resolve(kit));
            Files.createDirectories(site.resolve(kit));
            // An empty folder holds nothing and would give way to the kit.
            Files.writeString(site.resolve(kit).resolve("notes.txt"), "notes\n");
            yield "a folder is in its place";
          }
          case "behind a link" -> {
            Files.delete(site.resolve(kit));
            Files.delete(site.resolve("data/kits"));
            Files.createSymbolicLink(site.resolve("data/kits"), outside);
            yield "it is behind a link";
          }
          default -> {
            assumeTrue(site.resolve(kit).toFile().setReadable(false));
            assumeFalse(Files.isReadable(site.resolve(kit)));
            yield "Studio can’t read it";
          }
        };

    try {
      var pending = store.pendingRestore();
      assertEquals(List.of(new LeftAlone(kit, reason)), pending.leftAlone());
      store.reject(pending);

      assertEquals("other\n", read("data/other.aekit"));
      assertEquals("outside\n", Files.readString(outside.resolve("wall.aekit")));
    } finally {
      if (now.equals("unreadable")) site.resolve(kit).toFile().setReadable(true);
    }
  }

  @Test
  void aKitWhoseNameHoldsABackslashIsLeftAlone() throws Exception {
    var odd = "data/back\\slash.aekit";
    write(site.resolve(odd), "odd\n");
    var store = open();
    var checkpoint = store.create(Optional.empty());
    assertFalse(checkpoint.contains(odd));
    write(site.resolve("data/other.aekit"), "new\n");

    store.restore();

    assertEquals("odd\n", read(odd));
    assertFalse(Files.exists(site.resolve("data/other.aekit")));
    assertEquals(
        List.of(new LeftAlone(odd, "its name holds a backslash")), store.compare().leftAlone());
  }

  /// The names a Mac holds as one file and other disks hold as two.
  static Stream<Arguments> renames() {
    return Stream.of(
        arguments("data/kits/wall.aekit", "data/kits/Wall.aekit"),
        arguments("data/kits", "data/Kits"),
        arguments("data/kits/w\u00e9.aekit", "data/kits/we\u0301.aekit"),
        arguments("plots/east.ae", "plots/East.ae"),
        arguments("plots", "Plots"),
        arguments("data/roads/curve.txt", "data/roads/Curve.txt"));
  }

  @ParameterizedTest
  @MethodSource("renames")
  void aFileRenamedByCaseOrFormComesBackUnderItsFirstName(String from, String to) throws Exception {
    writeRenameSite();
    var store = open();
    store.create(Optional.empty());
    var before = tree(site);
    rename(from, to);

    var changes = store.changes();
    assertTrue(changes.stream().anyMatch(change -> change.kind() == FileChange.Kind.DELETED));
    store.reject(store.pendingRestore());

    assertEquals(before, covered(to));
    assertEquals(List.of(), store.changes());
  }

  @ParameterizedTest
  @MethodSource("renames")
  void anAcceptedRenameIsUndoneAndRedone(String from, String to) throws Exception {
    writeRenameSite();
    var store = open();
    store.create(Optional.empty());
    var before = tree(site);
    rename(from, to);
    var after = tree(site);
    store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of());

    store.replayDecision(replay, false);
    assertEquals(before, covered(to));
    store.replayDecision(replay, true);

    // A data file no design can name in its new form is held only under the first one.
    if (!to.endsWith("Curve.txt")) assertEquals(after, tree(site));
  }

  @Test
  void acceptingAFolderInAKitsPlaceDoesNotStopTheAcceptanceBeingUndone() throws Exception {
    write(site.resolve("data/kits/wall.aekit"), "wall\n");
    write(site.resolve("data/kits/door.aekit"), "door\n");
    var store = open();
    store.create(Optional.empty());
    Files.delete(site.resolve("data/kits/wall.aekit"));
    write(site.resolve("data/kits/wall.aekit/inside.txt"), "inside\n");
    write(site.resolve("data/kits/door.aekit"), "door, painted\n");
    store.accept(Optional.empty());

    store.replayDecision(store.retainAcceptance(List.of()), false);

    assertEquals("door\n", Files.readString(site.resolve("data/kits/door.aekit")));
    assertEquals("inside\n", Files.readString(site.resolve("data/kits/wall.aekit/inside.txt")));
  }

  /// A kit that goes with no copy of it held could be any new kit, but not one renamed from a kit
  /// that is held.
  @Test
  void anAcceptedRenameIsRedoneWhenAnUnheldKitIsGone() throws Exception {
    write(site.resolve("data/kits/wall.aekit"), "wall\n");
    var unheld = site.resolve("data/kits/link.aekit");
    Files.createSymbolicLink(unheld, Files.writeString(site.resolve("elsewhere.txt"), "linked\n"));
    var store = open();
    store.create(Optional.empty());
    var before = tree(site);
    rename("data/kits", "data/Kits");
    Files.delete(site.resolve("data/Kits/link.aekit"));
    var after = tree(site);
    store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of());

    store.replayDecision(replay, false);
    assertEquals(before.get("data/kits/wall.aekit"), tree(site).get("data/kits/wall.aekit"));
    store.replayDecision(replay, true);

    assertEquals(after, tree(site));
  }

  /// No design can name the data file in its new folder, so only the old name is in the decision.
  @Test
  void undoingAnAcceptedFolderRenameTakesTheFileThatCameWithTheFolderAsWritten() throws Exception {
    writeRenameSite();
    var store = open();
    store.create(Optional.empty());
    rename("data/roads", "data/Roads");
    store.accept(Optional.empty());

    store.replayDecision(store.retainAcceptance(List.of()), false);

    assertEquals("curve\n", Files.readString(site.resolve("data/roads/curve.txt")));
  }

  /// A link renamed by case is found under its old name too.
  @Test
  void aRenamedLinkIsNamedOnce() throws Exception {
    write(site.resolve("data/kits/wall.aekit"), "wall\n");
    var store = open();
    store.create(Optional.empty());
    var link = site.resolve("data/kits/wall.aekit");
    Files.delete(link);
    Files.createSymbolicLink(link, Files.writeString(site.resolve("elsewhere.txt"), "linked\n"));
    rename("data/kits", "data/Kits");

    var left = store.pendingRestore().leftAlone();

    assertEquals(1, left.size(), left.toString());
  }

  /// Every change to the site is stopped in turn, as a full disk would and as a crash would.
  @ParameterizedTest
  @MethodSource("renames")
  void aRenameIsUndoneWhereverItStops(String from, String to) throws Exception {
    writeRenameSite();
    var before = tree(site);
    for (var crash : List.of(false, true)) {
      for (int stop = 0; ; stop++) {
        var store = open();
        store.create(Optional.empty());
        rename(from, to);
        var renamed = tree(site).values().stream().sorted().toList();
        var writes = new Stopping(stop, crash);
        var stopping = CheckpointStore.open(cache, site, writes);
        try {
          stopping.reject(stopping.pendingRestore());
        } catch (IOException | Stopped expected) {
          assertTrue(writes.stopped);
        }
        var saved = contents(cache);
        saved.addAll(tree(site).values());
        assertTrue(saved.containsAll(renamed), "stopped at " + stop);

        // Opening finishes what it can. The builder rejects again for the rest.
        var reopened = open();
        reopened.reject(reopened.pendingRestore());

        assertEquals(before, covered(to), "stopped at " + stop + (crash ? " by a crash" : ""));
        if (!writes.stopped) break;
      }
    }
  }

  private void rename(String from, String to) throws IOException {
    var before = tree(site);
    Files.move(site.resolve(from), site.resolve(to), StandardCopyOption.ATOMIC_MOVE);
    assumeFalse(before.equals(tree(site)), "this disk keeps the old name");
  }

  /// The site's files, without the loose data file that a rename to a form no design can name
  /// leaves behind where both names can exist.
  private TreeMap<String, String> covered(String renamed) throws IOException {
    var all = tree(site);
    if (renamed.endsWith("Curve.txt")) all.remove(renamed);
    return all;
  }

  @Test
  void aChangedKitCountsAsDataOnlyWhenADesignNamesIt() throws Exception {
    write(
        site.resolve("plots/kits.ae"),
        "resource Track { surface = curveFile(source = \"kits/named.aekit\") }\n");
    write(site.resolve("data/kits/named.aekit"), "named\n");
    write(site.resolve("data/kits/spare.aekit"), "spare\n");
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("data/kits/named.aekit"), "named, painted\n");
    write(site.resolve("data/kits/spare.aekit"), "spare, painted\n");

    var compared = store.compare();

    assertEquals(
        List.of("data/kits/named.aekit", "data/kits/spare.aekit"),
        compared.changes().stream().map(FileChange::path).toList());
    assertEquals(Set.of("data/kits/spare.aekit"), compared.unnamedKits());
  }

  private void writeRenameSite() throws IOException {
    write(site.resolve("data/roads/curve.txt"), "curve\n");
    write(site.resolve("data/kits/wall.aekit"), "wall\n");
    write(site.resolve("data/kits/w\u00e9.aekit"), "accent\n");
  }

  private static List<String> contents(Path root) throws IOException {
    return new ArrayList<>(tree(root).values());
  }

  private static final class Stopped extends Error {}

  /// Fails, or dies, at the change numbered `stop`.
  private static final class Stopping implements FileWrites {
    private int left;
    private final boolean crash;
    private boolean stopped;

    Stopping(int stop, boolean crash) {
      this.left = stop;
      this.crash = crash;
    }

    private void step() throws IOException {
      if (left-- != 0) return;
      stopped = true;
      if (crash) throw new Stopped();
      throw new IOException("stopped");
    }

    @Override
    public void put(SitePath.Observation source, Path target) throws IOException {
      step();
      ATOMIC.put(source, target);
    }

    @Override
    public void delete(Path target) throws IOException {
      step();
      ATOMIC.delete(target);
    }

    @Override
    public void rename(Path from, Path to) throws IOException {
      step();
      ATOMIC.rename(from, to);
    }
  }

  /// One file cannot be put back under its name while another of the same file waits.
  @Test
  void aSingleFileOfARenameIsNotRestoredOverTheOther() throws Exception {
    writeRenameSite();
    assumeTrue(Files.exists(site.resolve("data/kits/WALL.aekit")), "a disk that ignores case");
    var store = open();
    store.create(Optional.empty());
    Files.move(
        site.resolve("data/kits/wall.aekit"),
        site.resolve("data/kits/Wall.aekit"),
        StandardCopyOption.ATOMIC_MOVE);

    var refused =
        assertThrows(
            IOException.class,
            () ->
                store.restoreReviewed(
                    new CheckpointStore.Restoration(List.of("data/kits/wall.aekit"), List.of()),
                    false));

    assertEquals(
        "data/kits/Wall.aekit and data/kits/wall.aekit are one file on this computer. Undo both"
            + " together.",
        refused.getMessage());
    assertEquals("wall\n", read("data/kits/Wall.aekit"));
  }

  @Test
  void aCheckpointFromBeforeKitsWereKeptDeletesNoKitItCannotAccountFor() throws Exception {
    write(site.resolve("data/kits/wall.aekit"), "wall\n");
    var store = open();
    var taken = store.create(Optional.empty());
    asFormatTwo(taken.directory(), taken, "data/kits/wall.aekit");
    var old = open();
    Files.move(site.resolve("data/kits/wall.aekit"), site.resolve("data/kits/stone.aekit"));
    write(site.resolve("data/kits/since.aekit"), "since\n");
    write(site.resolve("site.ae"), "changed\n");

    var pending = old.pendingRestore();

    assertEquals(List.of(), pending.plan().deleted());
    assertEquals(
        List.of(
            new LeftAlone(
                "data/kits/since.aekit",
                "it may be a kit this checkpoint does not" + " cover, moved"),
            new LeftAlone(
                "data/kits/stone.aekit", "it may be a kit this checkpoint does not cover, moved"),
            new LeftAlone(
                "data/kits/wall.aekit", "it is gone and this checkpoint does not cover it")),
        pending.leftAlone());
    old.reject(pending);
    assertEquals("wall\n", read("data/kits/stone.aekit"));
    assertEquals("since\n", read("data/kits/since.aekit"));
  }

  @Test
  void recoveringAnEarlierSavedCopyDeletesNoKitMadeSince() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("site.ae"), "proposed\n");
    var backup = store.reject(store.pendingRestore()).backup();
    var saved = store.savedVersions(backup).getParent();
    var manifest = saved.resolve("manifest.json");
    Files.writeString(manifest, Files.readString(manifest).replace("\"format\":3", "\"format\":2"));
    write(site.resolve("data/kits/since.aekit"), "since\n");

    var recovery = store.pendingRecovery(backup);

    assertEquals(List.of(), recovery.plan().deleted());
    assertEquals(
        List.of(new LeftAlone("data/kits/since.aekit", "this checkpoint does not cover it")),
        recovery.leftAlone());
    store.recover(recovery);
    assertEquals("since\n", read("data/kits/since.aekit"));
  }

  private static void asFormatTwo(Path directory, Checkpoint taken, String... unnamed)
      throws IOException {
    var manifest = directory.resolve("manifest.json");
    var written = Files.readString(manifest);
    for (var kit : unnamed) {
      var entry = "{\"path\":\"" + kit + "\",\"sha256\":\"" + taken.digests().get(kit) + "\"}";
      written = written.replace(entry + ",", "").replace("," + entry, "").replace(entry, "");
    }
    Files.writeString(manifest, written.replace("\"format\":3", "\"format\":2"));
  }

  @Test
  void theDesignCellsAreKeptAndCheckedAgainstTheSchema() throws Exception {
    var store = open();

    var checkpoint = store.create(Optional.of(CELLS_PATH));

    assertTrue(checkpoint.hasDesignCells());
    var cells = checkpoint.designCells().orElseThrow();
    assertEquals(2, cells.runs().size());
    assertEquals("floor", cells.runs().get(0).owner());
    // A later change to the Engine's file does not change the copy.
    write(site.resolve(CELLS_PATH), "{}");
    assertEquals(2, checkpoint.designCells().orElseThrow().runs().size());
  }

  @Test
  void cellsThatAreNotADesignCellsFileKeepNoCheckpoint() throws Exception {
    var store = open();
    write(site.resolve(CELLS_PATH), "{\"region\":{},\"runs\":[]}");

    assertThrows(MalformedReply.class, () -> store.create(Optional.of(CELLS_PATH)));
    assertThrows(IOException.class, () -> store.create(Optional.of("site.ae")));
    assertThrows(IOException.class, () -> store.create(Optional.of("../" + CELLS_PATH)));

    assertEquals(Optional.empty(), store.current());
    assertEquals(Optional.empty(), open().current());
    assertFalse(Files.exists(store.directory().resolve("checkpoints/1")));
  }

  @Test
  void restoreWritesBackChangedAndDeletedFilesAndDeletesWhatWasCreated() throws Exception {
    var store = open();
    var before = tree(site);
    store.create(Optional.empty());

    write(site.resolve("floor.ae"), "block floor {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));
    Files.delete(site.resolve("data/roads/curve.txt"));
    write(site.resolve("added.ae"), "new\n");
    write(site.resolve("rooms/a/b.ae"), "new in new folders\n");
    write(site.resolve("rooms/a/c.ae"), "new in new folders\n");
    // A new design file names a data file that is also new, and one that was there before.
    write(site.resolve("plots/west.ae"), "road bend {\n  source = \"made/new.txt\"\n}\n");
    write(site.resolve("data/made/new.txt"), "created later\n");
    write(site.resolve("data/unreferenced_new.txt"), "named by nothing\n");
    // The file that was there before is now named by a design file, but was there before.
    write(site.resolve("plots/north.ae"), "road bend {\n  source = \"loose.txt\"\n}\n");

    var done = store.restore();

    assertEquals(
        List.of("data/roads/curve.txt", "floor.ae", "plots/east.ae"),
        done.written().stream().sorted().toList());
    assertEquals(
        List.of(
            "added.ae",
            "data/made/new.txt",
            "plots/north.ae",
            "plots/west.ae",
            "rooms/a/b.ae",
            "rooms/a/c.ae"),
        done.deleted().stream().sorted().toList());
    assertFalse(
        Files.exists(site.resolve("rooms")), "folders the new files left empty are removed");
    assertFalse(Files.exists(site.resolve("data/made")));
    // What nothing names is not a design file or a named data file, so it is left alone.
    assertEquals("named by nothing\n", read("data/unreferenced_new.txt"));
    Files.delete(site.resolve("data/unreferenced_new.txt"));
    assertEquals(before, tree(site));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void aRestoreWithNothingToDoDoesNothingAndCanBeRepeated() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "changed\n");

    assertEquals(1, store.restore().written().size());
    var again = store.restore();

    assertEquals(List.of(), again.written());
    assertEquals(List.of(), again.deleted());
  }

  @Test
  void restoreTouchesNoFileOfTheEngine() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve(".ae/snapshots/two.json"), "{\"after\":1}");
    write(site.resolve("ae.lock"), "{\"after\":1}");
    write(site.resolve(".hidden/skipped.ae"), "after\n");
    write(site.resolve("floor.ae"), "changed\n");

    store.restore();

    assertEquals("{\"after\":1}", read(".ae/snapshots/two.json"));
    assertEquals("{\"after\":1}", read("ae.lock"));
    assertEquals("after\n", read(".hidden/skipped.ae"));
    assertEquals("{}\n", read(".ae/snapshots/one.json"));
  }

  @Test
  void aCrashPartwayThroughARestoreIsFinishedOnTheNextOpen() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(1, Integer.MAX_VALUE));
    var before = tree(site);
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "changed\n");
    write(site.resolve("plots/east.ae"), "changed\n");
    write(site.resolve("site.ae"), "changed\n");
    write(site.resolve("added.ae"), "new\n");
    // What a killed process leaves: a temporary file of an atomic write.
    write(site.resolve("plots/.studio-restore-123.tmp"), "half");

    assertThrows(IOException.class, store::restore);

    var record = store.directory().resolve("restore.json");
    assertTrue(Files.exists(record), "the record stays until the restore is finished");
    var partial = tree(site);
    assertNotEquals(before, partial);
    assertEquals("changed\n", read("site.ae"));
    assertTrue(Files.exists(site.resolve("added.ae")));

    var reopened = open();

    var recovered = reopened.recovered().orElseThrow().plan();
    assertEquals(3, recovered.written().size());
    assertEquals(List.of("added.ae"), recovered.deleted());
    assertFalse(Files.exists(record));
    assertEquals(before, tree(site));
    assertEquals(Optional.empty(), open().recovered());
  }

  @Test
  void aRestoreACrashCutShortIsNotFinishedOnFilesItDidNotBeginOn() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(0, Integer.MAX_VALUE));
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "the agent’s text\n");
    assertEquals("crash", assertThrowsExactly(IOException.class, store::restore).getMessage());
    assertTrue(Files.exists(store.directory().resolve("restore.json")));

    // The folder is replaced, at the same path, by files that match neither side of the restore.
    write(site.resolve("floor.ae"), "a fresh copy\n");
    var before = tree(site);

    var reopened = open();

    assertTrue(reopened.staleRestore());
    assertEquals(Optional.empty(), reopened.recovered());
    assertEquals(before, tree(site), "nothing remembered was written into the site");
    assertFalse(Files.exists(reopened.directory().resolve("restore.json")));
    assertFalse(open().staleRestore(), "it is dropped once");
  }

  @Test
  void aCrashDuringTheDeletesIsFinishedToo() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(Integer.MAX_VALUE, 1));
    var before = tree(site);
    store.create(Optional.empty());
    write(site.resolve("a.ae"), "new\n");
    write(site.resolve("b.ae"), "new\n");
    write(site.resolve("floor.ae"), "changed\n");

    var failure = assertThrows(RestoreInterrupted.class, store::restore);
    assertEquals(List.of("floor.ae"), failure.completed().written());
    assertEquals(List.of("a.ae"), failure.completed().deleted());
    assertEquals("block floor {\n  box = [0, 0, 0]\n}\n", read("floor.ae"));

    var reopened = open();

    assertEquals(List.of("a.ae", "b.ae"), reopened.recovered().orElseThrow().plan().deleted());
    assertEquals(before, tree(site));
  }

  @Test
  void aRestoreClearsLeftoverTemporariesAndPrunesEmptyFoldersUpToTheStoreRoot() throws Exception {
    var store = open();
    store.setStorePaths(List.of(".ae/earthworks"));
    var kept = ".ae/earthworks/.studio-restore-kept.tmp";
    write(site.resolve(kept), "a store file the checkpoint holds");
    write(site.resolve(".ae/earthworks/state.bin"), "before");
    store.create(Optional.empty());
    var created = ".ae/earthworks/deep/er/created.bin";
    write(site.resolve(created), "created during the turn");
    write(site.resolve(".ae/earthworks/state.bin"), "changed");
    write(site.resolve("floor.ae"), "changed\n");
    // Beside a restored file, outside anything a checkpoint covers.
    var leftover = ".studio-restore-left.tmp";
    var unrelated = "unrelated.tmp";
    write(site.resolve(leftover), "left by a killed write");
    write(site.resolve(unrelated), "not Studio's");

    var restored = store.restore();

    assertEquals(List.of(created), restored.deleted());
    assertEquals("before", read(".ae/earthworks/state.bin"));
    assertFalse(Files.exists(site.resolve(leftover)));
    assertEquals("a store file the checkpoint holds", read(kept));
    assertEquals("not Studio's", read(unrelated));
    assertFalse(Files.exists(site.resolve(".ae/earthworks/deep")));
    assertTrue(Files.isDirectory(site.resolve(".ae/earthworks")));
  }

  @Test
  void interruptedStoreRestoresRecoverWithPersistedRootsBeforeAnyDeclarations() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(1, Integer.MAX_VALUE));
    var changed = ".ae/earthworks/intact/old.bin";
    var missing = ".ae/earthworks/intact/removed.bin";
    var added = ".ae/earthworks/created.bin";
    var temporary = ".ae/earthworks/intact/.studio-restore-interrupted.tmp";
    var savedTemporary = ".ae/earthworks/intact/.studio-restore-saved.tmp";
    var siblingTemporary = ".ae/other/.studio-restore-interrupted.tmp";
    store.setStorePaths(List.of(".ae/earthworks"));
    write(site.resolve(changed), "before the turn");
    write(site.resolve(missing), "restore me");
    write(site.resolve(savedTemporary), "a store file that was already present");
    store.create(Optional.empty());
    write(site.resolve(changed), "changed");
    Files.delete(site.resolve(missing));
    write(site.resolve(added), "created during the turn");

    assertThrows(IOException.class, store::restore);
    assertFalse(Files.exists(site.resolve(missing)));
    write(site.resolve(temporary), "left by the interrupted restore");
    write(site.resolve(siblingTemporary), "a different store");

    var reopened = open();

    assertEquals(
        new CheckpointStore.Restoration(List.of(changed, missing), List.of(added)),
        reopened.recovered().orElseThrow().plan());
    assertEquals(List.of(".ae/earthworks"), reopened.current().orElseThrow().storePaths());
    assertEquals("before the turn", read(changed));
    assertEquals("restore me", read(missing));
    assertFalse(Files.exists(site.resolve(added)));
    assertFalse(Files.exists(site.resolve(temporary)));
    assertEquals("a store file that was already present", read(savedTemporary));
    assertEquals("a different store", read(siblingTemporary));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void recoveryRejectsDeletesOutsideTheRecordedCheckpointCoverageBeforeWriting() throws Exception {
    var store = open();
    var covered = ".ae/earthworks/covered.bin";
    store.setStorePaths(List.of(".ae/earthworks"));
    write(site.resolve(covered), "saved");
    store.create(Optional.empty());
    write(site.resolve(covered), "changed");
    var record = store.directory().resolve("restore.json");
    for (var rejected :
        List.of(
            ".ae/components/locked.jar",
            ".ae/Components/locked.jar",
            ".ae/earthworks-sibling/unregistered.bin",
            ".ae/earthworks/../components/locked.jar",
            ".ae/earthworks",
            ".ae/earthworks/covered.bin",
            "data/loose.txt",
            "ae.lock")) {
      write(
          record,
          """
          {"checkpoint":1,"write":[".ae/earthworks/covered.bin"],"delete":["%s"]}
          """
              .formatted(rejected));
      assertThrows(IOException.class, this::open, rejected);
      assertEquals("changed", read(covered), rejected);
      assertTrue(Files.exists(record), rejected);
    }
  }

  @Test
  void recoveryWillNotReadAComponentFileFromAnyForgedManifestCategory() throws Exception {
    var store = open();
    var reserved = ".ae/components/locked.ae";
    var root = ".ae/earthworks";
    var covered = root + "/covered.bin";
    store.setStorePaths(List.of(root));
    write(site.resolve(covered), "saved");
    write(site.resolve(reserved), "installed");
    var checkpoint = store.create(Optional.empty());
    write(checkpoint.directory().resolve("files").resolve(reserved), "forged copy");
    var manifest = checkpoint.directory().resolve("manifest.json");
    var original = Files.readString(manifest);
    var record = store.directory().resolve("restore.json");
    write(
        record,
        """
        {"checkpoint":1,"write":[".ae/components/locked.ae"],"delete":[]}
        """);

    assertThrows(IOException.class, this::open, "the journal cannot add to the write scope");
    for (var forged :
        List.of(
            original.replace("\"floor.ae\"", "\"" + reserved + "\""),
            original.replace("\"data/roads/curve.txt\"", "\"" + reserved + "\""),
            original.replace("\"" + covered + "\"", "\"" + reserved + "\""),
            original.replace("\"" + root + "\"", "\".ae/components\""))) {
      write(manifest, forged);
      assertThrows(IOException.class, this::open);
      assertTrue(Files.exists(record));
      assertEquals("installed", read(reserved));
    }
  }

  @Test
  void aStoreThatCannotFinishItsRestoreKeepsTheRecordAndSaysSo() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "changed\n");
    var record = store.directory().resolve("restore.json");
    write(record, "{\"checkpoint\":1,\"write\":[\"../outside.ae\"],\"delete\":[]}");

    assertThrows(IOException.class, this::open);

    assertTrue(Files.exists(record));
    assertFalse(Files.exists(temp.resolve("outside.ae")));
    assertEquals("changed\n", read("floor.ae"));
  }

  @Test
  void aLinkInTheSiteCannotSendARestoreOutside() throws Exception {
    var store = open();
    store.create(Optional.empty());
    var outside = Files.createDirectories(temp.resolve("outside"));
    var data = site.resolve("data");
    try (Stream<Path> walk = Files.walk(data)) {
      for (var path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
    }
    Files.createSymbolicLink(data, outside);

    assertThrows(IOException.class, store::restore);

    try (Stream<Path> listing = Files.list(outside)) {
      assertEquals(0, listing.count());
    }
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void snapshotRejectsSymlinksAtTheStoreRootAndInsideItsSubtree() throws Exception {
    var store = open();
    var root = site.resolve(".ae/earthworks");
    var components = site.resolve(".ae/components");
    write(components.resolve("locked.jar"), "installed");
    store.setStorePaths(List.of(".ae/earthworks"));
    Files.createSymbolicLink(root, components);

    assertThrows(IOException.class, () -> store.create(Optional.empty()));
    Files.delete(root);
    Files.createDirectory(root);
    Files.createSymbolicLink(root.resolve("locked.jar"), components.resolve("locked.jar"));

    assertThrows(IOException.class, () -> store.create(Optional.empty()));
    assertTrue(store.current().isEmpty());
    assertEquals("installed", read(".ae/components/locked.jar"));
  }

  @Test
  void previewAndRecoveryRejectAnInternalSymlinkIntroducedAfterTheSnapshot() throws Exception {
    var store = open();
    var directory = site.resolve(".ae/earthworks");
    var components = site.resolve(".ae/components");
    var covered = ".ae/earthworks/tracked.bin";
    var locked = ".ae/components/tracked.bin";
    store.setStorePaths(List.of(".ae/earthworks"));
    write(site.resolve(covered), "saved");
    write(site.resolve(locked), "installed");
    store.create(Optional.empty());
    Files.delete(site.resolve(covered));
    Files.delete(directory);
    Files.createSymbolicLink(directory, components);

    assertThrows(IOException.class, store::pending);
    assertThrows(IOException.class, store::restore);
    var record = store.directory().resolve("restore.json");
    assertFalse(Files.exists(record));
    write(
        record,
        """
        {"checkpoint":1,"write":[".ae/earthworks/tracked.bin"],"delete":[]}
        """);

    assertThrows(IOException.class, this::open);
    assertTrue(Files.exists(record));
    assertEquals("installed", read(locked));
  }

  @Test
  void acceptMovesTheCheckpointForwardAndKeepsTheOldOneForUndo() throws Exception {
    var store = open();
    var first = store.create(Optional.of(CELLS_PATH));
    write(site.resolve("floor.ae"), "accepted\n");
    write(site.resolve("data/roads/curve.txt"), "curve v2\n");
    var afterAccepting = tree(site);

    var second = store.accept(Optional.empty());

    assertEquals(afterAccepting, tree(site), "accept changes no site file");
    assertNotEquals(first.id(), second.id());
    assertEquals(Optional.of(second), store.current());
    assertEquals(Optional.of(first), store.previous());
    assertEquals("accepted\n", second.text("floor.ae"));
    assertEquals("curve v2\n", second.text("data/roads/curve.txt"));
    assertEquals("curve v1\n", first.text("data/roads/curve.txt"));
    assertEquals(Optional.empty(), second.designCells());
    assertTrue(first.designCells().isPresent());

    // The store remembers across a reopen.
    var reopened = open();
    assertEquals(second.id(), reopened.current().orElseThrow().id());
    assertEquals(first.id(), reopened.previous().orElseThrow().id());

    write(site.resolve("floor.ae"), "after the accept\n");
    reopened.restore();
    assertEquals("accepted\n", read("floor.ae"));

    var back = reopened.undoAccept();

    assertEquals(first.id(), back.id());
    assertEquals(Optional.of(back), reopened.current());
    assertEquals(Optional.empty(), reopened.previous());
    assertFalse(Files.exists(second.directory()), "the undone checkpoint is forgotten");
    assertEquals("accepted\n", read("floor.ae"), "undo changes no site file");
    reopened.restore();
    assertEquals("block floor {\n  box = [0, 0, 0]\n}\n", read("floor.ae"));
    assertEquals("curve v1\n", read("data/roads/curve.txt"));
    assertThrows(IllegalStateException.class, reopened::undoAccept);
  }

  @Test
  void discardingATurnDeletesItsCopyAndPreservesAcceptHistoryAcrossReopen() throws Exception {
    var store = open();
    var beforeAccept = store.create(Optional.of(CELLS_PATH));
    write(site.resolve("floor.ae"), "accepted\n");
    var accepted = store.accept(Optional.empty());
    var turn = store.createTentative(Optional.empty());
    var siteBefore = tree(site);
    var reopened = open();

    reopened.discardTentative();

    assertEquals(siteBefore, tree(site));
    assertFalse(Files.exists(turn.directory()));
    assertEquals(accepted.id(), reopened.current().orElseThrow().id());
    assertEquals(beforeAccept.id(), reopened.previous().orElseThrow().id());
    var again = open();
    assertFalse(again.isTentative());
    assertEquals(beforeAccept.id(), again.undoAccept().id());
    assertEquals("accepted\n", read("floor.ae"));
  }

  @Test
  void discardingTheFirstTurnLeavesNoCheckpointAndNeverRestoresSiteFiles() throws Exception {
    var store = open();
    var turn = store.createTentative(Optional.empty());
    write(site.resolve("floor.ae"), "written outside Studio\n");
    var before = tree(site);

    store.discardTentative();

    assertEquals(before, tree(site), "discard is not a restore, even when files differ");
    assertFalse(Files.exists(turn.directory()));
    assertTrue(open().current().isEmpty());
    assertTrue(open().previous().isEmpty());
  }

  @Test
  void aFailedDiscardStateWriteDoesNotDeleteTheNamedCheckpoint() throws Exception {
    var store = open();
    var turn = store.createTentative(Optional.empty());
    var state = store.directory().resolve("state.json");
    var recorded = Files.readString(state);
    Files.delete(state);
    Files.createDirectory(state);
    write(state.resolve("blocked"), "prevent replacement");

    assertThrows(IOException.class, store::discardTentative);

    assertEquals(turn.id(), store.current().orElseThrow().id());
    assertTrue(Files.exists(turn.directory()));
    Files.delete(state.resolve("blocked"));
    Files.delete(state);
    Files.writeString(state, recorded);
    assertEquals(turn.id(), open().current().orElseThrow().id());
  }

  @Test
  void aFailedAcceptStateWriteLeavesTheCheckpointPointersAsTheyWere() throws Exception {
    var store = open();
    var first = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "accepted\n");
    var second = store.accept(Optional.empty());
    long next = store.nextNumber();
    var state = store.directory().resolve("state.json");
    var recorded = Files.readString(state);
    Files.delete(state);
    Files.createDirectory(state);
    write(state.resolve("blocked"), "prevent replacement");
    write(site.resolve("floor.ae"), "accepted again\n");

    assertThrows(IOException.class, () -> store.accept(Optional.empty()));

    assertEquals(Optional.of(second), store.current());
    assertEquals(Optional.of(first), store.previous());
    assertEquals(next, store.nextNumber());
    assertTrue(Files.exists(first.directory()));
    Files.delete(state.resolve("blocked"));
    Files.delete(state);
    Files.writeString(state, recorded);
    assertEquals(Optional.of(second), open().current());
  }

  @Test
  void aFailedStateWriteWhileSavingACopyDoesNotMoveTheNextNumber() throws Exception {
    var store = open();
    var checkpoint = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "# gold");
    var approved = store.pendingRestore();
    long next = store.nextNumber();
    var state = store.directory().resolve("state.json");
    Files.delete(state);
    Files.createDirectory(state);
    write(state.resolve("blocked"), "prevent replacement");

    assertThrows(IOException.class, () -> store.reject(approved));

    assertEquals(next, store.nextNumber());
    assertEquals(Optional.of(checkpoint), store.current());
    assertEquals("# gold", read("floor.ae"));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void discardingCannotRemoveTheCheckpointAnUnfinishedRestoreNeeds() throws Exception {
    var store =
        CheckpointStore.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                throw new IOException("restore interrupted");
              }

              @Override
              public void delete(Path target) throws IOException {
                throw new IOException("restore interrupted");
              }
            });
    var turn = store.createTentative(Optional.empty());
    write(site.resolve("floor.ae"), "changed\n");
    assertThrows(IOException.class, store::restore);
    var stored = tree(store.directory());

    assertThrows(IOException.class, store::keepTentative);
    assertThrows(IOException.class, store::discardTentative);

    assertEquals(stored, tree(store.directory()));
    assertTrue(store.isTentative());
    assertTrue(Files.exists(turn.directory()));
    assertEquals(turn.id(), store.current().orElseThrow().id());
    assertTrue(open().recovered().isPresent());
    assertEquals("block floor {\n  box = [0, 0, 0]\n}\n", read("floor.ae"));
  }

  @Test
  void acceptingAgainForgetsTheCheckpointBeforeThePreviousOne() throws Exception {
    var store = open();
    var first = store.create(Optional.empty());
    var second = store.accept(Optional.empty());
    var third = store.accept(Optional.empty());

    assertEquals(Optional.of(third), store.current());
    assertEquals(Optional.of(second), store.previous());
    assertFalse(Files.exists(first.directory()));
    try (Stream<Path> kept = Files.list(store.directory().resolve("checkpoints"))) {
      assertEquals(2, kept.count());
    }
  }

  @Test
  void aLeasedCheckpointOutlivesTheStateUntilEveryLeaseIsReleased() throws Exception {
    var store = open();
    var before = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "accepted\n");
    var accepted = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of());
    var again = store.retainAcceptance(List.of("floor.ae"));

    store.accept(Optional.empty());
    store.accept(Optional.empty());

    assertTrue(Files.exists(before.directory()), "the history lease keeps the before side");
    assertTrue(Files.exists(accepted.directory()), "and the accepted side");
    store.releaseAcceptance(replay);
    store.accept(Optional.empty());
    assertTrue(Files.exists(before.directory()), "a second lease is still held");
    store.releaseAcceptance(again);
    store.accept(Optional.empty());
    assertFalse(Files.exists(before.directory()));
    assertFalse(Files.exists(accepted.directory()));
  }

  @Test
  void reviewedAcceptanceRefusesAnInterruptedRestoreEvenAfterItsLastWrite() throws Exception {
    String gate = "gate.ae";
    String rail = "rail.ae";
    write(site.resolve(gate), "# original gate");
    write(site.resolve(rail), "# original rail");
    var interrupted = new IOException("interrupted after the last write");
    var store =
        CheckpointStore.open(
            cache,
            site,
            afterWriting(
                rail,
                () -> {
                  throw interrupted;
                }));
    var checkpoint = store.createTentative(Optional.empty());
    write(site.resolve(gate), "# keep gate");
    write(site.resolve(rail), "# undo rail");
    var scope = new CheckpointStore.Restoration(List.of(rail), List.of());
    long backup = store.saveProposed(scope);
    var approved = Map.of(rail, SiteFiles.digest(site, Path.of(rail)));

    assertSame(
        interrupted,
        assertThrows(
            IOException.class, () -> store.restoreReviewed(scope, true, approved, backup)));
    assertEquals("# original rail", read(rail));
    assertTrue(store.interruptedRestore().isEmpty());
    var journal = store.directory().resolve("restore.json");
    assertTrue(Files.isRegularFile(journal));
    var storeBefore = tree(store.directory());
    var siteBefore = tree(site);
    var review = store.compare();
    assertEquals(List.of(gate), review.changes().stream().map(FileChange::path).toList());
    var reviewed = new TreeMap<>(checkpoint.digests());
    reviewed.put(gate, SiteFiles.digest(site, Path.of(gate)));

    var refused =
        assertThrows(
            IOException.class,
            () -> store.acceptReviewed(checkpoint.id(), reviewed, List.of(), Optional.empty()));

    assertTrue(refused.getMessage().contains("earlier restore is still pending"));
    assertEquals(storeBefore, tree(store.directory()));
    assertEquals(siteBefore, tree(site));
    assertEquals(review, store.compare());
    assertEquals(Optional.of(checkpoint), store.current());
    assertTrue(store.previous().isEmpty());
    assertTrue(store.isTentative());
    assertEquals("# original rail", checkpoint.text(rail));
    assertEquals("# undo rail", Files.readString(store.savedVersions(backup).resolve(rail)));

    write(site.resolve(rail), "# saved after acceptance was refused");
    var later = tree(site);
    var reopened = CheckpointStore.open(cache, site, failingAfter(0, 0));

    assertEquals(later, tree(site));
    assertEquals(Optional.of(checkpoint), reopened.current());
    assertTrue(reopened.isTentative());
    assertTrue(reopened.staleRestore());
    assertTrue(reopened.recovered().isEmpty());
    assertFalse(Files.exists(journal));
  }

  @Test
  void anUnfinishedHistoryRestoreOwnsTheCheckpointPointersUntilItRecovers() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(0, 0));
    var before = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "# accepted floor");
    var accepted = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of("floor.ae"));
    assertThrows(IOException.class, () -> store.replayDecision(replay, false));
    var stored = tree(store.directory());

    assertThrows(IOException.class, () -> store.create(Optional.empty()));
    assertThrows(IOException.class, () -> store.createTentative(Optional.empty()));
    assertThrows(IOException.class, () -> store.accept(Optional.empty()));
    assertThrows(IOException.class, store::undoAccept);

    assertEquals(stored, tree(store.directory()));
    assertEquals(Optional.of(accepted), store.current());
    assertEquals(Optional.of(before), store.previous());
    assertEquals("# accepted floor", read("floor.ae"));
    var reopened = open();
    assertTrue(reopened.recoveredHistory());
    assertEquals(Optional.of(before), reopened.current());
    assertTrue(reopened.previous().isEmpty());
    assertEquals(before.text("floor.ae"), read("floor.ae"));
  }

  @Test
  void createStartsOverAndAnEmptyStoreHasNothingToAcceptOrRestore() throws Exception {
    var store = open();

    assertThrows(IllegalStateException.class, () -> store.accept(Optional.empty()));
    assertThrows(IllegalStateException.class, store::restore);
    assertThrows(IllegalStateException.class, store::undoAccept);
    assertFalse(Files.exists(cache), "opening and failing to act writes nothing");

    store.create(Optional.empty());
    store.accept(Optional.empty());
    var fresh = store.create(Optional.empty());

    assertEquals(Optional.of(fresh), store.current());
    assertEquals(Optional.empty(), store.previous());
  }

  @Test
  void aFolderNothingNamesIsRemovedOnOpen() throws Exception {
    var store = open();
    store.create(Optional.empty());
    var orphan = store.directory().resolve("checkpoints/77");
    write(orphan.resolve("files/floor.ae"), "left by a crash before the state was written");
    write(store.directory().resolve("state.json.123.tmp"), "half");

    var reopened = open();

    assertFalse(Files.exists(orphan));
    assertFalse(Files.exists(store.directory().resolve("state.json.123.tmp")));
    assertTrue(reopened.current().isPresent());
  }

  @Test
  void aSiteIsKeyedByItsRealPathAndNotItsName() throws Exception {
    var link = temp.resolve("link-to-harbor");
    Files.createSymbolicLink(link, site);
    var viaSite = open();
    viaSite.create(Optional.empty());
    var viaLink = CheckpointStore.open(cache, link);

    assertEquals(viaSite.directory(), viaLink.directory());
    assertTrue(viaLink.current().isPresent());
    assertEquals(site.toRealPath(), viaLink.site());

    var other = temp.resolve("elsewhere/harbor");
    write(other.resolve("site.ae"), "site harbor {\n}\n");
    var otherStore = CheckpointStore.open(cache, other);
    assertNotEquals(viaSite.directory(), otherStore.directory());
    assertEquals(Optional.empty(), otherStore.current());
    assertEquals(cache, viaSite.directory().getParent());
  }

  @Test
  void nothingOutsideTheSiteAndTheStoreIsWritten() throws Exception {
    var outsideBefore = tree(home);
    var tempBefore = tree(temp);
    var engineBefore = new TreeMap<String, String>();
    for (var file : List.of(".ae/snapshots/one.json", "ae.lock", CELLS_PATH, ".hidden/skipped.ae"))
      engineBefore.put(file, read(file));

    var store = open();
    store.create(Optional.of(CELLS_PATH));
    write(site.resolve("floor.ae"), "changed\n");
    write(site.resolve("new.ae"), "new\n");
    store.accept(Optional.empty());
    write(site.resolve("floor.ae"), "changed again\n");
    store.restore();
    store.undoAccept();
    store.restore();

    assertEquals(outsideBefore, tree(home));
    var changed = new ArrayList<String>();
    var after = tree(temp);
    for (var entry : after.entrySet())
      if (!entry.getValue().equals(tempBefore.get(entry.getKey()))) changed.add(entry.getKey());
    for (var path : changed)
      assertTrue(
          path.startsWith("harbor" + java.io.File.separator)
              || path.startsWith("cache" + java.io.File.separator),
          "wrote outside the site and the store: " + path);
    for (var entry : engineBefore.entrySet()) assertEquals(entry.getValue(), read(entry.getKey()));
    // No temporary file is left in the site or the store.
    for (var path : after.keySet()) assertFalse(path.endsWith(".tmp"), path);
  }

  @Test
  void dataFileNamesAreTheTopLevelStringsOfABlock() {
    var text =
        """
        # "data/in_a_comment.txt"
        kind one {
          a = "top/level.txt"  # "trailing.txt"
          b = ["in_list.txt"]
          c = { d = "nested.txt" }
          e = "with \\" escape.txt"
          f = "after_escape.txt"
        }
        kind two {
          g = "second_block.txt"
        }
        """;

    assertEquals(
        List.of("top/level.txt", "after_escape.txt", "second_block.txt"),
        SiteFiles.topLevelStrings(text));
  }

  @Test
  void changesTellWhatHappenedToEachFileAndPendingIsWhatARestoreWouldDo() throws Exception {
    var store = open();
    store.create(Optional.empty());
    assertEquals(List.of(), store.changes());
    assertEquals(new CheckpointStore.Restoration(List.of(), List.of()), store.pending());
    write(site.resolve("floor.ae"), "block floor {\n  box = [9, 9, 9]\n}\n");
    Files.delete(site.resolve("plots/east.ae"));
    write(site.resolve("plots/new.ae"), "block fresh {\n}\n");
    write(site.resolve("data/roads/curve.txt"), "curve v2\n");
    var before = tree(site);

    var changes = store.changes();
    var pending = store.pending();

    assertEquals(
        List.of(
            new FileChange("data/roads/curve.txt", FileChange.Kind.CHANGED, true),
            new FileChange("floor.ae", FileChange.Kind.CHANGED, false),
            new FileChange("plots/east.ae", FileChange.Kind.DELETED, false),
            new FileChange("plots/new.ae", FileChange.Kind.ADDED, false)),
        changes);
    assertEquals(List.of("floor.ae", "plots/east.ae", "data/roads/curve.txt"), pending.written());
    assertEquals(List.of("plots/new.ae"), pending.deleted());
    assertEquals(before, tree(site), "neither call changes a file");
    assertEquals(pending, store.restore());
  }

  @Test
  void changesNeedACheckpoint() throws Exception {
    var store = open();

    assertThrows(IllegalStateException.class, store::changes);
    assertThrows(IllegalStateException.class, store::pending);
  }

  @Test
  void aCheckpointRefusesALinkUnderSolvedAndChangesNothing() throws Exception {
    var store = open();
    write(site.resolve("data/solved/earth.solved"), "v1");
    Files.createSymbolicLink(site.resolve("data/solved/other.solved"), Path.of("earth.solved"));
    var before = org.assemblyengine.studio.TreeSnapshot.of(site);

    assertThrows(IOException.class, () -> store.create(Optional.empty()));

    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(site));
    assertTrue(store.current().isEmpty());
  }

  @Test
  void aCheckpointRefusesAnOwnerFolderThatIsALinkAndChangesNothing() throws Exception {
    var store = open();
    write(site.resolve("kept/ground.bin"), "kept");
    Files.createDirectories(site.resolve("data/stores"));
    Files.createSymbolicLink(site.resolve("data/stores/earth"), Path.of("../../kept"));
    var before = org.assemblyengine.studio.TreeSnapshot.of(site);

    assertThrows(IOException.class, () -> store.create(Optional.empty()));

    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(site));
    assertTrue(store.current().isEmpty());
  }

  @Test
  void aRestoreRefusesALinkUnderSolvedAndChangesNothing() throws Exception {
    var store = open();
    var file = site.resolve("data/solved/earth.solved");
    write(file, "v1");
    store.create(Optional.empty());
    Files.delete(file);
    Files.createSymbolicLink(file, Path.of("../loose.txt"));
    var before = org.assemblyengine.studio.TreeSnapshot.of(site);

    assertThrows(IOException.class, store::restore);
    assertThrows(IOException.class, store::pending);

    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(site));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void aRestoreRefusesAnOwnerFolderThatIsALinkAndChangesNothing() throws Exception {
    var store = open();
    var owner = site.resolve("data/stores/earth");
    write(owner.resolve("ground.bin"), "v1");
    store.create(Optional.empty());
    Files.createDirectories(site.resolve("kept"));
    Files.move(owner, site.resolve("kept/earth"));
    Files.createSymbolicLink(owner, Path.of("../../kept/earth"));
    var before = org.assemblyengine.studio.TreeSnapshot.of(site);

    assertThrows(IOException.class, store::restore);

    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(site));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void undoingAnAcceptedSolveRefusesALinkAndChangesNothing() throws Exception {
    var store = open();
    var file = site.resolve("data/solved/earth.solved");
    store.create(Optional.empty());
    write(file, "accepted");
    store.accept(Optional.empty());
    Files.delete(file);
    Files.createSymbolicLink(file, Path.of("../loose.txt"));
    var before = org.assemblyengine.studio.TreeSnapshot.of(site);

    assertThrows(
        IOException.class, () -> store.restorePreviousSolve(List.of("data/solved/earth.solved")));

    assertEquals(before, org.assemblyengine.studio.TreeSnapshot.of(site));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void aSolveRedoRefusesChangedGroundAndRecoversAnInterruptionBetweenFiles() throws Exception {
    String solved = "data/solved/earth.solved";
    String ground = "data/stores/earth/grade/ground.bin";
    var writes = new AtomicInteger();
    var failAt = new AtomicInteger(Integer.MAX_VALUE);
    var store =
        CheckpointStore.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                if (writes.incrementAndGet() == failAt.get())
                  throw new IOException("interrupted replay");
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    write(site.resolve(solved), "before solve");
    write(site.resolve(ground), "before ground");
    var before = store.create(Optional.empty());
    write(site.resolve(solved), "after solve");
    write(site.resolve(ground), "after ground");
    var after = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of(solved, ground));
    store.replayDecision(replay, false);
    assertEquals(before.id(), store.current().orElseThrow().id());

    write(site.resolve(ground), "later file");
    assertTrue(
        assertThrows(IOException.class, () -> store.replayDecision(replay, true))
            .getMessage()
            .contains("changed since this decision"));
    assertEquals("before solve", read(solved));
    assertEquals("later file", read(ground));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));

    write(site.resolve(ground), "before ground");
    failAt.set(writes.get() + 2);
    assertThrows(IOException.class, () -> store.replayDecision(replay, true));
    assertTrue(Files.exists(store.directory().resolve("restore.json")));
    var reopened = open();
    assertTrue(reopened.recoveredHistory());
    assertEquals(after.id(), reopened.current().orElseThrow().id());
    assertEquals(before.id(), reopened.previous().orElseThrow().id());
    assertEquals("after solve", read(solved));
    assertEquals("after ground", read(ground));
    assertFalse(Files.exists(reopened.directory().resolve("restore.json")));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void redoReportsConfirmedWritesAndLeavesTheThrowingPutForJournalRecovery(boolean afterMove)
      throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var io = new FileSystemException(second, null, "Could not finish the staged write");
    var cleanup = new IOException("Could not remove the staging file");
    io.addSuppressed(cleanup);
    var fail = new AtomicBoolean();
    var attempts = new ArrayList<String>();
    var realSite = site.toRealPath();
    var store =
        CheckpointStore.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target, MutationCheck check)
                  throws IOException {
                String file = SiteFiles.relative(realSite, target);
                attempts.add(file);
                boolean interrupt = file.equals(second) && fail.getAndSet(false);
                FileWrites.ATOMIC.put(
                    source,
                    target,
                    () -> {
                      check.verify();
                      if (interrupt && !afterMove) throw io;
                    });
                if (interrupt) throw io;
              }

              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    var before = store.create(Optional.empty());
    write(site.resolve(first), "kept first");
    write(site.resolve(second), "kept second");
    var after = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of(first, second));
    store.replayReview(replay, false, null);
    attempts.clear();
    fail.set(true);

    var failure =
        assertThrows(RestoreInterrupted.class, () -> store.replayReview(replay, true, null));

    assertEquals(new CheckpointStore.Restoration(List.of(first), List.of()), failure.completed());
    assertEquals(io.getMessage(), failure.getMessage());
    assertSame(io, failure.getCause());
    assertSame(cleanup, failure.getCause().getSuppressed()[0]);
    assertEquals(List.of(first, second), attempts);
    assertEquals("kept first", read(first));
    assertEquals(afterMove ? "kept second" : before.text(second), read(second));
    assertEquals(before.id(), store.current().orElseThrow().id());
    assertTrue(store.interruptedRestore().isEmpty());
    var record = store.directory().resolve("restore.json");
    assertTrue(Files.isRegularFile(record));

    attempts.clear();
    assertEquals(List.of(first, second), store.replayReview(replay, true, null).written());
    assertEquals(afterMove ? List.of() : List.of(second), attempts);
    assertEquals(after.id(), store.current().orElseThrow().id());
    assertEquals("kept first", read(first));
    assertEquals("kept second", read(second));
    assertFalse(Files.exists(record));
  }

  @Test
  void redoReportsAllAppliedFilesWhenPublishingCheckpointStateFails() throws Exception {
    String file = "floor.ae";
    var store = open();
    var before = store.create(Optional.empty());
    write(site.resolve(file), "kept floor");
    var after = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of(file));
    store.replayReview(replay, false, null);
    var state = store.directory().resolve("state.json");
    var parkedState = store.directory().resolve("parked-state.json");
    var blocker = state.resolve("blocker");
    Files.move(state, parkedState);
    write(blocker, "prevent replacement of the state path");

    var failure =
        assertThrows(RestoreInterrupted.class, () -> store.replayReview(replay, true, null));

    assertEquals(new CheckpointStore.Restoration(List.of(file), List.of()), failure.completed());
    assertInstanceOf(IOException.class, failure.getCause());
    assertEquals("kept floor", read(file));
    assertEquals(before.id(), store.current().orElseThrow().id());
    assertTrue(store.interruptedRestore().isEmpty());
    var record = store.directory().resolve("restore.json");
    assertTrue(Files.isRegularFile(record));

    Files.delete(blocker);
    Files.delete(state);
    Files.move(parkedState, state);
    var reopened = open();
    assertTrue(reopened.recoveredHistory());
    assertEquals(after.id(), reopened.current().orElseThrow().id());
    assertEquals("kept floor", read(file));
    assertFalse(Files.exists(record));
  }

  /// A redo that finishes an interrupted one rewrites the report of what recovery did, under the
  /// store's lock. A reader asking meanwhile waits for the finished report instead of reading the
  /// fields while they change.
  @Test
  void aRecoveryReportReadDuringARecoveryWaitsForItsOutcome() throws Exception {
    String file = "floor.ae";
    var armed = new AtomicBoolean();
    var inside = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var store =
        CheckpointStore.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }

              @Override
              public void forceFolders(java.util.Collection<Path> folders) {
                if (!armed.get()) return;
                inside.countDown();
                try {
                  release.await();
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                }
              }
            });
    store.create(Optional.empty());
    write(site.resolve(file), "kept floor");
    var after = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of(file));
    store.replayReview(replay, false, null);
    var state = store.directory().resolve("state.json");
    var parkedState = store.directory().resolve("parked-state.json");
    Files.move(state, parkedState);
    write(state.resolve("blocker"), "prevent replacement of the state path");
    assertThrows(RestoreInterrupted.class, () -> store.replayReview(replay, true, null));
    Files.delete(state.resolve("blocker"));
    Files.delete(state);
    Files.move(parkedState, state);
    assertFalse(store.recoveredHistory());
    armed.set(true);

    var redo =
        new Thread(() -> {
          try {
            store.replayReview(replay, true, null);
          } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        });
    redo.start();
    assertTrue(inside.await(10, java.util.concurrent.TimeUnit.SECONDS));
    var seen = new AtomicReference<Boolean>();
    var reader = new Thread(() -> seen.set(store.recoveredHistory()));
    reader.start();
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (reader.getState() != Thread.State.BLOCKED
        && reader.isAlive()
        && System.nanoTime() < deadline) Thread.onSpinWait();
    var waiting = reader.getState();
    release.countDown();
    redo.join(10_000);
    reader.join(10_000);

    assertEquals(Thread.State.BLOCKED, waiting, "the reader waits for the recovery to finish");
    assertEquals(Boolean.TRUE, seen.get());
    assertEquals(after.id(), store.current().orElseThrow().id());
    assertEquals("kept floor", read(file));
  }

  @Test
  void aCommittedUndoRetiresItsJournalAndKeepsTheScopedReview() throws Exception {
    var journal = open().directory().resolve("restore.json");
    var pending = new AtomicReference<String>();
    var store =
        CheckpointStore.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                pending.set(Files.readString(journal));
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    var before = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "# accepted floor\n");
    write(site.resolve("site.ae"), read("site.ae") + "# outside the replay scope\n");
    var accepted = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of("floor.ae"));
    store.replayReview(replay, false, null);
    store.releaseAcceptance(replay);

    // Model a crash after the state replacement, before the journal was removed.
    write(journal, pending.get());
    write(site.resolve("floor.ae"), "# later edit\n");
    var reopened = open();

    assertFalse(Files.exists(journal));
    assertFalse(reopened.staleRestore());
    var held = reopened.heldReview().orElseThrow();
    assertEquals(before.id(), held.before().id());
    assertEquals(accepted.id(), held.after().id());
    assertEquals(replay.changes(), held.changes());
    assertEquals("# accepted floor\n", held.after().text("floor.ae"));
    assertEquals("# later edit\n", read("floor.ae"));

    reopened.pinHeldReview(held);
    reopened.dropHeldReview();
    assertTrue(Files.exists(accepted.directory()), "editor history still owns a lease");
    write(site.resolve("floor.ae"), before.text("floor.ae"));
    assertThrows(IOException.class, () -> reopened.replayReview(held, true, null));
    assertEquals(before.text("floor.ae"), read("floor.ae"));
    reopened.releaseAcceptance(held);
    assertEquals(before.id(), open().current().orElseThrow().id());
    assertFalse(Files.exists(accepted.directory()));
  }

  @Test
  void discardDoesNotWriteTheFirstFileWhenTheSecondFileChangedAfterPreflight() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(0, 0));
    String first = "floor.ae";
    String second = "plots/east.ae";
    store.create(Optional.empty());
    write(site.resolve(first), "# accepted first\n");
    write(site.resolve(second), "# accepted second\n");
    var accepted = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of(first, second));
    String typed = "# later text\n";
    write(site.resolve(first), typed);
    var discard = new CheckpointStore.Discard(first, typed, List.of(first, second));
    store.checkDiscard(replay, discard);

    write(site.resolve(second), "# changed after the confirmation opened\n");
    assertTrue(
        assertThrows(IOException.class, () -> store.replayDecision(replay, false, discard))
            .getMessage()
            .contains(second + " changed since this decision"));
    assertEquals(accepted.id(), store.current().orElseThrow().id());
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
    assertEquals(typed, read(first));
    assertEquals("# changed after the confirmation opened\n", read(second));
  }

  private static FileWrites failingAfter(int puts, int deletes) {
    var putCount = new AtomicInteger();
    var deleteCount = new AtomicInteger();
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        if (putCount.incrementAndGet() > puts) throw new IOException("crash");
        FileWrites.ATOMIC.put(source, target);
      }

      @Override
      public void delete(Path target) throws IOException {
        if (deleteCount.incrementAndGet() > deletes) throw new IOException("crash");
        FileWrites.ATOMIC.delete(target);
      }
    };
  }

  @Test
  void aRejectKeepsALaterSaveAndTheCopyOfTheFirstFile() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, savingAfter(first, second, "saved later"));
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    write(site.resolve(second), "reviewed second");
    var confirmed = store.pendingRestore();
    long backup = store.nextNumber();

    var conflict = assertThrows(RestoreConflict.class, () -> store.reject(confirmed));

    assertEquals(second, conflict.path());
    assertEquals(new CheckpointStore.Restoration(List.of(first), List.of()), conflict.completed());
    assertEquals(OptionalLong.of(backup), conflict.backup());
    assertEquals(checkpoint.text(first), read(first));
    assertEquals("saved later", read(second));
    var record = store.directory().resolve("restore.json");
    assertTrue(Files.isRegularFile(record));
    var reopened = open();
    assertEquals("saved later", read(second));
    var stopped = reopened.interruptedRestore().orElseThrow();
    assertEquals(checkpoint.text(first), conflict.applied().orElseThrow().source().text(first));
    assertEquals(conflict.completed(), stopped.completed());
    assertTrue(stopped.applied().isEmpty(), "Reopening a report never replays old writes");
    assertEquals(conflict.backup(), stopped.backup());
    assertTrue(Files.isRegularFile(record));

    var recovery = reopened.pendingRecovery(backup);
    long next = reopened.recover(recovery);
    assertEquals("reviewed first", read(first));
    assertEquals("reviewed second", read(second));
    assertEquals("saved later", Files.readString(reopened.savedVersions(next).resolve(second)));
    assertFalse(Files.exists(record));
    assertTrue(reopened.interruptedRestore().isEmpty());
  }

  @Test
  void reviewedAcceptanceCanProceedAfterARecordedRestoreConflict() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, savingAfter(first, second, "# later save"));
    var checkpoint = store.createTentative(Optional.empty());
    write(site.resolve(first), "# undo first");
    write(site.resolve(second), "# undo second");
    assertThrows(RestoreConflict.class, () -> store.reject(store.pendingRestore()));

    // Even when the old approval's bytes reappear, the stopped restore remains a report.
    write(site.resolve(second), "# undo second");
    var expected = new TreeMap<>(checkpoint.digests());
    expected.put(second, SiteFiles.digest(site, Path.of(second)));
    var accepted = store.acceptReviewed(checkpoint.id(), expected, List.of(), Optional.empty());
    var reopened = CheckpointStore.open(cache, site, failingAfter(0, 0));

    assertEquals(checkpoint.text(first), read(first));
    assertEquals("# undo second", read(second));
    assertEquals(Optional.of(accepted), reopened.current());
    assertEquals(Optional.of(checkpoint), reopened.previous());
    assertEquals(second, reopened.interruptedRestore().orElseThrow().path());
    assertTrue(reopened.recovered().isEmpty());
  }

  @Test
  void aRejectDoesNotDeleteAFileSavedAfterTheFirstWrite() throws Exception {
    String first = "floor.ae";
    String added = "new.ae";
    var store = CheckpointStore.open(cache, site, savingAfter(first, added, "saved later"));
    store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    write(site.resolve(added), "reviewed addition");
    var confirmed = store.pendingRestore();

    var conflict = assertThrows(RestoreConflict.class, () -> store.reject(confirmed));

    assertEquals(added, conflict.path());
    assertEquals(List.of(first), conflict.completed().written());
    assertTrue(conflict.completed().deleted().isEmpty());
    assertEquals("saved later", read(added));
  }

  @Test
  void recoveryKeepsAFileCreatedWhereTheReviewShowedAnAbsence() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = open();
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "proposed first");
    write(site.resolve(second), "proposed second");
    long proposed = store.nextNumber();
    store.reject(store.pendingRestore());
    Files.delete(site.resolve(second));
    var recovering = CheckpointStore.open(cache, site, savingAfter(first, second, "created later"));
    var confirmed = recovering.pendingRecovery(proposed);
    long backup = recovering.nextNumber();

    var conflict = assertThrows(RestoreConflict.class, () -> recovering.recover(confirmed));

    assertEquals(second, conflict.path());
    assertEquals(OptionalLong.of(backup), conflict.backup());
    assertEquals("proposed first", read(first));
    assertEquals("created later", read(second));
    assertEquals(
        checkpoint.text(first), Files.readString(store.savedVersions(backup).resolve(first)));
    assertFalse(Files.exists(store.savedVersions(backup).resolve(second)));
  }

  @Test
  void aRestartChecksEachTargetAgainAfterItsPreflight() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, failingAfter(0, 0));
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    write(site.resolve(second), "reviewed second");
    assertThrows(IOException.class, () -> store.reject(store.pendingRestore()));

    var reopened =
        CheckpointStore.open(cache, site, savingAfter(first, second, "saved during restart"));

    var conflict = reopened.interruptedRestore().orElseThrow();
    assertEquals(second, conflict.path());
    assertEquals(List.of(first), conflict.completed().written());
    assertFalse(reopened.staleRestore());
    assertTrue(reopened.recovered().isEmpty());
    assertEquals(checkpoint.id(), conflict.applied().orElseThrow().source().id());
    assertEquals(checkpoint.text(first), read(first));
    assertEquals("saved during restart", read(second));
    assertTrue(Files.isRegularFile(store.directory().resolve("restore.json")));
  }

  @Test
  void aSaveBetweenAnInterruptionAndReopenPreservesThePartialRestore() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, failingAfter(1, 0));
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    write(site.resolve(second), "reviewed second");
    long backup = store.nextNumber();
    assertThrows(IOException.class, () -> store.reject(store.pendingRestore()));
    write(site.resolve(second), "saved after the interruption");

    var reopened = open();

    var conflict = reopened.interruptedRestore().orElseThrow();
    assertEquals(List.of(first), conflict.completed().written());
    assertEquals(second, conflict.path());
    assertEquals(OptionalLong.of(backup), conflict.backup());
    assertEquals(checkpoint.text(first), read(first));
    assertEquals("saved after the interruption", read(second));
    assertTrue(Files.isRegularFile(reopened.directory().resolve("restore.json")));
  }

  @Test
  void aRestoreDoesNotRemoveAFileThatReplacedAnApprovedEmptyFolder() throws Exception {
    String first = "floor.ae";
    String folder = "data/solved";
    var store =
        CheckpointStore.open(
            cache,
            site,
            afterWriting(
                first,
                () -> {
                  Files.delete(site.resolve(folder));
                  write(site.resolve(folder), "external file");
                }));
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    Files.createDirectory(site.resolve(folder));

    var conflict = assertThrows(RestoreConflict.class, () -> store.reject(store.pendingRestore()));

    assertEquals(folder, conflict.path());
    assertEquals(List.of(first), conflict.completed().written());
    assertTrue(conflict.completed().removeFolders().isEmpty());
    assertEquals(checkpoint.text(first), read(first));
    assertEquals("external file", read(folder));
  }

  @Test
  void replayKeepsALaterSaveAndDoesNotMoveTheCheckpointPointers() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, savingAfter(first, second, "saved later"));
    var before = store.create(Optional.empty());
    write(site.resolve(first), "accepted first");
    write(site.resolve(second), "accepted second");
    var after = store.accept(Optional.empty());
    var decision = store.retainAcceptance(List.of(first, second));

    var conflict = assertThrows(RestoreConflict.class, () -> store.replayDecision(decision, false));

    assertEquals(List.of(first), conflict.completed().written());
    assertEquals(second, conflict.path());
    assertEquals(before.text(first), read(first));
    assertEquals("saved later", read(second));
    assertEquals(after.id(), store.current().orElseThrow().id());
    assertEquals("accepted first", after.text(first));
    var reopened = open();
    assertEquals(after.id(), reopened.current().orElseThrow().id());
    assertEquals(before.id(), reopened.previous().orElseThrow().id());
    assertFalse(reopened.recoveredHistory());
    assertEquals(second, reopened.interruptedRestore().orElseThrow().path());
  }

  @Test
  void aReviewedSubsetChecksItsTargetsWithoutRestoringTheRestOfTheProposal() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = CheckpointStore.open(cache, site, savingAfter(first, second, "saved later"));
    store.create(Optional.empty());
    write(site.resolve(first), "reviewed first");
    write(site.resolve(second), "reviewed second");
    write(site.resolve("site.ae"), "keep this review");
    var scope = new CheckpointStore.Restoration(List.of(first, second), List.of());

    assertThrows(IOException.class, () -> store.restoreReviewed(scope, true));

    assertEquals("saved later", read(second));
    assertEquals("keep this review", read("site.ae"));
  }

  @Test
  void anInterruptedRecoveryResumesFromTheSavedCopyAfterReopening() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = open();
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "proposed first");
    write(site.resolve(second), "proposed second");
    long proposed = store.nextNumber();
    store.reject(store.pendingRestore());
    var recovering = CheckpointStore.open(cache, site, failingAfter(1, 0));
    long backup = recovering.nextNumber();

    assertThrows(IOException.class, () -> recovering.recover(recovering.pendingRecovery(proposed)));

    assertEquals("proposed first", read(first));
    assertEquals(checkpoint.text(second), read(second));
    var reopened = open();
    assertEquals("proposed first", read(first));
    assertEquals("proposed second", read(second));
    assertTrue(reopened.reopenedWithSavedRecovery());
    assertEquals(checkpoint.id(), reopened.current().orElseThrow().id());
    assertEquals(
        checkpoint.text(first), Files.readString(store.savedVersions(backup).resolve(first)));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  @Test
  void anInterruptedRecoveryRequiresItsBackupBeforeMakingMoreChanges() throws Exception {
    String first = "floor.ae";
    String second = "plots/east.ae";
    var store = open();
    var checkpoint = store.create(Optional.empty());
    write(site.resolve(first), "proposed first");
    write(site.resolve(second), "proposed second");
    long proposed = store.nextNumber();
    store.reject(store.pendingRestore());
    var recovering = CheckpointStore.open(cache, site, failingAfter(1, 0));
    long backup = recovering.nextNumber();
    assertThrows(IOException.class, () -> recovering.recover(recovering.pendingRecovery(proposed)));
    Files.delete(recovering.savedVersions(backup).resolve(second));

    assertThrows(IOException.class, this::open);

    assertEquals("proposed first", read(first));
    assertEquals(checkpoint.text(second), read(second));
    assertTrue(Files.isRegularFile(store.directory().resolve("restore.json")));
  }

  private FileWrites savingAfter(String first, String second, String text) {
    return afterWriting(first, () -> write(site.resolve(second), text));
  }

  @FunctionalInterface
  private interface Save {
    void run() throws IOException;
  }

  private FileWrites afterWriting(String first, Save save) {
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        FileWrites.ATOMIC.put(source, target);
        if (target.equals(site.toRealPath().resolve(first))) save.run();
      }

      @Override
      public void delete(Path target) throws IOException {
        FileWrites.ATOMIC.delete(target);
      }
    };
  }

  @Test
  void aFailedBackupMoveLeavesTheReviewAndPublishedAreaIntactAndCanBeRetried() throws Exception {
    var store = open();
    var checkpoint = store.createTentative(Optional.empty());
    write(site.resolve("floor.ae"), "# gold");
    var approved = store.pendingRestore();
    long number = store.nextNumber();
    var destination = store.savedVersions(number).getParent();
    var obstacle = destination.resolve("keep.txt");
    write(obstacle, "existing file");
    var siteBefore = tree(site);

    var failure = assertThrows(CheckpointStore.BackupFailed.class, () -> store.reject(approved));

    assertInstanceOf(FileSystemException.class, failure.getCause());
    assertEquals(siteBefore, tree(site));
    assertEquals(Optional.of(checkpoint), store.current());
    assertTrue(store.isTentative());
    assertEquals(approved, store.pendingRestore());
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
    assertEquals("existing file", Files.readString(obstacle));
    assertTrue(store.savedCheckpoints().isEmpty());
    assertFalse(
        Files.exists(store.directory().resolve("checkpoints").resolve(Long.toString(number))));

    long retry = store.nextNumber();
    assertTrue(retry > number);
    assertEquals(retry, store.reject(approved).backup());

    assertEquals(checkpoint.text("floor.ae"), read("floor.ae"));
    assertEquals("# gold", Files.readString(store.savedVersions(retry).resolve("floor.ae")));
    assertEquals("existing file", Files.readString(obstacle));
  }

  @Test
  void aCopySavedBeforeARestoreIsRecoveredAfterReopeningAndTheRecoveryIsItselfKept()
      throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "block floor {\n  material = \"gold\"\n}\n");
    write(site.resolve("plots/new.ae"), "block added {}\n");
    long gold = store.saveProposed(store.pending());
    store.restore();
    assertEquals("block floor {\n  box = [0, 0, 0]\n}\n", read("floor.ae"));
    assertFalse(Files.exists(site.resolve("plots/new.ae")));

    // A new window on the site finds the copy by its number.
    var reopened = open();
    assertEquals(List.of(gold), reopened.savedCheckpoints().stream().map(s -> s.id()).toList());
    var plan = reopened.pendingRecovery(gold);
    assertEquals(
        List.of("floor.ae", "plots/new.ae"), plan.plan().written().stream().sorted().toList());
    assertEquals(List.of(), plan.plan().deleted());

    write(site.resolve("floor.ae"), "block floor {\n  material = \"glass\"\n}\n");
    var stale = assertThrows(IOException.class, () -> reopened.recover(plan));
    assertTrue(stale.getMessage().contains("changed since you looked"), stale.getMessage());
    assertEquals("block floor {\n  material = \"glass\"\n}\n", read("floor.ae"));

    long before = reopened.recover(reopened.pendingRecovery(gold));
    assertEquals("block floor {\n  material = \"gold\"\n}\n", read("floor.ae"));
    assertEquals("block added {}\n", read("plots/new.ae"));
    assertTrue(before > gold);
    reopened.recover(reopened.pendingRecovery(before));
    assertEquals("block floor {\n  material = \"glass\"\n}\n", read("floor.ae"));
    assertFalse(Files.exists(site.resolve("plots/new.ae")), "a file the copy lacked is removed");
  }

  @Test
  void aRestoreForcesEachFileBeforeItsRenameAndEachFolderOnceAfter() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "edited\n");
    write(site.resolve("site.ae"), "edited\n");
    var restored = new AtomicReference<CheckpointStore.Restoration>();

    var order = DiskOrder.record(() -> restored.set(store.restore()));

    assertEquals(List.of("floor.ae", "site.ae"), restored.get().written());
    assertEquals(
        List.of("forced " + read("floor.ae"), "moved", "synced"),
        order.of(site.resolve("floor.ae")));
    assertEquals(
        List.of("forced " + read("site.ae"), "moved", "synced"), order.of(site.resolve("site.ae")));
    var siteFolder = site.toRealPath();
    assertEquals(
        List.of("moved", "moved", "synced"),
        order.steps().stream()
            .filter(step ->
                siteFolder.equals(step.path())
                    || (step.to() != null && siteFolder.equals(step.to().getParent())))
            .map(DiskOrder.Step::kind)
            .toList());
    assertEquals(List.of("forced", "moved", "synced"), kinds(order, store.directory()));
  }

  /// The steps that replaced the store's own record of its checkpoints.
  private static List<String> kinds(DiskOrder order, Path directory) throws IOException {
    var folder = directory.toRealPath();
    var state =
        order.steps().stream()
            .filter(step -> "moved".equals(step.kind()) && step.to().getParent().equals(folder))
            .findFirst()
            .orElseThrow();
    return order.of(state.to()).stream().map(step -> step.split(" ")[0]).toList();
  }

  /// The copy of the person's files that a restore saves first is on disk, with its folders and its
  /// name, before the restore is recorded and before any site file is replaced.
  @Test
  void theCopySavedBeforeARestoreIsForcedBeforeTheRestoreIsRecorded() throws Exception {
    var store = open();
    store.createTentative(Optional.empty());
    write(site.resolve("floor.ae"), "# gold");
    write(site.resolve("plots/east.ae"), "# silver");
    var approved = store.pendingRestore();
    var rejected = new AtomicReference<CheckpointStore.BackedUpRestore>();

    var order = DiskOrder.record(() -> rejected.set(store.reject(approved)));

    var steps = order.steps();
    var saved = store.savedVersions(rejected.get().backup()).getParent().toRealPath();
    int published = indexOf(steps, step -> "moved".equals(step.kind()) && saved.equals(step.to()));
    var staged = steps.get(published).path();
    var forcedFiles = new java.util.TreeSet<String>();
    var forcedFolders = new java.util.TreeSet<String>();
    for (var step : steps.subList(0, published)) {
      if (!step.path().startsWith(staged)) continue;
      var relative = staged.relativize(step.path()).toString();
      if ("forced".equals(step.kind())) forcedFiles.add(relative);
      if ("synced".equals(step.kind())) forcedFolders.add(relative);
    }
    var files = new java.util.TreeSet<String>();
    var folders = new java.util.TreeSet<String>();
    try (Stream<Path> walk = Files.walk(saved)) {
      for (var path : walk.toList()) {
        var relative = saved.relativize(path).toString();
        if (Files.isDirectory(path)) folders.add(relative);
        else if (!relative.equals("manifest.json")) files.add(relative);
      }
    }
    files.removeAll(forcedFiles);
    assertEquals(new java.util.TreeSet<String>(), files, "copies not forced before publishing");
    assertEquals(folders, forcedFolders, "folders forced before publishing");
    int named =
        indexOf(
            steps,
            step -> "synced".equals(step.kind()) && saved.getParent().equals(step.path()),
            published);
    var record = store.directory().toRealPath().resolve("restore.json");
    int recorded = indexOf(steps, step -> "moved".equals(step.kind()) && record.equals(step.to()));
    var siteFolder = site.toRealPath();
    int replaced =
        indexOf(steps, step -> "moved".equals(step.kind()) && step.to().startsWith(siteFolder), 0);
    assertTrue(named < recorded, "the saved copy is named on disk before the restore record");
    assertTrue(recorded < replaced, "the restore record precedes the first site replacement");
  }

  private static int indexOf(
      List<DiskOrder.Step> steps, java.util.function.Predicate<DiskOrder.Step> match) {
    return indexOf(steps, match, 0);
  }

  private static int indexOf(
      List<DiskOrder.Step> steps, java.util.function.Predicate<DiskOrder.Step> match, int from) {
    for (int i = from; i < steps.size(); i++) if (match.test(steps.get(i))) return i;
    throw new AssertionError("No such step in " + steps);
  }

  /// A folder that cannot be forced after its renames does not leave a restore unfinished.
  @Test
  void aRestoreWhoseFoldersCannotBeForcedFinishesAndClearsItsRecord() throws Exception {
    var store = open();
    var checkpoint = store.create(Optional.empty());
    write(site.resolve("floor.ae"), "edited\n");
    var restored = new AtomicReference<CheckpointStore.Restoration>();

    DiskOrder.failingFolders(
        new IOException("Invalid argument"), () -> restored.set(store.restore()));

    assertEquals(List.of("floor.ae"), restored.get().written());
    assertEquals(checkpoint.text("floor.ae"), read("floor.ae"));
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
  }

  /// Contents that cannot be forced stop the restore before the file is replaced.
  @Test
  void aRestoreWhoseContentsCannotBeForcedReplacesNothing() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "edited\n");

    DiskOrder.failingFiles(
        new IOException("Input/output error"),
        () -> assertThrows(IOException.class, store::restore));

    assertEquals("edited\n", read("floor.ae"));
  }

  /// Once the agent edits the site, a turn checkpoint holds the only copy of the earlier files, so
  /// its copies and folders are on disk before the store names it.
  @Test
  void aTurnCheckpointIsForcedBeforeTheStoreNamesIt() throws Exception {
    var store = open();
    var taken = new AtomicReference<Checkpoint>();

    var order = DiskOrder.record(() -> taken.set(store.createTentative(Optional.empty())));

    var steps = order.steps();
    var checkpoint = taken.get().directory().toRealPath();
    var state = store.directory().toRealPath().resolve("state.json");
    int named = indexOf(steps, step -> "moved".equals(step.kind()) && state.equals(step.to()));
    var forcedFiles = new java.util.TreeSet<String>();
    var forcedFolders = new java.util.TreeSet<String>();
    for (var step : steps.subList(0, named)) {
      if (!step.path().startsWith(checkpoint)) continue;
      var relative = checkpoint.relativize(step.path()).toString();
      if ("forced".equals(step.kind())) forcedFiles.add(relative);
      if ("synced".equals(step.kind())) forcedFolders.add(relative);
    }
    var files = new java.util.TreeSet<String>();
    var folders = new java.util.TreeSet<String>();
    try (Stream<Path> walk = Files.walk(checkpoint)) {
      for (var path : walk.toList()) {
        var relative = checkpoint.relativize(path).toString();
        if (Files.isDirectory(path)) folders.add(relative);
        else files.add(relative);
      }
    }
    files.removeAll(forcedFiles);
    assertEquals(new java.util.TreeSet<String>(), files, "copies not forced before naming");
    assertEquals(folders, forcedFolders, "folders forced before naming");
    indexOf(
        steps.subList(0, named),
        step -> "synced".equals(step.kind()) && checkpoint.getParent().equals(step.path()));
  }

  @Test
  void aConvertedFolderGetsNoCheckpointNoRestoreAndNoSavedKit() throws Exception {
    var store = open();
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "block floor {\n  box = [1, 1, 1]\n}\n");
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    for (Executable writing :
        List.<Executable>of(
            () -> store.create(Optional.empty()),
            store::restore,
            () -> SavedKits.write(site, "walls", List.of())))
      assertEquals(NewerWorld.SENTENCE, assertThrows(IOException.class, writing).getMessage());

    assertEquals(before, TreeSnapshot.of(site), "world.ae stays and no old file comes back");
  }

  // Plant: a restore that asks once writes every file into a folder converted under it.
  @Test
  void aRestoreStopsAtAConversionAndNamesWhatItHadRestored() throws Exception {
    var store =
        CheckpointStore.open(
            cache, site, afterWriting("floor.ae", () -> ConvertedWorld.convert(site)));
    write(site.resolve("floor.ae"), "# saved floor");
    write(site.resolve("plots/east.ae"), "# saved east");
    store.create(Optional.empty());
    write(site.resolve("floor.ae"), "# changed floor");
    write(site.resolve("plots/east.ae"), "# changed east");

    var stopped = assertThrows(RestoreInterrupted.class, store::restore);

    assertEquals("# saved floor", read("floor.ae"));
    assertEquals("# changed east", read("plots/east.ae"));
    var said = RestoreSummary.stopped(stopped);
    assertTrue(said.startsWith("Restore stopped part way. Studio had restored floor.ae."), said);
    assertTrue(said.endsWith(" " + NewerWorld.ADVICE), said);
    assertFalse(said.contains("Reopen the site"), said);
    assertFalse(NewerWorld.words(said, null).again());
  }

  @Test
  void anInterruptedRestoreIsNotFinishedIntoAConvertedFolder() throws Exception {
    var store = CheckpointStore.open(cache, site, failingAfter(1, Integer.MAX_VALUE));
    write(site.resolve("gate.ae"), "# saved gate");
    write(site.resolve("rail.ae"), "# saved rail");
    store.create(Optional.empty());
    write(site.resolve("gate.ae"), "# changed gate");
    write(site.resolve("rail.ae"), "# changed rail");
    assertThrows(IOException.class, store::restore);
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    var refused = assertThrows(IOException.class, this::open);

    assertTrue(NewerWorld.stopped(refused), refused.toString());
    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void aReviewIsNotReplayedIntoAConvertedFolderAndLeavesNoRestoreToFinish() throws Exception {
    var store = open();
    write(site.resolve("gate.ae"), "# saved gate");
    store.create(Optional.empty());
    write(site.resolve("gate.ae"), "# kept gate");
    store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of("gate.ae"));
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    var refused = assertThrows(IOException.class, () -> store.replayReview(replay, false, null));

    assertEquals(NewerWorld.SENTENCE, refused.getMessage());
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
    assertEquals(before, TreeSnapshot.of(site));
  }
}
