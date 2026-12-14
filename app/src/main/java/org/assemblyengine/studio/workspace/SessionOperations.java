package org.assemblyengine.studio.workspace;

import javax.swing.SwingUtilities;

/** Tracks filesystem work through worker exit and UI publication or abandonment. */
public final class SessionOperations {
  private int pending;
  private int writing;
  private boolean formatLocked;
  private FormatSession formatSession;

  FormatSession formatSession(org.assemblyengine.studio.cli.SiteCommandOwnership ownership) {
    checkEdt();
    if (formatSession == null) formatSession = new FormatSession(ownership, this);
    else if (!formatSession.uses(ownership))
      throw new IllegalArgumentException("Session ownership differs.");
    return formatSession;
  }

  public boolean formatLocked() {
    checkEdt();
    return formatLocked;
  }

  void setFormatLocked(boolean value) {
    checkEdt();
    if (formatLocked == value) return;
    formatLocked = value;
    notifyAvailabilityChanged();
  }

  private final java.util.List<Runnable> idleCallbacks = new java.util.ArrayList<>();
  private final java.util.List<Runnable> availabilityListeners = new java.util.ArrayList<>();

  /// Keeps actions in step with the file-operation reservation, including its release.
  Runnable onAvailabilityChanged(Runnable listener) {
    checkEdt();
    availabilityListeners.add(listener);
    return () -> availabilityListeners.remove(listener);
  }

  private void notifyAvailabilityChanged() {
    java.util.List.copyOf(availabilityListeners).forEach(Runnable::run);
  }

  private static void checkEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Expected the UI thread.");
  }

  public Token begin() {
    return begin(false);
  }

  public Token beginRead() {
    return begin(true);
  }

  private Token begin(boolean readOnly) {
    checkEdt();
    if (formatLocked)
      throw new IllegalStateException("Wait for formatting and reloading design files to finish.");
    boolean started = ++pending == 1;
    if (!readOnly) started |= ++writing == 1;
    if (started) notifyAvailabilityChanged();
    return new Token(readOnly);
  }

  public boolean pending() {
    checkEdt();
    return pending != 0;
  }

  /// Whether any operation that writes files is still running. A read leaves the files as they are,
  /// so work that only has to wait for writers can go ahead beside it.
  public boolean writing() {
    checkEdt();
    return writing != 0;
  }

  void whenIdle(Runnable callback) {
    checkEdt();
    if (pending == 0) callback.run();
    else idleCallbacks.add(callback);
  }

  public final class Token {
    private final boolean readOnly;
    private boolean workerExited;
    private boolean published;
    private boolean settled;

    private Token(boolean readOnly) {
      this.readOnly = readOnly;
    }

    /// Releases admission without claiming a worker exited. Never valid for an accepted write.
    public void abandonRead() {
      checkEdt();
      if (!readOnly) throw new IllegalStateException("A write cannot be abandoned");
      finish();
    }

    public void workerExited() {
      checkEdt();
      workerExited = true;
      settle();
    }

    public void published() {
      checkEdt();
      published = true;
      settle();
    }

    private void settle() {
      if (workerExited && published) finish();
    }

    private void finish() {
      if (!settled) {
        settled = true;
        pending--;
        boolean writesDone = !readOnly && --writing == 0;
        if (pending == 0) {
          var callbacks = java.util.List.copyOf(idleCallbacks);
          idleCallbacks.clear();
          callbacks.forEach(SwingUtilities::invokeLater);
          notifyAvailabilityChanged();
        } else if (writesDone) {
          notifyAvailabilityChanged();
        }
      }
    }
  }
}
