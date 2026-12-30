package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Applied;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Outcome;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.FileEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceEditApplierTest {
  private static final String LIBRARY = "cd".repeat(32);

  @TempDir Path directory;

  private Path site;
  private final Map<Path, Buffer> open = new HashMap<>();
  private WorkspaceEditApplier applier;

  /// An editor buffer that holds text and a version, and fails a replace when told to.
  static final class Buffer implements WorkspaceEditApplier.RemovableBuffer {
    String text;
    long version;
    boolean editable = true;
    boolean failReplace;
    boolean closed;
    int replaces;

    Buffer(String text, long version) {
      this.text = text;
      this.version = version;
    }

    @Override
    public String text() {
      return closed ? null : text;
    }

    @Override
    public OptionalLong version() {
      return OptionalLong.of(version);
    }

    @Override
    public boolean editable() {
      return editable;
    }

    @Override
    public boolean replace(String expected, String replacement) {
      if (failReplace || closed || !text.equals(expected)) return false;
      text = replacement;
      replaces++;
      return true;
    }

    @Override
    public boolean detach(String expected) {
      if (closed || !editable || !text.equals(expected)) return false;
      closed = true;
      return true;
    }

    @Override
    public boolean restore() {
      if (!closed) return false;
      closed = false;
      return true;
    }

    @Override
    public boolean detached() {
      return closed;
    }
  }

  @BeforeEach
  void setUp() throws IOException {
    site = directory.toRealPath();
    applier = new WorkspaceEditApplier(site, file -> Optional.ofNullable(open.get(file)));
  }

  private String uri(String relative) {
    return site.resolve(relative).toUri().toString();
  }

  private static TextEdit replacing(int line, int from, int to, String text) {
    return new TextEdit(new Range(new Position(line, from), new Position(line, to)), text);
  }

  private FileEdit edit(String file, Long version, TextEdit... edits) {
    return new FileEdit(uri(file), version, List.of(edits));
  }

  private static WorkspaceEdit of(WorkspaceEdit.Change... changes) {
    return new WorkspaceEdit(List.of(changes));
  }

  private void write(String relative, String text) throws IOException {
    var file = site.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private String read(String relative) throws IOException {
    return Files.readString(site.resolve(relative));
  }

  private Applied applied(Outcome outcome) {
    return assertInstanceOf(Applied.class, outcome, () -> String.valueOf(outcome));
  }

  private String refused(Outcome outcome) {
    return assertInstanceOf(Refused.class, outcome, () -> String.valueOf(outcome)).message();
  }

  @Test
  void editsOpenAndClosedFilesInOneApply() throws IOException {
    write("a.ae", "alpha\nbeta\n");
    write("b.ae", "one\ntwo\n");
    open.put(Path.of("b.ae"), new Buffer("one\ntwo\n", 4));

    var outcome =
        applier.apply(
            of(
                edit("a.ae", null, replacing(1, 0, 4, "BETA")),
                edit("b.ae", 4L, replacing(0, 0, 3, "ONE"), replacing(1, 1, 3, "WO"))));

    var result = applied(outcome);
    assertEquals(List.of(Path.of("a.ae"), Path.of("b.ae")), result.files());
    assertEquals(List.of(Path.of("a.ae")), result.diskWrites());
    assertEquals("alpha\nBETA\n", read("a.ae"));
    assertEquals("ONE\ntWO\n", open.get(Path.of("b.ae")).text);
    assertEquals("one\ntwo\n", read("b.ae"), "an open file is left unsaved in its editor");
  }

  @Test
  void creatingAndReplayingAFileReportsItsAddedAndRemovedDirectories() {
    var file = Path.of("parts/north/piece.ae");
    var result =
        applied(
            applier.apply(
                of(
                    new WorkspaceEdit.LocalFile(
                        uri(file.toString()), null, null, null, "piece {}\n"))));
    var paths = List.of(Path.of("parts"), Path.of("parts/north"), file);
    assertEquals(paths, result.diskWrites());

    var undo = result.replay(false, "Create piece");
    assertTrue(undo.refusal().isEmpty());
    assertEquals(paths.reversed(), undo.diskWrites());
    assertFalse(Files.exists(site.resolve("parts")));

    var redo = result.replay(true, "Create piece");
    assertTrue(redo.refusal().isEmpty());
    assertEquals(paths, redo.diskWrites());
    assertTrue(Files.exists(site.resolve(file)));
  }

  @Test
  void replayReportsWhereTheEditLandsNow() throws IOException {
    var file = Path.of("a.ae");
    write("a.ae", "alpha\n");
    var result = applied(applier.apply(of(edit("a.ae", null, replacing(0, 0, 5, "beta")))));
    assertEquals(List.of(file), result.diskWrites());
    open.put(file, new Buffer("beta\n", 1));

    var undo = result.replay(false, "Edit design");
    assertTrue(undo.refusal().isEmpty());
    assertTrue(undo.diskWrites().isEmpty());
    assertEquals("alpha\n", open.get(file).text);
    assertEquals("beta\n", read("a.ae"));
  }

  @Test
  void positionsAreUtf16AndAnEditInsideASurrogatePairIsRefused() throws IOException {
    write("a.ae", "x😀y\n");

    refused(applier.apply(of(edit("a.ae", null, replacing(0, 2, 2, "!")))));
    assertEquals("x😀y\n", read("a.ae"));

    applied(applier.apply(of(edit("a.ae", null, replacing(0, 3, 4, "Y")))));
    assertEquals("x😀Y\n", read("a.ae"));
  }

  /// The engine ends a line at a line feed, a carriage return or the pair, and counts an edit's
  /// lines so.
  @Test
  void aLoneCarriageReturnEndsALineAsTheEngineCountsIt() throws IOException {
    write("old.ae", "one\rtwo\rthree\r");
    write("mixed.ae", "one\r\ntwo\rthree\nfour");

    applied(
        applier.apply(
            of(
                edit("old.ae", null, replacing(2, 0, 5, "THREE")),
                edit("mixed.ae", null, replacing(2, 0, 5, "3"), replacing(3, 0, 4, "4")))));

    assertEquals("one\rtwo\rTHREE\r", read("old.ae"));
    assertEquals("one\r\ntwo\r3\n4", read("mixed.ae"));
    refused(applier.apply(of(edit("old.ae", null, replacing(1, 0, 4, "past the line")))));
  }

  @Test
  void overlappingEditsAndRangesOutsideTheTextAreRefused() throws IOException {
    write("a.ae", "abcdef\n");

    assertTrue(
        refused(
                applier.apply(
                    of(edit("a.ae", null, replacing(0, 0, 4, "x"), replacing(0, 2, 5, "y")))))
            .contains("overlap"));
    assertTrue(
        refused(applier.apply(of(edit("a.ae", null, replacing(0, 0, 99, "x")))))
            .contains("does not fit"));
    assertTrue(
        refused(applier.apply(of(edit("a.ae", null, replacing(7, 0, 0, "x")))))
            .contains("does not fit"));
    assertEquals("abcdef\n", read("a.ae"));
  }

  // Plant: skipping the entry instead of refusing it leaves a.ae edited.
  @Test
  void aChangeStudioCannotApplyRefusesTheWholeEditByName() throws IOException {
    write("a.ae", "closed\n");
    var edit =
        of(
            edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
            new WorkspaceEdit.Unsupported("designFile", uri("b.ae")));

    var message = refused(applier.apply(edit));

    assertEquals(
        "Studio can’t accept design file changes (designFile: b.ae) yet, so it refused the whole"
            + " result. No files changed.",
        message);
    assertEquals("closed\n", read("a.ae"));
  }

  @Test
  void aBindingTableRefusesEvenAnEarlierTextEdit() throws IOException {
    write("a.ae", "closed\n");
    var edit =
        of(
            edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
            new WorkspaceEdit.SolutionBindings(
                uri("bindings.json"), uri("bay.json"), null, "sha256:" + "a".repeat(64)));
    refused(applier.apply(edit));
    assertEquals("closed\n", read("a.ae"));
  }

  @Test
  void aStaleOpenTabRefusesTheWholeEdit() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    var buffer = new Buffer("open\n", 5);
    open.put(Path.of("b.ae"), buffer);
    var edit =
        of(
            edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
            edit("b.ae", 4L, replacing(0, 0, 4, "OPEN")));

    var message = refused(applier.apply(edit));

    assertTrue(message.contains("changed after the edit was made"), message);
    assertEquals("closed\n", read("a.ae"));
    assertEquals("open\n", buffer.text);
    assertEquals(0, buffer.replaces);
  }

  @Test
  void theVersionMustMatchWhetherTheFileIsOpenOrNot() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    open.put(Path.of("b.ae"), new Buffer("open\n", 5));

    assertTrue(
        refused(applier.apply(of(edit("b.ae", null, replacing(0, 0, 4, "x")))))
            .contains("is open, but the edit was made for the text on disk"));
    assertTrue(
        refused(applier.apply(of(edit("a.ae", 2L, replacing(0, 0, 1, "x")))))
            .contains("no longer open"));
    assertEquals("closed\n", read("a.ae"));
  }

  @Test
  void aBufferThatCannotBeEditedOrHasChangedUnderTheEditRefusesIt() throws IOException {
    write("b.ae", "open\n");
    var buffer = new Buffer("other\n", 5);
    open.put(Path.of("b.ae"), buffer);
    buffer.editable = false;
    assertTrue(
        refused(applier.apply(of(edit("b.ae", 5L, replacing(0, 0, 4, "x")))))
            .contains("another file operation"));
    buffer.editable = true;
    buffer.closed = true;
    assertTrue(
        refused(applier.apply(of(edit("b.ae", 5L, replacing(0, 0, 4, "x")))))
            .contains("was closed"));
  }

  @Test
  void aFileInALockedLibraryRefusesTheWholeEdit() throws IOException {
    write("a.ae", "site\n");
    write(".ae/libraries/" + LIBRARY + "/lib.ae", "lib\n");
    write(
        "ae.lock", "{\"components\":{},\"libraries\":{\"acme.parts\":\"sha256:" + LIBRARY + "\"}}");

    var message =
        refused(
            applier.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 4, "SITE")),
                    edit(
                        ".ae/libraries/" + LIBRARY + "/lib.ae", null, replacing(0, 0, 3, "LIB")))));

    assertTrue(message.contains("locked library acme.parts"), message);
    assertEquals("site\n", read("a.ae"));
    assertEquals("lib\n", read(".ae/libraries/" + LIBRARY + "/lib.ae"));
  }

  @Test
  void aLibraryFolderTheLockDoesNotNameIsStillRefused() throws IOException {
    write(".ae/libraries/" + LIBRARY + "/lib.ae", "lib\n");

    assertTrue(
        refused(
                applier.apply(
                    of(
                        edit(
                            ".ae/libraries/" + LIBRARY + "/lib.ae",
                            null,
                            replacing(0, 0, 3, "x")))))
            .contains("under .ae/libraries"));
    assertEquals("lib\n", read(".ae/libraries/" + LIBRARY + "/lib.ae"));
  }

  @Test
  void aFileOutsideTheSiteOrNotAFileUriIsRefused() throws IOException {
    var outside = Files.createTempFile("outside", ".ae");
    try {
      Files.writeString(outside, "x\n");
      var edit = new FileEdit(outside.toUri().toString(), null, List.of(replacing(0, 0, 1, "y")));
      assertTrue(refused(applier.apply(of(edit))).contains("not inside the site"));
      assertEquals("x\n", Files.readString(outside));
    } finally {
      Files.deleteIfExists(outside);
    }
    var uri = "https://example.test/a.ae";
    var rejected =
        assertInstanceOf(
            WorkspaceEditApplier.Refused.class,
            applier.apply(of(new FileEdit(uri, null, List.of(replacing(0, 0, 0, "y"))))));
    assertFalse(rejected.message().contains(uri));
    assertEquals(uri, rejected.details());
    assertTrue(
        refused(applier.apply(of(edit("missing.ae", null, replacing(0, 0, 0, "y")))))
            .contains("missing.ae"));
  }

  @Test
  void aFailurePartwayPutsBackTheStepsAlreadyMade() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    var buffer = new Buffer("open\n", 1);
    buffer.failReplace = true;
    open.put(Path.of("b.ae"), buffer);

    var message =
        refused(
            applier.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
                    edit("b.ae", 1L, replacing(0, 0, 4, "OPEN")))));

    assertTrue(message.contains("b.ae"), message);
    assertEquals("closed\n", read("a.ae"));
    assertEquals("open\n", buffer.text);
  }

  @Test
  void aClosedFileChangedOnDiskAfterItWasReadFailsAndRollsBack() throws IOException {
    write("a.ae", "first\n");
    write("b.ae", "second\n");
    write("c.ae", "third\n");
    // Looking up c.ae happens after b.ae was read and before anything is written, so b.ae changes
    // under the applier and its save finds the disk is not what was read.
    var racing =
        new WorkspaceEditApplier(
            site,
            file -> {
              if (file.equals(Path.of("c.ae"))) {
                try {
                  write("b.ae", "someone else\n");
                } catch (IOException e) {
                  throw new IllegalStateException(e);
                }
              }
              return Optional.empty();
            });

    var message =
        refused(
            racing.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 5, "FIRST")),
                    edit("b.ae", null, replacing(0, 0, 6, "SECOND")),
                    edit("c.ae", null, replacing(0, 0, 5, "THIRD")))));

    assertTrue(message.contains("b.ae"), message);
    assertEquals("first\n", read("a.ae"), "the file already written is put back");
    assertEquals("someone else\n", read("b.ae"));
    assertEquals("third\n", read("c.ae"));
  }

  @Test
  void oneUndoRevertsEveryFile() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    var buffer = new Buffer("open\n", 7);
    open.put(Path.of("b.ae"), buffer);

    var result =
        applied(
            applier.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
                    edit("b.ae", 7L, replacing(0, 0, 4, "OPEN")))));
    assertEquals("CLOSED\n", read("a.ae"));
    assertEquals("OPEN\n", buffer.text);

    assertEquals(Optional.empty(), result.undo());

    assertEquals("closed\n", read("a.ae"));
    assertEquals("open\n", buffer.text);
    assertFalse(Files.exists(site.resolve("data")));
    assertTrue(result.undo().orElseThrow().contains("undone already"));
  }

  @Test
  void anUndoIsRefusedWholeWhenAFileChangedSinceTheEdit() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    var buffer = new Buffer("open\n", 7);
    open.put(Path.of("b.ae"), buffer);
    var result =
        applied(
            applier.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
                    edit("b.ae", 7L, replacing(0, 0, 4, "OPEN")))));
    buffer.text = "OPEN and typed\n";

    var message = result.undo().orElseThrow();

    assertTrue(message.contains("b.ae"), message);
    assertTrue(message.contains("not undone"), message);
    assertEquals("CLOSED\n", read("a.ae"));

    buffer.text = "OPEN\n";
    Files.writeString(site.resolve("a.ae"), "edited elsewhere\n");
    assertTrue(result.undo().orElseThrow().contains("a.ae"));
    assertEquals("OPEN\n", buffer.text);
  }

  @Test
  void aSelectiveUndoChecksEveryFileBeforeChangingAnyOfThem() throws IOException {
    write("a.ae", "start=4\n");
    var edited = new Buffer("start=4\nheight=1\n", 1);
    open.put(Path.of("b.ae"), edited);
    var result =
        applied(
            applier.apply(
                of(
                    edit("b.ae", 1L, replacing(0, 6, 7, "3")),
                    edit("a.ae", null, replacing(0, 6, 7, "3")))));

    edited.text = "start=2\nheight=2\n";
    assertTrue(result.replayText(false, "Move both areas").orElseThrow().contains("b.ae"));
    assertEquals("start=3\n", read("a.ae"));
    assertEquals("start=2\nheight=2\n", edited.text);

    edited.text = "start=3\nheight=2\n";
    assertEquals(Optional.empty(), result.replayText(false, "Move both areas"));
    assertEquals("start=4\n", read("a.ae"));
    assertEquals("start=4\nheight=2\n", edited.text);
    assertEquals(Optional.empty(), result.replayText(true, "Move both areas"));
    assertEquals("start=3\n", read("a.ae"));
    assertEquals("start=3\nheight=2\n", edited.text);
  }

  @Test
  void anUndoThatFailsPartwayPutsTheEditBack() throws IOException {
    write("a.ae", "closed\n");
    write("b.ae", "open\n");
    var buffer = new Buffer("open\n", 7);
    open.put(Path.of("b.ae"), buffer);
    var result =
        applied(
            applier.apply(
                of(
                    edit("a.ae", null, replacing(0, 0, 6, "CLOSED")),
                    edit("b.ae", 7L, replacing(0, 0, 4, "OPEN")))));
    buffer.failReplace = true;

    assertTrue(result.undo().isPresent());
    assertEquals("CLOSED\n", read("a.ae"));
    assertEquals("OPEN\n", buffer.text);
  }

  @Test
  void anEmptyEditAppliesNothing() {
    assertEquals(List.of(), applied(applier.apply(of())).files());
  }

  private WorkspaceEdit.LocalFile local(
      String file, Long version, String original, String disk, String replacement) {
    return new WorkspaceEdit.LocalFile(uri(file), version, original, disk, replacement);
  }

  @Test
  void localCreateDeleteAndReplaceShareOneUndo() throws IOException {
    write("old.ae", "remove");
    write("keep.ae", "before");
    var result =
        applied(
            applier.apply(
                of(
                    local("nested/new.ae", null, null, null, "created"),
                    local("old.ae", null, "remove", "remove", null),
                    local("keep.ae", null, "before", "before", "after"))));
    assertEquals("created", read("nested/new.ae"));
    assertFalse(Files.exists(site.resolve("old.ae")));
    assertEquals("after", read("keep.ae"));
    assertTrue(result.undo().isEmpty());
    assertFalse(Files.exists(site.resolve("nested")));
    assertEquals("remove", read("old.ae"));
    assertEquals("before", read("keep.ae"));
  }

  /// A design file an edit creates gets the mode of any new file in the site, and a file it
  /// replaces keeps its own; none is left readable by its owner only.
  @Test
  void createdAndReplacedDesignFilesKeepTheSitesUsualModes() throws IOException {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        site.getFileSystem().supportedFileAttributeViews().contains("posix"));
    var probe = Files.createFile(site.resolve("probe"));
    var usual = Files.getPosixFilePermissions(probe);
    Files.delete(probe);
    write("keep.ae", "before");
    var kept = java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-r--");
    Files.setPosixFilePermissions(site.resolve("keep.ae"), kept);
    applied(
        applier.apply(
            of(
                local("pad.ae", null, null, null, "created"),
                local("keep.ae", null, "before", "before", "after"))));
    assertEquals(usual, Files.getPosixFilePermissions(site.resolve("pad.ae")));
    assertEquals(kept, Files.getPosixFilePermissions(site.resolve("keep.ae")));
  }

  @Test
  void localDeleteRetainsUnsavedOpenTextAndRestoresItAlongsideTheOriginalDiskFile()
      throws IOException {
    write("open.ae", "saved");
    var buffer = new Buffer("unsaved", 4);
    open.put(Path.of("open.ae"), buffer);
    var result = applied(applier.apply(of(local("open.ae", 4L, "unsaved", "saved", null))));
    assertTrue(buffer.closed);
    assertFalse(Files.exists(site.resolve("open.ae")));
    assertTrue(result.undo().isEmpty());
    assertFalse(buffer.closed);
    assertEquals("unsaved", buffer.text);
    assertEquals("saved", read("open.ae"));
  }

  @Test
  void localOperationsCheckAbsentCreatesExpectedDeletesDiskAndBufferVersions() throws IOException {
    write("a.ae", "original");
    refused(applier.apply(of(local("a.ae", null, null, null, "created"))));
    refused(applier.apply(of(local("a.ae", null, "wrong", "original", null))));
    refused(applier.apply(of(local("a.ae", null, "original", "wrong", null))));
    var buffer = new Buffer("buffer", 5);
    open.put(Path.of("a.ae"), buffer);
    refused(applier.apply(of(local("a.ae", 4L, "buffer", "original", null))));
    refused(applier.apply(of(local("a.ae", null, "buffer", "original", "new"))));
    assertEquals("original", read("a.ae"));
    assertEquals("buffer", buffer.text);
    assertFalse(buffer.closed);
  }

  @Test
  void localFailureRollsBackCreatedDeletedAndOpenFiles() throws IOException {
    write("deleted.ae", "restore");
    write("open.ae", "saved");
    var buffer = new Buffer("buffer", 2);
    buffer.failReplace = true;
    open.put(Path.of("open.ae"), buffer);
    refused(
        applier.apply(
            of(
                local("new/file.ae", null, null, null, "created"),
                local("deleted.ae", null, "restore", "restore", null),
                local("open.ae", 2L, "buffer", "saved", "new buffer"))));
    assertFalse(Files.exists(site.resolve("new")));
    assertEquals("restore", read("deleted.ae"));
    assertEquals("saved", read("open.ae"));
    assertEquals("buffer", buffer.text);
  }

  @Test
  void localUndoPreservesCreatedFilesEditedAfterTheProposal() throws IOException {
    write("deleted.ae", "restore");
    var result =
        applied(
            applier.apply(
                of(
                    local("new.ae", null, null, null, "created"),
                    local("deleted.ae", null, "restore", "restore", null))));
    write("new.ae", "external");
    assertTrue(result.undo().isPresent());
    assertEquals("external", read("new.ae"));
    assertFalse(Files.exists(site.resolve("deleted.ae")));
  }

  @Test
  void localOperationsRefuseSymlinksAndDuplicatePathsBeforeChangingAnything() throws IOException {
    var outside = Files.createDirectory(directory.resolve("outside"));
    Files.writeString(outside.resolve("a.ae"), "outside");
    Files.createSymbolicLink(site.resolve("link"), outside);
    refused(applier.apply(of(local("link/a.ae", null, "outside", "outside", null))));
    refused(
        applier.apply(
            of(
                local("new.ae", null, null, null, "one"),
                local("new.ae", null, null, null, "two"))));
    assertEquals("outside", Files.readString(outside.resolve("a.ae")));
    assertFalse(Files.exists(site.resolve("new.ae")));
  }

  private static final String SETTINGS = "settings earthworks {\n  bench_interval = 2\n}\n";

  @Test
  void aSettingsFileWithNoMemberIsNeverCreated() throws IOException {
    var result =
        applied(
            applier.apply(of(local("settings.ae", null, null, null, "settings earthworks {}\n"))));
    assertEquals(List.of(), result.files());
    assertFalse(Files.exists(site.resolve("settings.ae")));

    applied(applier.apply(of(local("settings.ae", null, null, null, SETTINGS))));
    assertEquals(SETTINGS, read("settings.ae"));
  }

  @Test
  void useDefaultThatEmptiesAFileTheStudioCreatedRemovesItAndUndoBringsItBack() throws IOException {
    var made = new java.util.HashSet<Path>();
    applier = new WorkspaceEditApplier(site, file -> Optional.ofNullable(open.get(file)), made);
    applied(applier.apply(of(local("settings.ae", null, null, null, SETTINGS))));
    assertEquals(java.util.Set.of(Path.of("settings.ae")), made);

    var result = applied(applier.apply(of(edit("settings.ae", null, replacing(1, 0, 20, "")))));

    assertEquals(List.of(Path.of("settings.ae")), result.files());
    assertFalse(Files.exists(site.resolve("settings.ae")), "the empty block says nothing");
    assertEquals(java.util.Set.of(), made);
    assertEquals(Optional.empty(), result.undo());
    assertEquals(SETTINGS, read("settings.ae"));
  }

  @Test
  void aSettingsFileTheBuilderOwnsIsLeftEvenWhenItsLastMemberGoes() throws IOException {
    write("settings.ae", SETTINGS);
    applied(applier.apply(of(edit("settings.ae", null, replacing(1, 0, 20, "")))));
    assertEquals("settings earthworks {\n\n}\n", read("settings.ae"));

    write("comment.ae", "# kept for later\nsettings earthworks {\n  bench_interval = 2\n}\n");
    var made = new java.util.HashSet<Path>(java.util.Set.of(Path.of("comment.ae")));
    applier = new WorkspaceEditApplier(site, file -> Optional.ofNullable(open.get(file)), made);
    applied(applier.apply(of(edit("comment.ae", null, replacing(2, 0, 20, "")))));
    assertTrue(Files.exists(site.resolve("comment.ae")), "a comment is the builder's text");
  }

  @Test
  void anOpenSettingsFileTheStudioCreatedClosesWithItsRemoval() throws IOException {
    var made = new java.util.HashSet<Path>();
    applier = new WorkspaceEditApplier(site, file -> Optional.ofNullable(open.get(file)), made);
    applied(applier.apply(of(local("settings.ae", null, null, null, SETTINGS))));
    var buffer = new Buffer(SETTINGS, 3);
    open.put(Path.of("settings.ae"), buffer);

    var result = applied(applier.apply(of(edit("settings.ae", 3L, replacing(1, 0, 20, "")))));

    assertFalse(Files.exists(site.resolve("settings.ae")));
    assertTrue(buffer.closed, "the tab goes with the file");
    assertEquals(Optional.empty(), result.undo());
    assertEquals(SETTINGS, read("settings.ae"));
    assertFalse(buffer.closed, "Undo brings the tab back");
  }

  @Test
  void aBlockedUndoNamesWhatChangedAndWhatToUndoFirst() throws IOException {
    write("a.ae", "start=4\n");
    var edited = new Buffer("start=4\n", 1);
    open.put(Path.of("a.ae"), edited);
    var result = applied(applier.apply(of(edit("a.ae", 1L, replacing(0, 6, 7, "5")))));
    edited.text = "start=6\n";
    assertEquals(
        Optional.of("Area 1 was changed after the move; undo that first. Your changes are kept."),
        result.replayText(false, "Move Area 1"));
    assertEquals(
        Optional.of(
            "Text in a.ae was changed after \"Add area\"; undo that first. Your changes are"
                + " kept."),
        result.replayText(false, "Add area"));
  }
}
