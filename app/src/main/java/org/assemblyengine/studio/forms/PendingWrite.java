package org.assemblyengine.studio.forms;

import java.util.HashMap;
import java.util.Map;

/// The writes a form has in flight, and the versions of its inputs.
///
/// A form sends one write at a time, a setting's edit or the site's required setup, except while
/// its host holds a save for a design check. Edits made meanwhile are sent behind it, so settings
/// are counted by name. Staging an edit never sends one. Input versions only increase; a write
/// compares the version it started with to tell whether the person typed again before the host
/// answered.
final class PendingWrite {
  private final Map<String, Integer> memberVersions = new HashMap<>();
  private final Map<String, Integer> writing = new HashMap<>();
  private int version;
  private boolean pending;

  void begin() {
    pending = true;
  }

  void begin(String member) {
    writing.merge(member, 1, Integer::sum);
  }

  void end() {
    pending = false;
  }

  void end(String member) {
    var left = writing.getOrDefault(member, 0) - 1;
    if (left > 0) writing.put(member, left);
    else writing.remove(member);
  }

  boolean pending() {
    return pending || !writing.isEmpty();
  }

  boolean pending(String member) {
    return writing.containsKey(member);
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
