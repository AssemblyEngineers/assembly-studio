package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// A rejected offer takes its own copy of the site. Once every file is back, the accepts before it
/// are undone and redone as though the offer had never been made.
class RejectedOfferTest {
  private static final String CHANGED =
      "The checkpoint changed. This acceptance cannot be replayed.";

  @TempDir Path temp;
  private Path site;
  private Path cache;
  private String home = "";
  private WorldFormat world;
  private Proposal proposal;

  private void open(boolean inWorld) throws IOException {
    site = Files.createDirectory(temp.resolve("site")).toRealPath();
    cache = temp.resolve("checkpoints");
    if (inWorld) {
      write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
      write("world.ae", "world hall {\n  language = 1\n}\n");
      write("bay/assembly.ae", "assembly bay {\n}\n");
      home = "bay/";
    }
    write(home + "design.ae", "start");
    world = inWorld ? WorldFormat.read(site, "hall", "bay") : null;
    proposal = reopen();
  }

  private Proposal reopen() throws IOException {
    return world == null ? Proposal.open(cache, site) : Proposal.open(cache, world);
  }

  private CheckpointStore store(FileWrites writes) throws IOException {
    return world == null
        ? CheckpointStore.open(cache, site, writes)
        : CheckpointStore.open(cache, world, writes);
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private Map<String, String> bytes() throws IOException {
    var found = new TreeMap<String, String>();
    try (var walk = Files.walk(site)) {
      for (var file : walk.filter(Files::isRegularFile).toList())
        if (!file.toString().endsWith(".lock"))
          found.put(
              site.relativize(file).toString(), HexFormat.of().formatHex(Files.readAllBytes(file)));
    }
    return found;
  }

  /// What an offer changes: a design it rewrites, and a design and a kit it adds.
  private void offered(String text) throws IOException {
    write(home + "design.ae", text);
    write(home + text + ".ae", text);
    write(home + "data/kits/" + text + ".aekit", text);
  }

  /// An offer waiting for its decision, from an agent's turn or from a tool's published draft.
  private void waiting(boolean agent, String text) throws IOException {
    if (agent) {
      proposal.startAgentTurn(Optional.empty());
      offered(text);
    } else {
      var draft =
          proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
      offered(text);
      proposal.publishDraft(draft.id());
    }
  }

  private Proposal.Acceptance accepted(String text) throws IOException {
    waiting(false, text);
    return proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
  }

  /// As the window's history does, which leaves no review open.
  private void replay(Proposal.Acceptance decision, boolean redo) throws IOException {
    proposal.replayAcceptanceForHistory(decision, redo, null, null);
  }

  /// Undoes every accept from the last one and redoes them from the first. `states` holds the site
  /// before the first accept and after each one.
  private void undoAllAndRedo(List<Map<String, String>> states, Proposal.Acceptance... decisions)
      throws IOException {
    for (int i = decisions.length - 1; i >= 0; i--) {
      replay(decisions[i], false);
      assertEquals(states.get(i), bytes(), "undo " + i);
    }
    for (int i = 0; i < decisions.length; i++) {
      replay(decisions[i], true);
      assertEquals(states.get(i + 1), bytes(), "redo " + i);
    }
  }

  private void assertUndoRefused(Proposal.Acceptance decision) throws IOException {
    var before = bytes();
    var refused = assertThrows(IOException.class, () -> replay(decision, false));
    assertEquals(CHANGED, refused.getMessage());
    assertEquals(before, bytes());
  }

  @ParameterizedTest(name = "world {0}, agent {1}")
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void anAcceptIsUndoneAndRedoneAfterARejectedOffer(boolean inWorld, boolean agent)
      throws IOException {
    open(inWorld);
    var start = bytes();
    var first = accepted("first");
    var one = bytes();
    waiting(agent, "second");
    var shown = proposal.pendingReject();
    proposal.reject(shown);
    assertFalse(proposal.isOpen());
    assertEquals(one, bytes());
    // The window that rejected reads the files it put back from the copy it confirmed.
    assertEquals("first", shown.source().text(home + "design.ae"));
    undoAllAndRedo(List.of(start, one), first);
  }

  @ParameterizedTest(name = "world {0}")
  @ValueSource(booleans = {true, false})
  void twoRejectedOffersInARowLeaveTheAcceptsUndoable(boolean inWorld) throws IOException {
    open(inWorld);
    var start = bytes();
    var first = accepted("first");
    var one = bytes();
    waiting(true, "second");
    proposal.reject();
    waiting(false, "third");
    proposal.reject();
    assertEquals(one, bytes());
    undoAllAndRedo(List.of(start, one), first);
  }

  @ParameterizedTest(name = "world {0}")
  @ValueSource(booleans = {true, false})
  void anOfferPutBackFileByFileLeavesTheAcceptUndoable(boolean inWorld) throws IOException {
    open(inWorld);
    var start = bytes();
    var first = accepted("first");
    var one = bytes();
    waiting(true, "second");
    var copy = proposal.checkpoint().orElseThrow();
    var offered = proposal.review(Optional.empty(), "").files();
    for (int i = 0; i < offered.size(); i++) {
      var path = offered.get(i).path();
      var shown = proposal.review(Optional.empty(), "");
      var next = shown.files().stream().filter(file -> file.path().equals(path)).toList();
      proposal.undoReviewedFiles(shown, next, i == offered.size() - 1);
    }
    assertFalse(proposal.isOpen());
    assertEquals(one, bytes());
    assertEquals("first", copy.text(home + "design.ae"));
    undoAllAndRedo(List.of(start, one), first);
  }

  @ParameterizedTest(name = "world {0}")
  @ValueSource(booleans = {true, false})
  void anOfferWithOneFileKeptStillRefusesTheEarlierUndo(boolean inWorld) throws IOException {
    open(inWorld);
    var first = accepted("first");
    waiting(true, "second");
    var shown = proposal.review(Optional.empty(), "");
    var kept = shown.files().stream().filter(file -> file.path().endsWith("second.ae")).toList();
    proposal.keepReviewedFiles(shown, kept, false);
    shown = proposal.review(Optional.empty(), "");
    var rest = shown.files().stream().filter(file -> !file.path().endsWith("second.ae")).toList();
    proposal.undoReviewedFiles(shown, rest, true);
    assertFalse(proposal.isOpen());
    assertTrue(Files.exists(site.resolve(home + "second.ae")));
    assertUndoRefused(first);
  }

  @ParameterizedTest(name = "world {0}")
  @ValueSource(booleans = {true, false})
  void aFileChangedAfterTheConfirmationRefusesTheReject(boolean inWorld) throws IOException {
    open(inWorld);
    var start = bytes();
    var first = accepted("first");
    var one = bytes();
    waiting(true, "second");
    var shown = proposal.pendingReject();
    write(home + "design.ae", "by hand");
    var edited = bytes();
    assertThrows(IOException.class, () -> proposal.reject(shown));
    assertEquals(edited, bytes());
    assertTrue(proposal.isOpen());
    // Rejecting again, with the change shown and approved, puts everything back.
    proposal.reject();
    assertEquals(one, bytes());
    undoAllAndRedo(List.of(start, one), first);
  }

  @Test
  void aFileChangedDuringTheRejectStillRefusesTheEarlierUndo() throws IOException {
    open(false);
    var other = site.resolve("other.ae");
    FileWrites writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path target) throws IOException {
            FileWrites.ATOMIC.put(source, target);
          }

          @Override
          public void delete(Path target) throws IOException {
            FileWrites.ATOMIC.delete(target);
            Files.writeString(other, "by hand");
          }
        };
    proposal = Proposal.open(cache, site, writes);
    var first = accepted("first");
    waiting(true, "second");
    proposal.reject();
    assertFalse(proposal.isOpen());
    assertEquals("by hand", Files.readString(other));
    assertUndoRefused(first);
  }

  @ParameterizedTest(name = "world {0}, stopped after {1}")
  @CsvSource({"true,1", "true,2", "true,3", "false,1", "false,2", "false,3"})
  void aRejectStoppedPartwayIsFinishedOrRefusedOnTheNextStart(boolean inWorld, int changes)
      throws IOException {
    open(inWorld);
    accepted("first");
    var one = bytes();
    waiting(true, "second");
    var left = new AtomicInteger(changes);
    var stopping =
        store(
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
    assertThrows(AssertionError.class, () -> stopping.reject(stopping.pendingRestore()));
    var partway = bytes();

    proposal = reopen();
    // An old site records its files once all are written, so a stop between two of them is refused.
    boolean refused = !inWorld && changes < 3;
    assertEquals(refused, proposal.interruptedRestore().isPresent());
    assertEquals(refused, proposal.isOpen());
    assertEquals(refused ? partway : one, bytes());
  }

  /// The reject writes the store's state and then the proposal's record. A crash can come after the
  /// files are back and before the first, or between the two.
  @ParameterizedTest(name = "world {0}, state written {1}")
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void aRejectStoppedAfterItsFilesAreBackClosesOnTheNextStart(boolean inWorld, boolean stateWritten)
      throws IOException {
    open(inWorld);
    accepted("first");
    var one = bytes();
    waiting(true, "second");
    if (stateWritten) {
      var folder = store(FileWrites.ATOMIC).directory();
      var record = Files.readAllBytes(folder.resolve("proposal.json"));
      proposal.reject();
      Files.write(folder.resolve("proposal.json"), record);
    } else {
      var stopped = store(FileWrites.ATOMIC);
      stopped.reject(stopped.pendingRestore());
    }

    proposal = reopen();
    assertEquals(one, bytes());
    // Before the state is written, the review is still open and has nothing left to show.
    assertEquals(!stateWritten, proposal.isOpen());
    if (proposal.isOpen()) proposal.reject();
    assertFalse(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    var after = accepted("third");
    var three = bytes();
    waiting(true, "fourth");
    proposal.reject();
    undoAllAndRedo(List.of(one, three), after);
  }

  @ParameterizedTest(name = "world {0}")
  @ValueSource(booleans = {true, false})
  void aRejectWithNothingAcceptedBeforeItKeepsTheOffersCopy(boolean inWorld) throws IOException {
    open(inWorld);
    var start = bytes();
    waiting(true, "second");
    var copy = proposal.checkpoint().orElseThrow().id();
    proposal.reject();
    assertEquals(start, bytes());
    assertFalse(proposal.isOpen());
    assertFalse(proposal.canUndoAccept());
    var kept = store(FileWrites.ATOMIC);
    assertEquals(copy, kept.current().orElseThrow().id());
    assertTrue(kept.previous().isEmpty());
  }
}
