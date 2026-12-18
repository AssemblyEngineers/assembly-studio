package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.demo.DemoSite;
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
}
