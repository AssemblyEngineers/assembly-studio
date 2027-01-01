package org.assemblyengine.studio.workspace.drawing;

import java.awt.BorderLayout;
import java.util.List;
import java.util.function.Predicate;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JScrollPane;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// A draft preserves click order until the worker accepts its complete replacement selection.
final class ToolPickEditor extends StudioPanel {
  /// How many picked elements the list shows before it scrolls.
  private static final int LIST_ROWS = 3;

  private final JComboBox<String> pick;
  private final Predicate<ToolClient.PickState> hasCandidates;
  private final DefaultListModel<String> elements = new DefaultListModel<>();
  private final JList<String> list = new JList<>(elements);
  private final Prose constraints = Prose.small("", "text-secondary");
  private List<ToolClient.PickState> picks;
  private final JButton add = Buttons.secondary("Add selected element");
  private final JButton remove = Buttons.secondary("Remove selected elements");

  ToolPickEditor(List<ToolClient.PickState> picks, ActionContext context, Runnable changed) {
    this(picks, context, changed, state -> !state.kinds().isEmpty());
  }

  ToolPickEditor(
      List<ToolClient.PickState> picks,
      ActionContext context,
      Runnable changed,
      Predicate<ToolClient.PickState> hasCandidates) {
    super(new BorderLayout());
    this.hasCandidates = hasCandidates;
    setOpaque(false);
    this.picks = picks;
    pick = new JComboBox<>(picks.stream().map(ToolClient.PickState::name).toArray(String[]::new));
    pick.getAccessibleContext().setAccessibleName("Element selection");
    list.getAccessibleContext().setAccessibleName("Selected elements, in order");
    list.setVisibleRowCount(LIST_ROWS);
    ListRows.install(list, name -> new ListRows.Cell(name, null));
    Runnable update =
        () -> {
          var state = state();
          elements.clear();
          state.elements().forEach(elements::addElement);
          updateConstraints();
          changed.run();
        };
    pick.addActionListener(event -> update.run());
    update.run();
    list.addListSelectionListener(event -> changed.run());
    add.putClientProperty("studio.actionId", "tools.pick-selected");
    add.addActionListener(event -> MenuBars.dispatch(context, "tools.pick-selected"));
    remove.setName("toolPickRemove");
    remove.putClientProperty("studio.actionId", "tools.pick-remove");
    remove.addActionListener(event -> MenuBars.dispatch(context, "tools.pick-remove"));
    add(
        FormLayout.form()
            .field("Element selection", pick)
            .full(constraints)
            .full(new JScrollPane(list))
            .full(Ui.row(StudioTheme.px("space-8"), add, remove, Box.createHorizontalGlue())));
    availability(context);
  }

  private void updateConstraints() {
    var state = state();
    boolean available = hasCandidates.test(state);
    add.setVisible(available);
    constraints.setText(
        available
            ? "Choose "
                + state.min()
                + " to "
                + state.max()
                + " elements from these kinds: "
                + String.join(", ", state.kinds())
                + "."
            : ToolSession.NO_PICK_CANDIDATES);
  }

  ToolClient.PickState state() {
    return picks.get(pick.getSelectedIndex());
  }

  List<String> elements() {
    return java.util.Collections.list(elements.elements());
  }

  @Nullable String addReason(String name, String kind) {
    return addReason(name, "", kind);
  }

  @Nullable String addReason(String name, String component, String kind) {
    if (!hasCandidates.test(state())) return ToolSession.NO_PICK_CANDIDATES;
    if (!state().accepts(component, kind))
      return "Choose a different element. This selection doesn’t accept "
          + (state().spec().rule().isPresent() ? name : kind)
          + ".";
    if (elements.contains(name)) return "This element is already selected.";
    if (elements.size() >= state().max())
      return "This selection is full. Remove an element before adding another.";
    return null;
  }

  void add(String name) {
    elements.addElement(name);
  }

  boolean hasRemoval() {
    return !list.isSelectionEmpty();
  }

  void remove() {
    var indices = list.getSelectedIndices();
    for (int index = indices.length - 1; index >= 0; index--) elements.remove(indices[index]);
  }

  void back() {
    if (!elements.isEmpty()) elements.removeElementAt(elements.size() - 1);
  }

  int count() {
    return elements.size();
  }

  @Nullable String finishReason() {
    var state = state();
    if (!hasCandidates.test(state) && elements.isEmpty()) return ToolSession.NO_PICK_CANDIDATES;
    return count() < state.min() || count() > state.max()
        ? "Pick " + state.min() + " to " + state.max() + " elements."
        : null;
  }

  void availability(ActionContext context) {
    state(add, context.unavailableReason("tools.pick-selected"));
    state(remove, context.unavailableReason("tools.pick-remove"));
  }

  private static void state(JButton button, @Nullable String reason) {
    Buttons.block(button, reason);
  }

  void states(List<ToolClient.PickState> states) {
    picks = List.copyOf(states);
    updateConstraints();
  }
}
