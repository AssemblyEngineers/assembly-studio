package org.assemblyengine.studio.workspace.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Tracks filesystem work through worker exit and UI publication or abandonment.
public final class SessionOperations {
  private final Activity all = new Activity();
  private int writing;
  private boolean formatLocked;
  private final List<Runnable> afterFormat = new ArrayList<>();
  private @Nullable FormatSession formatSession;

  public FormatSession formatSession(org.assemblyengine.studio.cli.SiteCommandOwnership ownership) {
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

  public void setFormatLocked(boolean value) {
    checkEdt();
    if (formatLocked == value) return;
    formatLocked = value;
    if (!value) {
      var waiting = List.copyOf(afterFormat);
      afterFormat.clear();
      waiting.forEach(Runnable::run);
    }
    notifyAvailabilityChanged();
  }

  private final List<Runnable> availabilityListeners = new ArrayList<>();

  /// Quit waits for the session. Closing a single site needs only the writes belonging to it.
  public static final class Activity {
    private int pending;
    private final List<Runnable> idleCallbacks = new ArrayList<>();

    public boolean pending() {
      checkEdt();
      return pending > 0;
    }

    public void whenIdle(Runnable callback) {
      if (pending()) idleCallbacks.add(callback);
      else callback.run();
    }

    private boolean started() {
      return ++pending == 1;
    }

    private boolean finished() {
      if (--pending != 0) return false;
      idleCallbacks.forEach(SwingUtilities::invokeLater);
      idleCallbacks.clear();
      return true;
    }
  }

  /// Keeps actions in step with the file-operation reservation, including its release.
  public Runnable onAvailabilityChanged(Runnable listener) {
    checkEdt();
    availabilityListeners.add(listener);
    return () -> availabilityListeners.remove(listener);
  }

  private void notifyAvailabilityChanged() {
    List.copyOf(availabilityListeners).forEach(Runnable::run);
  }

  private static void checkEdt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Expected the UI thread.");
  }

  public Token begin() {
    return begin(false, null);
  }

  public Token beginRead() {
    return begin(true, null);
  }

  /// Startup recovery and the end of an agent turn can arrive while formatting owns the files.
  /// Queue their admission until the editor has published the formatted text.
  public void reserveWrite(Activity siteWrites, Consumer<Token> ready) {
    checkEdt();
    if (formatLocked) afterFormat.add(() -> reserveWrite(siteWrites, ready));
    else ready.accept(beginWrite(siteWrites));
  }

  Token beginWrite(Activity siteWrites) {
    return begin(false, siteWrites);
  }

  private Token begin(boolean readOnly, @Nullable Activity siteWrites) {
    checkEdt();
    if (formatLocked)
      throw new IllegalStateException("Wait for formatting and reloading design files to finish.");
    boolean started = all.started();
    if (siteWrites != null) siteWrites.started();
    if (!readOnly) started |= ++writing == 1;
    if (started) notifyAvailabilityChanged();
    return new Token(readOnly, siteWrites);
  }

  public boolean pending() {
    return all.pending();
  }

  /// Whether any operation that writes files is still running. A read leaves the files as they are,
  /// so work that only has to wait for writers can go ahead beside it.
  public boolean writing() {
    checkEdt();
    return writing != 0;
  }

  public void whenIdle(Runnable callback) {
    all.whenIdle(callback);
  }

  /// One running operation, from its start until it settles.
  public final class Token {
    private final boolean readOnly;
    private final @Nullable Activity siteWrites;
    private boolean workerExited;
    private boolean published;
    private boolean settled;

    private Token(boolean readOnly, @Nullable Activity siteWrites) {
      this.readOnly = readOnly;
      this.siteWrites = siteWrites;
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
        if (siteWrites != null) siteWrites.finished();
        boolean writesDone = !readOnly && --writing == 0;
        if (all.finished() || writesDone) notifyAvailabilityChanged();
      }
    }
  }
}
