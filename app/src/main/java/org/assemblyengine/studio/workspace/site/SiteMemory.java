package org.assemblyengine.studio.workspace.site;

import java.awt.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.function.UnaryOperator;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.jspecify.annotations.Nullable;

/// One window's hold on its site's remembered state: what was saved when it opened, and the saving
/// of what changes, a moment after it changes and once more when the window closes.
///
/// The window gives [#begin] a function that reads its live state into a [SiteState], once it has
/// put the saved state back. Until then a change is ignored and a close writes nothing, so a window
/// that has not yet restored what it found cannot overwrite it with its defaults. Parts the window
/// does not own, the server and regions, are changed with [#update] and kept as they were
/// otherwise.
///
/// The state is read and changed on the event thread. The file is written on a thread of its own,
/// one write at a time and in order, so a slow disk never holds the window.
public final class SiteMemory {
  private static final String SAVE_PROBLEM = "site.retry-save-view";
  private static final String VIEW_NOT_SAVED = "Studio couldn’t save this site’s view settings.";
  public static final String SETTINGS_FOLDER =
      "Check that you can write to Studio’s settings folder.";

  /// Where a failed save of the site's view settings is reported, with the action that retries it.
  @FunctionalInterface
  public interface SaveFeedback {
    /// A null failure clears the last problem.
    void update(@Nullable Throwable failure, @Nullable Runnable retry);
  }

  /// The disk result passed from site opening into the new window.
  public record Prepared(SiteStateStore store, SiteState saved, SiteState.Tabs restorable) {}

  private final SiteStateStore store;
  private final SaveFeedback feedback;
  private final Timer pause;
  private final SiteState saved;
  private SiteState current;
  private @Nullable SiteState written;
  private @Nullable UnaryOperator<SiteState> capture;
  private boolean closed;
  private boolean reported;
  private boolean retrying;
  private long saveGeneration;
  private @Nullable ServerUpdate latestServer;

  /// Every form and the Servers window update the same destination. Reserve the choice when it is
  /// made, before its disk check. Even a refused later choice retires all earlier replies.
  public ServerUpdate beginServerUpdate() {
    latestServer = new ServerUpdate();
    return latestServer;
  }

  /// One choice of server, reserved when it is made. It is remembered only while no later choice
  /// was reserved and the site is open.
  public final class ServerUpdate {
    private ServerUpdate() {}

    public boolean current() {
      return !closed && this == latestServer;
    }

    public void remember(Path file, String name, SiteState.@Nullable ServerFacts facts) {
      if (!current()) return;
      latestServer = null;
      update(state -> state.withServers(file, name, facts));
    }
  }

  private SiteMemory(Prepared prepared, int pauseMillis, SaveFeedback feedback) {
    this.store = prepared.store();
    this.feedback = feedback;
    this.saved = prepared.saved();
    this.current = saved;
    this.written = saved;
    this.pause = new Timer(pauseMillis, event -> save());
    pause.setRepeats(false);
  }

  public static Prepared prepare(Path root, SiteScope scope) {
    return prepare(scope.windowSettings(root), scope.root());
  }

  /// Loads the remembered state on the site-opening worker.
  public static Prepared prepare(Path root, Path site) {
    var store = SiteStateStore.open(root, site);
    var saved = store.remembered();
    var tabs = saved.tabs();
    return new Prepared(
        store,
        saved,
        new SiteState.Tabs(
            tabs.open().stream()
                .filter(tab -> Files.isRegularFile(site.resolve(tab.file())))
                .toList(),
            tabs.active()));
  }

  public static SiteMemory open(Prepared prepared, int pauseMillis, SaveFeedback feedback) {
    return new SiteMemory(prepared, pauseMillis, feedback);
  }

  public static SiteMemory open(
      Prepared prepared, int pauseMillis, Component owner, StatusBar status) {
    return open(
        prepared,
        pauseMillis,
        (failure, retry) -> {
          if (failure == null) {
            status.clearProblem(SAVE_PROBLEM);
          } else {
            status.problem(
                SAVE_PROBLEM,
                VIEW_NOT_SAVED,
                "status.details",
                "Details",
                () ->
                    ProblemDetails.show(
                        owner,
                        "Save view settings",
                        VIEW_NOT_SAVED,
                        SETTINGS_FOLDER,
                        failure.toString(),
                        "status.retry",
                        retry));
          }
        });
  }

  /// What was saved before this window opened.
  public SiteState saved() {
    return saved;
  }

  /// The folder the state is kept in, for tests.
  Path directory() {
    return store.directory();
  }

  /// Starts saving. `capture` takes the state as last saved and returns it with the window's live
  /// parts read into it. The initial capture also saves migrations made while restoring.
  public void begin(UnaryOperator<SiteState> reader) {
    if (closed) return;
    capture = reader;
    changed();
  }

  /// Whether [#begin] has been called, so changes are being kept.
  public boolean saving() {
    return capture != null && !closed;
  }

  /// Something the window shows changed, so the state is saved after a short pause. A burst of
  /// changes, such as a drag of the camera, is one save.
  public void changed() {
    if (saving()) pause.restart();
  }

  /// Changes the parts the window does not own, such as the server and the region a fetch used, and
  /// saves.
  public void update(UnaryOperator<SiteState> edit) {
    if (closed) return;
    current = edit.apply(current);
    changed();
  }

  /// The state now: what was saved, with what [#update] changed since.
  public SiteState state() {
    return current;
  }

  /// Reads the window's state now and queues it for writing at once, unless it is what was queued
  /// last. Does nothing before [#begin] or after [#close].
  public void save() {
    if (!saving()) return;
    read();
    write(current);
  }

  private void read() {
    // Both callers are behind saving(), which is false until a reader is there.
    var reader = Objects.requireNonNull(capture);
    try {
      current = reader.apply(current);
    } catch (RuntimeException unreadable) {
      // A window that cannot say what it shows leaves the state as it was. The message can name
      // the site's files, so only where the failure happened is recorded.
      System.getLogger(SiteMemory.class.getName())
          .log(
              System.Logger.Level.WARNING,
              "Studio couldn’t read this window’s view settings: {0} at {1}",
              unreadable.getClass().getName(),
              unreadable.getStackTrace().length == 0 ? "unknown" : unreadable.getStackTrace()[0]);
    }
  }

  private void write(SiteState state) {
    if (state.equals(written)) return;
    written = state;
    long generation = ++saveGeneration;
    store
        .queueSave(state)
        .whenCompleteAsync(
            (ignored, failure) -> saved(generation, failure), SwingUtilities::invokeLater);
  }

  private void saved(long generation, @Nullable Throwable failure) {
    if (generation != saveGeneration) return;
    if (closed) {
      if (failure != null) {
        System.getLogger(SiteMemory.class.getName())
            .log(System.Logger.Level.WARNING, VIEW_NOT_SAVED, failure);
      }
      return;
    }
    if (failure == null) {
      if (reported) feedback.update(null, null);
      reported = false;
      retrying = false;
      return;
    }
    written = null;
    if (reported && !retrying) return;
    retrying = false;
    reported = true;
    var detail = failure instanceof CompletionException ? failure.getCause() : failure;
    feedback.update(detail, this::retry);
  }

  private void retry() {
    if (!saving()) return;
    retrying = true;
    // A newer automatic save may already be in flight; let that attempt finish.
    if (written == null) {
      pause.stop();
      save();
    }
  }

  /// Queues one final captured state without waiting for disk. Safe to call twice.
  public void close() {
    if (closed) return;
    pause.stop();
    if (saving()) {
      read();
      write(current);
    }
    closed = true;
  }
}
