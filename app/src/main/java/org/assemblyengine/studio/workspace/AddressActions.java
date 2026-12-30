package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Runs an action at a design address, such as a finding's Go to setting or a shape command from a
/// message.
///
/// The address is a place in the Inspector's rows, so an action for an element the Inspector has
/// not loaded waits for its members. One action waits at a time. It runs at most once, and only on
/// the element it was asked at: a newer action, a selection that moves to another element or the
/// window closing drops it.
final class AddressActions {
  private record Request(DesignAddress address, String actionId) {}

  private final ElementSelection selection;
  private final ElementInspector inspector;
  private final ElementShapes shapes;
  private final ShapeNavigation navigation;
  private final Runnable focusInspector;
  private final Consumer<String> revealSource;
  private final Runnable leavePlan;
  private final ActionContext actions;
  private @Nullable Request waiting;
  private boolean closed;

  /// @param navigation whose pending reveal an action at an address replaces
  /// @param focusInspector brings the Inspector forward, for Go to setting
  /// @param revealSource shows the element's source when its address has no row to go to
  /// @param leavePlan returns the preview to the design when it shows a plan
  /// @param actions runs the action once its shape is selected, and is the source that selection
  ///   reports, which is none of the panes
  AddressActions(
      ElementSelection selection,
      ElementInspector inspector,
      ElementShapes shapes,
      ShapeNavigation navigation,
      Runnable focusInspector,
      Consumer<String> revealSource,
      Runnable leavePlan,
      ActionContext actions) {
    this.selection = selection;
    this.inspector = inspector;
    this.shapes = shapes;
    this.navigation = navigation;
    this.focusInspector = focusInspector;
    this.revealSource = revealSource;
    this.leavePlan = leavePlan;
    this.actions = actions;
    selection.onChange(name -> {
      if (waiting != null && !waiting.address().element().equals(name)) waiting = null;
    });
  }

  /// Selects the address's element and runs `id` there, now or once its members load.
  void run(DesignAddress address, String id) {
    navigation.supersedeReveal();
    var request = new Request(address, id);
    waiting = null;
    leavePlan.run();
    selection.select(address.element(), null, ElementSelection.Origin.PICKED);
    if (address.part() == null) {
      if (id.equals(DesignMessages.GO_TO_SETTING)) revealSource.accept(address.element());
      return;
    }
    var members = inspector.currentMembers();
    if (members == null || !members.members().element().name().equals(address.element())) {
      waiting = request;
      if (id.equals(DesignMessages.GO_TO_SETTING)) focusInspector.run();
      return;
    }
    apply(request);
  }

  /// The Inspector has loaded `loaded`. A waiting action runs later on the event thread, since the
  /// Inspector reports its members to update geometry before it has installed their rows.
  void membersLoaded(ElementInspector.MemberSelection loaded) {
    if (waiting == null) return;
    var request = waiting;
    SwingUtilities.invokeLater(() -> finish(request, loaded));
  }

  /// Drops the waiting action.
  void close() {
    closed = true;
    waiting = null;
  }

  private void finish(Request request, ElementInspector.MemberSelection loaded) {
    if (closed || waiting != request || inspector.currentMembers() != loaded) return;
    waiting = null;
    if (request.address().element().equals(selection.current())
        && request.address().element().equals(loaded.members().element().name())) {
      apply(request);
    }
  }

  private void apply(Request request) {
    var address = request.address();
    var id = request.actionId();
    // Only an address with a part waits or applies.
    var part = requireNonNull(address.part());
    if (id.equals(DesignMessages.GO_TO_SETTING)) {
      focusInspector.run();
      if (!inspector.revealAddress(part)) revealSource.accept(address.element());
    } else if (shapes.contains(part)) {
      shapes.select(part, actions);
      MenuBars.dispatch(actions, id);
    } else revealSource.accept(address.element());
  }
}
