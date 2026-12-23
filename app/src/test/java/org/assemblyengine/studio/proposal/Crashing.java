package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;

/// Makes a number of a restore's changes and then stops as a crash would, before the last of them
/// is recorded, so that only reopening the store can finish the restore.
final class Crashing implements FileWrites {
  /// Not an exception, so nothing on the way out treats the stopped restore as a failed one.
  static final class Crash extends Error {}

  private int left;

  Crashing(int changes) {
    left = changes;
  }

  @Override
  public void put(SitePath.Observation source, Path target) throws IOException {
    ATOMIC.put(source, target);
    step();
  }

  @Override
  public void delete(Path target) throws IOException {
    ATOMIC.delete(target);
    step();
  }

  private void step() {
    if (--left == 0) throw new Crash();
  }
}
