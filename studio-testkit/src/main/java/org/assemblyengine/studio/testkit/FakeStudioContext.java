package org.assemblyengine.studio.testkit;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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

/// A recording host for testing a module with supplied site and workspace state. Make UI calls and
/// change fixtures on the Swing event dispatch thread (EDT). What a module calls, the fake refuses
/// on the thread Studio refuses it on: registrations, services and closing a handle off the EDT,
/// and blocking site reads on it. Use [#runBackgroundTasks()] off the EDT to deliver queued work.
///
/// The fake has no Engine or editor and reads site content from memory. It records contributions
/// without mounting them and skips Studio's full contribution and site path validation. Use
/// [#outstandingRegistrations()] to inspect ownership before context cleanup. Listener
/// notifications are synchronous. A notification skips registrations closed before their turn,
/// including during a reentrant callback.
///
/// Overlays and profile sources are read with [#readOverlay] and [#readProfile], which refuse what
/// Studio refuses when it draws them. Studio reports a failing module and goes on. The fake throws
/// the failure to the test. It times no supplier, and it does not switch overlay layers off.
///
/// Actions are asked and run with [#actionUnavailableReason] and [#runAction]. The fake has no
/// menus, toolbar, shortcuts, status line or notices. A shape member tool is one of Studio's
/// actions too, but Studio decides whether it is available from the Engine's kind of the selected
/// element and from what its drawing tools can draw, and running it starts a drawing. The fake has
/// neither, so it neither asks nor runs them, and [#shapeTools()] returns their declarations.
public final class FakeStudioContext implements StudioContext {
  private static final Set<String> HOST_ACTIONS =
      Set.of(
          "kit.new",
          "kit.new-section",
          "kit.duplicate-section",
          "kit.rename-section",
          "kit.delete-section",
          "kit.add-role");
  private static final Pattern CONTRIBUTION_ID =
      Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)*");

  private final Map<Handle, String> live = new LinkedHashMap<>();
  private final Map<String, Contributions.Pane> panes = new LinkedHashMap<>();
  private final Map<String, Contributions.ShapeTool> shapeTools = new LinkedHashMap<>();
  private final Map<String, DeclaredAction> actions = new LinkedHashMap<>();
  private final List<Throwable> actionFailures = new ArrayList<>();
  private final Set<String> checkpointStores = new LinkedHashSet<>();
  private final Map<String, Supplier<Viewport.Overlay>> overlays = new LinkedHashMap<>();
  private final ProfileFeeds profiles = new ProfileFeeds(this::requireColorToken);
  private final Set<BackgroundTask<?>> pending = new LinkedHashSet<>();
  private final Listeners<Workspace.Selected> selections = new Listeners<>();
  private final Map<String, Listeners<Viewport.Finished>> finished = new LinkedHashMap<>();
  private final Listeners<Workspace.CameraPlace> cameras = new Listeners<>();
  // Keyed by identity, so closing one of two requests for an element leaves the other.
  private final Map<Object, String> seeThrough = new LinkedHashMap<>();
  private final Map<String, String> files;
  private final Map<String, byte[]> binaryFiles = new LinkedHashMap<>();
  private final Map<String, String> buffers = new ConcurrentHashMap<>();
  private final Map<String, SiteFiles.AppliedReceipt> receiptStates = new ConcurrentHashMap<>();
  private final List<String> openedReceipts = new ArrayList<>();
  private final List<String> hostActionRuns = new ArrayList<>();
  private final java.util.Map<String, String> hostActionReasons = new java.util.HashMap<>();
  private final Listeners<Void> designListeners = new Listeners<>();
  private final Listeners<Void> findingListeners = new Listeners<>();
  private List<Workspace.Finding> findings = List.of();
  private ViewportPick activePick;
  private long pickSequence;
  private final Listeners<Void> themeListeners = new Listeners<>();
  private ThemeTokens themeTokens;
  private final Tokens tokens =
      new Tokens() {
        @Override
        public java.awt.Color color(String name) {
          requireUi();
          return themeTokens.color(name);
        }

        @Override
        public java.awt.Font type(String name) {
          requireUi();
          return themeTokens.type(name);
        }

        @Override
        public int size(String name) {
          requireUi();
          return themeTokens.size(name);
        }

        @Override
        public Registration listen(Runnable changed) {
          requireUi();
          Objects.requireNonNull(changed);
          return themeListeners.add("token listener", ignored -> changed.run());
        }
      };
  private final Controls controls =
      new FakeControls(this::requireUi, this::isOpen, this::startPick);
  private final List<ProposedEdits.Proposal> proposals = new ArrayList<>();
  private int outOfDateSolves;
  private String outOfDateSolveRefusal;
  private final List<Jobs.Box> framedCells = new ArrayList<>();
  private Workspace.Selected selected = new Workspace.Selected(List.of());
  private Workspace.CameraPlace place =
      new Workspace.CameraPlace(new Workspace.Point(0, 0, 0), new Workspace.Point(0, 0, 0));
  private int actionAvailabilityRefreshes;
  private int profileRequests;
  private volatile boolean closed;

  /// Creates a dark context with no site files or selected elements.
  public FakeStudioContext() {
    this("dark", Map.of());
  }

  /// Creates a context with a fixed snapshot of the supplied text files and an empty selection.
  ///
  /// @param theme `dark`, `light` or `hc` for high contrast
  /// @param siteFiles file text keyed by slash-separated, site-relative path
  /// @throws IllegalArgumentException if the theme is unknown
  public FakeStudioContext(String theme, Map<String, String> siteFiles) {
    themeTokens = new ThemeTokens(theme, tokens::listen);
    files = Map.copyOf(siteFiles);
  }

  /// Changes token values before synchronously notifying token listeners, even when reusing the
  /// current theme. Call on the EDT.
  ///
  /// @param theme `dark`, `light` or `hc` for high contrast
  /// @throws IllegalArgumentException if the theme is unknown
  public void useTheme(String theme) {
    requireOpen();
    themeTokens = new ThemeTokens(theme, tokens::listen);
    themeListeners.publish(null);
  }

  /// Replaces the receipt evidence that a background lookup will return. An unseeded element yields
  /// [SiteFiles.Unknown].
  ///
  /// @param element exact element ID used for the lookup
  /// @param state recorded outcome to return, including an explicit unknown or not-applied state
  public void receiptState(String element, SiteFiles.AppliedReceipt state) {
    requireOpen();
    receiptStates.put(element, state);
  }

  /// {@return an immutable snapshot of successful receipt-open requests in call order, including
  /// repeats} A request succeeds only for an ID in the current applied receipt fixtures.
  public List<String> openedReceipts() {
    requireOpen();
    return List.copyOf(openedReceipts);
  }

  /// {@return the elements of the open see-through requests, oldest first} A module makes a request
  /// on the EDT, as in Studio. The fake shows nothing and applies none of the host's rules about
  /// which request wins.
  public List<String> seeThroughRequests() {
    requireOpen();
    return List.copyOf(seeThrough.values());
  }

  /// Use after module shutdown and before closing the fake to detect unreleased resources.
  ///
  /// @return an immutable list of live registration descriptions in registration order
  public List<String> outstandingRegistrations() {
    return List.copyOf(live.values());
  }

  /// Looks up a registered pane without calling its content factory.
  ///
  /// @param id module-local pane ID
  /// @return the current pane declaration
  /// @throws IllegalArgumentException if no pane with that ID is registered
  public Contributions.Pane contributedPane(String id) {
    requireOpen();
    var pane = panes.get(id);
    if (pane == null) throw new IllegalArgumentException("No contributed pane: " + id);
    return pane;
  }

  /// {@return an immutable snapshot of proposals in submission order} Both the review and one undo
  /// step routes record requests without validating or applying edits.
  public List<ProposedEdits.Proposal> proposedChanges() {
    return List.copyOf(proposals);
  }

  /// Sets the current selection and synchronously notifies selection listeners. Call on the EDT.
  ///
  /// @param value complete selection snapshot, with an empty list to clear the selection
  public void select(Workspace.Selected value) {
    requireOpen();
    selected = value;
    selections.publish(value);
    followSelection();
  }

  // Module code is only ever read on the EDT, so off it the chart follows what was last read.
  private void followSelection() {
    if (javax.swing.SwingUtilities.isEventDispatchThread()) profiles.read(selected);
    else profiles.follow(selected);
  }

  /// Adds or replaces a fixture for byte reads, such as an entry in the module's store. The fixture
  /// takes precedence over a text fixture at the same path for byte reads only.
  ///
  /// @param file site-relative path to use in byte reads
  /// @param bytes file contents, copied before returning
  public void setBinaryFile(String file, byte[] bytes) {
    requireOpen();
    binaryFiles.put(file, bytes.clone());
  }

  /// Replaces the effective design text and synchronously invalidates design listeners. Call on the
  /// EDT. Background design reads prefer the buffer over the original fixture and fail if the
  /// buffer exceeds the read limit.
  ///
  /// @param file site-relative `.ae` path used for effective design reads
  /// @param text current editor contents, or `null` to remove the buffer and expose the fixture
  public void setDesignBuffer(String file, String text) {
    requireOpen();
    if (text == null) buffers.remove(file);
    else buffers.put(file, text);
    designListeners.publish(null);
  }

  /// Replaces the findings and synchronously notifies each listener with the new findings for its
  /// element. Call on the EDT.
  ///
  /// @param snapshot complete set of findings across elements, copied before notification
  public void setFindings(List<Workspace.Finding> snapshot) {
    requireOpen();
    findings = List.copyOf(snapshot);
    findingListeners.publish(null);
  }

  /// Provides element-scoped findings from the latest [#setFindings] snapshot.
  ///
  /// @return a service for reading current findings and subscribing to later replacements
  @Override
  public Workspace.Findings findings() {
    requireUi();
    return new Workspace.Findings() {
      public List<Workspace.Finding> current(String element) {
        requireUi();
        return findings.stream().filter(f -> f.element().equals(element)).toList();
      }

      public Registration listen(String element, Consumer<List<Workspace.Finding>> listener) {
        requireUi();
        Objects.requireNonNull(listener);
        return findingListeners.add(
            "findings listener", ignored -> listener.accept(current(element)));
      }
    };
  }

  /// Runs the queued batch serially on the calling thread. Work queued during the batch waits for
  /// the next call. Closing a task skips pending work and suppresses late delivery without
  /// interrupting the calling thread. Results, exceptions and errors from work still owned by the
  /// context are delivered synchronously on the EDT. Each task retires after its callback. If a
  /// callback throws, the batch still finishes and the first callback failure is rethrown.
  ///
  /// @throws IllegalStateException if called on the EDT
  public void runBackgroundTasks() {
    if (javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Background work must run off the EDT");
    var batch =
        Edt.call(() -> {
          var work = List.copyOf(pending);
          pending.clear();
          return work;
        });
    var failures = new Failures();
    for (var task : batch) failures.run(task);
    failures.finish();
  }

  /// Stores a pane declaration for lookup through [#contributedPane(String)].
  ///
  /// @param pane declaration with an ID unique among the current panes
  /// @return the handle that removes the declaration when closed
  /// @throws IllegalArgumentException if a pane with that ID is already registered
  @Override
  public Registration pane(Contributions.Pane pane) {
    requireUi();
    if (panes.putIfAbsent(pane.id(), pane) != null)
      throw new IllegalArgumentException("Duplicate pane: " + pane.id());
    return register("pane " + pane.id(), () -> panes.remove(pane.id()));
  }

  /// Tracks toolbar group ownership without building a toolbar or enforcing a group limit.
  ///
  /// @param group declaration whose ID appears in the ownership records
  /// @return the handle for releasing the group record
  @Override
  public Registration toolbar(Contributions.ToolbarGroup group) {
    requireUi();
    return register("toolbar " + group.id(), () -> {});
  }

  /// Tracks Inspector section ownership without calling the content factory.
  ///
  /// @param section declaration whose ID appears in the ownership records
  /// @return the handle for releasing the section record
  @Override
  public Registration inspector(Contributions.InspectorSection section) {
    requireUi();
    return register("inspector " + section.id(), () -> {});
  }

  /// Keeps the declaration for [#actions()], [#actionUnavailableReason] and [#runAction]. Call on
  /// the EDT. It refuses what Studio refuses, except that the fake has no icons and takes any icon
  /// name. Studio also keeps one set of ids for every kind of contribution, while the fake compares
  /// an action's id only with those of other actions and shape member tools.
  ///
  /// @param action declaration with an ID unique among actions and shape member tools
  /// @return the handle that removes the action when closed
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  /// @throws NullPointerException if a part of the declaration is missing
  @Override
  public Registration action(Contributions.Action action) {
    requireUi();
    Objects.requireNonNull(action);
    Objects.requireNonNull(action.title());
    Objects.requireNonNull(action.description());
    Objects.requireNonNull(action.icon());
    Objects.requireNonNull(action.shortcut());
    Objects.requireNonNull(action.unavailableReason());
    Objects.requireNonNull(action.run());
    requireNewActionId(action.id());
    var handle = register("action " + action.id(), () -> actions.remove(action.id()));
    actions.put(action.id(), new DeclaredAction(action, handle));
    return handle;
  }

  /// {@return the registered actions, in registration order} Shape member tools are not among them.
  public List<Contributions.Action> actions() {
    requireOpen();
    return actions.values().stream().map(DeclaredAction::action).toList();
  }

  /// Asks why an action can't run now, as Studio does for its menu item and toolbar button. Call on
  /// the EDT, after setting the selection and other state the action reads. A supplier that throws,
  /// or returns null, gives "Studio couldn’t check whether this extension action is available." and
  /// its failure is added to [#actionFailures()]. An action that closes its own registration while
  /// asked gives "This action is no longer available."
  ///
  /// @param id module-local action ID
  /// @return the reason, or empty if the action can run
  /// @throws IllegalArgumentException if no action has that ID
  public Optional<String> actionUnavailableReason(String id) {
    requireUi();
    return unavailableReason(declaredAction(id));
  }

  /// Runs an action as choosing it in Studio does. Call on the EDT. Studio asks for the reason
  /// again first, and an action with a reason does not run. The action reads [#selection()] itself,
  /// so it gets what [#select] last set.
  ///
  /// What the action throws does not reach the caller. Studio reports it and goes on, so check
  /// [#actionFailures()] after a run. A virtual machine error is thrown to the caller. A refusal
  /// from [Jobs#solveOutOfDate()] that the action lets through is not a failure, since Studio has
  /// already shown it to the builder.
  ///
  /// @param id module-local action ID
  /// @return the reason it did not run, which Studio puts on its status line, or empty if it ran,
  ///   whether or not it threw
  /// @throws IllegalArgumentException if no action has that ID
  public Optional<String> runAction(String id) {
    requireUi();
    var declared = declaredAction(id);
    var reason = unavailableReason(declared);
    if (reason.isEmpty()) {
      try {
        declared.action().run().run();
      } catch (Throwable failure) {
        actionFailed(failure);
      }
    }
    return reason;
  }

  /// {@return what actions and their availability suppliers have thrown, oldest first} For each,
  /// Studio tells the builder that the extension couldn't finish the action, or couldn't update
  /// Studio, and goes on.
  public List<Throwable> actionFailures() {
    return List.copyOf(actionFailures);
  }

  private DeclaredAction declaredAction(String id) {
    var declared = actions.get(id);
    if (declared == null) throw new IllegalArgumentException("No contributed action: " + id);
    return declared;
  }

  private Optional<String> unavailableReason(DeclaredAction declared) {
    Optional<String> reason;
    try {
      reason = Optional.ofNullable(declared.action().unavailableReason().get().orElse(null));
    } catch (Throwable failure) {
      actionFailed(failure);
      reason = Optional.of("Studio couldn’t check whether this extension action is available.");
    }
    // Asking can close the registration, and Studio then drops the command.
    return declared.handle().isLive() ? reason : Optional.of("This action is no longer available.");
  }

  private void actionFailed(Throwable failure) {
    if (failure instanceof VirtualMachineError fatal) throw fatal;
    // Studio has shown why it refused, so it does not report the module for it.
    if (!(failure instanceof Refusal)) actionFailures.add(failure);
  }

  // A shape member tool is one of Studio's actions, so the two share their ids.
  private void requireNewActionId(String id) {
    Objects.requireNonNull(id);
    if (!CONTRIBUTION_ID.matcher(id).matches())
      throw new IllegalArgumentException("Contribution IDs use lower-case dotted words: " + id);
    if (actions.containsKey(id) || shapeTools.containsKey(id))
      throw new IllegalArgumentException("Duplicate module contribution ID: " + id);
  }

  /// Stores a shape member tool declaration on the EDT for inspection through [#shapeTools()].
  ///
  /// @param tool declaration with an ID unique among actions and shape member tools
  /// @return the handle that removes the declaration when closed
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration shapeTool(Contributions.ShapeTool tool) {
    requireUi();
    requireNewActionId(tool.id());
    shapeTools.put(tool.id(), tool);
    return register("shape tool " + tool.id(), () -> shapeTools.remove(tool.id(), tool));
  }

  /// Records a request for one of Studio's commands, for [#hostActionRuns()]. The fake runs
  /// nothing. It takes the ids Studio takes. Call on the EDT.
  @Override
  public void runHostAction(String actionId) {
    requireUi();
    requireHostAction(actionId);
    hostActionRuns.add(actionId);
  }

  /// {@return the reason set by [#hostActionReason] for the command, or empty}
  @Override
  public java.util.Optional<String> hostActionUnavailableReason(String actionId) {
    requireUi();
    requireHostAction(actionId);
    return java.util.Optional.ofNullable(hostActionReasons.get(actionId));
  }

  /// Sets why a command can't run, or null once it can. Call on the EDT.
  ///
  /// @param actionId the id a module asks about
  /// @param reason the sentence to give, or null
  /// @throws IllegalArgumentException if Studio has no such command for a module
  public void hostActionReason(String actionId, String reason) {
    requireUi();
    requireHostAction(actionId);
    if (reason == null) hostActionReasons.remove(actionId);
    else hostActionReasons.put(actionId, reason);
  }

  private static void requireHostAction(String actionId) {
    if (!HOST_ACTIONS.contains(Objects.requireNonNull(actionId)))
      throw new IllegalArgumentException("A module can’t run the command " + actionId);
  }

  /// {@return the ids of the commands the module has asked for, in call order}
  public List<String> hostActionRuns() {
    requireOpen();
    return List.copyOf(hostActionRuns);
  }

  /// Records a refresh request for [#actionAvailabilityRefreshes()]. Call on the EDT.
  @Override
  public void refreshActionAvailability() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Action availability refresh requires the EDT");
    actionAvailabilityRefreshes++;
  }

  /// {@return an immutable snapshot of the registered shape member tools in registration order}
  /// Registering a shape tool here does not start Studio's drawing flow.
  public List<Contributions.ShapeTool> shapeTools() {
    requireOpen();
    return List.copyOf(shapeTools.values());
  }

  /// Reads the active reference-list pick on the EDT. A new pick cancels the previous one.
  ///
  /// @return an immutable snapshot containing zero or one pick request
  public List<Controls.PickRequest> pendingPicks() {
    requireUi();
    return activePick == null ? List.of() : List.of(activePick.request);
  }

  /// On the EDT, offers a reference to the active viewport pick. A reference that fails the initial
  /// filter leaves the pick open.
  ///
  /// @param reference the element the builder would pick in the viewport
  /// @return whether the viewport accepted the choice
  public boolean pickElement(Controls.Reference reference) {
    requireUi();
    var pick = activePick;
    if (pick == null || !pick.request.accepts().test(reference) || activePick != pick) return false;
    pick.choose(reference);
    return true;
  }

  /// Cancels the active viewport pick on the EDT. A pick started by its callback remains active.
  public void cancelPicks() {
    requireUi();
    cancelActivePick();
  }

  /// {@return the number of availability refresh requests} The fake only counts them: it asks an
  /// action when a test does.
  public int actionAvailabilityRefreshes() {
    return actionAvailabilityRefreshes;
  }

  /// Records a request for [#profileRequests()]. Call on the EDT.
  @Override
  public void showProfile() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Opening Profile requires the EDT");
    profileRequests++;
  }

  /// {@return the number of requests to open Profile, including requests without a registered
  /// source}
  public int profileRequests() {
    return profileRequests;
  }

  /// Registers a simulated viewport tool for use with [#finishTool]. The fake forwards availability
  /// queries to the tool, but activation requests do not start a drawing session.
  ///
  /// @param tool declaration with a unique viewport tool ID in this context
  /// @return a handle that also releases all finish listeners when closed
  /// @throws IllegalArgumentException if a viewport tool with that ID is already registered
  @Override
  public Viewport.ToolRegistration tool(Viewport.Tool tool) {
    requireUi();
    var listeners = new Listeners<Viewport.Finished>();
    if (finished.putIfAbsent(tool.id(), listeners) != null)
      throw new IllegalArgumentException("Duplicate tool: " + tool.id());
    var handle =
        register(
            "tool " + tool.id(),
            () -> {
              finished.remove(tool.id());
              listeners.close();
            });
    return new Viewport.ToolRegistration() {
      @Override
      public Optional<String> unavailableReason() {
        requireUi();
        return tool.unavailableReason().get();
      }

      @Override
      public void requestActivation() {
        requireUi();
        if (!handle.isLive()) throw new IllegalStateException("Tool is closed");
      }

      @Override
      public Registration listenFinished(Consumer<Viewport.Finished> listener) {
        requireUi();
        if (!handle.isLive()) throw new IllegalStateException("Tool is closed");
        return listeners.add("tool finish listener", listener);
      }

      @Override
      public void close() {
        handle.close();
      }
    };
  }

  /// Publishes the event's resulting selection and, when present, its design buffer before running
  /// the tool's finish listeners on the EDT. This updates what those listeners can read without
  /// separately notifying selection or design listeners. No tool activation is required.
  ///
  /// @param id module-local ID of the registered viewport tool
  /// @param event simulated viewport result, including the selection after the drawing
  /// @throws IllegalArgumentException if no tool with that ID is registered
  /// @throws IllegalStateException if the context is closed or the caller is off the EDT
  public void finishTool(String id, Viewport.Finished event) {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Finish tools on the EDT");
    var listeners = finished.get(id);
    if (listeners == null) throw new IllegalArgumentException("Unknown tool: " + id);
    selected = event.after();
    event.design().ifPresent(design -> buffers.put(design.file(), design.text()));
    listeners.publish(event);
    followSelection();
  }

  /// Keeps the supplier for [#readOverlay]. Nothing is read until then.
  ///
  /// @param id module-local ID, distinct among this context's overlays and profile sources
  /// @param overlay snapshot supplier supplied to Studio
  /// @return the handle that removes the overlay
  /// @throws IllegalArgumentException if the ID is already registered
  @Override
  public Registration overlay(String id, Supplier<Viewport.Overlay> overlay) {
    requireUi();
    Objects.requireNonNull(overlay);
    requireNewDrawingId(id);
    overlays.put(id, overlay);
    return register("overlay " + id, () -> overlays.remove(id));
  }

  /// Subscribes to the source and reads it. The source is read again only after it signals a
  /// change, so a module that changes what it draws without signalling keeps the old drawing here
  /// as it does in Studio. A read that fails is thrown by [#readProfile] and the other calls that
  /// need the source, never by this one.
  ///
  /// @param id module-local ID, distinct among this context's overlays and profile sources
  /// @param source provider of the profile and its subscription
  /// @return the handle that closes the source subscription
  /// @throws IllegalArgumentException if the ID is already registered
  @Override
  public Registration profile(String id, ProfileSource source) {
    requireUi();
    Objects.requireNonNull(source);
    requireNewDrawingId(id);
    var feed = profiles.feed(source);
    var subscription = Objects.requireNonNull(source.listen(feed::signal), "profile listener");
    var handle =
        register(
            "profile " + id,
            () -> {
              profiles.remove(id);
              subscription.close();
            });
    profiles.add(id, feed);
    followSelection();
    return handle;
  }

  private void requireColorToken(String token) {
    themeTokens.color(token);
  }

  // Studio keeps one set of contribution ids for a module.
  private void requireNewDrawingId(String id) {
    Objects.requireNonNull(id);
    if (overlays.containsKey(id) || profiles.has(id))
      throw new IllegalArgumentException("Duplicate module contribution ID: " + id);
  }

  /// {@return the ids of the registered overlays, in registration order}
  public List<String> overlayIds() {
    requireOpen();
    return List.copyOf(overlays.keySet());
  }

  /// Calls an overlay's supplier, as Studio does when it refreshes, and checks what it returns as
  /// Studio does when it draws it: finite geometry, planar shapes, ordered boxes and known token
  /// names. Call on the EDT, after setting the selection and other state the supplier answers from.
  ///
  /// @param id module-local overlay ID
  /// @return the snapshot the supplier returned
  /// @throws IllegalArgumentException if no overlay has that ID, or a primitive has geometry or a
  ///   color token Studio refuses
  /// @throws NullPointerException if the snapshot or a point is null, or a size or type token is
  ///   unknown
  public Viewport.Overlay readOverlay(String id) {
    requireUi();
    var supplier = overlays.get(id);
    if (supplier == null) throw new IllegalArgumentException("No contributed overlay: " + id);
    var overlay = Objects.requireNonNull(supplier.get(), "Overlay snapshot is null.");
    DrawingRules.overlay(overlay, themeTokens);
    return overlay;
  }

  /// {@return the ids of the registered profile sources, in registration order}
  public List<String> profileIds() {
    requireOpen();
    return profiles.ids();
  }

  /// Returns what Studio holds of one source, whether or not the chart shows it: what the source
  /// supplied at registration or after its latest change signal. Call on the EDT.
  ///
  /// @param id module-local profile ID
  /// @return the runs, bands, markers, element, marked distance and scale request
  /// @throws IllegalArgumentException if no source has that ID, or it names an unknown color token,
  ///   repeats a marker id or marks a distance that is negative or not finite
  public ProfileSnapshot readProfile(String id) {
    requireUi();
    profiles.read(selected);
    return profiles.get(id).snapshot();
  }

  /// The sources the profile chart shows for the selection: those of the last selected element that
  /// a source names, and those that name none. Selecting nothing, or an element no source names,
  /// leaves the chart as it was. Of several selected elements the last in the list counts first. A
  /// source with no runs, bands or markers is not on the chart. Call on the EDT.
  ///
  /// @return the ids in registration order
  /// @throws IllegalArgumentException if any source fails as [#readProfile] describes
  public List<String> shownProfileIds() {
    requireUi();
    profiles.read(selected);
    return List.copyOf(profiles.shown().keySet());
  }

  /// Picks the item of an overlay that has this description, as the builder does from the keyboard,
  /// and runs its callback. The overlay is read as [#readOverlay] reads it. The callback's failure
  /// is thrown to the test. Studio takes no pick while the view picks an element for a setting, and
  /// neither does the fake. Call on the EDT.
  ///
  /// @param overlayId module-local overlay ID
  /// @param description the description of one pickable in the overlay
  /// @throws IllegalArgumentException if no overlay has that ID, or not exactly one of its items
  ///   has that description
  /// @throws IllegalStateException if a view element pick is pending
  public void pickOverlayItem(String overlayId, String description) {
    Objects.requireNonNull(description);
    var items =
        readOverlay(overlayId).primitives().stream()
            .filter(Viewport.Pickable.class::isInstance)
            .map(Viewport.Pickable.class::cast)
            .filter(item -> item.description().equals(description))
            .toList();
    if (items.size() != 1)
      throw new IllegalArgumentException(
          items.size() + " items of " + overlayId + " are described as " + description);
    if (activePick != null)
      throw new IllegalStateException("Nothing can be picked while the view picks an element.");
    items.getFirst().picked().run();
  }

  /// Picks a marker on the profile chart, as a click on it does. The fake first records the
  /// marker's cells for [#framedCells()], since Studio frames them before it tells the source, and
  /// then gives the source the marker's distance and id. It moves no camera. Call on the EDT.
  ///
  /// @param sourceId module-local profile ID
  /// @param markerId id of a marker the source supplied
  /// @throws IllegalArgumentException if no source has that ID or the source has no such marker
  /// @throws IllegalStateException if the chart does not show the source
  public void pickProfileMarker(String sourceId, String markerId) {
    requireUi();
    Objects.requireNonNull(markerId);
    profiles.read(selected);
    var feed = profiles.get(sourceId);
    var snapshot = profiles.shown().get(sourceId);
    if (snapshot == null)
      throw new IllegalStateException("The chart doesn't show the profile " + sourceId);
    var marker =
        snapshot.markers().stream()
            .filter(candidate -> candidate.id().equals(markerId))
            .findFirst()
            .orElseThrow(() ->
                new IllegalArgumentException(
                    "The profile " + sourceId + " has no marker " + markerId));
    marker.cells().ifPresent(framedCells::add);
    feed.pick(new ProfileSource.Pick(marker.distance(), Optional.of(markerId)));
  }

  /// Picks a distance on the profile chart, as a click beside the markers does. Every source the
  /// chart shows hears of it. Call on the EDT.
  ///
  /// @param distance blocks from the start of the section, no further than the longest run, band or
  ///   marker on the chart
  /// @throws IllegalArgumentException if the chart has no section at that distance
  /// @throws IllegalStateException if the chart shows nothing
  public void pickProfileDistance(double distance) {
    requireUi();
    profiles.read(selected);
    var shown = profiles.shown();
    if (shown.isEmpty()) throw new IllegalStateException("The chart shows nothing to pick.");
    double length = shown.values().stream().mapToDouble(ProfileSnapshot::length).max().orElse(0);
    if (!(distance >= 0 && distance <= length))
      throw new IllegalArgumentException("The chart's section runs from 0 to " + length);
    var pick = new ProfileSource.Pick(distance, Optional.empty());
    var feeds = shown.keySet().stream().collect(Collectors.toMap(id -> id, profiles::get));
    for (var id : shown.keySet()) {
      // A source that an earlier one's callback closed hears nothing.
      if (profiles.has(id) && profiles.get(id) == feeds.get(id)) feeds.get(id).pick(pick);
    }
  }

  // What the painters need besides what a test can read.
  Collection<ProfileSnapshot> shownProfiles() {
    requireUi();
    profiles.read(selected);
    return profiles.shown().values();
  }

  boolean profileAwaitsSelection() {
    requireUi();
    profiles.read(selected);
    return profiles.shown().isEmpty()
        && profiles.ids().stream().anyMatch(id -> profiles.get(id).snapshot().draws());
  }

  String theme() {
    requireOpen();
    return themeTokens.theme;
  }

  /// {@return the cells of the markers picked, in pick order} Studio frames them in 3D.
  public List<Jobs.Box> framedCells() {
    requireOpen();
    return List.copyOf(framedCells);
  }

  private final ProviderSlot<Contributions.ElementPictures> pictures = new ProviderSlot<>();
  private final ProviderSlot<Contributions.KitFormat> kitFormat = new ProviderSlot<>();

  /// Installs the source used by [#pictures(String, String)] and [#picture(String)].
  ///
  /// @param source provider for reference settings and pictures of their elements
  /// @return the handle that clears this publication if it is still current when closed
  @Override
  public Registration pictures(Contributions.ElementPictures source) {
    return pictures.publish("pictures", source);
  }

  /// Asks the current picture source whether a reference setting offers pictures. Exceptions from
  /// the source propagate to the caller.
  ///
  /// @param kind kind of the element that owns the setting
  /// @param member name of the reference setting on that element
  /// @return whether a source is registered and supports that setting
  public boolean pictures(String kind, String member) {
    return pictures.value != null && pictures.value.pictures(kind, member);
  }

  /// Calls the current picture source directly, without checking a setting first. Exceptions from
  /// the source propagate to the caller.
  ///
  /// @param element ID of the referenced element to draw
  /// @return the source's result, or empty if no source is registered
  public Optional<Contributions.Picture> picture(String element) {
    return pictures.value == null ? Optional.empty() : pictures.value.picture(element);
  }

  /// Installs the declaration returned by [#kitFormat()] without opening a kit editor.
  ///
  /// @param format module's format for reading and writing kit files
  /// @return the handle that clears this publication if it is still current when closed
  @Override
  public Registration kitFormat(Contributions.KitFormat format) {
    return kitFormat.publish("kit format", format);
  }

  /// {@return the current kit format declaration, or empty if none is registered}
  public Optional<Contributions.KitFormat> kitFormat() {
    return Optional.ofNullable(kitFormat.value);
  }

  /// Tracks ownership of a checkpoint directory declaration without taking checkpoints.
  ///
  /// @param directory site-relative directory. The fake compares the string as supplied
  /// @return the handle that releases this directory so it can be registered again
  /// @throws IllegalArgumentException if the same directory string is already registered
  @Override
  public Registration checkpointStore(String directory) {
    requireUi();
    if (!checkpointStores.add(directory))
      throw new IllegalArgumentException("Duplicate checkpoint store: " + directory);
    return register("checkpoint store " + directory, () -> checkpointStores.remove(directory));
  }

  /// {@return the current selection service} Subscriptions observe later [#select] calls. Read
  /// current state separately, including the selection published by a finished tool.
  @Override
  public Workspace.Selection selection() {
    requireUi();
    return new Workspace.Selection() {
      @Override
      public Workspace.Selected current() {
        requireUi();
        return selected;
      }

      @Override
      public Registration listen(Consumer<Workspace.Selected> listener) {
        requireUi();
        return selections.add("selection listener", listener);
      }
    };
  }

  /// {@return a camera service that accepts each requested position and synchronously notifies
  /// listeners} The initial eye and target are both at the origin.
  @Override
  public Workspace.Camera camera() {
    requireUi();
    return new Workspace.Camera() {
      @Override
      public Workspace.CameraPlace current() {
        requireUi();
        return place;
      }

      @Override
      public Registration listen(Consumer<Workspace.CameraPlace> listener) {
        requireUi();
        return cameras.add("camera listener", listener);
      }

      @Override
      public void requestMove(Workspace.CameraPlace value) {
        requireUi();
        place = value;
        cameras.publish(value);
      }

      @Override
      public Registration seeThrough(String element) {
        requireUi();
        Objects.requireNonNull(element);
        var request = new Object();
        seeThrough.put(request, element);
        return register("see-through request", () -> seeThrough.remove(request));
      }
    };
  }

  /// Provides in-memory site reads. Directory listings return sorted text fixture paths under the
  /// requested prefix, including descendants. Binary fixtures and editor buffers do not add list
  /// entries. This service does not check filesystem permissions or verify receipt records.
  ///
  /// @return the fixture-backed site service
  @Override
  public SiteFiles siteFiles() {
    requireUi();
    return new SiteFiles() {
      @Override
      public List<String> list(String directory) {
        requireBlockingRead();
        String prefix = directory.isEmpty() ? "" : directory + "/";
        return files.keySet().stream().filter(file -> file.startsWith(prefix)).sorted().toList();
      }

      @Override
      public String readText(String file) throws FileNotFoundException {
        requireBlockingRead();
        if (!files.containsKey(file)) throw new FileNotFoundException(file);
        return files.get(file);
      }

      @Override
      public byte[] readBytes(String file, int maxBytes) throws IOException {
        requireBlockingRead();
        if (maxBytes < 0) throw new IllegalArgumentException("Negative byte limit");
        var recorded = binaryFiles.get(file);
        var bytes = recorded != null ? recorded : readText(file).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxBytes) throw new IOException("The file exceeds the byte limit.");
        return recorded != null ? recorded.clone() : bytes;
      }

      @Override
      public String readDesignText(String file) throws FileNotFoundException {
        requireBlockingRead();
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
        requireUi();
        Objects.requireNonNull(listener);
        return designListeners.add("design listener", ignored -> listener.run());
      }

      @Override
      public AppliedReceipt appliedReceipt(String element) {
        requireBlockingRead();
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

  /// Provides jobs that start in `running` and can report `cancelled` to their followers. Starting
  /// a job here does not run a solver or produce job output or a preview. Asking to solve
  /// everything out of date only counts in [#outOfDateSolves()], or is refused as
  /// [#outOfDateSolveRefusal(String)] says. Ask on the EDT.
  ///
  /// @return the service for creating simulated jobs owned by this context
  @Override
  public Jobs jobs() {
    requireUi();
    return new Jobs() {
      @Override
      public Jobs.OwnedJob start(Jobs.Request request) {
        requireUi();
        return job(request);
      }

      @Override
      public void solveOutOfDate() {
        requireUi();
        if (outOfDateSolveRefusal != null) throw new Refusal(outOfDateSolveRefusal);
        outOfDateSolves++;
      }
    };
  }

  private Jobs.OwnedJob job(Jobs.Request request) {
    var handle = register("job " + request.jobId(), () -> {});
    return new Jobs.OwnedJob() {
      private final Listeners<Jobs.Update> followers = new Listeners<>();
      private Jobs.Update state = new Jobs.Update("running", "Test job started", 0);

      @Override
      public Jobs.Update current() {
        requireUi();
        return state;
      }

      @Override
      public Registration follow(Consumer<Jobs.Update> listener) {
        requireUi();
        if (!handle.isLive()) throw new IllegalStateException("Job is closed");
        return followers.add("job listener " + request.jobId(), listener);
      }

      @Override
      public void cancel() {
        requireUi();
        state = new Jobs.Update("cancelled", "Test job cancelled", 0);
        followers.publish(state);
        close();
      }

      @Override
      public void close() {
        followers.close();
        handle.close();
      }
    };
  }

  /// {@return how many times Studio would have taken the module's request to solve everything out
  /// of date} A refused request is not counted.
  public int outOfDateSolves() {
    return outOfDateSolves;
  }

  /// Sets why Studio can't start the solve of everything out of date, so that
  /// [Jobs#solveOutOfDate()] throws it, or null once it can. Call on the EDT.
  ///
  /// @param reason the sentence Studio gives, or null
  public void outOfDateSolveRefusal(String reason) {
    requireUi();
    outOfDateSolveRefusal = reason;
  }

  /// {@return an edit service whose only effect is adding proposals to [#proposedChanges()]}
  @Override
  public ProposedEdits proposedEdits() {
    requireUi();
    return new ProposedEdits() {
      @Override
      public void review(Proposal proposal) {
        requireUi();
        proposals.add(proposal);
      }

      @Override
      public void oneUndoStep(String toolId, Proposal proposal) {
        requireUi();
        proposals.add(proposal);
      }
    };
  }

  /// Resolves current values from the bundled Studio tokens. Fonts use JDK logical families and
  /// sizes are unscaled. A name with no token fails as [Tokens] says: a color with
  /// [IllegalArgumentException], a type or size with [NullPointerException].
  ///
  /// @return a token service that follows [#useTheme(String)] changes
  @Override
  public Tokens tokens() {
    requireUi();
    return tokens;
  }

  /// Creates lightweight Swing controls on the EDT for exercising value commits and reference picks
  /// in tests.
  ///
  /// @return the fake context's shared control factory
  @Override
  public Controls controls() {
    requireUi();
    return controls;
  }

  /// Queues work until the test calls [#runBackgroundTasks()]. Submit on the EDT with a non-null
  /// computation and both callbacks.
  ///
  /// @return the context-owned queue for background work
  @Override
  public Background background() {
    requireUi();
    return new Background() {
      @Override
      public <T> Registration submit(
          Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
        requireUi();
        var task =
            new BackgroundTask<>(
                Objects.requireNonNull(work),
                Objects.requireNonNull(success),
                Objects.requireNonNull(failure));
        pending.add(task);
        return task.handle;
      }
    };
  }

  /// Closes the context's live registrations and clears queued work. Call on the EDT. If releases
  /// throw, cleanup continues and the first failure is rethrown with later failures suppressed. A
  /// repeated call has no effect.
  @Override
  public void close() {
    requireEventThread();
    if (closed) return;
    closed = true;
    var cleanup = new Failures();
    for (var handle : List.copyOf(live.keySet())) cleanup.run(handle::close);
    pending.clear();
    cleanup.finish();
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

  private boolean isOpen() {
    return !closed;
  }

  private void requireUi() {
    requireOpen();
    requireEventThread();
  }

  private static void requireEventThread() {
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Studio UI calls require the EDT");
  }

  private void requireBlockingRead() {
    requireOpen();
    if (javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Blocking site reads require a background thread");
  }

  private Registration startPick(Controls.PickRequest request) {
    requireUi();
    long sequence = ++pickSequence;
    cancelActivePick();
    // A cancellation callback can close the context or start a newer pick before this one opens.
    if (closed || sequence != pickSequence) {
      request.cancelled().run();
      return () -> {};
    }
    var pick = new ViewportPick(request);
    activePick = pick;
    return pick.handle;
  }

  private void cancelActivePick() {
    if (activePick != null) activePick.handle.close();
  }

  private record DeclaredAction(Contributions.Action action, Handle handle) {}

  // A refusal Studio shows the builder itself and never reports as the module's failure.
  private static final class Refusal extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    Refusal(String reason) {
      super(reason);
    }
  }

  private final class ViewportPick {
    private final Controls.PickRequest request;
    private final Handle handle;

    ViewportPick(Controls.PickRequest request) {
      this.request = request;
      handle = register("view pick", this::cancel);
    }

    void choose(Controls.Reference reference) {
      activePick = null;
      handle.close();
      // Studio releases the viewport before checking eligibility again for delivery.
      if (request.accepts().test(reference)) request.picked().accept(reference);
      else request.cancelled().run();
    }

    private void cancel() {
      if (activePick != this) return;
      activePick = null;
      request.cancelled().run();
    }
  }

  private final class BackgroundTask<T> implements Runnable {
    private final Handle handle;
    // The EDT owns the queued computation and callbacks. The caller borrows the computation.
    private Callable<T> work;
    private Consumer<T> success;
    private Consumer<Throwable> failure;

    BackgroundTask(Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
      this.work = work;
      this.success = success;
      this.failure = failure;
      handle = register("background task", this::release);
    }

    @Override
    public void run() {
      var computation = Edt.call(() -> handle.isLive() ? work : null);
      if (computation == null) return;
      T value;
      try {
        value = computation.call();
      } catch (Throwable error) {
        deliver(null, error);
        return;
      }
      deliver(value, null);
    }

    private void deliver(T value, Throwable error) {
      Edt.call(() -> {
        if (handle.isLive()) {
          try {
            if (error == null) success.accept(value);
            else failure.accept(error);
          } finally {
            handle.close();
          }
        }
        return null;
      });
    }

    private void release() {
      pending.remove(this);
      work = null;
      success = null;
      failure = null;
    }
  }

  private final class Listeners<T> {
    private final List<Subscription> subscriptions = new ArrayList<>();

    Registration add(String description, Consumer<T> callback) {
      var subscription = new Subscription(description, Objects.requireNonNull(callback));
      subscriptions.add(subscription);
      return subscription.handle;
    }

    void publish(T value) {
      // Snapshot membership, then check each handle at delivery since a callback may close it.
      for (var subscription : List.copyOf(subscriptions)) {
        if (subscription.handle.isLive()) subscription.callback.accept(value);
      }
    }

    void close() {
      for (var subscription : List.copyOf(subscriptions)) subscription.handle.close();
    }

    private final class Subscription {
      private final Consumer<T> callback;
      private final Handle handle;

      Subscription(String description, Consumer<T> callback) {
        this.callback = callback;
        handle = register(description, () -> subscriptions.remove(this));
      }
    }
  }

  private final class ProviderSlot<T> {
    private T value;
    private Handle handle;

    Registration publish(String description, T source) {
      requireUi();
      Objects.requireNonNull(source);
      if (handle != null) handle.close();
      value = source;
      handle =
          register(
              description,
              () -> {
                value = null;
                handle = null;
              });
      return handle;
    }
  }

  private final class Handle implements Registration {
    private Runnable release;

    Handle(Runnable release) {
      this.release = release;
    }

    boolean isLive() {
      return !closed && release != null;
    }

    @Override
    public void close() {
      requireEventThread();
      var dispose = release;
      if (dispose == null) return;
      release = null;
      live.remove(this);
      dispose.run();
    }
  }
}
