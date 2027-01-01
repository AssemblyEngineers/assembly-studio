package org.assemblyengine.studio.extensions;

import java.awt.BorderLayout;
import java.awt.Graphics;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The single failure boundary for calls to in-process extension code. A report never escapes back
/// into the dock, action dispatch or the listener that invoked the extension.
public final class ExtensionCalls {
  private static final Logger LOG = LoggerFactory.getLogger(ExtensionCalls.class);
  private static final ConcurrentHashMap<String, CopyOnWriteArrayList<Consumer<Notice>>> REPORTERS =
      new ConcurrentHashMap<>();
  private static final CopyOnWriteArrayList<ExtensionWatchdog.Identity> LOADED =
      new CopyOnWriteArrayList<>();
  private static boolean eventQueueInstalled;

  /// @param actionLabel what the action's button says, or null for what the action is named
  /// @param places what the notice can show in the 3D view, in order
  public record Notice(
      String message,
      @Nullable String details,
      @Nullable String actionId,
      @Nullable Runnable action,
      boolean warning,
      @Nullable String actionLabel,
      List<Place> places) {
    /// @param label why the place is named, beside its button when there are several
    public record Place(String label, Runnable show) {}

    public Notice {
      places = List.copyOf(places);
    }

    public Notice(
        String message,
        @Nullable String details,
        @Nullable String actionId,
        @Nullable Runnable action,
        boolean warning,
        @Nullable String actionLabel) {
      this(message, details, actionId, action, warning, actionLabel, List.of());
    }

    public Notice(
        String message,
        @Nullable String details,
        @Nullable String actionId,
        @Nullable Runnable action,
        boolean warning) {
      this(message, details, actionId, action, warning, null);
    }

    public Notice(
        String message,
        @Nullable String details,
        @Nullable String actionId,
        @Nullable Runnable action) {
      this(message, details, actionId, action, true);
    }

    public Notice(String message, @Nullable String details) {
      this(message, details, null, null);
    }
  }

  static void loaded(ExtensionWatchdog.Identity identity) {
    LOADED.add(identity);
    if (eventQueueInstalled) return;
    eventQueueInstalled = true;
    StudioDiagnostics.handleEdtFailures(failure -> {
      String owner = owner(failure);
      if (owner == null) return false;
      report(owner, "Event listener", failure);
      return true;
    });
  }

  static void unloaded(ExtensionWatchdog.Identity identity) {
    LOADED.remove(identity);
  }

  private static @Nullable String owner(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      for (var frame : cause.getStackTrace()) {
        for (var identity : LOADED) {
          if (identity.loaderName().equals(frame.getClassLoaderName())
              || (frame.getClassLoaderName() == null
                  && identity.classes().contains(frame.getClassName()))) return identity.name();
        }
      }
      if (cause.getCause() == cause) break;
    }
    return null;
  }

  private ExtensionCalls() {}

  public static Registration listen(String extension, Consumer<Notice> reporter) {
    REPORTERS.compute(
        extension,
        (ignored, listeners) -> {
          var current =
              listeners == null ? new CopyOnWriteArrayList<Consumer<Notice>>() : listeners;
          current.add(reporter);
          return current;
        });
    return () ->
        REPORTERS.computeIfPresent(
            extension,
            (ignored, listeners) -> {
              listeners.remove(reporter);
              return listeners.isEmpty() ? null : listeners;
            });
  }

  public static void run(String extension, String operation, Runnable callback) {
    try {
      callback.run();
    } catch (Throwable failure) {
      report(extension, operation, failure);
    }
  }

  public static <T> T call(
      String extension, String operation, Callable<T> callback, Supplier<T> fallback) {
    try {
      return callback.call();
    } catch (Throwable failure) {
      report(extension, operation, failure);
      return fallback.get();
    }
  }

  public static final class PaneProblem extends IllegalArgumentException {
    private final String headline;

    public PaneProblem(String headline, String diagnostic, Throwable cause) {
      super(diagnostic, cause);
      this.headline = headline;
    }
  }

  /// A refusal Studio makes on purpose inside a call from an extension, such as a solve while the
  /// engine is not running or for an element the design does not name. Studio says why where the
  /// refusal belongs, so it is the builder's next step, never the extension's failure: it is not
  /// logged, and no "couldn't finish" notice replaces its sentence.
  public static final class Refusal extends IllegalStateException {
    private final String sentence;

    public Refusal(String sentence) {
      super(sentence);
      this.sentence = sentence;
    }

    /// {@return the sentence, which a refusal always has}
    @Override
    public String getMessage() {
      return sentence;
    }
  }

  public static void report(String extension, String operation, Throwable failure) {
    if (failure instanceof Refusal) return;
    log(extension, operation, failure);
    var notice =
        new Notice(
            failure instanceof PaneProblem pane
                ? pane.headline
                : switch (operation) {
                  case "Studio module startup", "Studio module construction" ->
                      "Studio couldn’t load " + extension + ".";
                  case "Studio module shutdown",
                      "Extension cleanup",
                      "Contribution removal",
                      "Reporter cleanup" ->
                      "Studio couldn’t close " + extension + " cleanly.";
                  case "job update" -> extension + " couldn’t show the solve update.";
                  case "tool availability" ->
                      "Studio couldn’t tell if a tool from " + extension + " is available.";
                  default ->
                      operation.startsWith("action ")
                          ? extension + " couldn’t finish the action."
                          : extension + " couldn’t update Studio.";
                },
            operation + "\n" + details(failure));
    var listeners = REPORTERS.get(extension);
    if (listeners != null) {
      Runnable deliver =
          () -> {
            for (var listener : listeners) {
              try {
                listener.accept(notice);
              } catch (RuntimeException | LinkageError problem) {
                LOG.error("Extension failure reporting failed", TraceOnly.of(problem));
              }
            }
          };
      if (SwingUtilities.isEventDispatchThread()) deliver.run();
      else SwingUtilities.invokeLater(deliver);
    }
  }

  private static void log(String extension, String operation, Throwable failure) {
    if (failure instanceof VirtualMachineError fatal) throw fatal;
    LOG.error("{}: {}", extension, operation, TraceOnly.of(failure));
  }

  public static String reason(Throwable failure) {
    Throwable cause = cause(failure);
    return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
  }

  public static String details(Throwable failure) {
    return cause(failure).toString();
  }

  private static Throwable cause(Throwable failure) {
    Throwable cause = failure;
    while (cause.getCause() != null
        && (cause instanceof java.lang.reflect.InvocationTargetException
            || cause instanceof java.util.concurrent.CompletionException)) cause = cause.getCause();
    return cause;
  }

  public static JComponent pane(String extension, String operation, Supplier<JComponent> create) {
    return new GuardedPane(extension, operation, create);
  }

  private static final class GuardedPane extends StudioPanel {
    private final String extension;
    private final String operation;
    private boolean failed;

    GuardedPane(String extension, String operation, Supplier<JComponent> create) {
      super(new BorderLayout());
      this.extension = extension;
      this.operation = operation;
      StudioTheme.bg(this, "surface-panel");
      try {
        add(Objects.requireNonNull(create.get()), BorderLayout.CENTER);
      } catch (Throwable failure) {
        log(extension, operation, failure);
        showFailure(operation, failure);
      }
    }

    private void showFailure(String task, Throwable failure) {
      failed = true;
      removeAll();
      setName("extension-error");
      int padding = StudioTheme.px("space-4");
      setBorder(BorderFactory.createEmptyBorder(padding, padding, padding, padding));
      var content = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-2")));
      StudioTheme.bg(content, "surface-panel");
      var title = new JLabel(extension + " couldn’t show this pane.");
      title.setFont(StudioTheme.font("ui-title"));
      StudioTheme.fg(title, "text-primary");
      content.add(title, BorderLayout.NORTH);
      content.add(
          ProblemDetails.disclosure("extensionPaneDetails", task + "\n" + details(failure)),
          BorderLayout.CENTER);
      add(content, BorderLayout.NORTH);
      revalidate();
    }

    @Override
    public void paint(Graphics graphics) {
      if (failed) {
        super.paint(graphics);
        return;
      }
      try {
        super.paint(graphics);
      } catch (Throwable failure) {
        log(extension, operation + " paint", failure);
        showFailure(operation + " paint", failure);
        validate();
        super.paint(graphics);
      }
    }
  }
}
