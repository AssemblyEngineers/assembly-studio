package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.proposal.Proposal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SolveUndoneNoteTest {
  @TempDir Path temp;

  // Plant: an undo that says the earlier files are back while one it wrote was passed over.
  @Test
  void anUndoThatCouldNotPutAFileBackNamesIt() throws IOException {
    var site = Files.createDirectory(temp.resolve("site"));
    Files.writeString(site.resolve("design.ae"), "road trunk {\n}\n");
    var store = CheckpointStore.open(temp.resolve("checkpoints"), site);
    store.create(Optional.empty());
    Files.writeString(site.resolve("design.ae"), "road trunk {\n}\nroad spur {\n}\n");
    store.accept(Optional.empty());

    var whole = acceptance(store, List.of("design.ae"));
    var partial = acceptance(store, List.of("design.ae", "data/solved/trunk.shape"));

    assertEquals(
        "Solve undone. The earlier files are back in place.", ProposalHistory.undone(whole));
    assertEquals(
        "Solve undone. Not put back: data/solved/trunk.shape (this checkpoint does not cover it).",
        ProposalHistory.undone(partial));
  }

  private static Proposal.Acceptance acceptance(CheckpointStore store, List<String> wrote) {
    return new Proposal.Acceptance(store.retainAcceptance(wrote), wrote, null, false);
  }
}
