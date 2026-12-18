package org.assemblyengine.studio.forms;

import java.util.HashMap;
import java.util.Map;

/// The one write a form has in flight, and the versions of its inputs.
///
/// A form sends at most one write at a time: a setting's edit or the site's required setup. Each
/// can start only while no write is pending, and staging an edit never sends one, so one flag
/// serves both. Input versions only increase; a write compares the version it started with to tell
/// whether the person typed again before the host answered.
final class PendingWrite {
  private final Map<String, Integer> memberVersions = new HashMap<>();
  private int version;
  private boolean pending;

  void begin() {
    pending = true;
  }

  void end() {
    pending = false;
  }

  boolean pending() {
    return pending;
  }

  /// Records that the person changed a setting's input.
  void edited(String member) {
    memberVersions.put(member, ++version);
  }

  /// The version of every input together.
  int version() {
    return version;
  }

  /// The version of one setting's input; zero before it was first changed.
  int version(String member) {
    return memberVersions.getOrDefault(member, 0);
  }
}
