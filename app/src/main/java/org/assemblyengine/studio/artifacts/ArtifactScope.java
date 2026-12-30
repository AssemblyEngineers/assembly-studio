package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/// The caller chooses a site or an inspected world once for the entire read.
record ArtifactScope(Path root, @Nullable WorldFormat format) {
  static ArtifactScope site(Path site) {
    return new ArtifactScope(site.toAbsolutePath().normalize(), null);
  }

  static ArtifactScope world(WorldFormat format) {
    return new ArtifactScope(format.root(), format);
  }

  Path receipts() {
    return root.resolve(format == null ? "receipts" : ".ae-world/history/entries");
  }

  Path plans() {
    return root.resolve(format == null ? ".ae/plans" : ".ae-world/plans");
  }

  Path historicalPlans() {
    return root.resolve(".ae-world/history/legacy/plans");
  }

  Path reviews() {
    return root.resolve(format == null ? ".ae/reviews" : ".ae-world/reviews");
  }

  Path snapshots() {
    return root.resolve(format == null ? ".ae/snapshots" : ".ae-world/snapshots");
  }

  Path manifests() {
    return root.resolve(format == null ? ".ae/manifests" : ".ae-world/manifests");
  }

  Path index() {
    return root.resolve(format == null ? "index" : ".ae-world/ownership");
  }

  Path pendingIndex() {
    return root.resolve(
        format == null ? ".ae/index/pending.json" : ".ae-world/ownership/pending.json");
  }

  void checkCurrent() throws IOException {
    if (format != null) format.checkCurrent();
  }

  void checkReceiptPath() throws IOException {
    checkCurrent();
    for (Path part = receipts(); part != null; part = part.getParent())
      if (Files.isSymbolicLink(part)) throw new IOException("Linked receipts path: " + part);
  }

  long importedReceipts() {
    var legacy = format == null ? null : format.legacy();
    return legacy == null ? 0 : legacy.receipts();
  }
}
