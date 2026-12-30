package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Accepting an offer that also writes design files and new data files: every file or none, with
/// each guard checked first, and every write undone by a failure, a crash or an undo.
class SolverAcceptanceDesignTest {
  private static final String SOLVE = "a".repeat(64);
  private static final String SURVEY = "b".repeat(64);
  private static final String COMPONENT = "org.example.solver";
  private static final String DESIGN = "road trunk {\n}\n";
  private static final String PROTECTION = "\nprotection wall {\n}\n";
  private static final String POSTS = "post spur {\n}\n";
  private static final String KIT = "a kit";
  private static final String NOTE = "what was read";
  private static final JobClient.Binding BINDING =
      new JobClient.Binding("design.ae", "trunk", Set.of("answer", "shape"));

  @TempDir Path temp;
  private Path site;
  private Proposal proposal;
  private int checkpoints;
  private final Map<Path, SolverAcceptance.Buffer> buffers = new HashMap<>();
  private boolean retiresOnCheckpoint, retired;
  // Runs as Studio asks for a file's open document, which is between its looks at the disk.
  private Consumer<Path> meanwhile = path -> {};

  private final SolverAcceptance.Host host =
      new SolverAcceptance.Host() {
        public boolean current() {
          return !retired;
        }

        public SolverAcceptance.Buffer buffer(Path path) {
          meanwhile.accept(path);
          return buffers.get(path);
        }

        public String checkpoint() throws IOException {
          checkpoints++;
          retired = retiresOnCheckpoint;
          return proposal.checkpointBeforeSolve();
        }

        public void checkpointRolledBack(String before) throws IOException {
          proposal.checkpointRolledBack(before);
        }

        public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
          proposal.checkpointAcceptedSolve(accepted);
        }
      };

  @BeforeEach
  void prepare() throws Exception {
    site = Files.createDirectory(temp.resolve("site")).toRealPath();
    put("design.ae", DESIGN);
    put("data/unrelated.bin", "leave alone");
    put(SolverAcceptance.LOCK.toString(), "");
    put(job(SOLVE, "solution"), "new answer");
    put(job(SOLVE, "solution.shape"), "new shape");
    put(job(SURVEY, "0-stone.aekit"), KIT);
    put(job(SURVEY, "1-read.txt"), NOTE);
    proposal = Proposal.open(temp.resolve("checkpoints"), site);
  }

  private static String job(String job, String file) {
    return ".ae/jobs/" + job + "/" + file;
  }

  private void put(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  private static String hash(String text) {
    return StoreDisk.hash(text.getBytes(UTF_8));
  }

  private String uri(String path) {
    return site.resolve(path).toUri().toString();
  }

  /// Every file outside the job directories and the lock, by content, with no folders.
  private Map<String, String> snapshot() throws IOException {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
        var name = site.relativize(p).toString();
        if (!name.startsWith(".ae/jobs/") && !name.equals(SolverAcceptance.LOCK.toString()))
          state.put(name, Files.readString(p));
      }
    }
    return state;
  }

  private boolean pending() {
    return Files.exists(site.resolve(SolverAcceptance.PENDING));
  }

  private static WorkspaceEdit.TextEdit insert(int line, String text) {
    var at = new WorkspaceEdit.Position(line, 0);
    return new WorkspaceEdit.TextEdit(new WorkspaceEdit.Range(at, at), text);
  }

  /// Appends `text` to a design file that holds `before`.
  private WorkspaceEdit.DesignFile append(String path, String before, String text, Long version) {
    int lines = (int) before.chars().filter(c -> c == '\n').count();
    return new WorkspaceEdit.DesignFile(
        uri(path), version, hash(before), List.of(insert(lines, text)));
  }

  private WorkspaceEdit.DesignFile create(String path, String text) {
    return new WorkspaceEdit.DesignFile(uri(path), null, null, List.of(insert(0, text)));
  }

  private WorkspaceEdit.SolvedFile solved(
      String member, String staged, String text, String design) {
    return new WorkspaceEdit.SolvedFile(
        uri(job(SOLVE, staged)),
        uri("data/solved/trunk." + member),
        uri("design.ae"),
        buffers.containsKey(Path.of("design.ae"))
            ? buffers.get(Path.of("design.ae")).version()
            : null,
        hash(design),
        null,
        hash(text));
  }

  private WorkspaceEdit.DataFile data(String staged, String path, String text) {
    return new WorkspaceEdit.DataFile(uri(job(SURVEY, staged)), uri(path), hash(text));
  }

  private static JobClient.Result result(
      String job, List<String> files, List<WorkspaceEdit.Change> changes) {
    return new JobClient.Result(
        job,
        JobClient.Outcome.DONE,
        files,
        new JobClient.Report("done", List.of()),
        Optional.of(new WorkspaceEdit(changes)),
        Optional.empty());
  }

  /// Two solved members, an edit of the element's design file and a new design file.
  private SolverOffer.Request solve() {
    return solve(
        List.of(
            solved("answer", "solution", "new answer", DESIGN),
            solved("shape", "solution.shape", "new shape", DESIGN),
            append("design.ae", DESIGN, PROTECTION, null),
            create("walls.ae", POSTS)));
  }

  private SolverOffer.Request solve(List<WorkspaceEdit.Change> changes) {
    var files =
        changes.stream()
            .filter(WorkspaceEdit.SolvedFile.class::isInstance)
            .map(c -> ((WorkspaceEdit.SolvedFile) c).oldUri())
            .map(u -> site.relativize(Path.of(java.net.URI.create(u))).toString())
            .sorted()
            .toList();
    return new SolverOffer.Request(SOLVE, COMPONENT, BINDING, result(SOLVE, files, changes));
  }

  /// A kit, a note, a new element in the design file and a new design file.
  private SolverOffer.Request survey() {
    return survey(
        List.of(
            data("0-stone.aekit", "data/kits/stone.aekit", KIT),
            data("1-read.txt", "data/notes/read.txt", NOTE),
            append("design.ae", DESIGN, POSTS, null),
            create("plots/east.ae", PROTECTION)));
  }

  private SolverOffer.Request survey(List<WorkspaceEdit.Change> changes) {
    var files =
        changes.stream()
            .filter(WorkspaceEdit.DataFile.class::isInstance)
            .map(c -> ((WorkspaceEdit.DataFile) c).oldUri())
            .map(u -> site.relativize(Path.of(java.net.URI.create(u))).toString())
            .sorted()
            .toList();
    return new SolverOffer.Request(SURVEY, COMPONENT, null, result(SURVEY, files, changes), "copy");
  }

  private SolverOffer.Request request(String kind) {
    return kind.equals("solve") ? solve() : survey();
  }

  private void accept(SolverOffer.Request request) throws IOException {
    new SolverAcceptance(site).accept(request, host);
  }

  private String refused(SolverOffer.Request request) throws IOException {
    var before = snapshot();
    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept(request));
    assertEquals(before, snapshot(), refusal.getMessage());
    assertFalse(pending(), refusal.getMessage());
    assertEquals(0, checkpoints, "no checkpoint is taken for a refused offer");
    return SolverAcceptance.refusalMessage(refusal);
  }

  @Test
  void aSolveWritesEveryMemberAndDesignFileAndOneUndoRestoresThem() throws Exception {
    var before = snapshot();
    accept(solve());

    assertEquals("new answer", read("data/solved/trunk.answer"));
    assertEquals("new shape", read("data/solved/trunk.shape"));
    assertEquals(DESIGN + PROTECTION, read("design.ae"));
    assertEquals(POSTS, read("walls.ae"));
    assertFalse(pending());

    proposal.undoSolve();
    assertEquals(before, snapshot());
  }

  // Plant: a checkpoint that holds only what a design names loses the note on undo.
  @Test
  void aSurveyWritesItsFilesAndElementsAndOneUndoRemovesThem() throws Exception {
    var before = snapshot();
    accept(survey());

    assertEquals(KIT, read("data/kits/stone.aekit"));
    assertEquals(NOTE, read("data/notes/read.txt"));
    assertEquals(DESIGN + POSTS, read("design.ae"));
    assertEquals(PROTECTION, read("plots/east.ae"));

    var reopened = Proposal.open(temp.resolve("checkpoints"), site);
    assertEquals(
        Optional.of(Proposal.AcceptanceKind.SURVEY), reopened.view().undoableAcceptanceKind());
    reopened.undoSolve();
    assertEquals(before, snapshot());
  }

  // Plant: a staged copy keeps the permissions it was created with, which anyone may read.
  @Test
  void aRewrittenDesignFileKeepsItsPermissions() throws Exception {
    var design = site.resolve("design.ae");
    var ownerOnly = PosixFilePermissions.fromString("rw-------");
    Files.setPosixFilePermissions(design, ownerOnly);

    accept(solve());

    assertEquals(ownerOnly, Files.getPosixFilePermissions(design));
  }

  @Test
  void undoRestoresNothingOnceADesignFileItWroteWasEdited() throws Exception {
    accept(solve());
    put("walls.ae", POSTS + "// mine\n");
    var after = snapshot();

    var refusal = assertThrows(IOException.class, proposal::undoSolve);

    assertTrue(refusal.getMessage().startsWith("walls.ae changed"), refusal.getMessage());
    assertEquals(after, snapshot());
  }

  // Plants: dropping any one guard lets its case through to the writes.
  @ParameterizedTest
  @ValueSource(
      strings = {
        "design",
        "solved destination",
        "second staged file",
        "new design file exists",
        "new design file in another case",
        "tab of a new design file",
        "clean tab at another version",
        "edit does not fit"
      })
  void aFailedGuardRefusesTheWholeSolve(String broken) throws Exception {
    var request = solve();
    switch (broken) {
      case "design" -> put("design.ae", DESIGN + "// mine\n");
      case "solved destination" -> put("data/solved/trunk.shape", "someone's");
      case "second staged file" -> Files.delete(site.resolve(job(SOLVE, "solution.shape")));
      case "new design file exists" -> put("walls.ae", "mine");
      case "new design file in another case" -> put("Walls.ae", "mine");
      case "tab of a new design file" ->
          buffers.put(Path.of("walls.ae"), new SolverAcceptance.Buffer("unsaved", 1L));
      case "clean tab at another version" ->
          buffers.put(Path.of("design.ae"), new SolverAcceptance.Buffer(DESIGN, 4L));
      case "edit does not fit" ->
          request =
              solve(
                  List.of(
                      solved("answer", "solution", "new answer", DESIGN),
                      new WorkspaceEdit.DesignFile(
                          uri("design.ae"), null, hash(DESIGN), List.of(insert(40, POSTS)))));
      default -> throw new AssertionError(broken);
    }
    refused(request);
  }

  // Plant: an exact-name check alone writes data/kits/stone.aekit beside data/Kits.
  @ParameterizedTest
  @CsvSource({
    "data/kits/stone.aekit, data/kits/stone.aekit already exists",
    "data/kits/Stone.aekit, data/kits/Stone.aekit already exists",
    "data/Kits/other.aekit, data/Kits is in the way",
    "data/notes, data/notes is in the way"
  })
  void aSurveyNeverReplacesAFileWhateverItsCase(String there, String named) throws Exception {
    put(there, "mine");
    var said = refused(survey());
    assertTrue(said.startsWith(named), said);
    assertTrue(said.contains("run the survey again"), said);
  }

  @Test
  void aNewDataFileThatIsOpenCountsAsThere() throws Exception {
    buffers.put(Path.of("data/notes/read.txt"), new SolverAcceptance.Buffer("unsaved", 1L));
    var said = refused(survey());
    assertTrue(said.contains("data/notes/read.txt is open"), said);
  }

  // A tab with unsaved text in a file a design edit writes, which is not the solved element's own,
  // is handled as an agent's edit handles it: the file is written and the tab keeps its text.
  @Test
  void aDesignFileWithUnsavedTextIsWrittenAsAnAgentsEditWritesIt() throws Exception {
    put("other.ae", POSTS);
    buffers.put(Path.of("other.ae"), new SolverAcceptance.Buffer(POSTS + "// typing", 9L));
    var request =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("other.ae", POSTS, PROTECTION, 8L)));

    accept(request);

    assertEquals(POSTS + PROTECTION, read("other.ae"));
  }

  // Plants: an edit written into a file that the disk finds under another name than the checkpoint
  // holds it by cannot be undone.
  @ParameterizedTest
  @CsvSource({
    "other.ae, Other.ae, Other.ae",
    "parts/other.ae, Parts/other.ae, Parts",
    "caf\u00e9.ae, cafe\u0301.ae, cafe\u0301.ae"
  })
  void aDesignRenamedByCaseOrFormRefusesTheResult(String named, String now, String found)
      throws Exception {
    put(now, POSTS);
    assumeTrue(Files.exists(site.resolve(named)), "the disk takes one name for the other");
    var changes =
        List.<WorkspaceEdit.Change>of(
            solved("answer", "solution", "new answer", DESIGN),
            append(named, POSTS, PROTECTION, null));

    var said = refused(solve(changes));

    assertTrue(
        said.startsWith("The result edits " + named + ", but the disk now has " + found), said);
    assertTrue(said.endsWith("Rename it back, then solve again."), said);
  }

  // Plant: a replay that passes over a path neither checkpoint holds says nothing of it.
  @Test
  void anAcceptedFileThatNoCheckpointHoldsUnderItsNameIsReportedAsNotPutBack() throws Exception {
    put("data/solved/Trunk.shape", "old shape");
    assumeTrue(
        Files.exists(site.resolve("data/solved/trunk.shape")),
        "the disk takes one name for the other");
    var shape =
        new WorkspaceEdit.SolvedFile(
            uri(job(SOLVE, "solution.shape")),
            uri("data/solved/trunk.shape"),
            uri("design.ae"),
            null,
            hash(DESIGN),
            hash("old shape"),
            hash("new shape"));
    accept(solve(List.of(solved("answer", "solution", "new answer", DESIGN), shape)));

    var left = proposal.keepAcceptedSolve().files().leftAlone();

    assertEquals(
        List.of("data/solved/trunk.shape (its name is spelled differently now)"),
        left.stream().map(file -> file.path() + " (" + file.reason() + ")").toList());
  }

  // Plant: a failure part way through says only that Studio couldn't accept the result.
  // The survey puts a data file in data/kits and a design file in plots.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits", "plots"})
  void aFolderStudioCannotWriteToIsNamedBeforeAnythingIsWritten(String name) throws Exception {
    var folder = Files.createDirectories(site.resolve(name));
    var writable = Files.getPosixFilePermissions(folder);
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assumeTrue(!Files.isWritable(folder), "this account writes anywhere");
      assertEquals(
          "Studio isn’t allowed to write to "
              + name
              + ". No files changed. Allow writing to it, then run the survey again.",
          refused(survey()));
    } finally {
      Files.setPosixFilePermissions(folder, writable);
    }
  }

  @ParameterizedTest
  @CsvSource({"data/kits, data/kits/stone.aekit", "plots, plots/east.ae"})
  void aLinkInPlaceOfAFolderIsNamed(String folder, String file) throws Exception {
    var elsewhere = Files.createDirectory(temp.resolve("elsewhere"));
    Files.createDirectories(site.resolve(folder).getParent());
    Files.createSymbolicLink(site.resolve(folder), elsewhere);
    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept(survey()));

    assertEquals(
        folder
            + " is a link or can’t be read, so "
            + file
            + " can’t be created. No files changed. Put a folder there, then run the survey again.",
        SolverAcceptance.refusalMessage(refusal));
    assertEquals(0, checkpoints);
    assertFalse(Files.exists(site.resolve("data/notes")));
  }

  @Test
  void anOpenFileTheEngineHasNotCheckedIsNamed() throws Exception {
    put("other.ae", POSTS);
    var lost = "The engine hasn’t checked the latest version of other.ae.";
    meanwhile =
        path -> {
          if (path.equals(Path.of("other.ae"))) throw new IllegalStateException(lost);
        };
    var request =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("other.ae", POSTS, PROTECTION, null)));

    assertEquals(lost + " No files changed. Solve again once it has.", refused(request));
  }

  // Plant: a folder made private to be moved into place stays unreadable to others.
  @Test
  void aNewFolderGetsTheModeAnyNewFolderGets() throws Exception {
    var usual = Files.getPosixFilePermissions(Files.createDirectory(temp.resolve("usual")));

    accept(survey());

    for (var folder : List.of("plots", "data/kits", "data/notes"))
      assertEquals(usual, Files.getPosixFilePermissions(site.resolve(folder)), folder);
  }

  // Plant: decoding that puts a replacement character for a bad byte rewrites it in the design.
  @Test
  void aDesignThatIsNotReadableTextIsLeftAsItIs() throws Exception {
    var latin = "post spur {\n}\n# \u00ff\n".getBytes(ISO_8859_1);
    Files.write(site.resolve("other.ae"), latin);
    var request =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                new WorkspaceEdit.DesignFile(
                    uri("other.ae"), null, StoreDisk.hash(latin), List.of(insert(0, PROTECTION)))));

    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept(request));

    assertEquals(
        "other.ae isn’t readable text, so Studio changed no files.",
        SolverAcceptance.refusalMessage(refusal));
    assertArrayEquals(latin, Files.readAllBytes(site.resolve("other.ae")));
    assertFalse(Files.exists(site.resolve("data/solved/trunk.answer")));
    assertEquals(0, checkpoints);
  }

  // Plant: a design put back from its backup takes the mode a new file gets.
  @Test
  void aDesignPutBackAfterAFailureKeepsItsPermissions() throws Exception {
    var design = site.resolve("design.ae");
    var ownerOnly = PosixFilePermissions.fromString("rw-------");
    Files.setPosixFilePermissions(design, ownerOnly);

    crashAt("solve", "synced");
    proposal = Proposal.open(temp.resolve("checkpoints"), site);

    assertEquals(DESIGN, read("design.ae"));
    assertEquals(ownerOnly, Files.getPosixFilePermissions(design));
  }

  // Plant: applying an edit without comparing its fingerprint puts it into text it was not made
  // for.
  @Test
  void aDesignFileThatIsNotTheTextTheEditWasMadeForRefusesTheResult() throws Exception {
    put("other.ae", POSTS + "// mine\n");
    var changes =
        List.<WorkspaceEdit.Change>of(
            solved("answer", "solution", "new answer", DESIGN),
            append("other.ae", POSTS, PROTECTION, null));

    var said = refused(solve(changes));

    assertEquals(
        "other.ae changed since the result was made, so its edit no longer fits. Solve again.",
        said);
  }

  @Test
  void anEditMadeFromUnsavedTextAsksForASave() throws Exception {
    put("other.ae", "// saved\n");
    buffers.put(Path.of("other.ae"), new SolverAcceptance.Buffer(POSTS, 9L));
    var changes =
        List.<WorkspaceEdit.Change>of(
            solved("answer", "solution", "new answer", DESIGN),
            append("other.ae", POSTS, PROTECTION, 9L));

    var said = refused(solve(changes));

    assertEquals(
        "other.ae has unsaved text that the result was made from. Save it, then solve again.",
        said);
  }

  // Plant: taking the file as it is once it has been backed up writes over what appeared.
  @ParameterizedTest
  @CsvSource({"data/notes/read.txt", "design.ae"})
  void aFileThatChangesWhileTheResultIsCheckedIsKept(String path) throws Exception {
    var before = new TreeMap<>(snapshot());
    meanwhile =
        asked -> {
          if (!asked.equals(Path.of(path))) return;
          try {
            put(path, "from outside");
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        };

    assertThrows(SolverAcceptance.Refusal.class, () -> accept(survey()));

    before.put(path, "from outside");
    assertEquals(before, snapshot());
    assertFalse(pending());
    assertEquals(0, checkpoints);
  }

  // Plant: claiming each new file against the disk alone lets the second replace the first.
  @Test
  void twoNewDesignFilesThatDifferOnlyByCaseAreRefused() throws Exception {
    var request = survey(List.of(create("Walls.ae", POSTS), create("walls.ae", PROTECTION)));

    var said = refused(request);

    assertEquals(
        "The results create two files that can’t both exist, one of them walls.ae. No files"
            + " changed.",
        said);
  }

  @Test
  void aSavedTabMustStillBeAtTheVersionTheResultWasMadeFor() throws Exception {
    put("other.ae", POSTS);
    buffers.put(Path.of("other.ae"), new SolverAcceptance.Buffer(POSTS, 9L));
    var said =
        refused(
            solve(
                List.of(
                    solved("answer", "solution", "new answer", DESIGN),
                    append("other.ae", POSTS, PROTECTION, 8L))));
    assertTrue(said.startsWith("other.ae was opened, closed or edited"), said);
  }

  // A tab opened after a result that had no open file holds the same text, so it follows the file.
  @Test
  void aSavedTabOpenedSinceAResultWithoutAVersionDoesNotHoldItUp() throws Exception {
    put("other.ae", POSTS);
    buffers.put(Path.of("other.ae"), new SolverAcceptance.Buffer(POSTS, 9L));

    accept(
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("other.ae", POSTS, PROTECTION, null))));

    assertEquals(POSTS + PROTECTION, read("other.ae"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"design first", "data in a solve", "solved in a survey"})
  void anOrderTheContractForbidsIsRefusedWithoutAskingForAnotherRun(String order) throws Exception {
    var design = append("design.ae", DESIGN, POSTS, null);
    var file = solved("answer", "solution", "new answer", DESIGN);
    var note = data("1-read.txt", "data/notes/read.txt", NOTE);
    var request =
        switch (order) {
          case "design first" -> solve(List.of(design, file));
          case "data in a solve" -> solve(List.of(file, note));
          default -> survey(List.of(note, file));
        };
    var said = refused(request);
    assertEquals(
        "The result lists its changes in an order the engine doesn’t allow, so Studio refused all"
            + " of it. No files changed.",
        said);
  }

  /// The durable steps of one successful acceptance, up to the commit.
  private List<String> steps(String kind) throws Exception {
    var steps = new ArrayList<String>();
    var before = snapshot();
    new SolverAcceptance(site).accept(request(kind), host, steps::add);
    proposal.undoSolve();
    assertEquals(before, snapshot());
    proposal = Proposal.open(temp.resolve("checkpoints"), site);
    steps.remove("committed");
    return steps;
  }

  // Plants: a rollback that skips design files or new files leaves them behind at one of these.
  @ParameterizedTest
  @ValueSource(strings = {"solve", "survey"})
  void aWriteThatFailsAtAnyStepLeavesTheSiteAsItWas(String kind) throws Exception {
    var steps = steps(kind);
    assertEquals(7, steps.size(), steps.toString());
    var before = snapshot();
    for (var at : steps) {
      var failure =
          assertThrows(
              IOException.class,
              () ->
                  new SolverAcceptance(site)
                      .accept(
                          request(kind),
                          host,
                          step -> {
                            if (step.equals(at)) throw new IOException("disk full");
                          }),
              at);
      assertEquals("disk full", failure.getMessage(), at);
      assertEquals(before, snapshot(), at);
      assertFalse(pending(), at);
    }
  }

  private static final class Crash extends Error {}

  private void crashAt(String kind, String at) {
    assertThrows(
        Crash.class,
        () ->
            new SolverAcceptance(site)
                .accept(
                    request(kind),
                    host,
                    step -> {
                      if (step.equals(at)) throw new Crash();
                    }));
  }

  @ParameterizedTest
  @ValueSource(strings = {"solve", "survey"})
  void aCrashAtAnyStepIsUndoneWhenTheSiteOpensAgain(String kind) throws Exception {
    var steps = steps(kind);
    var before = snapshot();
    for (var at : steps) {
      crashAt(kind, at);
      proposal = Proposal.open(temp.resolve("checkpoints"), site);
      assertEquals(before, snapshot(), at);
      assertFalse(pending(), at);
    }
  }

  // Plant: removing a folder that holds a file Studio didn't write fails, so every later open
  // tries the same recovery and fails the same way.
  @Test
  void recoveryKeepsAFolderThatHoldsAStrayFileAndFinishes() throws Exception {
    var expected = new TreeMap<>(snapshot());
    crashAt("survey", "synced");
    put("data/kits/.DS_Store", "finder");
    put("plots/mine.txt", "mine");
    expected.put("data/kits/.DS_Store", "finder");
    expected.put("plots/mine.txt", "mine");

    proposal = Proposal.open(temp.resolve("checkpoints"), site);

    assertEquals(expected, snapshot());
    assertFalse(pending());
    assertFalse(Files.exists(site.resolve("data/notes")), "an empty folder of the accept is gone");
  }

  // Plant: removing the outer of two new folders first finds it not yet empty and leaves it.
  @Test
  void recoveryRemovesBothOfTwoNestedNewFolders() throws Exception {
    var request = survey(List.of(create("plots/north/east.ae", PROTECTION)));
    assertThrows(
        Crash.class,
        () ->
            new SolverAcceptance(site)
                .accept(
                    request,
                    host,
                    step -> {
                      if (step.equals("synced")) throw new Crash();
                    }));
    assertTrue(Files.exists(site.resolve("plots/north/east.ae")));

    proposal = Proposal.open(temp.resolve("checkpoints"), site);

    assertFalse(Files.exists(site.resolve("plots")));
  }

  // Plant: restoring every entry from its backup overwrites the line added after the crash.
  @Test
  void recoveryKeepsADesignFileChangedSinceStudioWroteIt() throws Exception {
    var before = snapshot();
    crashAt("solve", "synced");
    var mine = DESIGN + PROTECTION + "// mine\n";
    put("design.ae", mine);

    var failure =
        assertThrows(IOException.class, () -> Proposal.open(temp.resolve("checkpoints"), site));

    var said = failure.getMessage();
    assertTrue(said.contains("these files changed since: design.ae (earlier text in "), said);
    assertEquals(mine, read("design.ae"));
    assertFalse(Files.exists(site.resolve("walls.ae")), "the rest is put back");
    assertFalse(Files.exists(site.resolve("data/solved")), "and the folder made for it is gone");
    assertFalse(Files.exists(site.resolve("data/solved/trunk.answer")));
    assertTrue(pending());
    var backup = said.substring(said.indexOf(".ae/solver-store-accept"), said.indexOf(')'));
    assertEquals(DESIGN, read(backup));

    put("design.ae", DESIGN);
    proposal = Proposal.open(temp.resolve("checkpoints"), site);
    assertFalse(pending());
    assertEquals(before.get("design.ae"), read("design.ae"));
  }

  @Test
  void recoveryLeavesAloneADesignFileStudioHadNotWrittenYet() throws Exception {
    crashAt("solve", "staged");
    put("design.ae", DESIGN + "// mine\n");

    proposal = Proposal.open(temp.resolve("checkpoints"), site);

    assertEquals(DESIGN + "// mine\n", read("design.ae"));
    assertFalse(pending());
  }

  // Plant: moving the staged design file without looking replaces what was just written there.
  @Test
  void aChangeFromOutsideJustBeforeTheDesignIsWrittenIsKept() throws Exception {
    var mine = DESIGN + "// mine\n";

    assertThrows(
        SolverAcceptance.Refusal.class,
        () ->
            new SolverAcceptance(site)
                .accept(
                    solve(),
                    host,
                    step -> {
                      if (step.equals("data/solved/trunk.shape")) put("design.ae", mine);
                    }));

    assertEquals(mine, read("design.ae"));
    assertFalse(Files.exists(site.resolve("data/solved/trunk.answer")));
    assertFalse(Files.exists(site.resolve("walls.ae")));
    assertFalse(pending());
  }

  // Plant: keeping the generic message leaves the builder to guess which files are not as before.
  @Test
  void aRollbackThatStopsSaysWhichFilesAreStillChanged() throws Exception {
    var before = snapshot();
    var solved = site.resolve("data/solved");
    Files.createDirectory(solved);
    var writable = Files.getPosixFilePermissions(solved);
    SolverAcceptance.Refusal refusal;
    try {
      refusal =
          assertThrows(
              SolverAcceptance.Refusal.class,
              () ->
                  new SolverAcceptance(site)
                      .accept(
                          solve(),
                          host,
                          step -> {
                            if (!step.equals("synced")) return;
                            Files.setPosixFilePermissions(
                                solved, PosixFilePermissions.fromString("r-xr-xr-x"));
                            throw new IOException("disk full");
                          }));
    } finally {
      Files.setPosixFilePermissions(solved, writable);
    }

    var said = SolverAcceptance.refusalMessage(refusal);
    assertTrue(
        said.startsWith(
            "Studio couldn’t put every file back. These are still changed: "
                + "data/solved/trunk.answer, data/solved/trunk.shape"),
        said);
    for (var name : List.of("data/solved/trunk.answer", "data/solved/trunk.shape"))
      assertTrue(Files.exists(site.resolve(name)), name);

    proposal = Proposal.open(temp.resolve("checkpoints"), site);
    assertEquals(before, snapshot());
  }

  // Plant: the sentence of a converted world alone would deny that any file had changed.
  @Test
  void aSolveStoppedByAConversionSaysWhichFilesAreStillChanged() throws Exception {
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () ->
                new SolverAcceptance(site)
                    .accept(
                        solve(),
                        host,
                        step -> {
                          if (step.equals("data/solved/trunk.shape")) ConvertedWorld.convert(site);
                        }));

    assertTrue(SolverAcceptance.mayHaveChanged(refusal));
    var said = SolverAcceptance.refusalMessage(refusal);
    assertTrue(
        said.startsWith("Studio couldn’t put every file back. These are still changed: "), said);
    assertTrue(said.contains("data/solved/trunk.answer"), said);
    assertTrue(said.endsWith(". " + NewerWorld.ADVICE), said);
    assertFalse(said.contains("Your files are unchanged"), said);
    assertFalse(said.contains("Check their permissions"), said);
    var words = NewerWorld.words(said, null);
    assertEquals(said, words.headline());
    assertFalse(words.again());
  }

  // Plant: checking the second offer against the file on disk refuses a set the engine built.
  @Test
  void aLaterOfferIsCheckedAgainstTheTextTheEarlierOnesLeave() throws Exception {
    put(job(SOLVE, "solution"), "new answer");
    var other = "c".repeat(64);
    put(job(other, "solution"), "other answer");
    var first =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("design.ae", DESIGN, PROTECTION, null)));
    var second = second(other, DESIGN + PROTECTION);

    new SolverAcceptance(site).acceptSet(List.of(first, second), host);

    assertEquals(DESIGN + PROTECTION + POSTS, read("design.ae"));
    proposal.undoSolve();
    assertEquals(DESIGN, read("design.ae"));
  }

  // Plant: comparing each edit with the saved file shows a later solve of a set as if the earlier
  // ones had not proposed anything.
  @Test
  void aReviewShowsEachEditAgainstTheTextTheEarlierOnesLeave() throws Exception {
    var other = "c".repeat(64);
    put(job(other, "solution"), "other answer");
    var first =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("design.ae", DESIGN, PROTECTION, null)));
    var acceptance = new SolverAcceptance(site);
    var offers =
        List.of(
            SolverOffer.decode(site, first),
            SolverOffer.decode(site, second(other, DESIGN + PROTECTION)));

    var shown = acceptance.designTexts(offers).get(1).getFirst();

    assertEquals(DESIGN + PROTECTION, shown.before());
    assertEquals(DESIGN + PROTECTION + POSTS, shown.after());
  }

  // Plant: reading a proposed file without its fingerprint shows bytes that Accept would refuse.
  @Test
  void aProposedFileThatChangedIsNotShown() throws Exception {
    var kit =
        SolverOffer.decode(site, survey()).data().stream()
            .filter(file -> file.to().endsWith("stone.aekit"))
            .findFirst()
            .orElseThrow();
    var acceptance = new SolverAcceptance(site);
    assertEquals(KIT, acceptance.proposedText(kit));

    put(job(SURVEY, "0-stone.aekit"), "another kit");

    var refused = assertThrows(IOException.class, () -> acceptance.proposedText(kit));
    assertEquals(
        "The proposed data/kits/stone.aekit changed since the job made it.", refused.getMessage());
  }

  // Plant: a tab that was open for the solve and is gone is taken for one that never was.
  @Test
  void aTabClosedSinceTheResultWasMadeRefusesIt() throws Exception {
    var request = survey(List.of(append("design.ae", DESIGN, POSTS, 1L)));

    assertEquals(
        "design.ae was opened, closed or edited after the result was made. Run the survey again.",
        refused(request));
  }

  // Plant: nothing looks at whether the review is still there once the checkpoint is taken.
  @Test
  void aReviewThatEndsWhileTheCheckpointIsTakenWritesNothing() throws Exception {
    var before = snapshot();
    retiresOnCheckpoint = true;

    assertThrows(SolverAcceptance.Refusal.class, () -> accept(solve()));

    assertEquals(before, snapshot());
    assertFalse(pending());
  }

  // Plant: a survey refused while its files are staged asks for another solve.
  @Test
  void aSurveyRefusedWhileItsFilesAreStagedAsksForTheSurvey() throws Exception {
    var request = survey();
    put(job(SURVEY, "1-read.txt"), "something else");

    var said = refused(request);

    assertTrue(said.endsWith("Run the survey again."), said);
  }

  // Plants: each rule of the engine's contract, dropped, lets through what it forbids.
  @Test
  void aResultOutsideTheContractIsRefusedForTheRuleItBreaks() throws Exception {
    var design = "The result edits a design file it may not edit, or lists them out of order.";
    var change = "The result has an invalid design file change.";
    var data = "The result proposes a data file outside data, or lists them out of order.";
    var staged = "The result has an invalid data file change.";
    var name = "a".repeat(201);
    refusedFor(design, survey(List.of(create(name + ".ae", POSTS))));
    refusedFor(data, survey(List.of(data("1-read.txt", "data/notes/" + name, NOTE))));
    var twice =
        new WorkspaceEdit.DesignFile(
            uri("walls.ae"), null, null, List.of(insert(0, POSTS), insert(0, PROTECTION)));
    refusedFor(change, survey(List.of(twice)));
    refusedFor(
        staged,
        survey(
            List.of(
                new WorkspaceEdit.DataFile(
                    uri("data/unrelated.bin"), uri("data/notes/read.txt"), hash("leave alone")))));
    refusedFor(
        "The result edits a different design than it solved.",
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("design.ae", DESIGN + "// other\n", PROTECTION, null))));
  }

  private void refusedFor(String why, SolverOffer.Request request) throws IOException {
    assertEquals(why + " No files changed.", refused(request));
  }

  /// For a refusal whose words for the builder are general and whose details say why.
  private void refusedSaying(String why, SolverOffer.Request request) throws IOException {
    var before = snapshot();
    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept(request));
    assertTrue(refusal.getMessage().contains(why), refusal.getMessage());
    assertEquals(before, snapshot());
  }

  // Plant: a staged file nothing names is accepted along with the rest.
  @Test
  void aJobThatStagedAFileTheOfferDoesNotNameIsRefused() throws Exception {
    var changes =
        List.<WorkspaceEdit.Change>of(data("0-stone.aekit", "data/kits/stone.aekit", KIT));
    var files = List.of(job(SURVEY, "0-stone.aekit"), job(SURVEY, "1-read.txt"));
    var request =
        new SolverOffer.Request(SURVEY, COMPONENT, null, result(SURVEY, files, changes), "copy");

    refusedSaying("The staged files do not match the survey result.", request);
  }

  // Plant: members listed out of order are accepted.
  @Test
  void solvedMembersOutOfOrderAreRefused() throws Exception {
    put(job(SOLVE, "solution.grade"), "new grade");
    var changes =
        List.<WorkspaceEdit.Change>of(
            solved("answer", "solution", "new answer", DESIGN),
            solved("shape", "solution.shape", "new shape", DESIGN),
            solved("grade", "solution.grade", "new grade", DESIGN));
    var binding = new JobClient.Binding("design.ae", "trunk", Set.of("answer", "shape", "grade"));
    var files =
        List.of(job(SOLVE, "solution"), job(SOLVE, "solution.grade"), job(SOLVE, "solution.shape"));
    var request = new SolverOffer.Request(SOLVE, COMPONENT, binding, result(SOLVE, files, changes));

    refusedSaying("The result names a different element, member or design file.", request);
  }

  // Plant: applying each offer to the file on disk lets the second overwrite the first's edit.
  @Test
  void anOfferThatDoesNotFollowTheEarlierOneRefusesTheWholeSet() throws Exception {
    var other = "c".repeat(64);
    put(job(other, "solution"), "other answer");
    var first =
        solve(
            List.of(
                solved("answer", "solution", "new answer", DESIGN),
                append("design.ae", DESIGN, PROTECTION, null)));
    var before = snapshot();

    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () ->
                new SolverAcceptance(site).acceptSet(List.of(first, second(other, DESIGN)), host));

    assertEquals(Optional.of("bridge"), SolverAcceptance.refusedElement(refusal));
    assertFalse(SolverAcceptance.mayHaveChanged(refusal));
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  /// The offer of a second element of the same design file, made from `design`.
  private SolverOffer.Request second(String job, String design) {
    var changes =
        List.<WorkspaceEdit.Change>of(
            new WorkspaceEdit.SolvedFile(
                uri(job(job, "solution")),
                uri("data/solved/bridge.answer"),
                uri("design.ae"),
                null,
                hash(design),
                null,
                hash("other answer")),
            append("design.ae", design, POSTS, null));
    return new SolverOffer.Request(
        job,
        COMPONENT,
        new JobClient.Binding("design.ae", "bridge", Set.of("answer")),
        result(job, List.of(job(job, "solution")), changes));
  }
}
