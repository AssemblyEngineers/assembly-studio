package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.SelectionObstruction;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPane.SelectionNotice;
import org.assemblyengine.studio.view3d.View3dPane.Shown;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Owns framing, reveal and restore for the workspace selection on the event thread. A ready
/// interaction pairs the current request or restore with the notice it published. While changing
/// the view, that notice stays mounted and its action is inert.
final class SelectionReveal implements AutoCloseable {
  private static final String REVEAL = "view.reveal-selection";
  private static final String RESTORE = "view.restore-reveal";
  private static final String NO_LONGER_HIDDEN =
      "The selection is no longer hidden by those settings.";

  private final View3dPane view;
  private final @Nullable LocalScene scene;
  private final StatusBar status;
  private final CommandBindings commands;
  private final Supplier<Target> currentTarget;
  private final BiConsumer<Runnable, Runnable> movePreview;
  private final BiConsumer<String, Supplier<@Nullable String>> dispatch;
  private final Runnable availabilityChanged;
  private Phase phase = new Ready(null, null);
  private Runnable stopObserving = () -> {};

  private sealed interface Phase permits Ready, Changing, Inactive {}

  private record Ready(@Nullable State state, @Nullable InlineAction notice) implements Phase {}

  private record Changing(Target target) implements Phase {}

  private enum Inactive implements Phase {
    SELECTION_CHANGED,
    CLOSED
  }

  private record Outcome(@Nullable State state, @Nullable String restoredMessage) {
    Outcome(@Nullable State state) {
      this(state, null);
    }
  }

  private sealed interface State permits Request, Restore {
    Target target();
  }

  private sealed interface InlineAction permits Offer, Restore {
    String message();

    String label();

    String id();
  }

  /// The saved snapshot and displayed bounds can change without a new element or member address.
  record Target(
      @Nullable String element,
      @Nullable Path file,
      @Nullable ShapeId address,
      @Nullable Shape shape,
      @Nullable String snapshot,
      @Nullable Shown shown) {}

  private record View(
      Camera camera,
      @Nullable CutRegion cut,
      boolean designShown,
      View3dPane.@Nullable SliceSetting slice) {}

  private record Offer(Target target, SelectionObstruction obstruction) implements InlineAction {
    @Override
    public String message() {
      return obstruction.message();
    }

    @Override
    public String label() {
      return obstruction.revealLabel();
    }

    @Override
    public String id() {
      return REVEAL;
    }
  }

  private record Request(
      Target target, SelectionObstruction obstruction, Camera beforeShow, Camera framed)
      implements State {
    @Nullable SelectionObstruction remaining(@Nullable SelectionObstruction current) {
      return current == null ? null : current.remainingFrom(obstruction);
    }

    Restore revealed(View before, View after) {
      // Framing belongs to Show in view. The cut and layer belong to the later Reveal.
      return new Restore(
          target,
          new View(beforeShow, before.cut(), before.designShown(), null),
          new View(framed, after.cut(), after.designShown(), null));
    }
  }

  private record Restore(Target target, View before, View after) implements State, InlineAction {
    @Override
    public String message() {
      return revealedMessage(before, after);
    }

    @Override
    public String label() {
      return "Restore view";
    }

    @Override
    public String id() {
      return RESTORE;
    }

    View restore(View current) {
      // A setting that the builder changed again is now theirs.
      return new View(
          restore(before.camera(), after.camera(), current.camera()),
          restore(before.cut(), after.cut(), current.cut()),
          restore(before.designShown(), after.designShown(), current.designShown()),
          restoreSlice(before.slice(), after.slice(), current.slice()));
    }

    // The cut and the framing are separate settings, and a slice the builder switched away from
    // is theirs.
    private static View3dPane.@Nullable SliceSetting restoreSlice(
        View3dPane.@Nullable SliceSetting before,
        View3dPane.@Nullable SliceSetting after,
        View3dPane.@Nullable SliceSetting now) {
      if (before == null || after == null || now == null || now.mode() != after.mode()) return now;
      var slice =
          new SiteState.Slice(
              restore(before.slice().at(), after.slice().at(), now.slice().at()),
              restore(before.slice().frame(), after.slice().frame(), now.slice().frame()));
      return new View3dPane.SliceSetting(now.mode(), slice);
    }

    private static <T extends @Nullable Object> T restore(T before, T after, T current) {
      return Objects.equals(after, current) ? before : current;
    }
  }

  SelectionReveal(
      View3dPane view,
      @Nullable LocalScene scene,
      StatusBar status,
      CommandBindings commands,
      Supplier<Target> currentTarget,
      BiConsumer<Runnable, Runnable> movePreview,
      BiConsumer<String, Supplier<@Nullable String>> dispatch,
      Runnable availabilityChanged) {
    this.view = view;
    this.scene = scene;
    this.status = status;
    this.commands = commands;
    this.currentTarget = currentTarget;
    this.movePreview = movePreview;
    this.dispatch = dispatch;
    this.availabilityChanged = availabilityChanged;
  }

  void bind(ElementShapes shapes) {
    commands.bind(REVEAL, this::reveal, this::revealUnavailable);
    commands.bind(RESTORE, this::restore, this::restoreUnavailable);
    var stopShapes = shapes.listen((model, source) -> selectionChanged());
    var stopPreview =
        view.observeSelectionView(() -> refreshSelection(true), this::refreshRestoreNotice);
    stopObserving =
        () -> {
          stopPreview.run();
          stopShapes.run();
        };
  }

  void selectionChanged() {
    refreshSelection(false);
  }

  private void refreshSelection(boolean visibilityChanged) {
    if (phase instanceof Changing change) {
      // Losing the reference ends this interaction even if the same selection comes back.
      if (!change.target().equals(currentTarget.get())) phase = Inactive.SELECTION_CHANGED;
      return;
    }
    if (!(phase instanceof Ready ready)) return;
    var target = currentTarget.get();
    var state = stateFor(target);
    boolean retired = ready.state() != state;
    if (retired) {
      clearStatus();
      if (phase != ready) return;
    }
    publishNotice(target, state, ready.notice());
    if (visibilityChanged
        && state instanceof Request request
        && owns(request)
        && status.hasAction(REVEAL)) {
      var remaining = request.remaining(view.selectionObstruction());
      if (remaining == null) status.message(NO_LONGER_HIDDEN);
      else noteRequest(request, remaining);
    }
    if (retired || visibilityChanged) availabilityChanged.run();
  }

  private void refreshRestoreNotice() {
    if (!(phase instanceof Ready ready)) return;
    var target = currentTarget.get();
    if (stateFor(target) instanceof Restore restore) publishNotice(target, restore, ready.notice());
  }

  private @Nullable State stateFor(Target current) {
    if (phase instanceof Ready ready
        && ready.state() != null
        && ready.state().target().equals(current)) return ready.state();
    return null;
  }

  private void publishNotice(
      Target target, @Nullable State state, @Nullable InlineAction previous) {
    var next = inlineAction(target, state);
    if (next == previous || next instanceof Offer && next.equals(previous)) {
      // Reusing the offer also preserves a key press in progress for the same action.
      phase = new Ready(state, previous);
      return;
    }
    phase = new Ready(state, next);
    view.selectionNotice(
        next == null
            ? null
            : new SelectionNotice(next.message(), next.id(), next.label(), () -> runInline(next)));
  }

  private @Nullable InlineAction inlineAction(Target target, @Nullable State state) {
    // A slice restore stays in the status bar and the View menu. The footer keeps its legend, which
    // says what Top or Side is showing.
    if (state instanceof Restore restore && restore.after().slice() == null) {
      var current = currentView();
      if (!restore.restore(current).equals(current)) return restore;
    }
    var hidden = view.selectionObstruction();
    if (hidden == null || !hidden.selection().name().equals(target.element())) return null;
    return new Offer(target, hidden);
  }

  void showInView() {
    if (!(phase instanceof Ready)) return;
    var target = currentTarget.get();
    var previous = stateFor(target);
    changeView(
        target,
        change -> {
          var sliceBefore = currentView();
          var request = frame(change, null);
          if (request != null) return new Outcome(request);
          return new Outcome(movedSlice(change, sliceBefore, previous));
        });
  }

  /// Top or Side has no hidden setting to reveal, but Show in view can move its cut or framing, so
  /// that move is the one to put back.
  private @Nullable State movedSlice(Changing change, View before, @Nullable State previous) {
    var after = currentView();
    if (!isCurrent(change)
        || before.slice() == null
        || after.slice() == null
        || before.slice().slice().at() == after.slice().slice().at()) return previous;
    return new Restore(change.target(), before, after);
  }

  private @Nullable Request frame(Changing change, @Nullable SelectionObstruction offered) {
    var before = view.framingCamera();
    view.showSelectionInView();
    var hidden = view.selectionObstruction();
    if (hidden != null && offered != null) hidden = hidden.remainingFrom(offered);
    return hidden == null || !isCurrent(change)
        ? null
        : new Request(change.target(), hidden, before, view.framingCamera());
  }

  private @Nullable String revealUnavailable() {
    var blocked = view.selectionFramingUnavailable();
    if (blocked != null) return blocked;
    var hidden = view.selectionObstruction();
    if (stateFor(currentTarget.get()) instanceof Request request)
      return request.remaining(hidden) == null ? NO_LONGER_HIDDEN : null;
    return hidden == null
        ? "Nothing hides the selection."
        : hidden.message() + " Use Frame selection first.";
  }

  private void reveal() {
    if (stateFor(currentTarget.get()) instanceof Request request)
      changeView(request.target(), change -> applyReveal(change, request, request));
  }

  private void runInline(InlineAction expected) {
    if (!(phase instanceof Ready ready) || ready.notice() != expected) return;
    switch (expected) {
      case Offer offer -> dispatch.accept(REVEAL, () -> revealOffered(offer));
      case Restore restore -> runOwned(restore, RESTORE);
    }
  }

  private @Nullable String revealOffered(Offer offer) {
    if (!(phase instanceof Ready ready) || ready.notice() != offer) return null;
    var target = offer.target();
    var state = stateFor(target);
    // The inline link names the hidden settings, so its request can stay local to the command.
    changeView(
        target,
        change -> {
          if (!offer.equals(inlineAction(target, state))) return new Outcome(state);
          var request = framedFor(offer, state);
          if (request == null) request = frame(change, offer.obstruction());
          return request == null ? new Outcome(state) : applyReveal(change, request, state);
        });
    return null;
  }

  private static @Nullable Request framedFor(Offer offer, @Nullable State state) {
    // A prior Show can supply the camera only if its request covers everything the link names.
    // Newly hidden settings need their own explicit offer.
    var hidden = offer.obstruction();
    return state instanceof Request request && hidden.equals(request.remaining(hidden))
        ? request
        : null;
  }

  private Outcome applyReveal(Changing change, Request request, @Nullable State previous) {
    var hidden = request.remaining(view.selectionObstruction());
    if (hidden == null) return new Outcome(previous);
    var before = currentView();
    if (hidden.designHidden()) showDesignLayer(true);
    if (hidden.cut() != null && isCurrent(change))
      view.cutRegion(hidden.selection().revealedFrom(hidden.cut()));
    return new Outcome(request.revealed(before, currentView()));
  }

  private @Nullable String restoreUnavailable() {
    if (!(stateFor(currentTarget.get()) instanceof Restore restore))
      return "Nothing was revealed to put back.";
    var current = currentView();
    return restore.restore(current).equals(current)
        ? "There are no earlier view settings to restore."
        : null;
  }

  private void restore() {
    if (stateFor(currentTarget.get()) instanceof Restore restore)
      changeView(restore.target(), change -> applyRestore(change, restore));
  }

  private Outcome applyRestore(Changing change, Restore restore) {
    var current = currentView();
    var prior = restore.restore(current);
    if (prior.equals(current)) return new Outcome(null);
    if (!Objects.equals(current.cut(), prior.cut())) view.cutRegion(prior.cut());
    if (current.designShown() != prior.designShown() && isCurrent(change))
      showDesignLayer(prior.designShown());
    if (!current.camera().equals(prior.camera()) && isCurrent(change)) view.moveTo(prior.camera());
    if (!Objects.equals(current.slice(), prior.slice()) && isCurrent(change))
      view.restoreSliceSetting(prior.slice());
    return new Outcome(null, restoredMessage(current, prior));
  }

  private View currentView() {
    return new View(
        view.framingCamera(),
        view.cutRegion(),
        scene == null || scene.designShown(),
        view.sliceSetting());
  }

  private void showDesignLayer(boolean shown) {
    if (scene != null) scene.showLayers(scene.worldShown(), shown);
  }

  private void changeView(Target target, Function<Changing, Outcome> update) {
    if (!(phase instanceof Ready ready)) return;
    var change = new Changing(target);
    phase = change;
    boolean handedOver = false;
    try {
      // A preview with no size yet makes the change later, and not at all if it is hidden first.
      movePreview.accept(
          () -> {
            try {
              if (!isCurrent(change)) return;
              var outcome = update.apply(change);
              if (isCurrent(change)) complete(change, ready, outcome);
            } finally {
              settle(change, ready);
            }
          },
          () -> settle(change, ready));
      handedOver = true;
    } finally {
      if (!handedOver) settle(change, ready);
    }
  }

  /// Leaves the interaction ready again after a change that did not complete it.
  private void settle(Changing change, Ready previous) {
    if (phase == change || phase == Inactive.SELECTION_CHANGED) {
      clearStatus();
      if (phase != Inactive.CLOSED) publishNotice(currentTarget.get(), null, previous.notice());
    }
    if (phase instanceof Ready) availabilityChanged.run();
  }

  private boolean isCurrent(Changing change) {
    return phase == change && change.target().equals(currentTarget.get());
  }

  private void complete(Changing change, Ready previous, Outcome outcome) {
    switch (outcome.state()) {
      case Request request when request != previous.state() ->
          noteRequest(request, request.obstruction());
      case Restore restore when restore != previous.state() ->
          status.message(
              restore.message(), RESTORE, restore.label(), () -> runOwned(restore, RESTORE));
      case null -> {
        if (outcome.restoredMessage() != null) status.result(outcome.restoredMessage());
        else if (previous.state() != null) clearStatus();
      }
      default -> {}
    }
    if (isCurrent(change)) publishNotice(change.target(), outcome.state(), previous.notice());
  }

  private void noteRequest(Request request, SelectionObstruction hidden) {
    status.message(hidden.message(), REVEAL, "Reveal", () -> runOwned(request, REVEAL));
  }

  private void runOwned(State expected, String id) {
    // Equal text can belong to a different framing of the same selection.
    if (owns(expected))
      dispatch.accept(id, () -> owns(expected) ? commands.dispatch(id, null, null) : null);
  }

  private boolean owns(State expected) {
    return phase instanceof Ready ready
        && ready.state() == expected
        && expected.target().equals(currentTarget.get());
  }

  private void clearStatus() {
    if (status.hasAction(REVEAL) || status.hasAction(RESTORE)) status.message(null);
  }

  @Override
  public void close() {
    if (phase == Inactive.CLOSED) return;
    phase = Inactive.CLOSED;
    stopObserving.run();
    view.selectionNotice(null);
    clearStatus();
  }

  private static String sliceName(View3dPane.SliceSetting slice) {
    return slice.mode() == ViewMode.PLAN ? "Top" : "Side";
  }

  private static String sliceCut(View3dPane.SliceSetting slice) {
    return (slice.mode() == ViewMode.PLAN ? "Y " : "Z ") + slice.slice().at();
  }

  private static String revealedMessage(View before, View after) {
    // Only a moved cut is offered back, so the slice's framing alone never gets here.
    if (after.slice() != null && before.slice() != null)
      return sliceName(after.slice()) + " moved to " + sliceCut(after.slice()) + ".";
    boolean raised = !Objects.equals(before.cut(), after.cut());
    if (before.designShown() != after.designShown())
      return raised
          ? "Design layer shown and cutaway " + moved(after.cut()) + "."
          : "Design layer shown.";
    return raised ? "Cutaway " + moved(after.cut()) + "." : NO_LONGER_HIDDEN;
  }

  private static String restoredMessage(View before, View after) {
    if (after.slice() != null && before.slice() != null) {
      var moved = before.slice().slice().at() != after.slice().slice().at();
      return moved
          ? sliceName(after.slice()) + " back at " + sliceCut(after.slice()) + "."
          : "Previous " + sliceName(after.slice()) + " view restored.";
    }
    boolean cut = !Objects.equals(before.cut(), after.cut());
    if (before.designShown() != after.designShown())
      return cut
          ? "Design layer hidden again and cutaway " + back(after.cut()) + "."
          : "Design layer hidden again.";
    return cut ? "Cutaway " + back(after.cut()) + "." : "Previous camera restored.";
  }

  private static String moved(@Nullable CutRegion cut) {
    if (cut == null) return "cleared";
    return cut.aboveLevel().isPresent()
        ? "raised to Y " + cut.aboveLevel().getAsInt()
        : "moved to " + cut.describe();
  }

  private static String back(@Nullable CutRegion cut) {
    if (cut == null) return "cleared again";
    return cut.aboveLevel().isPresent()
        ? "back at Y " + cut.aboveLevel().getAsInt()
        : "back at " + cut.describe();
  }
}
