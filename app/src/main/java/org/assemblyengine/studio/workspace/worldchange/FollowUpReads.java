package org.assemblyengine.studio.workspace.worldchange;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.contracts.TileGrid;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// The reads that follow a world command: which ones the review offers, and which are still owed.
///
/// A read changes nothing in the world. Nothing here can name the command itself, so retrying a
/// read can never send the write again.
///
/// @param invocations the reads, in the order they run
/// @param note why there are none, or what Studio does with their result, or empty
record FollowUpReads(List<Invocation> invocations, String note) {

  FollowUpReads {
    invocations = List.copyOf(invocations);
  }

  /// The site's region on the same server, through the same servers file and engine as the command.
  /// Without a saved region, or with another engine chosen since, none are offered and the result
  /// says the world was not read.
  ///
  /// @param current the engine chosen now, which must be the one the review froze
  /// @param region the site's saved region, or null
  static FollowUpReads planned(
      MutationReview frozen, Optional<Engine> current, SiteState.@Nullable Region region) {
    var engine = current.filter(e -> e.executable().equals(frozen.executable()));
    if (engine.isEmpty())
      return none(
          "The engine changed since this review, so Studio can’t read the world afterwards.");
    if (region == null)
      return none(
          "No world region is saved for this site, so fetch the world afterwards to see the"
              + " result.");
    if (!sameDimension(region.dimension(), dimension(frozen)))
      return none(
          "The saved region is in "
              + region.dimension()
              + ", not the dimension of this command, so fetch the world afterwards.");
    try {
      var reads =
          FetchWorld.invocations(
                  engine.orElseThrow(),
                  frozen.site(),
                  frozen.config(),
                  frozen.server().name(),
                  region.dimension(),
                  TileGrid.argument(
                      region.chunkX(), region.chunkZ(), region.countX(), region.countZ()))
              .stream()
              .map(read -> read.inWorld(frozen.world()))
              .toList();
      String note =
          frozen.mode() == MutationReview.Mode.APPLY
              ? ""
              : "With a supported engine, Studio then compares saved block samples with the"
                  + " original block states at rollback positions. The comparison uses local"
                  + " files.";
      return new FollowUpReads(reads, note);
    } catch (IllegalArgumentException unusable) {
      return none("The saved region cannot be read again, so fetch the world afterwards.");
    }
  }

  private static FollowUpReads none(String note) {
    return new FollowUpReads(List.of(), note);
  }

  /// The reads a retry may still run.
  ///
  /// @param reads what remains, in order
  /// @param blockListOnly whether the snapshot is already saved and only the block list is owed
  record Outstanding(List<Invocation> reads, boolean blockListOnly) {
    static final Outstanding NONE = new Outstanding(List.of(), false);

    Outstanding {
      reads = List.copyOf(reads);
    }

    /// @param state where the verification stands, or null when this window cannot see it
    static Outstanding of(@Nullable State state) {
      if (state == null) return NONE;
      return new Outstanding(state.outstandingReads(), state.waitingForRegistry());
    }

    boolean any() {
      return !reads.isEmpty();
    }
  }

  /// The dimension the reviewed plan or receipt names, or null when neither says.
  private static @Nullable String dimension(MutationReview frozen) {
    return frozen
        .planMetadata()
        .map(MutationArtifactInspection.Plan::dimension)
        .or(() -> frozen.receiptMetadata().map(MutationArtifactInspection.Receipt::dimension))
        .orElse(null);
  }

  private static boolean sameDimension(String region, @Nullable String command) {
    if (command == null) return true;
    return region.replaceFirst("^minecraft:", "").equals(command.replaceFirst("^minecraft:", ""));
  }
}
