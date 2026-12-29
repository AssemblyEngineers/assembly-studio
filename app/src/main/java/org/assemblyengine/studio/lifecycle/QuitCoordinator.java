package org.assemblyengine.studio.lifecycle;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.jspecify.annotations.Nullable;

/// Coordinates quit requests on the event dispatch thread.
public final class QuitCoordinator {
  private static final System.Logger LOG = System.getLogger(QuitCoordinator.class.getName());
  static final long CLEANUP_TIMEOUT_MILLIS = 8_000;

  /// Schedules the post-confirmation deadline and returns its cancellation callback.
  @FunctionalInterface
  public interface Deadline {
    Runnable schedule(Runnable expired);
  }

  /// A participant prepares a close, or returns null to cancel quit.
  @FunctionalInterface
  public interface Participant {
    void prepareClose(Consumer<@Nullable PreparedClose> completed);
  }

  /// Both callbacks run on the EDT without opening a nested event loop. Validation must be
  /// side-effect free except for user feedback; commit closes the prepared participant.
  public record PreparedClose(BooleanSupplier valid, Runnable commit) {}

  private record Pending(Participant participant, PreparedClose close) {}

  private record Request(
      Runnable completed,
      Runnable cancelled,
      Runnable afterWindowsClose,
      Consumer<Runnable> cleanup,
      @Nullable Runnable hardExit) {}

  private final ChildProcesses children;
  private final Executor background;
  private final Executor eventThread;
  private final List<Participant> participants = new ArrayList<>();
  private final Deadline deadline;
  private boolean quitting;
  private @Nullable Participant awaiting;
  private @Nullable Runnable awaitingRemoval;

  public QuitCoordinator() {
    this(
        ChildProcesses.shared(),
        // Not a daemon thread: once the windows close it is what keeps the JVM alive until the
        // children are gone.
        task -> new Thread(task, "studio-stop-children").start(),
        SwingUtilities::invokeLater);
  }

  /// @param children stopped once the user has confirmed quitting
  /// @param background runs the stop, which waits on processes and so must not be the event thread
  /// @param eventThread runs the final completion callback
  public QuitCoordinator(ChildProcesses children, Executor background, Executor eventThread) {
    this(children, background, eventThread, QuitCoordinator::scheduleDeadline);
  }

  /// The deadline bounds cleanup only, never user approval or dirty-buffer preparation.
  public QuitCoordinator(
      ChildProcesses children, Executor background, Executor eventThread, Deadline deadline) {
    this.children = children;
    this.background = background;
    this.eventThread = eventThread;
    this.deadline = deadline;
  }

  /// Installs the native application quit handler when the desktop supports it.
  public static void installNativeHandler(BiConsumer<Runnable, Runnable> requestQuit) {
    if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return;
    var desktop = Desktop.getDesktop();
    if (!desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) return;
    desktop.setQuitHandler((event, response) ->
        SwingUtilities.invokeLater(
            () -> requestQuit.accept(response::performQuit, response::cancelQuit)));
  }

  /// Registers an open window and returns a callback to remove its registration.
  public Runnable register(Participant participant) {
    participants.add(participant);
    return () -> {
      participants.remove(participant);
      if (participant == awaiting && awaitingRemoval != null) awaitingRemoval.run();
    };
  }

  /// Requests each window in turn. A concurrent request is cancelled immediately.
  public void requestQuit(Runnable completed, Runnable cancelled) {
    requestQuit(completed, cancelled, Runnable::run);
  }

  /// After close commits and child shutdown, starts final cleanup off the EDT. Cleanup must call
  /// its argument when finished; the shared deadline also covers cleanup that never calls back.
  public void requestQuit(Runnable completed, Runnable cancelled, Consumer<Runnable> cleanup) {
    requestQuit(completed, cancelled, cleanup, null);
  }

  /// A process owner can supply a signal-only final exit that does not depend on EDT or logging.
  public void requestQuit(
      Runnable completed,
      Runnable cancelled,
      Consumer<Runnable> cleanup,
      @Nullable Runnable hardExit) {
    requestQuit(completed, cancelled, () -> {}, cleanup, hardExit);
  }

  /// The process owner may also close auxiliary windows after the approved close commits on EDT.
  public void requestQuit(
      Runnable completed,
      Runnable cancelled,
      Runnable afterWindowsClose,
      Consumer<Runnable> cleanup,
      @Nullable Runnable hardExit) {
    if (quitting) {
      cancelled.run();
      return;
    }
    quitting = true;
    Set<Participant> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    next(
        visited,
        new ArrayList<>(),
        new Request(completed, cancelled, afterWindowsClose, cleanup, hardExit));
  }

  private void next(Set<Participant> visited, List<Pending> pending, Request request) {
    Participant next =
        participants.stream().filter(p -> !visited.contains(p)).findFirst().orElse(null);
    if (next == null) {
      if (pending.stream()
          .filter(p -> participants.contains(p.participant()))
          .anyMatch(p -> !p.close().valid().getAsBoolean())) {
        quitting = false;
        request.cancelled().run();
        return;
      }
      // Snapshot before disposal: one accepted close can unregister other accepted participants.
      var accepted = pending.stream().filter(p -> participants.contains(p.participant())).toList();
      finishQuit(accepted, request);
      return;
    }
    visited.add(next);
    boolean[] answered = {false};
    awaiting = next;
    awaitingRemoval =
        () -> {
          if (answered[0]) return;
          answered[0] = true;
          awaiting = null;
          awaitingRemoval = null;
          next(visited, pending, request);
        };
    next.prepareClose(prepared -> {
      if (answered[0]) return;
      answered[0] = true;
      awaiting = null;
      awaitingRemoval = null;
      if (!participants.contains(next)) {
        next(visited, pending, request);
      } else if (prepared != null) {
        pending.add(new Pending(next, prepared));
        next(visited, pending, request);
      } else {
        quitting = false;
        request.cancelled().run();
      }
    });
  }

  private void finishQuit(List<Pending> accepted, Request request) {
    var completion = new QuitCompletion(request);
    completion.startDeadline();
    closeWindows(accepted, request.afterWindowsClose());
    try {
      background.execute(() -> cleanUpAfterClose(request, completion::complete));
    } catch (RuntimeException | Error failure) {
      LOG.log(System.Logger.Level.ERROR, "Could not start quit cleanup; continuing exit", failure);
      completion.complete();
    }
  }

  private static void closeWindows(List<Pending> accepted, Runnable closeAuxiliaryWindows) {
    for (var participant : accepted) {
      try {
        participant.close().commit().run();
      } catch (RuntimeException | Error failure) {
        LOG.log(
            System.Logger.Level.ERROR, "Confirmed window close failed; continuing quit", failure);
      }
    }
    try {
      closeAuxiliaryWindows.run();
    } catch (RuntimeException | Error failure) {
      LOG.log(
          System.Logger.Level.ERROR, "Could not close auxiliary windows; continuing quit", failure);
    }
    StudioDiagnostics.record("quit windows closed");
  }

  private void cleanUpAfterClose(Request request, Runnable complete) {
    if (request.hardExit() != null) {
      var handedOff = new CompletableFuture<Void>();
      // Start cleanup before handoff so a blocked process cannot prevent writes from draining.
      startCleanup(request, () -> handedOff.thenRun(complete));
      try {
        stopChildren(children::handOffForQuit);
      } finally {
        handedOff.complete(null);
      }
    } else {
      stopChildren(children::stopAll);
      startCleanup(request, complete);
    }
  }

  private static void stopChildren(Runnable stop) {
    try {
      stop.run();
    } catch (RuntimeException | Error failure) {
      LOG.log(System.Logger.Level.ERROR, "Child shutdown failed; continuing quit", failure);
    }
  }

  private final class QuitCompletion {
    private final Request request;
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicReference<Runnable> cancelDeadline = new AtomicReference<>(() -> {});

    private QuitCompletion(Request request) {
      this.request = request;
    }

    private void startDeadline() {
      StudioDiagnostics.record(
          "quit approved pid="
              + ProcessHandle.current().pid()
              + " cleanupDeadlineMs="
              + CLEANUP_TIMEOUT_MILLIS);
      try {
        cancelDeadline.set(deadline.schedule(this::expire));
        // A deadline can expire before the scheduler returns its cancellation callback.
        if (finished.get() && request.hardExit() == null) cancelDeadline.get().run();
      } catch (RuntimeException | Error failure) {
        expire();
      }
    }

    private void expire() {
      if (request.hardExit() != null) {
        try {
          StudioDiagnostics.record("quit deadline expired");
          children.killAll();
        } finally {
          request.hardExit().run();
        }
        return;
      }
      if (!finished.compareAndSet(false, true)) return;
      cancelDeadline.get().run();
      LOG.log(
          System.Logger.Level.WARNING,
          "Confirmed quit cleanup exceeded its deadline; completing exit");
      request.completed().run();
    }

    private void complete() {
      eventThread.execute(() -> {
        if (!finished.compareAndSet(false, true)) return;
        // The hard deadline also covers a stuck native response or JVM hook after completion.
        if (request.hardExit() == null) cancelDeadline.get().run();
        StudioDiagnostics.record("quit cleanup complete");
        request.completed().run();
      });
    }
  }

  private static void startCleanup(Request request, Runnable complete) {
    try {
      request.cleanup().accept(complete);
    } catch (RuntimeException | Error failure) {
      LOG.log(System.Logger.Level.ERROR, "Final quit cleanup failed; continuing exit", failure);
      complete.run();
    }
  }

  private static Runnable scheduleDeadline(Runnable expired) {
    // Keep the runtime alive until explicit exit even after all windows and cleanup workers finish.
    var timer = new Timer("studio-quit-deadline", false);
    timer.schedule(
        new TimerTask() {
          @Override
          public void run() {
            try {
              expired.run();
            } finally {
              timer.cancel();
            }
          }
        },
        CLEANUP_TIMEOUT_MILLIS);
    return timer::cancel;
  }
}
