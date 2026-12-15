package org.assemblyengine.studio.cli;

/// Apply and rollback use the same zero-based stage identities in Engine output and local records.
/// Studio counts those stages from one when naming them for builders.
public final class StagePresentation {
  private StagePresentation() {}

  public static long number(long engineIndex) {
    return engineIndex + 1;
  }
}
