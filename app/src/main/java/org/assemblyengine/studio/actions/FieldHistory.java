package org.assemblyengine.studio.actions;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.undo.UndoManager;
import org.jspecify.annotations.Nullable;

/// The history of a design field's draft, up to the spelling last accepted by the control.
public final class FieldHistory {
  private final JTextField field;
  private final Supplier<String> acceptedText;
  private final UndoManager draft = new UndoManager();

  private FieldHistory(JTextField field, Supplier<String> acceptedText) {
    this.field = field;
    this.acceptedText = acceptedText;
  }

  /// Gives this field its own history for the lifetime of its document. Design actions still go
  /// through the owner of the field.
  public static FieldHistory install(
      JTextField field, Supplier<String> acceptedText, Consumer<String> designAction) {
    var history = new FieldHistory(field, acceptedText);
    field.putClientProperty(FieldHistory.class, history);
    field.getDocument().addUndoableEditListener(history.draft);
    for (var direction : Direction.values()) history.bind(direction, designAction);
    return history;
  }

  public static @Nullable FieldHistory at(@Nullable Component component) {
    return component instanceof JComponent control
            && control.getClientProperty(FieldHistory.class) instanceof FieldHistory history
        ? history
        : null;
  }

  /// Whether the requested direction crosses from this field to design history.
  public boolean usesDesignHistory(boolean redo) {
    return route(redo ? Direction.REDO : Direction.UNDO) == Route.DESIGN;
  }

  /// Drops the draft after acceptance or restoration, if the accepted spelling is on screen.
  public void resetAtAcceptedText() {
    if (atAcceptedText()) draft.discardAllEdits();
  }

  private boolean atAcceptedText() {
    return field.getText().equals(acceptedText.get());
  }

  Route route(Direction direction) {
    if (!field.isEnabled() || !field.isEditable()) return Route.UNAVAILABLE;
    // Undo can bring the draft back to the accepted spelling with a local redo still waiting.
    if (direction == Direction.REDO && draft.canRedo()) return Route.DRAFT;
    if (atAcceptedText()) return Route.DESIGN;
    return direction == Direction.UNDO && draft.canUndo() ? Route.DRAFT : Route.UNAVAILABLE;
  }

  void stepDraft(Direction direction) {
    if (direction == Direction.REDO) draft.redo();
    else draft.undo();
  }

  private void bind(Direction direction, Consumer<String> designAction) {
    var key = Actions.get(direction.actionId).keyStroke();
    if (key == null) return;
    field.getInputMap().put(key, direction.actionId);
    field
        .getActionMap()
        .put(
            direction.actionId,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                switch (route(direction)) {
                  case DESIGN -> designAction.accept(direction.designActionId);
                  case DRAFT -> stepDraft(direction);
                  case UNAVAILABLE -> {}
                }
              }
            });
  }

  enum Direction {
    UNDO("edit.undo", "edit.undo-workspace-edit"),
    REDO("edit.redo", "edit.redo-workspace-edit");

    final String actionId;
    final String designActionId;

    Direction(String actionId, String designActionId) {
      this.actionId = actionId;
      this.designActionId = designActionId;
    }

    static @Nullable Direction forAction(String id) {
      return switch (id) {
        case "edit.undo" -> UNDO;
        case "edit.redo" -> REDO;
        default -> null;
      };
    }
  }

  enum Route {
    DESIGN,
    DRAFT,
    UNAVAILABLE
  }
}
