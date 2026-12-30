package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckpointReviewTest {
  @TempDir Path temp;

  @Test
  void rejectRequiresTheRestorationThatWasConfirmed() throws IOException {
    var root = Files.createDirectory(temp.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site bridge { language = 1 }\n");
    var design = Files.writeString(root.resolve("bridge.ae"), "before\n");
    var site = DemoSite.openLocal(root);
    try (var lsp = site.lsp()) {
      var checkpoints = new CheckpointReview(site, lsp, context -> null, () -> {});
      var opened = checkpoints.open(temp.resolve("checkpoints"));
      var proposal = opened.proposal();
      proposal.start(Optional.empty());
      Files.writeString(design, "proposed\n");
      var confirmed = proposal.pendingReject();

      var added = Files.writeString(root.resolve("ramp.ae"), "added\n");
      assertThrows(IOException.class, () -> checkpoints.reject(proposal, confirmed));
      assertTrue(proposal.isOpen());
      assertEquals("proposed\n", Files.readString(design));
      assertEquals("added\n", Files.readString(added));
      assertTrue(proposal.savedCheckpoints().isEmpty());

      var samePaths = proposal.pendingReject();
      Files.writeString(design, "newer external save\n");
      assertThrows(IOException.class, () -> checkpoints.reject(proposal, samePaths));
      assertEquals("newer external save\n", Files.readString(design));
      assertTrue(proposal.savedCheckpoints().isEmpty());

      var rejected = checkpoints.reject(proposal, proposal.pendingReject());
      assertEquals(List.of("bridge.ae"), rejected.restoration().written());
      assertEquals(List.of("ramp.ae"), rejected.restoration().deleted());
      assertEquals("before\n", Files.readString(design));
      assertFalse(Files.exists(added));
      assertFalse(proposal.isOpen());
      assertEquals(proposal.savedCheckpoints().getFirst().id(), rejected.backup());
    }
  }

  @Test
  void undoingAKeepNamesWhatItLeaves() throws IOException {
    var root = Files.createDirectory(temp.resolve("site")).toRealPath();
    Files.writeString(root.resolve("site.ae"), "site bridge { language = 1 }\n");
    var shared = Files.createDirectories(root.resolve("shared"));
    Files.writeString(shared.resolve("wall.aekit"), "shared\n");
    var kits = Files.createDirectory(root.resolve("data")).resolve("kits");
    Files.createSymbolicLink(kits, shared);
    var proposal = Proposal.open(temp.resolve("checkpoints"), root);
    proposal.startAgentTurn(Optional.empty());
    Files.delete(kits);
    Files.writeString(Files.createDirectory(kits).resolve("wall.aekit"), "own\n");
    var accepted =
        proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());

    proposal.replayAcceptance(accepted, false);

    assertEquals(
        "Keep undone. The agent’s changes are open for review again. Some files were left as they"
            + " are: data/kits/wall.aekit (its folder was a link that Studio doesn’t restore).",
        ProposalHistory.reopenedReviewMessage(accepted));
    assertEquals("own\n", Files.readString(kits.resolve("wall.aekit")));
  }

  @Test
  void opensTheInspectedAssemblyAndResumesItsReviewWithoutRestoringTheHeaders() throws IOException {
    var root = Files.createDirectory(temp.resolve("project")).toRealPath();
    var assembly = Files.createDirectory(root.resolve("bay"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(assembly.resolve("assembly.ae"), "assembly bay {}");
    var format = Files.createDirectories(root.resolve(".ae-world")).resolve("format.json");
    Files.writeString(format, "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var design = Files.writeString(assembly.resolve("door.ae"), "before");
    var origin = new WorldInspection.Point(0, 0, 0);
    var inspected =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", origin, origin),
            new WorldInspection.Pending(
                ".ae-world/ownership/pending.json", "index", "ae world settle"));
    var site = DemoSite.openWorld(inspected);
    try (var lsp = site.lsp()) {
      var review = new CheckpointReview(site, lsp, context -> null, () -> {});
      var checkpoints = temp.resolve("checkpoints");
      var proposal = review.open(checkpoints).proposal();
      proposal.start(Optional.empty());
      Files.writeString(design, "edited");
      var resumed = review.open(checkpoints).proposal();
      assertTrue(resumed.isOpen());
      assertEquals(
          proposal.checkpoint().orElseThrow().id(), resumed.checkpoint().orElseThrow().id());
      var restore = resumed.pendingReject();
      assertEquals(List.of("bay/door.ae"), restore.plan().written());
      review.reject(resumed, restore);
      assertEquals("before", Files.readString(design));
      Files.writeString(format, "{\"features\":[],\"format\":2,\"world\":\"other\"}");
      var refused = review.open(checkpoints);
      assertNull(refused.proposal());
      assertTrue(refused.reason().contains("format.json"));
    }
  }
}
