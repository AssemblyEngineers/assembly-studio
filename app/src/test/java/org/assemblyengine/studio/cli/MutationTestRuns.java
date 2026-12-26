package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Supplier;

public final class MutationTestRuns {
  private MutationTestRuns() {}

  /// Makes the reading of every report of these runs end in `error`.
  public static void failReading(MutationRuns runs, Error error) {
    runs.reading =
        (observation, review) -> {
          throw error;
        };
  }

  /// The review of an Apply at the fewest bytes of a request that still offer it, which for a plan
  /// of a few hundred cells is close to too large.
  public static MutationReview reviewAtTheMostBytes(
      Engine engine, Path site, Path config, String server, String plan)
      throws MutationReview.ReviewException {
    long low = 1;
    long high = 1 << 20;
    while (low < high) {
      long middle = (low + high) / 2;
      try {
        within(middle, engine, site, config, server, plan);
        high = middle;
      } catch (MutationReview.ReviewException refused) {
        if (refused.reason() != MutationReview.Failure.TOO_LARGE_FOR_SERVER) throw refused;
        low = middle + 1;
      }
    }
    return within(low, engine, site, config, server, plan);
  }

  private static MutationReview within(
      long bytes, Engine engine, Path site, Path config, String server, String plan)
      throws MutationReview.ReviewException {
    var usual = MutationReview.LIMITS;
    var limits =
        new MutationReview.Limits(
            usual.entries(),
            usual.depth(),
            usual.bytes(),
            usual.records(),
            bytes,
            usual.requestCells());
    return MutationReview.capture(
        MutationReview.Mode.APPLY, engine.executable(), site, config, server, plan, engine, limits);
  }

  public static MutationRuns create(Supplier<MutationRuns.Command> commands, Duration timeout) {
    return new MutationRuns(commands, timeout);
  }

  public static MutationRuns withRecovery(
      Path preferencesDirectory, Supplier<MutationRuns.Command> commands, Duration timeout) {
    return new MutationRuns(
        new SiteCommandOwnership(),
        commands,
        timeout,
        MutationEvidence::inspect,
        preferencesDirectory);
  }

  public static MutationRuns create(
      Supplier<MutationRuns.Command> commands,
      Duration timeout,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections) {
    return new MutationRuns(commands, timeout, inspections);
  }

  public static MutationRuns create(
      SiteCommandOwnership ownership, Supplier<MutationRuns.Command> commands, Duration timeout) {
    return new MutationRuns(ownership, commands, timeout, MutationEvidence::inspect);
  }
}
