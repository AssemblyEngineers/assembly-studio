package org.assemblyengine.studio.testkit;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NotDirectoryException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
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
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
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
import org.jspecify.annotations.Nullable;

/// A recording host for testing a module with supplied site and workspace state. Make UI calls and
/// change fixtures on the Swing event dispatch thread (EDT). What a module calls, the fake refuses
/// on the thread Studio refuses it on: registrations, services and closing a handle off the EDT,
/// and blocking site reads on it. Use [#runBackgroundTasks()] off the EDT to deliver queued work.
///
/// The fake has no Engine or editor and reads site content from memory. It draws nothing and builds
/// no panes, menus or toolbar. It keeps one set of contribution ids, as Studio does, and checks
/// their form. It does not check icon names, and it skips Studio's full site path validation. Use
/// [#outstandingRegistrations()] to inspect ownership before context cleanup. Listener
/// notifications are synchronous. A notification skips registrations closed before their turn,
/// including during a reentrant callback.
///
/// Studio mounts what a module contributes once its `start` returns, and only then reads a profile
/// source. The fake cannot see `start` return. It takes the module to be starting from its first
/// contribution with an id until the event thread call that made it has ended, or until the test
/// asks about what was contributed or drives the context, whichever comes first. So call `start` in
/// an event thread call and read back after it has returned, in the same call or a later one. A
/// contribution made after that is mounted at once. A test that contributes something itself before
/// it starts the module ends the start early.
///
/// Overlays and profile sources are read with [#readOverlay] and [#readProfile], which refuse what
/// Studio refuses when it draws them. Studio reports a failing module and goes on. The fake throws
/// the failure to the test. It times no supplier, and it does not switch overlay layers off.
///
/// Actions are asked and run with [#actionUnavailableReason] and [#runAction]. The fake has no
/// status line or notices, and it installs no shortcuts. A shape member tool is one of Studio's
/// actions too, but Studio decides whether it is available from the Engine's kind of the selected
/// element and from what its drawing tools can draw, and running it starts a drawing. The fake has
/// neither, so it neither asks nor runs them, and [#shapeTools()] returns their declarations.
///
/// A question a module [asks][#ask] stays open until a test [confirms][#confirmQuestion] or
/// [cancels][#cancelQuestion] it, or the module does. The fake shows no dialog, so nothing moves
/// keyboard focus. It asks the refusal when Studio does and keeps the answer: just after [#ask] has
/// returned, after a change of a field from [#controls()], on [#refreshActionAvailability()], on a
/// change of the selection and once more when a test confirms.
public final class FakeStudioContext implements StudioContext {
  private static final Set<String> HOST_ACTIONS =
      Set.of(
          "kit.open",
          "kit.new",
          "kit.new-section",
          "kit.duplicate-section",
          "kit.rename-section",
          "kit.delete-section",
          "kit.add-role");
  private static final Set<String> KIT_ACTIONS = Set.of("kit.open", "kit.new-section");
  private static final Pattern CONTRIBUTION_ID =
      Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)*");

  private final Map<Handle, String> live = new LinkedHashMap<>();
  private final Map<String, Contributions.Pane> panes = new LinkedHashMap<>();
  private final Map<String, Contributions.ShapeTool> shapeTools = new LinkedHashMap<>();
  private final Map<String, DeclaredAction> actions = new LinkedHashMap<>();
  // Studio keeps one set of contribution ids for a module, whatever the kind.
  private final Set<String> ids = new HashSet<>();
  // Each viewport tool's action id, by tool id.
  private final Map<String, String> toolActions = new LinkedHashMap<>();
  private final List<ToolActivation> toolActivations = new ArrayList<>();
  private boolean toolbarGroup;
  private Stage stage = Stage.EMPTY;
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
  private final List<KitAction> kitActionRuns = new ArrayList<>();
  private final java.util.Map<KitAction, String> kitActionReasons = new java.util.HashMap<>();
  private final java.util.Map<DataMember, String> dataFiles = new java.util.HashMap<>();

  /// A command a module asked for on a kit it named.
  ///
  /// @param actionId `kit.open` or `kit.new-section`
  /// @param kit the kit as the module named it
  public record KitAction(String actionId, String kit) {
    /// Checks that both are given.
    public KitAction {
      Objects.requireNonNull(actionId);
      Objects.requireNonNull(kit);
    }
  }

  private record DataMember(String element, String member) {}

  private final Listeners<@Nullable Void> designListeners = new Listeners<>();
  private final Listeners<@Nullable Void> findingListeners = new Listeners<>();
  private List<Workspace.Finding> findings = List.of();
  private @Nullable ViewportPick activePick;
  private @Nullable Asked asked;
  // Whether a question's refusal is running.
  private boolean refusing;
  private long pickSequence;
  private final Listeners<@Nullable Void> themeListeners = new Listeners<>();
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
      new FakeControls(this::requireUi, this::isOpen, this::startPick, this::recheckQuestion);
  private final List<ProposedEdits.Proposal> proposals = new ArrayList<>();
  private int outOfDateSolves;
  private @Nullable String outOfDateSolveRefusal;
  private final List<Jobs.Box> framedCells = new ArrayList<>();
  private final List<FakeSurvey> surveys = new ArrayList<>();
  private Jobs.@Nullable Box selectionBounds;
  private int solvesRunning;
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
    requirePublisher("useTheme");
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
    mounted();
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
  /// @throws IllegalStateException if the context is closed or the caller is off the EDT
  public void select(Workspace.Selected value) {
    requirePublisher("select");
    selected = value;
    selections.publish(value);
    recheckQuestion();
    profiles.read(selected);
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
  public void setDesignBuffer(String file, @Nullable String text) {
    requirePublisher("setDesignBuffer");
    if (text == null) buffers.remove(file);
    else buffers.put(file, text);
    designListeners.publish(null);
  }

  /// Replaces the findings and synchronously notifies each listener with the new findings for its
  /// element. Call on the EDT.
  ///
  /// @param snapshot complete set of findings across elements, copied before notification
  public void setFindings(List<Workspace.Finding> snapshot) {
    requirePublisher("setFindings");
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
          mounted();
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
  /// @param pane declaration with an ID no other contribution holds
  /// @return the handle that removes the declaration when closed
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration pane(Contributions.Pane pane) {
    requireUi();
    reserve(pane.id());
    panes.put(pane.id(), pane);
    return contribution("pane ", pane.id(), () -> panes.remove(pane.id()));
  }

  /// Tracks toolbar group ownership without building a toolbar. A module has one group.
  ///
  /// @param group declaration whose ID no other contribution holds
  /// @return the handle for releasing the group record
  /// @throws IllegalArgumentException if a group is registered, or the ID is taken or is not
  ///   lower-case dotted words
  @Override
  public Registration toolbar(Contributions.ToolbarGroup group) {
    requireUi();
    if (toolbarGroup)
      throw new IllegalArgumentException("A module can contribute only one toolbar group");
    reserve(group.id());
    toolbarGroup = true;
    return contribution("toolbar ", group.id(), () -> toolbarGroup = false);
  }

  /// Tracks Inspector section ownership without calling the content factory.
  ///
  /// @param section declaration whose ID no other contribution holds
  /// @return the handle for releasing the section record
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration inspector(Contributions.InspectorSection section) {
    requireUi();
    reserve(section.id());
    return contribution("inspector ", section.id(), () -> {});
  }

  /// Keeps the declaration for [#actions()], [#actionUnavailableReason] and [#runAction]. Call on
  /// the EDT. It refuses what Studio refuses of an action, with two exceptions: the fake has no
  /// icons and takes any icon name, and it knows this module's shortcuts and not Studio's own.
  ///
  /// @param action declaration with an ID no other contribution or viewport tool's action holds
  /// @return the handle that removes the action when closed
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  /// @throws IllegalStateException if the JDK cannot read the shortcut as a keystroke, or another
  ///   action of the module has it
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
    var keys = keys(action);
    reserveCommand(action.id());
    var handle = contribution("action ", action.id(), () -> actions.remove(action.id()));
    actions.put(action.id(), new DeclaredAction(action, keys, handle));
    return handle;
  }

  /// {@return the registered actions, in registration order} Shape member tools are not among them.
  public List<Contributions.Action> actions() {
    requireOpen();
    mounted();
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
    mounted();
    return unavailableReason(declaredAction(id));
  }

  /// Runs an action as choosing it in Studio does. Call on the EDT. Studio asks for the reason
  /// again first, and an action with a reason does not run. The action reads [#selection()] itself,
  /// so it gets what [#select] last set.
  ///
  /// What the action throws is added to [#actionFailures()] and thrown to the test. Studio reports
  /// it to the builder and goes on. A refusal from [Jobs#solveOutOfDate()] that the action lets
  /// through is neither, since Studio has already shown it to the builder.
  ///
  /// @param id module-local action ID
  /// @return the reason it did not run, which Studio puts on its status line, or empty if it ran
  /// @throws IllegalArgumentException if no action has that ID
  public Optional<String> runAction(String id) {
    requireUi();
    mounted();
    var declared = declaredAction(id);
    var reason = unavailableReason(declared);
    if (reason.isEmpty()) {
      try {
        declared.action().run().run();
      } catch (Throwable failure) {
        actionFailed(failure);
        if (!(failure instanceof Refusal)) throw failure;
      }
    }
    return reason;
  }

  /// {@return what actions and their availability suppliers have thrown, oldest first} For each,
  /// Studio tells the builder that the extension couldn't finish the action, or couldn't update
  /// Studio, and goes on. A supplier's failure reaches the test only here.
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

  private void reserve(String id) {
    Objects.requireNonNull(id);
    requireContributionId(id);
    if (!ids.add(id)) throw new IllegalArgumentException("Duplicate module contribution ID: " + id);
    if (stage == Stage.EMPTY) {
      stage = Stage.STARTING;
      javax.swing.SwingUtilities.invokeLater(() -> {
        if (!closed && stage == Stage.STARTING) mount();
      });
    }
  }

  private static void requireContributionId(String id) {
    if (!CONTRIBUTION_ID.matcher(id).matches())
      throw new IllegalArgumentException("Contribution IDs use lower-case dotted words: " + id);
  }

  // A viewport tool's action joins the actions, which Studio registers when it mounts them.
  private void reserveCommand(String id) {
    if (stage == Stage.MOUNTED && toolActions.containsValue(id)) throw duplicateAction(id);
    reserve(id);
  }

  private static IllegalStateException duplicateAction(String id) {
    return new IllegalStateException("duplicate action id: " + id);
  }

  private Handle contribution(String kind, String id, Runnable release) {
    return register(
        kind + id,
        () -> {
          ids.remove(id);
          release.run();
        });
  }

  // What a test does next happens after Studio has mounted the module.
  void mounted() {
    if (stage == Stage.STARTING && javax.swing.SwingUtilities.isEventDispatchThread()) mount();
    for (var id : toolActions.values()) {
      if (actions.containsKey(id) || shapeTools.containsKey(id)) throw duplicateAction(id);
    }
  }

  private void mount() {
    stage = Stage.MOUNTED;
    profiles.read(selected);
  }

  // Studio reads `primary` as Meta on macOS and Ctrl elsewhere. It will not mount a module with a
  // keystroke the JDK cannot read, or one that two of its actions share on either system.
  private @Nullable Keys keys(Contributions.Action action) {
    if (action.shortcut().isEmpty()) return null;
    var spec = action.shortcut().orElseThrow();
    var keys = new Keys(keystroke(spec, "meta", action.id()), keystroke(spec, "ctrl", action.id()));
    for (var declared : actions.values()) {
      var taken = declared.keys();
      if (taken == null) continue;
      if (keys.mac().equals(taken.mac())) throw duplicateKeys("macOS", action, declared);
      if (keys.other().equals(taken.other())) throw duplicateKeys("non-macOS", action, declared);
    }
    return keys;
  }

  private static KeyStroke keystroke(String spec, String primary, String id) {
    var key = KeyStroke.getKeyStroke(spec.replaceAll("\\bprimary\\b", primary));
    if (key == null) throw new IllegalStateException("bad keystroke " + spec + " for " + id);
    return key;
  }

  private static IllegalStateException duplicateKeys(
      String system, Contributions.Action action, DeclaredAction taken) {
    return new IllegalStateException(
        "duplicate " + system + " keystroke for " + action.id() + " and " + taken.action().id());
  }

  /// Stores a shape member tool declaration on the EDT for inspection through [#shapeTools()].
  ///
  /// @param tool declaration with an ID no other contribution or viewport tool's action holds
  /// @return the handle that removes the declaration when closed
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration shapeTool(Contributions.ShapeTool tool) {
    requireUi();
    reserveCommand(tool.id());
    shapeTools.put(tool.id(), tool);
    return contribution("shape tool ", tool.id(), () -> shapeTools.remove(tool.id(), tool));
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

  /// {@return the ids of the commands the module has asked for without naming a kit, in call order}
  public List<String> hostActionRuns() {
    requireOpen();
    return List.copyOf(hostActionRuns);
  }

  /// Records a request for a command on a named kit, for [#kitActionRuns()]. The fake opens nothing
  /// and checks no file. It takes the ids Studio takes. Call on the EDT.
  @Override
  public void runHostAction(String actionId, String kit) {
    requireUi();
    kitActionRuns.add(requireKitAction(actionId, kit));
  }

  /// {@return the reason set by [#kitActionReason] for the command on that kit, or empty}
  @Override
  public java.util.Optional<String> hostActionUnavailableReason(String actionId, String kit) {
    requireUi();
    return java.util.Optional.ofNullable(kitActionReasons.get(requireKitAction(actionId, kit)));
  }

  /// Sets why a command can't run on a kit, or null once it can. Call on the EDT.
  ///
  /// @param actionId `kit.open` or `kit.new-section`
  /// @param kit the kit a module asks about
  /// @param reason the sentence to give, or null
  /// @throws IllegalArgumentException if the id is neither of those
  public void kitActionReason(String actionId, String kit, String reason) {
    requireUi();
    var asked = requireKitAction(actionId, kit);
    if (reason == null) kitActionReasons.remove(asked);
    else kitActionReasons.put(asked, reason);
  }

  private static KitAction requireKitAction(String actionId, String kit) {
    if (!KIT_ACTIONS.contains(Objects.requireNonNull(actionId)))
      throw new IllegalArgumentException("A module can’t run the command on a kit: " + actionId);
    return new KitAction(actionId, kit);
  }

  /// {@return the commands the module has asked for on a kit it named, in call order}
  public List<KitAction> kitActionRuns() {
    requireOpen();
    return List.copyOf(kitActionRuns);
  }

  /// Sets the data file a member of an element names, for [Workspace.Selection#dataFile] to give
  /// while that element is the one selected, and tells selection listeners, as Studio does when the
  /// value arrives or changes. A member the design leaves out is given the default here. Call on
  /// the EDT.
  ///
  /// @param element the element's name
  /// @param member the member's name
  /// @param value the text the member holds, or null for none
  public void setDataFile(String element, String member, String value) {
    requirePublisher("setDataFile");
    var named = new DataMember(Objects.requireNonNull(element), Objects.requireNonNull(member));
    var before = value == null ? dataFiles.remove(named) : dataFiles.put(named, value);
    if (Objects.equals(before, value) || !isSelected(element)) return;
    selections.publish(selected);
    recheckQuestion();
  }

  private boolean isSelected(String element) {
    return selected.elements().size() == 1 && selected.elements().getFirst().id().equals(element);
  }

  /// Records a refresh request for [#actionAvailabilityRefreshes()]. Call on the EDT.
  @Override
  public void refreshActionAvailability() {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Action availability refresh requires the EDT");
    actionAvailabilityRefreshes++;
    recheckQuestion();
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
    mounted();
    var pick = activePick;
    if (pick == null || !pick.request.accepts().test(reference) || activePick != pick) return false;
    pick.choose(reference);
    return true;
  }

  /// Cancels the active viewport pick on the EDT. A pick started by its callback remains active.
  public void cancelPicks() {
    requireUi();
    mounted();
    cancelActivePick();
  }

  @Override
  public Registration ask(Contributions.Question question) {
    requireUi();
    Objects.requireNonNull(question);
    if (refusing) throw new IllegalStateException("A question’s refusal can’t ask a question.");
    closeQuestion();
    var handle = register("question " + question.title(), () -> asked = null);
    var open = new Asked(question, handle);
    asked = open;
    // As Studio does, so that a refusal can read the handle.
    SwingUtilities.invokeLater(() -> {
      if (asked == open && open.answer == null) recheckQuestion();
    });
    return handle;
  }

  /// {@return the question the module has open, or empty} Read its title and words from it, and ask
  /// its refusal as Studio does. Call on the EDT.
  public Optional<Contributions.Question> openQuestion() {
    requireUi();
    mounted();
    return asked == null ? Optional.empty() : Optional.of(asked.question);
  }

  /// Confirms the open question as the builder does. The fake closes it and then runs what it
  /// confirms. Call on the EDT.
  ///
  /// As in Studio, a question whose refusal last answered with a sentence stays refused until the
  /// refusal is asked again, such as by [#refreshActionAvailability()].
  ///
  /// @throws AssertionError if no question is open, a field from [#controls()] in its content shows
  ///   an invalid message, or its refusal has a sentence
  public void confirmQuestion() {
    var question = requireQuestion();
    requireNoInvalidField(question);
    // requireQuestion found it.
    var open = Objects.requireNonNull(asked);
    if (open.answer != null) requireNoRefusal(open.answer);
    recheckQuestion();
    requireNoInvalidField(question);
    // recheckQuestion sets the answer.
    requireNoRefusal(Objects.requireNonNull(open.answer));
    closeQuestion();
    question.confirmed().run();
  }

  private static void requireNoInvalidField(Contributions.Question question) {
    var message = FakeControls.invalidMessage(question.content());
    if (message.isPresent())
      throw new AssertionError(
          "The question can't be confirmed while a field shows: " + message.orElseThrow());
  }

  private static void requireNoRefusal(Optional<String> answer) {
    if (answer.isPresent())
      throw new AssertionError(
          "The question can't be confirmed while it is refused: " + answer.orElseThrow());
  }

  // Asks the open question's refusal again and keeps what it says.
  private void recheckQuestion() {
    var open = asked;
    // A refusal that changes a field or refreshes actions would ask itself again.
    if (open == null || refusing) return;
    refusing = true;
    try {
      open.answer = open.question.refusal().get().filter(sentence -> !sentence.isBlank());
    } finally {
      refusing = false;
    }
  }

  /// Cancels the open question as the builder does, which runs nothing. Call on the EDT.
  ///
  /// @throws AssertionError if no question is open
  public void cancelQuestion() {
    requireQuestion();
    closeQuestion();
  }

  private Contributions.Question requireQuestion() {
    return openQuestion().orElseThrow(() -> new AssertionError("No question is open."));
  }

  private void closeQuestion() {
    if (asked != null) asked.handle.close();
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
  /// @param tool declaration with an ID no other contribution holds, and an action ID no action or
  ///   other viewport tool has
  /// @return a handle that also releases all finish listeners when closed
  /// @throws IllegalArgumentException if the ID is taken, or either ID is not lower-case dotted
  ///   words
  /// @throws IllegalStateException if the action ID is taken
  @Override
  public Viewport.ToolRegistration tool(Viewport.Tool tool) {
    requireUi();
    var action = Objects.requireNonNull(tool.actionId());
    requireContributionId(action);
    if (toolActions.containsValue(action)
        || stage == Stage.MOUNTED
            && (actions.containsKey(action) || shapeTools.containsKey(action)))
      throw duplicateAction(action);
    reserve(tool.id());
    toolActions.put(tool.id(), action);
    var listeners = new Listeners<Viewport.Finished>();
    finished.put(tool.id(), listeners);
    var handle =
        contribution(
            "tool ",
            tool.id(),
            () -> {
              toolActions.remove(tool.id());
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
      public void requestActivation(Map<String, List<String>> picks) {
        requireUi();
        if (!handle.isLive()) throw new IllegalStateException("Tool is closed");
        toolActivations.add(new ToolActivation(tool.id(), picks));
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

  /// A module's request to start a fresh drawing with initial picks.
  ///
  /// @param id the module-local tool ID
  /// @param picks an immutable snapshot in submission order
  public record ToolActivation(String id, Map<String, List<String>> picks) {
    /// Takes a snapshot of both the map and each list.
    ///
    /// @param id the module-local tool ID
    /// @param picks element IDs by field name
    public ToolActivation {
      Objects.requireNonNull(id);
      var snapshot = new LinkedHashMap<String, List<String>>();
      picks.forEach(
          (name, elements) -> snapshot.put(Objects.requireNonNull(name), List.copyOf(elements)));
      picks = Collections.unmodifiableMap(snapshot);
    }
  }

  /// {@return the requests made with initial picks, in call order} Includes empty maps and requests
  /// made before a registration closed. The fake records the call without checking availability or
  /// simulating an Engine result. The no-argument toggle is not recorded.
  public List<ToolActivation> toolActivations() {
    requireUi();
    return List.copyOf(toolActivations);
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
    requirePublisher("finishTool");
    var listeners = finished.get(id);
    if (listeners == null) throw new IllegalArgumentException("Unknown tool: " + id);
    selected = event.after();
    event.design().ifPresent(design -> buffers.put(design.file(), design.text()));
    listeners.publish(event);
    profiles.read(selected);
  }

  /// Keeps the supplier for [#readOverlay]. Nothing is read until then.
  ///
  /// @param id module-local ID no other contribution holds
  /// @param overlay snapshot supplier supplied to Studio
  /// @return the handle that removes the overlay
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration overlay(String id, Supplier<Viewport.Overlay> overlay) {
    requireUi();
    Objects.requireNonNull(overlay);
    reserve(id);
    overlays.put(id, overlay);
    return contribution("overlay ", id, () -> overlays.remove(id));
  }

  /// Subscribes to the source. It is first read when Studio would mount it, as the class describes,
  /// and again only after it signals a change, so a module that changes what it draws without
  /// signalling keeps the old drawing here as it does in Studio. A read that fails is thrown by
  /// [#readProfile] and the other calls that need the source, never by this one. Studio subscribes
  /// when it mounts too, so a `listen` that needs something `start` sets up later fails here and
  /// not there.
  ///
  /// @param id module-local ID no other contribution holds
  /// @param source provider of the profile and its subscription
  /// @return the handle that closes the source subscription
  /// @throws IllegalArgumentException if the ID is taken or is not lower-case dotted words
  @Override
  public Registration profile(String id, ProfileSource source) {
    requireUi();
    Objects.requireNonNull(source);
    reserve(id);
    var feed = profiles.feed(source);
    Registration subscription;
    try {
      subscription = Objects.requireNonNull(source.listen(feed::signal), "profile listener");
    } catch (RuntimeException | Error failure) {
      ids.remove(id);
      throw failure;
    }
    var handle =
        contribution(
            "profile ",
            id,
            () -> {
              profiles.remove(id);
              subscription.close();
            });
    profiles.add(id, feed);
    if (stage == Stage.MOUNTED) profiles.read(selected);
    return handle;
  }

  private void requireColorToken(String token) {
    themeTokens.color(token);
  }

  /// {@return the ids of the registered overlays, in registration order}
  public List<String> overlayIds() {
    requireOpen();
    mounted();
    return List.copyOf(overlays.keySet());
  }

  /// Calls an overlay's supplier, as Studio does when it refreshes, and checks what it returns as
  /// Studio does when it draws it: finite geometry, planar shapes, ordered boxes and known token
  /// names, and a label on every legend entry whose color the overlay draws. Call on the EDT, after
  /// setting the selection and other state the supplier answers from.
  ///
  /// @param id module-local overlay ID
  /// @return the snapshot the supplier returned
  /// @throws IllegalArgumentException if no overlay has that ID, or a primitive has geometry or a
  ///   color token Studio refuses
  /// @throws NullPointerException if the snapshot, a point or the label of a swatch Studio would
  ///   draw is null, or a size or type token is unknown
  public Viewport.Overlay readOverlay(String id) {
    requireUi();
    mounted();
    var supplier = overlays.get(id);
    if (supplier == null) throw new IllegalArgumentException("No contributed overlay: " + id);
    var overlay = Objects.requireNonNull(supplier.get(), "Overlay snapshot is null.");
    DrawingRules.overlay(overlay, themeTokens);
    return overlay;
  }

  /// {@return the ids of the registered profile sources, in registration order}
  public List<String> profileIds() {
    requireOpen();
    mounted();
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
    mounted();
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
    mounted();
    profiles.read(selected);
    return List.copyOf(profiles.shown().keySet());
  }

  /// Picks the item of an overlay that has this description, as the builder does from the keyboard,
  /// and runs its callback. The overlay is read as [#readOverlay] reads it. The callback's failure
  /// is thrown to the test. Studio takes no pick while the view picks an element for a setting, and
  /// neither does the fake. Call on the EDT. Where items share a description, use
  /// [#pickOverlayItem(String, String, int)].
  ///
  /// @param overlayId module-local overlay ID
  /// @param description the description of one pickable in the overlay
  /// @throws IllegalArgumentException if no overlay has that ID, or not exactly one of its items
  ///   has that description
  /// @throws IllegalStateException if a view element pick is pending
  public void pickOverlayItem(String overlayId, String description) {
    var items = items(overlayId, description);
    if (items.size() != 1)
      throw new IllegalArgumentException(
          items.size() + " items of " + overlayId + " are described as " + description);
    pick(items.getFirst());
  }

  /// Picks one of the items of an overlay that share a description, as [#pickOverlayItem(String,
  /// String)] picks the only one.
  ///
  /// @param overlayId module-local overlay ID
  /// @param description the description of the pickables to choose among
  /// @param index which of them, counted from 0 in the overlay's drawing order
  /// @throws IllegalArgumentException if no overlay has that ID, or it has no such item
  /// @throws IllegalStateException if a view element pick is pending
  public void pickOverlayItem(String overlayId, String description, int index) {
    var items = items(overlayId, description);
    if (index < 0 || index >= items.size())
      throw new IllegalArgumentException(
          overlayId + " has no item " + index + " described as " + description);
    pick(items.get(index));
  }

  private List<Viewport.Pickable> items(String overlayId, String description) {
    Objects.requireNonNull(description);
    return readOverlay(overlayId).primitives().stream()
        .filter(Viewport.Pickable.class::isInstance)
        .map(Viewport.Pickable.class::cast)
        .filter(item -> item.description().equals(description))
        .toList();
  }

  private void pick(Viewport.Pickable item) {
    if (activePick != null)
      throw new IllegalStateException("Nothing can be picked while the view picks an element.");
    item.picked().run();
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
    mounted();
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
    mounted();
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
    mounted();
    profiles.read(selected);
    return profiles.shown().values();
  }

  boolean profileAwaitsSelection() {
    requireUi();
    mounted();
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
    mounted();
    return pictures.value != null && pictures.value.pictures(kind, member);
  }

  /// Calls the current picture source directly, without checking a setting first. Exceptions from
  /// the source propagate to the caller.
  ///
  /// @param element ID of the referenced element to draw
  /// @return the source's result, or empty if no source is registered
  public Optional<Contributions.Picture> picture(String element) {
    mounted();
    return pictures.value == null ? Optional.empty() : pictures.value.picture(element);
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

  /// Takes the status on the EDT, as Studio does, and keeps nothing.
  @Override
  public void publishSolveStatus(Optional<Contributions.SolveStatus> status) {
    requireUi();
    Objects.requireNonNull(status);
  }

  /// Checks the names on the EDT, as Studio does, and keeps nothing.
  ///
  /// @throws IllegalArgumentException if a name is blank
  @Override
  public void cellRoleNames(Map<Viewport.CellRole, String> names) {
    requireUi();
    if (Map.copyOf(names).values().stream().anyMatch(String::isBlank))
      throw new IllegalArgumentException("Cell role names must not be blank.");
  }

  /// Takes the source on the EDT, as Studio does, and keeps nothing.
  ///
  /// @return a handle that closes on the EDT
  @Override
  public Registration levelRanges(Contributions.LevelRanges ranges) {
    requireUi();
    Objects.requireNonNull(ranges);
    return FakeStudioContext::requireEventThread;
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

      @Override
      public java.util.Optional<String> dataFile(String element, String member) {
        requireUi();
        var named = new DataMember(element, member);
        return isSelected(element)
            ? java.util.Optional.ofNullable(dataFiles.get(named))
            : java.util.Optional.empty();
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
  /// requested prefix, including descendants. Both `""` and `.` name the site root. Binary fixtures
  /// and editor buffers do not add list entries.
  ///
  /// Listing a text or binary fixture fails with [NotDirectoryException], as in Studio. A directory
  /// without fixtures lists as empty, where Studio fails with [java.nio.file.NoSuchFileException].
  /// This service does not check filesystem permissions or verify receipt records.
  ///
  /// @return the fixture-backed site service
  @Override
  public SiteFiles siteFiles() {
    requireUi();
    return new SiteFiles() {
      @Override
      public List<String> list(String directory) throws NotDirectoryException {
        requireBlockingRead();
        if (files.containsKey(directory) || binaryFiles.containsKey(directory))
          throw new NotDirectoryException(directory);
        String prefix = directory.isEmpty() || directory.equals(".") ? "" : directory + "/";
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
      public boolean legacyStorePresent() {
        requireBlockingRead();
        return false;
      }

      @Override
      public void showLegacyStore() {
        requireUi();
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

  /// {@return the surveys modules have started, oldest first} Each records what was asked for and
  /// lets the test play the builder and the engine.
  public List<FakeSurvey> startedSurveys() {
    requireOpen();
    return List.copyOf(surveys);
  }

  /// Sets the box Studio would put around the selection, for surveys of it. The fake's selected
  /// elements have no place in the world, so a survey of the selection is refused until this is
  /// set. Call on the EDT.
  ///
  /// @param bounds the inclusive cell bounds, or null for a selection with no place
  public void selectionBounds(Jobs.Box bounds) {
    requireUi();
    selectionBounds = bounds;
  }

  /// Provides jobs that start in `running` and can report `cancelled` to their followers. Starting
  /// a solve here does not run a solver or produce job output or a preview. A survey can be given a
  /// proposal through [#startedSurveys()]. As in Studio, a survey does not start while another job
  /// runs, and no job starts while a survey does, which a cancelled or closed one does until
  /// [FakeSurvey#end] ends it. Asking to solve everything out of date only counts in
  /// [#outOfDateSolves()], or is refused as [#refuseOutOfDateSolve(String)] says. Ask on the EDT.
  ///
  /// @return the service for creating simulated jobs owned by this context
  @Override
  public Jobs jobs() {
    requireUi();
    return new Jobs() {
      @Override
      public Jobs.OwnedJob start(Jobs.Request request) {
        requireUi();
        if (surveys.stream().anyMatch(survey -> !survey.over()))
          throw new IllegalStateException("This extension already has a survey in progress.");
        return job(request);
      }

      @Override
      public Jobs.OwnedJob startSurvey(Jobs.SurveyRequest request) {
        requireUi();
        return survey(request);
      }

      @Override
      public void solveOutOfDate() {
        requireUi();
        if (outOfDateSolveRefusal != null) throw new Refusal(outOfDateSolveRefusal);
        outOfDateSolves++;
      }

      @Override
      public Optional<Jobs.StopAge> latestStop(String element) {
        requireUi();
        return Optional.empty();
      }
    };
  }

  private Jobs.OwnedJob survey(Jobs.SurveyRequest request) {
    if (surveys.stream().anyMatch(survey -> !survey.over()))
      throw new IllegalStateException("This extension already has a survey in progress.");
    if (solvesRunning > 0)
      throw new IllegalStateException("This extension already has a solve in progress.");
    Objects.requireNonNull(request);
    boolean selection = request.area() == Jobs.SurveyArea.SELECTION;
    if (selection && selectionBounds == null)
      throw new Refusal("Select what the survey should cover, then run it again.");
    var survey = new FakeSurvey(this, request, selection ? selectionBounds : null);
    surveys.add(survey);
    return survey.handle();
  }

  private Jobs.OwnedJob job(Jobs.Request request) {
    var handle = register("job " + request.jobId(), () -> solvesRunning--);
    solvesRunning++;
    return new Jobs.OwnedJob() {
      private final Listeners<Jobs.Update> followers = new Listeners<>();
      private Jobs.Update state = new Jobs.Update("running", "Test job started", 0);

      @Override
      public Jobs.Update current() {
        requireUi();
        return state;
      }

      @Override
      public Optional<Jobs.ProposedData> proposedData() {
        requireUi();
        return Optional.empty();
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
  public void refuseOutOfDateSolve(String reason) {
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
      public <T extends @Nullable Object> Registration submit(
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

  Handle register(String description, Runnable release) {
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

  <T extends @Nullable Object> Listeners<T> listeners() {
    return new Listeners<>();
  }

  void requireUi() {
    requireOpen();
    requireEventThread();
  }

  private static void requireEventThread() {
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Studio UI calls require the EDT");
  }

  // Said to the test author: off the EDT the refusal would otherwise come out of the module's own
  // listener, which Studio always calls on the EDT.
  private void requirePublisher(String method) {
    requireOpen();
    if (!javax.swing.SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException(
          "Call " + method + " on the event thread: it runs the module's listeners.");
    mounted();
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

  // Where the module is between its first contribution and Studio's mounting it.
  private enum Stage {
    EMPTY,
    STARTING,
    MOUNTED
  }

  private record Keys(KeyStroke mac, KeyStroke other) {}

  private static final class Asked {
    private final Contributions.Question question;
    private final Handle handle;
    // What the refusal last said, or null before it has been asked.
    private @Nullable Optional<String> answer;

    Asked(Contributions.Question question, Handle handle) {
      this.question = question;
      this.handle = handle;
    }
  }

  private record DeclaredAction(Contributions.Action action, @Nullable Keys keys, Handle handle) {}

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

  private final class BackgroundTask<T extends @Nullable Object> implements Runnable {
    private final Handle handle;
    // The EDT owns the queued computation and callbacks. The caller borrows the computation.
    private @Nullable Callable<T> work;
    private @Nullable Consumer<T> success;
    private @Nullable Consumer<Throwable> failure;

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
        // A live handle has not run release(), which is all that clears the callbacks.
        deliver(() -> Objects.requireNonNull(failure).accept(error));
        return;
      }
      deliver(() -> Objects.requireNonNull(success).accept(value));
    }

    private void deliver(Runnable callback) {
      Edt.call(() -> {
        if (handle.isLive()) {
          try {
            callback.run();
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

  final class Listeners<T extends @Nullable Object> {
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
    private @Nullable T value;
    private @Nullable Handle handle;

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

  final class Handle implements Registration {
    private @Nullable Runnable release;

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
