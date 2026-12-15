package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.cli.ProcessRunner.Descendants;
import org.assemblyengine.studio.cli.ProcessRunner.DirectTermination;
import org.assemblyengine.studio.cli.ProcessRunner.Launch;
import org.assemblyengine.studio.cli.ProcessRunner.Lifecycle;

final class ProcessAssertions {
  private ProcessAssertions() {}

  /// Descendant sampling may miss a short-lived child even when the direct exit is observed.
  static void assertCompletedLifecycle(Lifecycle lifecycle) {
    assertEquals(Launch.LAUNCHED, lifecycle.launch());
    assertEquals(DirectTermination.EXIT_OBSERVED, lifecycle.direct());
    assertFalse(lifecycle.releaseBlocked());
    assertTrue(lifecycle.unobservedDescendantsPossible());
    assertTrue(
        lifecycle.descendants() == Descendants.NONE_OBSERVED
            || lifecycle.descendants() == Descendants.OBSERVED_EXITED,
        lifecycle::toString);
  }
}
