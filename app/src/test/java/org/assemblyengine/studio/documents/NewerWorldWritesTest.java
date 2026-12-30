package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.FileEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What Studio does with each way of writing a document once another program has converted the open
/// site into a newer version's form.
final class NewerWorldWritesTest {
  private static final String SITE = "site hall {\n}\n";
  private static final String DESIGN = "road a {\n}\n";

  @TempDir Path directory;
  private Path site;

  @BeforeEach
  void setUp() throws IOException {
    site = directory.toRealPath();
    Files.writeString(site.resolve("site.ae"), SITE);
    Files.writeString(site.resolve("roads.ae"), DESIGN);
  }

  @Test
  void anOpenDocumentIsNeitherSavedNorWrittenOverTheDisk() throws IOException {
    var siteFile = StudioDocument.openInSite(site, Path.of("site.ae"));
    var roads = StudioDocument.openInSite(site, Path.of("roads.ae"));
    Files.writeString(site.resolve("roads.ae"), "road b {\n}\n");
    roads.setText("road mine {\n}\n");
    var conflict = roads.trySave().orElseThrow();
    siteFile.setText("site mine {\n}\n");
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    assertThrows(NewerWorld.Refused.class, siteFile::save);
    assertThrows(NewerWorld.Refused.class, siteFile::trySave);
    assertThrows(NewerWorld.Refused.class, () -> roads.tryOverwrite(conflict));
    assertThrows(NewerWorld.Refused.class, siteFile::trySaveRemakingFolder);

    assertEquals(before, TreeSnapshot.of(site));
    assertEquals("site mine {\n}\n", siteFile.text(), "the unsaved text stays to copy");
  }

  @Test
  void noNewDesignFileOrKitIsMadeAndAnOlderOneIsNotTakenAway() throws IOException {
    var made = NewDesignFile.create(site, Path.of("extra/more.ae"), "");
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    assertThrows(
        NewerWorld.Refused.class, () -> NewDesignFile.create(site, Path.of("walls.ae"), DESIGN));
    made.remove();

    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void anEditFromTheEngineOrAModuleIsRefusedWhole() throws IOException {
    var open = new HashMap<Path, WorkspaceEditApplierTest.Buffer>();
    open.put(Path.of("site.ae"), new WorkspaceEditApplierTest.Buffer(SITE, 3));
    var applier = new WorkspaceEditApplier(site, file -> Optional.ofNullable(open.get(file)));
    var closed = edit("roads.ae", null, new TextEdit(at(0, 5, 6), "b"));
    var buffered = edit("site.ae", 3L, new TextEdit(at(0, 5, 9), "shed"));
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    for (var change : List.of(closed, buffered)) {
      var refused =
          assertInstanceOf(
              WorkspaceEditApplier.Refused.class,
              applier.apply(new WorkspaceEdit(List.of(change))));
      assertEquals(NewerWorld.SENTENCE, refused.message());
    }

    assertEquals(before, TreeSnapshot.of(site));
    assertEquals(SITE, open.get(Path.of("site.ae")).text(), "an open tab is not edited either");
  }

  @Test
  void anEditOfSeveralFilesConvertedPartwayNamesWhatIsLeftChanged() throws IOException {
    Files.writeString(site.resolve("walls.ae"), DESIGN);
    var roads = step("roads.ae", () -> {});
    var walls = step("walls.ae", () -> ConvertedWorld.convert(site));

    var refused = EditTransaction.run(List.of(roads, walls), true).refusal().orElseThrow();

    assertEquals("road b {\n}\n", Files.readString(site.resolve("roads.ae")));
    var said = NewerWorld.words(refused.message(), null);
    assertEquals(
        "Studio couldn’t apply the edit to walls.ae. Studio couldn’t restore roads.ae."
            + " Check those files before trying again. "
            + NewerWorld.ADVICE,
        said.headline());
    assertNull(said.reason());
    assertFalse(said.again());
  }

  @Test
  void anAbandonedFileIsStillTakenBackWhateverItIsCalled() throws IOException {
    var made = NewDesignFile.create(site, Path.of("extra/assembly.ae"), "");

    made.remove();

    assertFalse(Files.exists(site.resolve("extra")));
  }

  private interface First {
    void run() throws IOException;
  }

  /// A step that changes `name` from [#DESIGN], after doing `first`. Its change is not put back in
  /// a converted world, as the real writes' are not.
  private EditTransaction.Write step(String name, First first) {
    return new EditTransaction.Write() {
      private final LocalDocumentWrite write = new LocalDocumentWrite(site, Path.of(name));

      @Override
      public void apply(EditTransaction.DiskWrites diskWrites) throws IOException {
        first.run();
        write.write(DESIGN, "road b {\n}\n", diskWrites);
      }

      @Override
      public void revert(EditTransaction.DiskWrites diskWrites) throws IOException {
        write.write("road b {\n}\n", DESIGN, diskWrites);
      }

      @Override
      public String name() {
        return name;
      }
    };
  }

  @Test
  void anAppliedEditIsNotUndoneIntoIt() throws IOException {
    var applier = new WorkspaceEditApplier(site, file -> Optional.empty());
    var applied =
        assertInstanceOf(
            WorkspaceEditApplier.Applied.class,
            applier.apply(
                new WorkspaceEdit(
                    List.of(edit("roads.ae", null, new TextEdit(at(0, 5, 6), "b"))))));
    ConvertedWorld.convert(site);
    // A conversion also moves design files, which must not be reported as a change on disk.
    Files.move(site.resolve("roads.ae"), site.resolve("hall/roads.ae"));
    var before = TreeSnapshot.of(site);

    assertEquals(Optional.of(NewerWorld.SENTENCE), applied.undo());

    assertEquals(before, TreeSnapshot.of(site));
  }

  private static Range at(int line, int from, int to) {
    return new Range(new Position(line, from), new Position(line, to));
  }

  private FileEdit edit(String file, Long version, TextEdit... edits) {
    return new FileEdit(site.resolve(file).toUri().toString(), version, List.of(edits));
  }

  @Test
  void anEditWhoseFileWasMovedIsNotSavedForReview() throws IOException {
    var applier = new WorkspaceEditApplier(site, file -> Optional.empty());
    var change = edit("roads.ae", null, new TextEdit(at(0, 5, 6), "b"));
    ConvertedWorld.convert(site);
    Files.move(site.resolve("roads.ae"), site.resolve("hall/roads.ae"));
    var before = TreeSnapshot.of(site);

    var draft = applier.saveDraft(new WorkspaceEdit(List.of(change)), () -> true);

    assertEquals(NewerWorld.SENTENCE, draft.refusal().orElseThrow().message());
    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void aReviewedFileIsNeitherAddedNorDeleted() throws IOException {
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);
    var writes = new EditTransaction.DiskWrites();
    var removal = new LocalDocumentWrite(site, Path.of("roads.ae"));
    var addition = new LocalDocumentWrite(site, Path.of("extra/new.ae"));

    assertThrows(NewerWorld.Refused.class, () -> removal.write(DESIGN, null, writes));
    assertThrows(NewerWorld.Refused.class, () -> addition.write(null, DESIGN, writes));

    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void aFolderMadeForANewFileStaysOnceTheSiteIsConverted() throws IOException {
    var writes = new EditTransaction.DiskWrites();
    var addition = new LocalDocumentWrite(site, Path.of("extra/new.ae"));
    addition.write(null, DESIGN, writes);
    ConvertedWorld.convert(site);
    Files.delete(site.resolve("extra/new.ae"));

    addition.removeMade(writes);

    assertTrue(Files.isDirectory(site.resolve("extra")));
  }

  /// The folder can be converted between a caller's own check and the write.
  @Test
  void aWriteThatMeetsTheConversionSaysSoAndNothingElse() {
    var step =
        new EditTransaction.Write() {
          @Override
          public void apply(EditTransaction.DiskWrites writes) throws IOException {
            NewerWorld.requireOlderForm(ConvertedWorld.convert(site));
          }

          @Override
          public void revert(EditTransaction.DiskWrites writes) {}

          @Override
          public String name() {
            return "roads.ae";
          }
        };

    var result = EditTransaction.run(List.of(step), true);

    assertEquals(NewerWorld.SENTENCE, result.refusal().orElseThrow().message());
  }
}
