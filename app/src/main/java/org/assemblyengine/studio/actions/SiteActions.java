package org.assemblyengine.studio.actions;

import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// The actions one workspace window adds on top of the built-in [Actions].
///
/// Docking, tools and extension modules register here, so their commands reach the menus, the
/// command palette and the keymap of that window only. Registering goes through the same rules as a
/// built-in: ids are unique across both layers, keystrokes parse and do not collide, and a
/// `server.*` action has no key. A layer action cannot change a world and runs no `ae` command, so
/// it carries neither a world effect nor a command template. Anything that does either is a
/// built-in with a reviewed preview.
///
/// A window owns one instance and closes it with the window, which drops every action and every
/// listener. Registering and removing happen on the event dispatch thread, because the listeners
/// change Swing input maps, and a handler always runs there.
public final class SiteActions {
  /// A layer action's id is lower-case dotted words, so the `server.` check cannot be dodged by
  /// spelling.
  private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)+");

  /// A layer that is already closed, for contexts that have no window to own one.
  public static final SiteActions NONE = closedLayer();

  /// An action added to a window's layer.
  ///
  /// @param id the action id, lower-case dotted words such as `run.start`
  /// @param name the label, in sentence case
  /// @param mac the keystroke on macOS in [javax.swing.KeyStroke#getKeyStroke(String)] form, or
  ///   null
  /// @param other the keystroke on Windows and Linux, or null
  /// @param menu the title of the menu the action appears in, or null for the palette only
  /// @param handler what the action does, run on the event dispatch thread
  /// @param unavailableReason why the action is unavailable now, or null when it is available
  public record SiteAction(
      String id,
      String name,
      @Nullable String mac,
      @Nullable String other,
      @Nullable String menu,
      Runnable handler,
      Supplier<@Nullable String> unavailableReason) {
    public SiteAction {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(handler, "handler");
      Objects.requireNonNull(unavailableReason, "unavailable reason");
      if (!ID.matcher(id).matches()) {
        throw new IllegalArgumentException("malformed action id: " + id);
      }
      if (name.isBlank()) {
        throw new IllegalArgumentException("an action has a name: " + id);
      }
    }

    /// An action that is always available, has no key and appears only in the palette.
    public static SiteAction of(String id, String name, Runnable handler) {
      return new SiteAction(id, name, null, null, null, handler, () -> null);
    }

    /// This action with keystrokes. Either may be null when the platform has none.
    public SiteAction withKeys(@Nullable String mac, @Nullable String other) {
      return new SiteAction(id, name, mac, other, menu, handler, unavailableReason);
    }

    /// This action placed in the menu with this title, one of [MenuBars#PLACEABLE_MENUS].
    public SiteAction inMenu(String menu) {
      return new SiteAction(id, name, mac, other, menu, handler, unavailableReason);
    }

    /// This action with an availability function that returns why it is unavailable, or null.
    public SiteAction availableWhen(Supplier<@Nullable String> unavailableReason) {
      return new SiteAction(id, name, mac, other, menu, handler, unavailableReason);
    }

    StudioAction studioAction() {
      return new StudioAction(id, name, mac, other, null, StudioAction.WorldEffect.NONE);
    }
  }

  /// Hears the layer change, so key bindings follow its actions.
  public interface Listener {
    /// Called for every action already in the layer when the listener subscribes, then for each
    /// action registered later.
    void added(StudioAction action);

    /// Called when an action leaves the layer, including at close.
    void removed(StudioAction action);
  }

  private final Map<String, SiteAction> actions = new LinkedHashMap<>();
  private final Map<String, RuntimeException> availabilityFailures = new LinkedHashMap<>();
  private final List<Listener> listeners = new ArrayList<>();
  private final List<Consumer<String>> refusalListeners = new ArrayList<>();
  private Function<String, @Nullable String> held = id -> null;
  private boolean closed;

  public SiteActions() {}

  private static SiteActions closedLayer() {
    var layer = new SiteActions();
    layer.closed = true;
    return layer;
  }

  /// Adds an action to the layer.
  ///
  /// @throws IllegalStateException if the id is already taken by a built-in or another layer
  ///   action, a keystroke is malformed or taken, the action has a key and a `server.` id, the menu
  ///   is not one that takes layer actions, or the layer is closed
  public void register(SiteAction action) {
    requireEventThread();
    if (closed) {
      throw new IllegalStateException("the workspace is closed: " + action.id());
    }
    if (action.menu() != null && !MenuBars.PLACEABLE_MENUS.contains(action.menu())) {
      throw new IllegalStateException(
          "no menu " + action.menu() + " takes actions, for " + action.id());
    }
    // The built-in rules run over both layers at once, so nothing the layer adds can slip past
    // them.
    var combined = Actions.registered();
    for (var existing : actions.values()) {
      combined.put(existing.id(), existing.studioAction());
    }
    Actions.register(combined, action.studioAction());

    actions.put(action.id(), action);
    for (var listener : List.copyOf(listeners)) {
      listener.added(action.studioAction());
    }
  }

  /// Sets the window's own reason to hold back a command now, whatever the command says itself. A
  /// held action reads as unavailable and does not run.
  public void holdWhile(Function<String, @Nullable String> reason) {
    held = reason;
  }

  /// Why the window holds back the command with this id now, or null. The id need not be in the
  /// layer.
  public @Nullable String heldReason(String id) {
    return held.apply(id);
  }

  /// Removes the action with this id.
  ///
  /// @return whether the layer had it
  public boolean remove(String id) {
    requireEventThread();
    var removed = actions.remove(id);
    if (removed == null) {
      return false;
    }
    availabilityFailures.remove(id);
    for (var listener : List.copyOf(listeners)) {
      listener.removed(removed.studioAction());
    }
    return true;
  }

  /// Calls the listener for each action now in the layer and each one added later, until the layer
  /// closes. A closed layer ignores the listener.
  ///
  /// @return what stops the listening, for a subscriber that goes away before the layer does, such
  ///   as a floating window
  public Runnable subscribe(Listener listener) {
    // No thread check: a window subscribes while it is built, as it already installs its keys then.
    if (closed) {
      return () -> {};
    }
    listeners.add(listener);
    for (var action : List.copyOf(actions.values())) {
      listener.added(action.studioAction());
    }
    return () -> listeners.remove(listener);
  }

  /// Calls the listener with the id of each action, built in or the layer's, that the person chose
  /// and was told can't run. A closed layer ignores the listener.
  ///
  /// @return what stops the listening
  public Runnable onRefusal(Consumer<String> listener) {
    if (closed) return () -> {};
    refusalListeners.add(listener);
    return () -> refusalListeners.remove(listener);
  }

  /// Tells the listeners that the person chose this action and was refused.
  void refused(String id) {
    for (var listener : List.copyOf(refusalListeners)) listener.accept(id);
  }

  /// Drops every action and every listener. Later registrations fail. Closing twice does nothing.
  public void close() {
    if (closed) {
      return;
    }
    var gone = List.copyOf(actions.values());
    var heard = List.copyOf(listeners);
    actions.clear();
    availabilityFailures.clear();
    listeners.clear();
    refusalListeners.clear();
    closed = true;
    for (var action : gone) {
      for (var listener : heard) {
        listener.removed(action.studioAction());
      }
    }
  }

  /// The layer's actions in registration order, as the palette and the keymap read them. The list
  /// is a copy.
  public List<StudioAction> actions() {
    return actions.values().stream().map(SiteAction::studioAction).toList();
  }

  /// Returns command metadata for the current layer registration, if present. Availability is
  /// evaluated separately by [#unavailableReason(String)].
  public Optional<StudioAction> find(String id) {
    var action = actions.get(id);
    return action == null ? Optional.empty() : Optional.of(action.studioAction());
  }

  /// The layer's actions that ask for the menu with this title, in registration order.
  List<StudioAction> inMenu(String menu) {
    return actions.values().stream()
        .filter(action -> menu.equals(action.menu()))
        .map(SiteAction::studioAction)
        .toList();
  }

  /// Whether the layer has an action with this id.
  public boolean has(String id) {
    return actions.containsKey(id);
  }

  /// Why the layer's action with this id is unavailable, or null when it is available.
  ///
  /// A layer action's own availability function may throw. That must not break a menu or a palette
  /// repaint, so the action reads as unavailable instead.
  ///
  /// @throws IllegalArgumentException if the layer has no action with the id
  public @Nullable String unavailableReason(String id) {
    var action = require(id);
    var waiting = held.apply(id);
    if (waiting != null) return waiting;
    String reason;
    RuntimeException failed = null;
    try {
      reason = action.unavailableReason().get();
    } catch (RuntimeException failure) {
      failed = failure;
      reason = "This extension action is unavailable.";
    }
    // The callback can publish new actions, including a replacement under this id.
    if (actions.get(id) != action) return "This action is no longer available.";
    if (failed == null) availabilityFailures.remove(id);
    else availabilityFailures.put(id, failed);
    return reason;
  }

  @Nullable RuntimeException availabilityFailure(String id) {
    return availabilityFailures.get(id);
  }

  /// Checks availability and captures that registration while the caller checks its target. Both
  /// calls belong on the event thread. The invocation does nothing if its action has left.
  public Optional<Runnable> availableInvocation(String id) {
    requireEventThread();
    var action = actions.get(id);
    if (action == null || unavailableReason(id) != null) return Optional.empty();
    return Optional.of(() -> {
      requireEventThread();
      runNow(action);
    });
  }

  /// Runs the layer's action with this id on the event dispatch thread, queuing it when called from
  /// another thread. The action is looked up again when it runs, so one removed or closed in the
  /// meantime does nothing.
  ///
  /// @throws IllegalArgumentException if the layer has no action with the id
  public void run(String id) {
    var action = require(id);
    if (EventQueue.isDispatchThread()) {
      runNow(action);
    } else {
      EventQueue.invokeLater(() -> runNow(action));
    }
  }

  private void runNow(SiteAction action) {
    if (actions.get(action.id()) == action && held.apply(action.id()) == null) {
      action.handler().run();
    }
  }

  private SiteAction require(String id) {
    var action = actions.get(id);
    if (action == null) {
      throw new IllegalArgumentException("no site action " + id);
    }
    return action;
  }

  private static void requireEventThread() {
    if (!EventQueue.isDispatchThread()) {
      throw new IllegalStateException("site actions change on the event dispatch thread");
    }
  }
}
