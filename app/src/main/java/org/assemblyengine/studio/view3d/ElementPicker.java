package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.ActionMap;
import javax.swing.InputMap;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// Owns the temporary element choice on the event thread. A choice can highlight a cell without
/// changing the workspace selection. Its key bindings and highlight are released before calling the
/// client, which can open another pick from either completion callback.
final class ElementPicker implements AutoCloseable {
  /// The current name, with a cell only when a 3D ray supplied the choice.
  record Target(String name, DesignLayer.@Nullable Picked cell) {}

  interface Presentation {
    void showPrompt(String prompt, Predicate<String> accepts);

    void showTarget(@Nullable Target target);

    void dismiss();

    JComponent focusTarget();
  }

  private final JComponent viewport;
  private final JComponent slice;
  private final Supplier<@Nullable List<String>> candidates;
  private final Function<Ray, Optional<DesignLayer.Picked>> sceneCell;
  private final Presentation presentation;
  private @Nullable Session active;
  private long sequence;
  private boolean closed;

  ElementPicker(
      JComponent viewport,
      JComponent slice,
      Supplier<@Nullable List<String>> candidates,
      Function<Ray, Optional<DesignLayer.Picked>> sceneCell,
      Presentation presentation) {
    this.viewport = viewport;
    this.slice = slice;
    this.candidates = candidates;
    this.sceneCell = sceneCell;
    this.presentation = presentation;
  }

  Registration start(
      String prompt, Predicate<String> accepts, Consumer<String> picked, Runnable cancelled) {
    Objects.requireNonNull(prompt);
    Objects.requireNonNull(accepts);
    Objects.requireNonNull(picked);
    Objects.requireNonNull(cancelled);
    long request = ++sequence;
    cancel();
    // A cancellation callback can close the view or start a newer pick while this one opens.
    if (closed || sequence != request) {
      cancelled.run();
      return () -> {};
    }
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var session = new Session(accepts, picked, cancelled, focus);
    active = session;
    session.installKeys();
    presentation.showPrompt(prompt, accepts);
    SwingUtilities.invokeLater(() -> {
      if (active == session) presentation.focusTarget().requestFocusInWindow();
    });
    return session;
  }

  boolean isActive() {
    return active != null;
  }

  @Nullable Target target() {
    return active == null ? null : active.target;
  }

  void hoverScene(Ray ray) {
    var session = active;
    if (session != null) session.show(session.sceneTarget(ray), ray);
  }

  void chooseScene(Ray ray) {
    var session = active;
    if (session == null) return;
    var target = session.sceneTarget(ray);
    if (target != null) session.finish(target.name());
  }

  void hoverSlice(@Nullable String name) {
    var session = active;
    if (session != null)
      session.show(name != null && session.accepts(name) ? new Target(name, null) : null, null);
  }

  boolean chooseSlice(@Nullable String name) {
    var session = active;
    if (session == null || !session.accepts(name)) return false;
    session.finish(name);
    return true;
  }

  void clearTarget() {
    if (active != null) active.show(null, null);
  }

  /// Tile delivery can change the cell while the pointer stands still. Keep a highlight only while
  /// the ray reaches the same choice. Keyboard candidates are read live at Enter.
  void sceneCellsChanged() {
    var session = active;
    if (session != null && session.hoverRay != null) session.validateTarget();
  }

  void cancel() {
    if (active != null) active.finish(null);
  }

  @Override
  public void close() {
    closed = true;
    cancel();
  }

  private final class Session implements Registration {
    private final Predicate<String> accepts;
    private final Consumer<String> picked;
    private final Runnable cancelled;
    private final @Nullable Component returnFocus;
    private final List<KeyBinding> bindings = new ArrayList<>();
    private @Nullable Target target;
    private @Nullable Ray hoverRay;

    Session(
        Predicate<String> accepts,
        Consumer<String> picked,
        Runnable cancelled,
        @Nullable Component returnFocus) {
      this.accepts = accepts;
      this.picked = picked;
      this.cancelled = cancelled;
      this.returnFocus = returnFocus;
    }

    boolean accepts(@Nullable String name) {
      return name != null && accepts.test(name);
    }

    @Nullable Target sceneTarget(Ray ray) {
      var cell = sceneCell.apply(ray).orElse(null);
      if (cell != null)
        for (var name : cell.elements()) if (accepts(name)) return new Target(name, cell);
      return null;
    }

    void show(@Nullable Target next, @Nullable Ray ray) {
      if (active != this) return;
      hoverRay = next == null ? null : ray;
      if (Objects.equals(target, next)) return;
      target = next;
      presentation.showTarget(next);
    }

    private void cycle(int step) {
      var available = candidates.get();
      var names =
          available == null
              ? List.<String>of()
              : available.stream().filter(this::accepts).distinct().toList();
      if (names.isEmpty()) {
        show(null, null);
        return;
      }
      int current = target == null ? -1 : names.indexOf(target.name());
      if (current < 0) current = step > 0 ? -1 : 0;
      show(new Target(names.get(Math.floorMod(current + step, names.size())), null), null);
    }

    private boolean targetStillAvailable(Target candidate, @Nullable Ray ray) {
      if (ray != null) return candidate.equals(sceneTarget(ray));
      var names = candidates.get();
      return names != null && names.contains(candidate.name()) && accepts(candidate.name());
    }

    private @Nullable Target validateTarget() {
      var candidate = target;
      if (candidate == null) return null;
      boolean available = targetStillAvailable(candidate, hoverRay);
      if (target != candidate) return null;
      if (available) return candidate;
      show(null, null);
      return null;
    }

    private void chooseTarget() {
      var candidate = validateTarget();
      if (candidate != null) finish(candidate.name());
    }

    private void installKeys() {
      bindKeys(viewport, JComponent.WHEN_FOCUSED, true);
      bindKeys(viewport, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, false);
      bindKeys(slice, JComponent.WHEN_FOCUSED, true);
    }

    private void bindKeys(JComponent component, int condition, boolean enter) {
      bind(component, condition, "UP", "viewport-pick-previous", () -> cycle(-1));
      bind(component, condition, "LEFT", "viewport-pick-previous", () -> cycle(-1));
      bind(component, condition, "DOWN", "viewport-pick-next", () -> cycle(1));
      bind(component, condition, "RIGHT", "viewport-pick-next", () -> cycle(1));
      bind(component, condition, "ESCAPE", "viewport-pick-cancel", () -> finish(null));
      if (enter) bind(component, condition, "ENTER", "viewport-pick-choose", this::chooseTarget);
    }

    private void bind(JComponent component, int condition, String stroke, String id, Runnable run) {
      var input = component.getInputMap(condition);
      var key = KeyStroke.getKeyStroke(stroke);
      var actions = component.getActionMap();
      var action =
          new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
              if (active == Session.this) run.run();
            }
          };
      bindings.add(
          new KeyBinding(
              input, key, localInput(input, key), actions, id, localAction(actions, id), action));
      input.put(key, id);
      actions.put(id, action);
    }

    private void finish(@Nullable String name) {
      if (active != this) return;
      active = null;
      // Focused and ancestor bindings share an ActionMap. Unwind in reverse installation order.
      for (var binding : bindings.reversed()) binding.restore();
      bindings.clear();
      target = null;
      hoverRay = null;
      presentation.dismiss();
      long finishing = sequence;
      try {
        if (name == null) cancelled.run();
        else picked.accept(name);
      } finally {
        if (!closed && active == null && returnFocus != null)
          SwingUtilities.invokeLater(() -> {
            if (!closed && sequence == finishing && active == null && returnFocus.isShowing())
              returnFocus.requestFocusInWindow();
          });
      }
    }

    @Override
    public void close() {
      if (SwingUtilities.isEventDispatchThread()) finish(null);
      else SwingUtilities.invokeLater(() -> finish(null));
    }
  }

  // get() searches parents. Saving only local bindings preserves inheritance after dismissal.
  private static @Nullable Object localInput(InputMap map, KeyStroke key) {
    var keys = map.keys();
    return keys != null && Arrays.asList(keys).contains(key) ? map.get(key) : null;
  }

  private static @Nullable Action localAction(ActionMap map, Object id) {
    var keys = map.keys();
    return keys != null && Arrays.asList(keys).contains(id) ? map.get(id) : null;
  }

  private record KeyBinding(
      InputMap input,
      KeyStroke stroke,
      @Nullable Object previousInput,
      ActionMap actions,
      Object id,
      @Nullable Action previousAction,
      Action installed) {
    void restore() {
      if (id.equals(localInput(input, stroke))) input.put(stroke, previousInput);
      if (localAction(actions, id) == installed) actions.put(id, previousAction);
    }
  }
}
