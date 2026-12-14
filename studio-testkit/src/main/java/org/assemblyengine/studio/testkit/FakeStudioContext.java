package org.assemblyengine.studio.testkit;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// A recording host, not an Engine emulator. UI calls belong on the EDT. Background work is queued
/// until runBackgroundTasks is called off the EDT, making cancellation checks deterministic. A
/// module may release individual handles or close this context, just as in Studio.
public final class FakeStudioContext implements StudioContext {
  private final Map<Handle, String> live = new LinkedHashMap<>();
  private final Map<String, Contributions.Pane> panes = new LinkedHashMap<>();
  private final Map<String, Contributions.ShapeTool> shapeTools = new LinkedHashMap<>();
  private final Set<String> checkpointStores = new LinkedHashSet<>();
  private final List<Runnable> pending = new ArrayList<>();
  private final List<Consumer<Workspace.Selected>> selections = new ArrayList<>();
  private final Map<String, List<Consumer<Viewport.Finished>>> finished = new LinkedHashMap<>();
  private final List<Consumer<Workspace.CameraPlace>> cameras = new ArrayList<>();
  private final Map<String, String> files;
  private final Map<String, byte[]> binaryFiles = new LinkedHashMap<>();
  private final Map<String, String> buffers = new ConcurrentHashMap<>();
  private final Map<String, SiteFiles.AppliedReceipt> receiptStates = new ConcurrentHashMap<>();
  private final List<String> openedReceipts = new ArrayList<>();
  private final List<Runnable> designListeners = new ArrayList<>();
  private final List<Runnable> findingListeners = new ArrayList<>();
  private List<Workspace.Finding> findings = List.of();
  private final List<Controls.PickRequest> picks = new ArrayList<>();
  private final List<Runnable> themeListeners = new ArrayList<>();
  private ThemeTokens themeTokens;
  private final Tokens tokens =
      new Tokens() {
        @Override
        public java.awt.Color color(String name) {
          requireOpen();
          return themeTokens.color(name);
        }

        @Override
        public java.awt.Font type(String name) {
          requireOpen();
          return themeTokens.type(name);
        }

        @Override
        public int size(String name) {
          requireOpen();
          return themeTokens.size(name);
        }

        @Override
        public Registration listen(Runnable changed) {
          requireOpen();
          themeListeners.add(changed);
          return register("token listener", () -> themeListeners.remove(changed));
        }
      };
  private final Controls controls = new FakeControls(this::requireUi, this::startPick);
  private final List<ProposedEdits.Proposal> proposals = new ArrayList<>();
  private Workspace.Selected selected = new Workspace.Selected(List.of());
  private Workspace.CameraPlace place =
      new Workspace.CameraPlace(new Workspace.Point(0, 0, 0), new Workspace.Point(0, 0, 0));
  private int actionAvailabilityRefreshes;
  private int profileRequests;
  private volatile boolean closed;

  public FakeStudioContext() {
    this("dark", Map.of());
  }

  public FakeStudioContext(String theme, Map<String, String> siteFiles) {
    themeTokens = new ThemeTokens(theme, tokens::listen);
    files = Map.copyOf(siteFiles);
  }

  public void useTheme(String theme) {
    requireOpen();
    themeTokens = new ThemeTokens(theme, tokens::listen);
    for (var listener : List.copyOf(themeListeners)) listener.run();
  }

  /// Supplies recorded receipt evidence for an element.
  public void receiptState(String element, SiteFiles.AppliedReceipt state) {
    requireOpen();
    receiptStates.put(element, state);
  }

  public List<String> openedReceipts() {
    requireOpen();
    return List.copyOf(openedReceipts);
  }

  /// Descriptions of resources still owned after module.close, before host cleanup.
  public List<String> outstandingRegistrations() {
    return List.copyOf(live.values());
  }

  public Contributions.Pane contributedPane(String id) {
    requireOpen();
    var pane = panes.get(id);
    if (pane == null) throw new IllegalArgumentException("No contributed pane: " + id);
    return pane;
  }

  public List<ProposedEdits.Proposal> proposedChanges() {
    return List.copyOf(proposals);
  }

  public void select(Workspace.Selected value) {
    requireOpen();
    selected = value;
    for (var listener : List.copyOf(selections)) listener.accept(value);
  }

  /// Supplies the contents of a readable binary fixture, including a module's own store.
  public void setBinaryFile(String file, byte[] bytes) {
    requireOpen();
    binaryFiles.put(file, bytes.clone());
  }

  /// Sets the current editor text, including unsaved changes. Null closes the file and exposes its
  /// disk fixture again. Background design reads prefer this text while the file stays open.
  public void setDesignBuffer(String file, String text) {
    requireOpen();
    if (text == null) buffers.remove(file);
    else buffers.put(file, text);
    for (var listener : List.copyOf(designListeners)) listener.run();
  }

  public void setFindings(List<Workspace.Finding> snapshot) {
    requireOpen();
    findings = List.copyOf(snapshot);
    for (var listener : List.copyOf(findingListeners)) listener.run();
  }

  @Override
  public Workspace.Findings findings() {
    requireOpen();
    return new Workspace.Findings() {
      public List<Workspace.Finding> current(String element) {
        requireOpen();
        return findings.stream().filter(f -> f.element().equals(element)).toList();
      }

      public Registration listen(String element, Consumer<List<Workspace.Finding>> listener) {
        requireOpen();
        Runnable change = () -> listener.accept(current(element));
        findingListeners.add(change);
        return register("findings listener", () -> findingListeners.remove(change));
      }
    };
  }

  /// Runs the queued snapshot outside the EDT and delivers each uncancelled result on the EDT.
  public void runBackgroundTasks() {
    if (javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Background work must run off the EDT");
    var batch =
        Edt.call(() -> {
          var work = List.copyOf(pending);
          pending.clear();
          return work;
        });
    batch.forEach(Runnable::run);
  }

  @Override
  public Registration pane(Contributions.Pane pane) {
    requireOpen();
    if (panes.putIfAbsent(pane.id(), pane) != null)
      throw new IllegalArgumentException("Duplicate pane: " + pane.id());
    return register("pane " + pane.id(), () -> panes.remove(pane.id()));
  }

  @Override
  public Registration toolbar(Contributions.ToolbarGroup group) {
    return register("toolbar " + group.id(), () -> {});
  }

  @Override
  public Registration inspector(Contributions.InspectorSection section) {
    return register("inspector " + section.id(), () -> {});
  }

  @Override
  public Registration action(Contributions.Action action) {
    return register("action " + action.id(), () -> {});
  }

  @Override
  public Registration shapeTool(Contributions.ShapeTool tool) {
    requireUi();
    if (shapeTools.putIfAbsent(tool.id(), tool) != null)
      throw new IllegalArgumentException("Duplicate shape tool: " + tool.id());
    return register("shape tool " + tool.id(), () -> shapeTools.remove(tool.id(), tool));
  }

  @Override
  public void refreshActionAvailability() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Action availability refresh requires the EDT");
    actionAvailabilityRefreshes++;
  }

  /// Shape member tools currently registered with the fake host.
  public List<Contributions.ShapeTool> shapeTools() {
    requireOpen();
    return List.copyOf(shapeTools.values());
  }

  /// View picks waiting for a reference list to accept or cancel them.
  public List<Controls.PickRequest> pendingPicks() {
    requireUi();
    return List.copyOf(picks);
  }

  /// Completes the first matching simulated view pick.
  public boolean pickElement(Controls.Reference reference) {
    requireUi();
    for (var request : List.copyOf(picks)) {
      if (request.accepts().test(reference)) {
        request.picked().accept(reference);
        return true;
      }
    }
    return false;
  }

  /// Cancels each simulated view pick that is waiting for an element.
  public void cancelPicks() {
    requireUi();
    for (var request : List.copyOf(picks)) request.cancelled().run();
  }

  /// Number of module requests to reread action availability.
  public int actionAvailabilityRefreshes() {
    return actionAvailabilityRefreshes;
  }

  @Override
  public void showProfile() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Opening Profile requires the EDT");
    profileRequests++;
  }

  /// Number of explicit requests to open the shared Profile.
  public int profileRequests() {
    return profileRequests;
  }

  @Override
  public Viewport.ToolRegistration tool(Viewport.Tool tool) {
    var listeners = new ArrayList<Consumer<Viewport.Finished>>();
    if (finished.putIfAbsent(tool.id(), listeners) != null)
      throw new IllegalArgumentException("Duplicate tool: " + tool.id());
    var subscriptions = new ArrayList<Registration>();
    var handle =
        register(
            "tool " + tool.id(),
            () -> {
              finished.remove(tool.id());
              List.copyOf(subscriptions).forEach(Registration::close);
            });
    return new Viewport.ToolRegistration() {
      @Override
      public Optional<String> unavailableReason() {
        requireOpen();
        return tool.unavailableReason().get();
      }

      @Override
      public void requestActivation() {
        requireOpen();
        if (!live.containsKey(handle)) throw new IllegalStateException("Tool is closed");
      }

      @Override
      public Registration listenFinished(Consumer<Viewport.Finished> listener) {
        if (!live.containsKey(handle)) throw new IllegalStateException("Tool is closed");
        listeners.add(listener);
        var subscription = register("tool finish listener", () -> listeners.remove(listener));
        subscriptions.add(subscription);
        return subscription;
      }

      @Override
      public void close() {
        handle.close();
      }
    };
  }

  /// Delivers a finished drawing to its registered listeners just as the viewport does.
  public void finishTool(String id, Viewport.Finished event) {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Finish tools on the EDT");
    var listeners = finished.get(id);
    if (listeners == null) throw new IllegalArgumentException("Unknown tool: " + id);
    selected = event.after();
    event.design().ifPresent(design -> buffers.put(design.file(), design.text()));
    List.copyOf(listeners).forEach(listener -> listener.accept(event));
  }

  @Override
  public Registration overlay(String id, Supplier<Viewport.Overlay> overlay) {
    return register("overlay " + id, () -> {});
  }

  @Override
  public Registration profile(String id, ProfileSource source) {
    requireOpen();
    var subscription = source.listen(() -> {});
    return register("profile " + id, subscription::close);
  }

  private Contributions.ElementPictures pictures;
  private Contributions.KitFormat kitFormat;

  @Override
  public Registration pictures(Contributions.ElementPictures source) {
    requireOpen();
    pictures = java.util.Objects.requireNonNull(source);
    return register(
        "pictures",
        () -> {
          if (pictures == source) pictures = null;
        });
  }

  /// Whether the module pictures the setting `member` of a `kind` element, as Studio asks.
  public boolean pictures(String kind, String member) {
    return pictures != null && pictures.pictures(kind, member);
  }

  /// The picture the module supplies for `element`, as Studio's picker would ask for it.
  public Optional<Contributions.Picture> picture(String element) {
    return pictures == null ? Optional.empty() : pictures.picture(element);
  }

  @Override
  public Registration kitFormat(Contributions.KitFormat format) {
    requireOpen();
    kitFormat = java.util.Objects.requireNonNull(format);
    return register(
        "kit format",
        () -> {
          if (kitFormat == format) kitFormat = null;
        });
  }

  /// The kit format the module registered, if any.
  public Optional<Contributions.KitFormat> kitFormat() {
    return Optional.ofNullable(kitFormat);
  }

  @Override
  public Registration checkpointStore(String directory) {
    requireOpen();
    if (!checkpointStores.add(directory))
      throw new IllegalArgumentException("Duplicate checkpoint store: " + directory);
    return register("checkpoint store " + directory, () -> checkpointStores.remove(directory));
  }

  @Override
  public Workspace.Selection selection() {
    requireOpen();
    return new Workspace.Selection() {
      @Override
      public Workspace.Selected current() {
        requireOpen();
        return selected;
      }

      @Override
      public Registration listen(Consumer<Workspace.Selected> listener) {
        requireOpen();
        selections.add(listener);
        return register("selection listener", () -> selections.remove(listener));
      }
    };
  }

  @Override
  public Workspace.Camera camera() {
    requireOpen();
    return new Workspace.Camera() {
      @Override
      public Workspace.CameraPlace current() {
        requireOpen();
        return place;
      }

      @Override
      public Registration listen(Consumer<Workspace.CameraPlace> listener) {
        requireOpen();
        cameras.add(listener);
        return register("camera listener", () -> cameras.remove(listener));
      }

      @Override
      public void requestMove(Workspace.CameraPlace value) {
        requireOpen();
        place = value;
        for (var listener : List.copyOf(cameras)) listener.accept(value);
      }
    };
  }

  @Override
  public SiteFiles siteFiles() {
    requireOpen();
    return new SiteFiles() {
      @Override
      public List<String> list(String directory) {
        requireOpen();
        String prefix = directory.isEmpty() ? "" : directory + "/";
        return files.keySet().stream().filter(file -> file.startsWith(prefix)).sorted().toList();
      }

      @Override
      public String readText(String file) throws FileNotFoundException {
        requireOpen();
        if (!files.containsKey(file)) throw new FileNotFoundException(file);
        return files.get(file);
      }

      @Override
      public byte[] readBytes(String file, int maxBytes) throws IOException {
        requireOpen();
        if (maxBytes < 0) throw new IllegalArgumentException("Negative byte limit");
        var recorded = binaryFiles.get(file);
        var bytes = recorded != null ? recorded : readText(file).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxBytes) throw new IOException("The file exceeds the byte limit.");
        return recorded != null ? recorded.clone() : bytes;
      }

      @Override
      public String readDesignText(String file) throws FileNotFoundException {
        requireOpen();
        if (javax.swing.SwingUtilities.isEventDispatchThread())
          throw new IllegalStateException("Blocking site reads require a background thread");
        if (!file.endsWith(".ae")) throw new IllegalArgumentException("A design file is required.");
        var text = buffers.get(file);
        return text != null ? text : readText(file);
      }

      @Override
      public String readDesignText(String file, int maxChars) throws IOException {
        if (maxChars < 0) throw new IllegalArgumentException("Negative display limit");
        var text = readDesignText(file);
        if (text.length() > maxChars)
          throw new IOException(
              file + " exceeds the display limit of " + maxChars + " characters.");
        return text;
      }

      @Override
      public Registration listenDesignChanges(Runnable listener) {
        requireOpen();
        designListeners.add(listener);
        return register("design listener", () -> designListeners.remove(listener));
      }

      @Override
      public AppliedReceipt appliedReceipt(String element) {
        requireOpen();
        if (javax.swing.SwingUtilities.isEventDispatchThread())
          throw new IllegalStateException("Blocking site reads require a background thread");
        return receiptStates.getOrDefault(element, new Unknown());
      }

      @Override
      public boolean openReceipt(String id) {
        requireOpen();
        if (!javax.swing.SwingUtilities.isEventDispatchThread())
          throw new IllegalStateException("Opening a receipt requires the EDT");
        if (receiptStates.values().stream()
            .noneMatch(state -> state instanceof Applied applied && applied.receiptId().equals(id)))
          return false;
        openedReceipts.add(id);
        return true;
      }
    };
  }

  @Override
  public Jobs jobs() {
    requireOpen();
    return request -> {
      var handle = register("job " + request.jobId(), () -> {});
      return new Jobs.OwnedJob() {
        private final List<Consumer<Jobs.Update>> followers = new ArrayList<>();
        private final List<Registration> registrations = new ArrayList<>();
        private Jobs.Update state = new Jobs.Update("running", "Test job started", 0);

        @Override
        public Jobs.Update current() {
          requireOpen();
          return state;
        }

        @Override
        public Registration follow(Consumer<Jobs.Update> listener) {
          requireOpen();
          followers.add(listener);
          var registration =
              register("job listener " + request.jobId(), () -> followers.remove(listener));
          registrations.add(registration);
          return registration;
        }

        @Override
        public void cancel() {
          requireOpen();
          state = new Jobs.Update("cancelled", "Test job cancelled", 0);
          for (var listener : List.copyOf(followers)) listener.accept(state);
          close();
        }

        @Override
        public void close() {
          for (var registration : registrations) registration.close();
          registrations.clear();
          handle.close();
        }
      };
    };
  }

  @Override
  public ProposedEdits proposedEdits() {
    requireOpen();
    return new ProposedEdits() {
      @Override
      public void review(Proposal proposal) {
        requireOpen();
        proposals.add(proposal);
      }

      @Override
      public void oneUndoStep(String toolId, Proposal proposal) {
        requireOpen();
        proposals.add(proposal);
      }
    };
  }

  @Override
  public Tokens tokens() {
    requireOpen();
    return tokens;
  }

  @Override
  public Controls controls() {
    requireUi();
    return controls;
  }

  @Override
  public Background background() {
    requireOpen();
    return new Background() {
      @Override
      public <T> Registration submit(
          Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
        var handle = register("background task", () -> {});
        pending.add(() -> {
          if (!Edt.call(() -> live.containsKey(handle))) return;
          T result;
          try {
            result = work.call();
          } catch (Exception error) {
            Edt.call(() -> {
              if (live.containsKey(handle)) {
                try {
                  failure.accept(error);
                } finally {
                  handle.close();
                }
              }
              return null;
            });
            return;
          }
          Edt.call(() -> {
            if (live.containsKey(handle)) {
              try {
                success.accept(result);
              } finally {
                handle.close();
              }
            }
            return null;
          });
        });
        return handle;
      }
    };
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    for (var handle : List.copyOf(live.keySet())) handle.close();
    pending.clear();
  }

  private Handle register(String description, Runnable release) {
    requireOpen();
    var handle = new Handle(release);
    live.put(handle, description);
    return handle;
  }

  private void requireOpen() {
    if (closed) throw new IllegalStateException("Studio context is closed");
  }

  private void requireUi() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Studio UI calls require the EDT");
  }

  private Registration startPick(Controls.PickRequest request) {
    requireUi();
    picks.add(request);
    return register(
        "view pick",
        () -> {
          boolean pendingPick = picks.remove(request);
          if (pendingPick && !closed) request.cancelled().run();
        });
  }

  private final class Handle implements Registration {
    private final Runnable release;

    Handle(Runnable release) {
      this.release = release;
    }

    @Override
    public void close() {
      if (live.remove(this) != null) release.run();
    }
  }
}
