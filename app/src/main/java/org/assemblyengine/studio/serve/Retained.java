package org.assemblyengine.studio.serve;

import java.util.Map;

/// Which compile a workspace reply was answered from, since only the latest bound snapshot is
/// retained.
///
/// @param compile the number of the compile that bound the retained snapshot
/// @param snapshot the identity of that snapshot, which a later request may name
/// @param versions the version of each file the compile used, by path
/// @param stale whether the latest compile is unfinished or ended with findings; the snapshot may
///   still be of the current text, which `versions` tells
public record Retained(
    long compile, String snapshot, Map<String, Integer> versions, boolean stale) {
  public Retained {
    versions = Map.copyOf(versions);
  }

  static Retained of(Object json) {
    return new Retained(
        Wire.integer(json, "compile"),
        Wire.string(json, "snapshot"),
        Wire.versions(json, "versions"),
        Wire.flag(json, "stale"));
  }
}
