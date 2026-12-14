package org.assemblyengine.studio.cli;

import java.time.Duration;
import java.util.function.Supplier;

public final class MutationTestRuns {
  private MutationTestRuns() {}

  public static MutationRuns create(Supplier<MutationRuns.Command> commands, Duration timeout) {
    return new MutationRuns(commands, timeout);
  }
}
