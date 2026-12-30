package org.assemblyengine.studio.shell;

import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;

/// One recent site as Welcome shows it, with what Studio has learned about its folder.
///
/// The identity of a choice is the folder. Its history metadata may change while a check for the
/// folder is still running, and that check still answers for the same choice.
public final class RecentChoice {
  /// What a folder check has found so far. Only a check changes it.
  enum State {
    CHECKING,
    AVAILABLE,
    MISSING,
    UNREACHABLE,
    /// The folder holds a world that only a newer Studio can open.
    NEWER
  }

  private RecentSite site;
  private State state = State.CHECKING;
  private boolean previousCheckFailed;
  private boolean firstCheck = true;

  RecentChoice(RecentSite site) {
    this.site = site;
  }

  public RecentSite site() {
    return site;
  }

  public boolean available() {
    return state == State.AVAILABLE;
  }

  public boolean unreachable() {
    return state == State.UNREACHABLE;
  }

  public boolean checking() {
    return state == State.CHECKING;
  }

  public boolean missing() {
    return state == State.MISSING;
  }

  public boolean needsNewerStudio() {
    return state == State.NEWER;
  }

  State state() {
    return state;
  }

  /// True while the folder has never been checked, so no answer has been seen yet.
  boolean awaitingFirstCheck() {
    return firstCheck;
  }

  /// True when the last finished check could not reach the folder, so Retry stays on offer while
  /// the next check runs.
  boolean lastCheckFailed() {
    return previousCheckFailed;
  }

  void replaceSite(RecentSite site) {
    this.site = site;
  }

  void startChecking() {
    state = State.CHECKING;
  }

  /// Records a finished check and returns the state it replaced.
  State finishCheck(State found) {
    var before = state;
    state = found;
    previousCheckFailed = found == State.UNREACHABLE;
    firstCheck = false;
    return before;
  }
}
