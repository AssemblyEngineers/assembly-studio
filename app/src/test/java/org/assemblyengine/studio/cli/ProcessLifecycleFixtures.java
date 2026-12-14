package org.assemblyengine.studio.cli;

/** Lifecycle observations used when tests construct process results directly. */
public final class ProcessLifecycleFixtures {
  private ProcessLifecycleFixtures() {}

  public static ProcessRunner.Lifecycle notLaunched() {
    return new ProcessRunner.Lifecycle(
        ProcessRunner.Launch.NOT_LAUNCHED,
        ProcessRunner.DirectTermination.NOT_APPLICABLE,
        ProcessRunner.Descendants.NOT_APPLICABLE,
        false);
  }

  public static ProcessRunner.Lifecycle exited() {
    return new ProcessRunner.Lifecycle(
        ProcessRunner.Launch.LAUNCHED,
        ProcessRunner.DirectTermination.EXIT_OBSERVED,
        ProcessRunner.Descendants.NONE_OBSERVED,
        true);
  }

  public static ProcessRunner.Lifecycle unknown() {
    return new ProcessRunner.Lifecycle(
        ProcessRunner.Launch.LAUNCHED,
        ProcessRunner.DirectTermination.UNKNOWN,
        ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN,
        true);
  }
}
