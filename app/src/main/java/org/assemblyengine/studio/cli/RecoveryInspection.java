package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.jspecify.annotations.Nullable;

/** A timestamped, read-only observation of local recovery records. */
public final class RecoveryInspection {
  /**
   * Store and index are inspected independently and are not an atomic filesystem snapshot. An empty
   * index means accepted receipt evidence was unavailable, so the index was not read.
   */
  public record Result(
      Instant observedAt,
      @Nullable Path site,
      ReceiptStoreInspection.Result store,
      Optional<OwnershipIndexInspection.Result> index) {}

  private RecoveryInspection() {}

  /** Inspects the site receipt store and, when accepted receipt evidence exists, its index. */
  public static Result inspect(@Nullable Path site) {
    Instant observedAt = Instant.now();
    Path normalizedSite = site == null ? null : site.toAbsolutePath().normalize();
    ReceiptStoreInspection.Result store = ReceiptStoreInspection.inspect(normalizedSite);
    Optional<OwnershipIndexInspection.Result> index =
        store
            .acceptedReceipts()
            .map(accepted -> OwnershipIndexInspection.inspect(normalizedSite, accepted));
    return new Result(observedAt, normalizedSite, store, index);
  }
}
