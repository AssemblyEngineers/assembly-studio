// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.io.IOException;
import java.time.LocalDate;

/// Where finished lines go.
@FunctionalInterface
interface LogOutput {
  /// Adds whole lines at the end of the log.
  ///
  /// @param day the day in UTC the lines belong to
  /// @param lines the lines in UTF-8, each with its line break
  /// @throws IOException when the lines are not in the log, or not all of them
  void append(LocalDate day, byte[] lines) throws IOException;
}
