package org.assemblyengine.studio.workspace.drawing;

import java.awt.Component;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.ToolLayer;
import org.assemblyengine.studio.workspace.inspector.ExactCoordinates;
import org.jspecify.annotations.Nullable;

/// The dialogs and the in-view pick for the active tool's gestures: elements to pick, ranges, exact
/// points and exact corners. The station pointing in the views is the layer's; its commands pass
/// through here.
///
/// An editor lives until the worker session ends or the panel closes. [#sessionChanged] applies
/// that rule: with no session every editor closes, and with one the open pick and range editors
/// take the session's new states. At most one point dialog is open; running its command again
/// submits it, and opening the other kind dismisses it. All calls belong on the EDT.
final class GestureEditors {
  /// What the editors tell the tool panel.
  interface Updates {
    /// Drawing state changed and toolbars and menus should refresh.
    void changed();

    /// Keys go back to the canvas.
    void focusCanvas();
  }

  private record PointEntry(
      DialogScaffold dialog,
      JTextField coordinates,
      JComboBox<String> handle,
      Prose refusal,
      boolean insert) {}

  private final ToolSession session;
  private final ToolLayer layer;
  private final ActionContext context;
  private final Component view;
  private final Runnable focusView;
  private final DrawingSelection selection;
  private final ToolPanel.Presenter presenter;
  private final Updates updates;
  private @Nullable PointEntry pointEntry;
  private @Nullable ToolPickEditor pickEditor;
  private @Nullable ToolRangeEditor rangeEditor;

  /// @param view the preview, which the range dialog sits over
  /// @param focusView gives the preview keyboard focus once the corner form closes
  GestureEditors(
      ToolSession session,
      ToolLayer layer,
      ActionContext context,
      Component view,
      Runnable focusView,
      DrawingSelection selection,
      ToolPanel.Presenter presenter,
      Updates updates) {
    this.session = session;
    this.layer = layer;
    this.context = context;
    this.view = view;
    this.focusView = focusView;
    this.selection = selection;
    this.presenter = presenter;
    this.updates = updates;
  }

  /// Closes every editor once the session ends, and otherwise refreshes the open ones.
  void sessionChanged() {
    if (session.session() == null && pointEntry != null) pointEntry.dialog().dismiss();
    if (session.session() == null) closeEditors();
    if (pickEditor != null && session.session() != null) {
      pickEditor.states(session.picks());
      updatePick();
    }
    if (rangeEditor != null && session.session() != null) {
      rangeEditor.states(session.ranges(), session.rangeLines());
      var notice = session.notice();
      rangeEditor.message(session.message(), notice != null && notice.details() != null);
    }
  }

  boolean picking() {
    return pickEditor != null;
  }

  /// Whether a station is being pointed at, which makes Back a step of that gesture.
  boolean pointing() {
    return !picking() && layer.stations().pointing();
  }

  /// The gesture names that replace an action's usual label while an editor is open, or null.
  @Nullable String actionName(String id) {
    if (id.equals("tools.pick") && pickEditor != null) return "Preview selection";
    if (id.equals("tools.range") && rangeEditor != null) return "Preview range";
    if (id.equals("tools.cancel") && pickEditor != null) return "Clear selection";
    if (pointEntry != null) {
      if (pointEntry.insert() && id.equals("tools.insert")) return "Add point";
      if (!pointEntry.insert() && id.equals("tools.coordinates")) return "Move point";
    }
    return null;
  }

  /// Why a gesture command cannot run now, or null. Only gesture ids are answered here.
  @Nullable String unavailableReason(String id) {
    return switch (id) {
      case "tools.pick" -> finishPickReason();
      case "tools.pick-selected" -> pickSelectedReason();
      case "tools.pick-remove" ->
          pickEditor == null || !pickEditor.hasRemoval()
              ? "Select an element in the list to remove it."
              : session.unavailableReason("pick");
      case "tools.range" ->
          session.ranges().isEmpty()
              ? "This tool has no ranges."
              : session.unavailableReason("range");
      case "tools.stations" ->
          picking() ? "Finish picking elements first." : layer.stations().startRefusal();
      case "tools.station-next", "tools.station-previous" -> nudgeReason();
      case "tools.station-set" ->
          picking() ? "Finish picking elements first." : layer.stations().setRefusal();
      case "tools.insert" -> session.unavailableReason("insert");
      case "tools.remove", "tools.coordinates" ->
          layer.selected() == null
              ? "Focus a tool point first."
              : session.unavailableReason("move");
      case "tools.box" ->
          boxPoints().size() == 2
              ? session.unavailableReason("move")
              : "Focus a grip on a tool shape with two points.";
      default -> throw new IllegalArgumentException(id);
    };
  }

  /// Runs a gesture command that [#unavailableReason] allowed.
  void run(String id) {
    switch (id) {
      case "tools.pick" -> pick();
      case "tools.pick-selected" -> {
        var selected = Objects.requireNonNull(selection.current());
        Objects.requireNonNull(pickEditor).add(selected.members().element().name());
        updatePick();
      }
      case "tools.pick-remove" -> {
        Objects.requireNonNull(pickEditor).remove();
        updatePick();
      }
      case "tools.range" -> range();
      case "tools.stations" -> {
        layer.stations().start();
        updates.focusCanvas();
      }
      case "tools.station-next" -> nudge(1);
      case "tools.station-previous" -> nudge(-1);
      case "tools.station-set" -> layer.stations().set();
      case "tools.insert" -> coordinates(true);
      case "tools.coordinates" -> coordinates(false);
      case "tools.remove" -> {
        var point = Objects.requireNonNull(layer.selected());
        session.remove(point.handle(), point.index());
      }
      case "tools.box" -> box();
      default -> throw new IllegalArgumentException(id);
    }
  }

  // The arrows mean the station in the range dialog's field when pressed there.
  private @Nullable String nudgeReason() {
    if (rangeEditor != null && rangeEditor.nudging()) return null;
    if (picking()) return "Finish picking elements first.";
    return pointing() ? null : "Nothing is waiting for a station.";
  }

  private void nudge(int by) {
    if (rangeEditor != null && rangeEditor.nudging()) rangeEditor.nudge(by);
    else layer.stations().nudge(by);
  }

  /// Walks the station pointing back one step, which from the first station is the tool's pick.
  void stationBack() {
    if (layer.stations().back() && finishPickReason() == null) pick();
  }

  /// Why Back cannot remove the last picked element, while the pick is open.
  @Nullable String pickBackReason() {
    return Objects.requireNonNull(pickEditor).count() == 0
        ? "There’s no element to remove from the selection."
        : session.unavailableReason("pick");
  }

  void pickBack() {
    Objects.requireNonNull(pickEditor).back();
    updatePick();
  }

  private @Nullable String finishPickReason() {
    // A tool of either form holds no picks while it has no engine session, which says nothing
    // about what it asks for.
    if (!session.takesEitherForm() && session.picks().isEmpty())
      return "This tool doesn’t ask you to select any elements.";
    if (!session.drawing().isEmpty() && !session.canClearHeldPicks())
      return "Finish this drawing first.";
    String stopped = session.lostSessionReason();
    if (stopped != null) return stopped;
    String reason = session.unavailableReason("pick");
    if (reason != null) return reason;
    if (pickEditor != null) return pickEditor.finishReason();
    return session.noPickCandidates() ? ToolSession.NO_PICK_CANDIDATES : null;
  }

  private @Nullable String pickSelectedReason() {
    if (pickEditor == null) return "Open Pick tool elements first.";
    String reason = session.unavailableReason("pick");
    if (reason != null) return reason;
    if (!session.hasCandidates(pickEditor.state())) return ToolSession.NO_PICK_CANDIDATES;
    var selected = selection.current();
    if (selected == null) return "Select an element in 3D or Site.";
    var element = selected.members().element();
    String refusal = pickEditor.addReason(element.name(), element.component(), element.kind());
    return refusal != null
        ? refusal
        : session.pickTargetRefusal(pickEditor.state(), element.name());
  }

  /// Each pick needs the state returned by the preceding one. The session only calls the
  /// continuation on acceptance by the same live worker, even when the tool was restarted.
  void initialPicks(Iterator<Map.Entry<String, List<String>>> picks) {
    if (!picks.hasNext()) return;
    var next = picks.next();
    long owner = session.ownership();
    session.pick(
        next.getKey(),
        next.getValue(),
        () -> {
          layer.stations().picked();
          if (session.ownership() == owner) initialPicks(picks);
        });
  }

  private void pick() {
    if (pickEditor != null) {
      var open = pickEditor;
      session.pick(
          open.state().name(),
          open.elements(),
          () -> {
            if (pickEditor == open) closePick();
            layer.stations().picked();
          });
      return;
    }
    pickEditor =
        new ToolPickEditor(session.picks(), context, this::updatePick, session::hasCandidates);
    layer.pickEditor(pickEditor);
    updatePick();
    updates.focusCanvas();
  }

  /// Refreshes the open pick's availability after the selection or session changed.
  void updatePick() {
    if (pickEditor == null) return;
    pickEditor.availability(context);
    layer.drawingInputChanged();
    updates.changed();
  }

  void closePick() {
    if (pickEditor == null) return;
    pickEditor = null;
    layer.pickEditor(null);
    updates.changed();
  }

  private void range() {
    if (rangeEditor != null) {
      session.range(rangeEditor.range(), rangeEditor.from(), rangeEditor.to());
      return;
    }
    rangeEditor =
        new ToolRangeEditor(
            session.ranges(),
            session.rangeLines(),
            finishGuidance(),
            context,
            () -> {
              rangeEditor = null;
              updates.changed();
            });
    presenter.show(rangeEditor, "Edit tool range", false);
  }

  private void closeEditors() {
    closePick();
    if (rangeEditor != null) rangeEditor.dismiss();
  }

  private void coordinates(boolean insert) {
    if (pointEntry != null && pointEntry.insert() == insert) {
      submitPoint();
      return;
    }
    if (pointEntry != null) pointEntry.dialog().dismiss();
    if (session.tool() == null) return;
    var names =
        session.tool().handles().stream().map(ToolClient.HandleSpec::name).toArray(String[]::new);
    var handle = new JComboBox<>(names);
    var selected = layer.selected();
    if (selected != null) handle.setSelectedItem(selected.handle());
    handle.setEnabled(insert);
    var field =
        new JTextField(selected == null ? "0, 0, 0" : ExactCoordinates.text(selected.position()));
    field.setColumns(24);
    String id = insert ? "tools.insert" : "tools.coordinates";
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading(insert ? "Add a point at exact coordinates." : "Set the point’s coordinates.");
    scaffold.closeLabel("Cancel").initialFocus(field);
    var refusal = ExactCoordinates.refusal();
    var submit = scaffold.primary(insert ? "Add point" : "Move point");
    submit.addActionListener(event -> MenuBars.dispatch(context, id));
    field.addActionListener(event -> MenuBars.dispatch(context, id));
    handle.getAccessibleContext().setAccessibleName("Tool handle");
    field.getAccessibleContext().setAccessibleName("Tool point coordinates in blocks");
    scaffold.intro("Press Enter to place the point in the preview." + finishGuidance());
    scaffold.body(
        FormLayout.form()
            .field("Handle", handle)
            .field("X, Y, Z in blocks (up to three decimal places)", field)
            .full(refusal));
    scaffold.onDismiss(() -> {
      if (pointEntry != null && pointEntry.dialog() == scaffold) pointEntry = null;
    });
    pointEntry = new PointEntry(scaffold, field, handle, refusal, insert);
    presenter.show(scaffold, insert ? "Add tool point" : "Move tool point with coordinates", false);
    // The scaffold puts focus on the first control once it is up; this is the one to type in.
    SwingUtilities.invokeLater(() -> {
      field.requestFocusInWindow();
      field.selectAll();
    });
  }

  private void submitPoint() {
    var entry = pointEntry;
    if (entry == null) return;
    var position = ExactCoordinates.read(entry.dialog(), entry.coordinates(), entry.refusal());
    if (position != null) {
      if (entry.insert()) {
        String name = (String) entry.handle().getSelectedItem();
        long index = session.handles().stream().filter(p -> p.handle().equals(name)).count();
        session.insert(name, index, position);
      } else {
        var selected = layer.selected();
        if (selected == null) return;
        session.move(selected.handle(), selected.index(), position);
      }
      entry.coordinates().selectAll();
    }
  }

  private List<ToolClient.HandlePoint> boxPoints() {
    var selected = layer.selected();
    return selected == null
        ? List.of()
        : session.handles().stream().filter(p -> p.handle().equals(selected.handle())).toList();
  }

  private void box() {
    var points = boxPoints();
    if (points.size() != 2) return;
    var min = new JTextField(ExactCoordinates.text(points.get(0).position()));
    var max = new JTextField(ExactCoordinates.text(points.get(1).position()));
    min.getAccessibleContext().setAccessibleName("First tool corner coordinates");
    max.getAccessibleContext().setAccessibleName("Second tool corner coordinates");
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Set exact coordinates for both corners.");
    var minRefusal = ExactCoordinates.refusal();
    var maxRefusal = ExactCoordinates.refusal();
    scaffold.body(
        FormLayout.form()
            .field("First corner: X, Y, Z", min)
            .full(minRefusal)
            .field("Second corner: X, Y, Z", max)
            .full(maxRefusal));
    scaffold.closeLabel("Cancel");
    scaffold
        .primary("Set corners")
        .addActionListener(event -> {
          Point first = ExactCoordinates.read(scaffold, min, minRefusal);
          if (first == null) return;
          Point second = ExactCoordinates.read(scaffold, max, maxRefusal);
          if (second == null) return;
          session.move(points.get(0).handle(), points.get(0).index(), first);
          session.move(points.get(1).handle(), points.get(1).index(), second);
          scaffold.dismiss();
          focusView.run();
        });
    presenter.show(scaffold, "Set tool corners", true);
  }

  /// Text that tells the builder how to keep the tool's result, for the gesture dialogs.
  private String finishGuidance() {
    String label = layer.finishLabel();
    if (label == null) return "";
    return session.writesDesign()
        ? " Use " + label + " to save the edit to the design file."
        : " Use " + label + " when the preview is ready.";
  }

  /// Dismisses the point dialog and closes the pick and range editors.
  void close() {
    if (pointEntry != null) pointEntry.dialog().dismiss();
    closeEditors();
  }
}
