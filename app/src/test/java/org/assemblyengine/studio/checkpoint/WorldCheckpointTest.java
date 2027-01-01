package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorldCheckpointTest {
  private static final String STORE = ".ae-world/studio/bay/test.module/private";
  private static final String FILE = STORE + "/nested/state.ae";
  private static final String NEW = STORE + "/new/file.bin";
  private static final String OTHER = ".ae-world/studio/east/test.module/private";

  @TempDir Path temp;
  private Path site;
  private WorldFormat world;

  @BeforeEach
  void prepare() throws IOException {
    site = Files.createDirectory(temp.resolve("site")).toRealPath();
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write("bay/front.ae", "{}");
    world = WorldFormat.read(site, "hall", "bay");
  }

  private Path write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text);
  }

  private CheckpointStore open() throws IOException {
    return CheckpointStore.open(temp.resolve("cache"), world, FileWrites.ATOMIC);
  }

  /// A second undo stopped after any of its changes is finished by the next start.
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void anInterruptedSecondUndoIsFinishedOnTheNextStart(int changes) throws IOException {
    var left = new AtomicInteger();
    var store =
        CheckpointStore.open(
            temp.resolve("cache"),
            world,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                FileWrites.ATOMIC.put(source, target);
                if (left.decrementAndGet() == 0) throw new AssertionError("stopped");
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
                if (left.decrementAndGet() == 0) throw new AssertionError("stopped");
              }
            });
    store.create(Optional.empty());
    var design = write("bay/extra.ae", "offered");
    var kit = write("bay/data/kits/sample.aekit", "offered");
    store.accept(Optional.empty());
    var first = store.retainAcceptance(List.of());
    store.create(Optional.empty());
    var solved = write("bay/data/solved/front.shape", "solved");
    var table = write(".ae-world/bindings/bay.json", "{}");
    var paths = List.of(".ae-world/bindings/bay.json", "bay/data/solved/front.shape");
    store.accept(Optional.empty(), paths);
    store.replayDecision(store.retainAcceptance(paths), false);
    assertFalse(Files.exists(solved));
    assertFalse(Files.exists(table));
    left.set(changes);
    assertThrows(AssertionError.class, () -> store.replayDecision(first, false));

    assertTrue(open().recovered().isPresent());
    assertFalse(Files.exists(design));
    assertFalse(Files.exists(kit));
    assertEquals("{}", Files.readString(site.resolve("bay/front.ae")));
  }

  @Test
  void restoreAndRecoverOnlyTheDeclaredSubtreeEvenAfterRegistrationsChange() throws IOException {
    var store = open();
    store.setStorePaths(List.of(STORE, "bay/data/stores/test.module"));
    var bytes = new byte[] {(byte) 0xff, 0, 1};
    var file = Files.write(write(FILE, ""), bytes);
    var deleted = write(STORE + "/missing.bin", "original");
    write("bay/data/stores/test.module/output", "data");
    var outside =
        List.of(
            OTHER + "/state.bin",
            ".ae-world/studio/bay/other/state.bin",
            ".ae-world/studio/bay/test.module/neighbor.bin",
            STORE + "-other/file.bin",
            ".ae-world/jobs/one/state.bin",
            ".ae-world/history/entries/one/receipt.json");
    for (var path : outside) write(path, "before");
    var before = store.create(Optional.empty());
    assertEquals(List.of(STORE), before.storePaths());
    assertEquals(List.of(STORE + "/missing.bin", FILE), before.storeFiles());
    assertEquals(List.of("bay/data/stores/test.module/output"), before.dataFiles());
    assertEquals(List.of("bay/front.ae"), before.designFiles());

    var reopened = open();
    assertEquals(before, reopened.current().orElseThrow());
    reopened.setStorePaths(List.of(".ae-world/studio/bay/other"));
    Files.writeString(file, "changed");
    Files.delete(deleted);
    write(NEW, "added");
    for (var path : outside) write(path, "after");
    assertEquals(3, reopened.changes().size());
    assertTrue(reopened.changes().stream().allMatch(FileChange::data));
    var restored = reopened.reject(reopened.pendingRestore());
    assertArrayEquals(bytes, Files.readAllBytes(file));
    assertEquals("original", Files.readString(deleted));
    assertFalse(Files.exists(site.resolve(STORE + "/new")));
    for (var path : outside) assertEquals("after", Files.readString(site.resolve(path)));

    var again = open();
    again.recover(again.pendingRecovery(restored.backup()));
    assertEquals("changed", Files.readString(file));
    assertFalse(Files.exists(deleted));
    assertEquals("added", Files.readString(site.resolve(NEW)));
  }

  @Test
  void undoKeepsAnUnreviewedSiblingWithAStudioTemporaryName() throws IOException {
    var store = open();
    store.setStorePaths(List.of(STORE));
    var file = write(FILE, "before");
    store.create(Optional.empty());
    write(FILE, "after");
    store.accept(Optional.empty());
    var accepted = store.retainAcceptance(List.of());
    var sibling = write(STORE + "/nested/.studio-restore-notes.tmp", "module notes");

    store.replayDecision(accepted, false);
    assertEquals("before", Files.readString(file));
    assertEquals("module notes", Files.readString(sibling));
  }

  @Test
  void interruptionResumesWithTheManifestBeforeAnyModulesRegister() throws IOException {
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            if (target.endsWith("state.ae")) throw new AssertionError("interrupted");
            FileWrites.ATOMIC.put(source, target);
          }

          @Override
          public void delete(Path target) throws IOException {
            FileWrites.ATOMIC.delete(target);
          }
        };
    var store = CheckpointStore.open(temp.resolve("cache"), world, writes);
    store.setStorePaths(List.of(STORE));
    var file = write(FILE, "before");
    store.create(Optional.empty());
    write(FILE, "after");
    var design = write("bay/front.ae", "after");
    write(NEW, "added");
    assertThrows(AssertionError.class, store::restore);
    assertEquals("after", Files.readString(file));
    assertEquals("{}", Files.readString(design));
    var reopened = open();
    assertTrue(reopened.recovered().isPresent());
    assertEquals("before", Files.readString(file));
    assertEquals("{}", Files.readString(design));
    assertFalse(Files.exists(site.resolve(NEW)));
  }

  @Test
  void registrationsAndManifestsCannotClaimOtherAssembliesOrManagedFolders() throws IOException {
    var store = open();
    store.setStorePaths(List.of(STORE));
    write(FILE, "before");
    var manifest = store.create(Optional.empty()).directory().resolve("manifest.json");
    var original = Files.readString(manifest);
    for (var invalid :
        List.of(
            OTHER,
            "east/data/stores/test.module",
            ".ae-world/studio/bay",
            ".ae-world/studio/bay/libraries",
            ".ae-world/studio/bay/jobs",
            ".ae-world/history",
            STORE + "/../neighbor",
            STORE + "/")) {
      assertThrows(IllegalArgumentException.class, () -> store.setStorePaths(List.of(invalid)));
      Files.writeString(manifest, original.replace(STORE, invalid));
      assertThrows(IOException.class, this::open);
    }
    Files.writeString(manifest, original.replace(FILE, OTHER + "/state.ae"));
    assertThrows(IOException.class, this::open);
    Files.writeString(manifest, original.replace(FILE, STORE + "-other/state.ae"));
    assertThrows(IOException.class, this::open);
  }

  @Test
  void linksStopCaptureAndRestoreBeforeAnyFileChanges() throws IOException {
    var store = open();
    store.setStorePaths(List.of(STORE));
    var file = write(FILE, "before");
    store.create(Optional.empty());
    var outside = write(OTHER + "/state.ae", "outside");
    var design = write("bay/front.ae", "changed");
    Files.delete(file);
    Files.createSymbolicLink(file, outside);
    assertThrows(IOException.class, () -> store.accept(Optional.empty()));
    assertThrows(IOException.class, store::restore);
    assertEquals("outside", Files.readString(outside));
    assertEquals("changed", Files.readString(design));
  }
}
