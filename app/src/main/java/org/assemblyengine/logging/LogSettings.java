// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.nio.file.Path;
import java.time.InstantSource;
import org.slf4j.event.Level;

/// How one program logs.
///
/// @param folder the folder of its log files, which [LogFolder] finds
/// @param filePrefix what the names of its files start with, so that programs can share a folder
/// @param home the user's home folder, which the files show as `~`
/// @param level the least important level that is written
/// @param clock gives the time of each line
public record LogSettings(
    Path folder, String filePrefix, Path home, Level level, InstantSource clock) {}
