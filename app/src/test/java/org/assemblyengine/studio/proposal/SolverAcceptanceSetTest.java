package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.StaleSetSite;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Accepting the review set of one `ae solve --stale` run: every offer or none, in one transaction
/// and one checkpoint, with a store chained through the set's earlier offers.
class SolverAcceptanceSetTest {
  private static final List<String> CHAIN = List.of("trunk", "bridge", "cut");
  @TempDir Path temp;
  private Path site;
  private StaleSetSite set;
  private Proposal proposal;
  private int checkpoints;
  private final SolverAcceptance.Host host =
      new SolverAcceptance.Host() {
        public boolean current() {
          return true;
        }

        public SolverAcceptance.Buffer buffer(Path path) {
          return null;
        }

        public String checkpoint() throws IOException {
          checkpoints++;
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
    set = StaleSetSite.create(site, CHAIN);
    StaleSetSite.put(site, SolverAcceptance.LOCK.toString(), "");
    proposal = Proposal.open(temp.resolve("checkpoints"), site);
  }

  private List<SolverOffer.Request> requests() {
    var parsed =
        assertInstanceOf(StaleSolveEvents.ReviewSet.class, StaleSolveEvents.parse(set.stdout(), 0));
    return parsed.jobs().stream()
        .map(job ->
            new SolverOffer.Request(
                job.id(),
                job.component(),
                new JobClient.Binding("design.ae", job.element(), Set.of("solved")),
                job.result().orElseThrow()))
        .toList();
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  /// Every file under the site but the job directories and the lock, by content.
  private Map<String, String> snapshot() throws IOException {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.filter(Files::isRegularFile).toList()) {
        var name = site.relativize(p).toString();
        if (!name.startsWith(".ae/")) state.put(name, Files.readString(p));
      }
    }
    return state;
  }

  // Plants: comparing each offer's store fingerprint with the store on disk instead of the chained
  // one refuses bridge as STORE_MODIFIED; letting the first offer that moves a file win leaves
  // "ground after trunk".
  @Test
  void theWholeSetIsAcceptedWithTheStoreTheLastJobLeft() throws Exception {
    var accepted = new SolverAcceptance(site).acceptSet(requests(), host);
    assertEquals(3, accepted.size());
    for (var element : CHAIN) assertEquals("solved " + element, read(StaleSetSite.data(element)));
    assertEquals("ground after cut", read(StaleSetSite.GROUND));
    assertEquals(1, checkpoints);
  }

  // Plant: committing each offer in its own transaction leaves trunk's solved file written when
  // bridge is refused.
  @Test
  void oneRefusedOfferRefusesTheSetAndChangesNothing() throws Exception {
    var before = snapshot();
    StaleSetSite.put(site, StaleSetSite.data("bridge"), "edited after the solve");
    before.put(StaleSetSite.data("bridge"), "edited after the solve");
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () -> new SolverAcceptance(site).acceptSet(requests(), host));
    assertEquals(SolverAcceptance.Check.DESTINATION_MODIFIED, refusal.check);
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  // Plant: taking the check out of SolverOffer.Request.supported() loses the sentence that names
  // the change, and Review is left with its own words.
  @Test
  void anOfferWithAChangeStudioCannotAcceptRefusesTheSetByNameAndWritesNothing() throws Exception {
    var before = snapshot();
    var requests = new ArrayList<>(requests());
    var design = site.resolve("design.ae").toUri().toString();
    requests.set(1, offering(requests.get(1), new WorkspaceEdit.Unsupported("designFile", design)));
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () -> new SolverAcceptance(site).acceptSet(requests, host));
    var sentence =
        "Studio can’t accept design file changes (designFile: design.ae) yet, so it refused the"
            + " whole result. No files changed.";
    assertEquals(sentence, refusal.getMessage());
    assertEquals(sentence, SolverAcceptance.refusalMessage(refusal));
    assertEquals(Optional.of(sentence), SolverAcceptance.unsupportedMessage(refusal));
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  // A solve that answers for several solved members offers a solved file for each, with its store,
  // if any, after them. Plant: a rule that only counts the changes takes the second solved file for
  // the store.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anOfferWithSeveralSolvedFilesRefusesTheSetAndWritesNothing(boolean stored) throws Exception {
    var before = snapshot();
    var requests = new ArrayList<>(requests());
    var result = requests.get(1).result();
    var changes = new ArrayList<>(result.edit().orElseThrow().changes());
    var first = (WorkspaceEdit.SolvedFile) changes.getFirst();
    changes.add(
        1,
        new WorkspaceEdit.SolvedFile(
            first.oldUri() + ".formation",
            first.newUri().replace(".solved", ".formation"),
            first.designUri(),
            first.version(),
            first.designFingerprint(),
            null,
            first.solutionFingerprint()));
    if (!stored) changes.removeLast();
    requests.set(1, with(requests.get(1), changes));
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () -> new SolverAcceptance(site).acceptSet(requests, host));
    assertEquals(
        "Studio can’t save these changes together. Studio can’t save this result as one change."
            + " Solve again.",
        refusal.getMessage());
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  private static SolverOffer.Request offering(
      SolverOffer.Request request, WorkspaceEdit.Change change) {
    var changes = new ArrayList<>(request.result().edit().orElseThrow().changes());
    changes.add(change);
    return with(request, changes);
  }

  private static SolverOffer.Request with(
      SolverOffer.Request request, List<WorkspaceEdit.Change> changes) {
    var result = request.result();
    return new SolverOffer.Request(
        request.job(),
        request.component(),
        request.binding(),
        new JobClient.Result(
            result.job(),
            result.outcome(),
            result.files(),
            result.report(),
            Optional.of(new WorkspaceEdit(changes)),
            result.refused()));
  }

  // Plant: a checkpoint that records only the first offer's files leaves bridge's and cut's
  // solved files after the undo.
  @Test
  void oneUndoRestoresEveryFileOfTheSet() throws Exception {
    var before = snapshot();
    new SolverAcceptance(site).acceptSet(requests(), host);
    proposal.undoSolve();
    assertEquals(before, snapshot());
  }

  // Plant: dropping the duplicate destination check lets the second offer overwrite the first.
  @Test
  void twoOffersForOneSolvedFileAreRefused() throws Exception {
    var requests = requests();
    var twice = List.of(requests.get(0), requests.get(0));
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () -> new SolverAcceptance(site).acceptSet(twice, host));
    assertEquals(SolverAcceptance.Check.INVALID_SOURCE, refusal.check);
  }

  // A set out of solve order compares bridge's capture with a store trunk has not yet left, so it
  // is refused, never reordered.
  @Test
  void aSetOutOfSolveOrderIsRefusedAtTheStore() throws Exception {
    var requests = requests();
    var before = snapshot();
    var reordered = List.of(requests.get(1), requests.get(0), requests.get(2));
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class,
            () -> new SolverAcceptance(site).acceptSet(reordered, host));
    assertEquals(SolverAcceptance.Check.STORE_MODIFIED, refusal.check);
    assertEquals(before, snapshot());
  }

  // A crash after every file moved and before the commit marker rolls the whole set back.
  // Plant: recovery that restores only the entries of one store leaves the solved files moved.
  @Test
  void anInterruptedSetIsRolledBackWhole() throws Exception {
    var before = snapshot();
    var acceptance = new SolverAcceptance(site);
    assertThrows(
        Crash.class,
        () ->
            acceptance.acceptAll(
                requests(),
                host,
                step -> {
                  if (step.equals("synced")) throw new Crash();
                }));
    new SolverAcceptance(site)
        .inspect(requests().getFirst(), () -> true, proposal::checkpointRolledBack);
    assertEquals(before, snapshot());
  }

  private static final class Crash extends Error {}
}
