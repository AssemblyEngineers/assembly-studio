package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Supplier;

public final class MutationTestRuns {
  private MutationTestRuns() {}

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
