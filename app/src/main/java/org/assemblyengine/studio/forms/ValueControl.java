package org.assemblyengine.studio.forms;

import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.undo.UndoManager;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Ui;

final class ValueControl {
  private static final String CANCEL_PENDING_SAVE = "studio.cancelPendingSave";
  private static final String LAST_SUBMITTED = "studio.lastSubmittedValue";
  private static final String BEFORE_SUBMIT = "studio.valueBeforeSubmit";
  private static final String REVERTED = "studio.valueReverted";

  private ValueControl() {}

  enum Mode {
    EDIT,
    COPY,
    DISPLAY
  }

  static JComponent create(
      String name,
      MemberPresentation p,
      MemberType type,
      MemberValue value,
      boolean optionalField,
      Mode mode,
      boolean staged,
      BiConsumer<JTextField, MemberValue> save,
      Consumer<String> refusal) {
    String text = value == null ? "" : value.toJson().toString();
    JComponent control;
    if (mode == Mode.DISPLAY) {
      control =
          Ui.label(
              value == null ? "Not set" : Html.literal(p.display(type, value)), "text-primary");
    } else {
      var field = new ValueField(text, Math.clamp(text.length(), 10, 22));
      field.setFont(StudioTheme.font("code-small"));
      p.defaultValue()
          .ifPresent(v -> field.putClientProperty(ValueField.PLACEHOLDER, p.display(type, v)));
      field.setEditable(mode == Mode.EDIT);
      if (mode == Mode.EDIT) {
        Consumer<JTextField> validate =
            source -> validate(source, optionalField, type, save, refusal);
        if (staged) listenText(field, () -> validate.accept(field));
        else listen(field, validate, () -> refusal.accept(null));
      }
      control = field;
    }
    control.setName(name);
    control.getAccessibleContext().setAccessibleName(p.label());
    String help = p.help();
    control.getAccessibleContext().setAccessibleDescription(help);
    control.setToolTipText(Html.literal(help.isEmpty() ? p.label() : help));
    control.setMaximumSize(control.getPreferredSize());
    return control;
  }

  private static void validate(
      JTextField source,
      boolean optionalField,
      MemberType type,
      BiConsumer<JTextField, MemberValue> save,
      Consumer<String> refusal) {
    if (source.getText().isEmpty() && optionalField) {
      save.accept(source, null);
    } else if (type == MemberType.INTEGERS) {
      var entries = integers(source.getText());
      if (entries == null) {
        refused(source);
        refusal.accept("Enter whole numbers separated by commas, such as [3, 0, 5].");
      } else save.accept(source, entries);
    } else save.accept(source, new MemberValue.TextValue(source.getText()));
  }

  /// Reads a list of whole numbers as the design writes it, with or without its brackets. Whether
  /// an entry is in range for the kind, such as a radius below 0, is left to the engine and the
  /// extension, since a kind's bounds for each entry are only suggestions.
  ///
  /// @return the list, or null when the text is not a list of whole numbers
  static MemberValue.IntegersValue integers(String text) {
    var body = text.strip();
    if (body.startsWith("[") && body.endsWith("]"))
      body = body.substring(1, body.length() - 1).strip();
    else if (body.startsWith("[") || body.endsWith("]")) return null;
    var values = new java.util.ArrayList<Long>();
    if (body.isEmpty()) return new MemberValue.IntegersValue(values);
    for (var entry : body.split(",", -1)) {
      var number = entry.strip();
      if (!number.matches("-?[0-9]+")) return null;
      try {
        values.add(Long.parseLong(number));
      } catch (NumberFormatException outOfRange) {
        return null;
      }
    }
    return new MemberValue.IntegersValue(values);
  }

  static void listen(JTextField field, Consumer<JTextField> commit) {
    listen(field, commit, () -> {});
  }

  /// @param reverted runs after Escape puts back the last valid value, so a refusal of the text it
  ///   replaced no longer stands
  static void listen(JTextField field, Consumer<JTextField> commit, Runnable reverted) {
    field.putClientProperty(LAST_SUBMITTED, field.getText());
    field.putClientProperty(REVERTED, reverted);
    field.addActionListener(e -> {
      if (field.getClientProperty(CANCEL_PENDING_SAVE) != null) return;
      submit(field, commit);
    });
    field.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "commitValue");
    field
        .getActionMap()
        .put(
            "commitValue",
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                field.postActionEvent();
              }
            });
    field.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ESCAPE"), "revertOrCancelValue");
    field
        .getActionMap()
        .put(
            "revertOrCancelValue",
            new AbstractAction() {
              @Override
              public boolean isEnabled() {
                return !field.getText().equals(field.getClientProperty(LAST_SUBMITTED))
                    || field.getClientProperty(CANCEL_PENDING_SAVE) != null;
              }

              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                var submitted = (String) field.getClientProperty(LAST_SUBMITTED);
                if (!field.getText().equals(submitted)) {
                  field.setText(submitted);
                  if (field.getClientProperty(REVERTED) instanceof Runnable revert) revert.run();
                } else if (field.getClientProperty(CANCEL_PENDING_SAVE) instanceof Runnable cancel)
                  cancel.run();
              }
            });
    field.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            if (!e.isTemporary()
                && field.getClientProperty(CANCEL_PENDING_SAVE) == null
                && !field.getText().equals(field.getClientProperty(LAST_SUBMITTED))) {
              submit(field, commit);
            }
          }
        });
  }

  private static void submit(JTextField field, Consumer<JTextField> commit) {
    if (!field.isEnabled() || !field.isEditable()) return;
    field.putClientProperty(BEFORE_SUBMIT, field.getClientProperty(LAST_SUBMITTED));
    field.putClientProperty(LAST_SUBMITTED, field.getText());
    commit.accept(field);
  }

  /// The text just submitted was refused, so it never became the field's value: the value before it
  /// stays the one Escape puts back.
  static void refused(JTextField field) {
    if (field == null || !field.getText().equals(field.getClientProperty(LAST_SUBMITTED))) return;
    field.putClientProperty(LAST_SUBMITTED, field.getClientProperty(BEFORE_SUBMIT));
  }

  static void cancelPendingSave(JTextField field, Runnable cancel) {
    if (field != null) {
      field.putClientProperty(CANCEL_PENDING_SAVE, cancel);
      if (field.getClientProperty("studio.numberField")
          instanceof org.assemblyengine.studio.ui.kit.NumberField number)
        number.cancelPendingSave(cancel);
    }
  }

  static void restoreSaveInput(JTextField previous, JTextField replacement) {
    replacement.putClientProperty(LAST_SUBMITTED, previous.getClientProperty(LAST_SUBMITTED));
    replacement.putClientProperty(BEFORE_SUBMIT, previous.getClientProperty(BEFORE_SUBMIT));
    replacement.putClientProperty(
        CANCEL_PENDING_SAVE, previous.getClientProperty(CANCEL_PENDING_SAVE));
    previous.putClientProperty(CANCEL_PENDING_SAVE, null);
    replacement.setText(previous.getText());
    if (previous.getClientProperty("studio.numberField")
            instanceof org.assemblyengine.studio.ui.kit.NumberField oldNumber
        && replacement.getClientProperty("studio.numberField")
            instanceof org.assemblyengine.studio.ui.kit.NumberField newNumber)
      newNumber.copyPendingFrom(oldNumber);
  }

  static void listenText(JTextField field, Runnable listener) {
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                listener.run();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                listener.run();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                listener.run();
              }
            });
  }

  static void designUndo(JTextField field, Supplier<String> written, Consumer<String> dispatch) {
    var history = new UndoManager();
    field.getDocument().addUndoableEditListener(history);
    Runnable update =
        () -> field.putClientProperty("studio.designUndo", field.getText().equals(written.get()));
    field.putClientProperty("studio.refreshDesignUndo", update);
    listenText(field, update);
    update.run();
    for (String action : List.of("edit.undo", "edit.redo")) {
      boolean undo = action.equals("edit.undo");
      var key = Actions.get(action).keyStroke();
      if (key == null) continue;
      field.getInputMap().put(key, action);
      field
          .getActionMap()
          .put(
              action,
              new AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent event) {
                  if (field.getText().equals(written.get())) {
                    history.discardAllEdits();
                    dispatch.accept(undo ? "edit.undo-workspace-edit" : "edit.redo-workspace-edit");
                  } else if (undo && history.canUndo()) {
                    history.undo();
                  } else if (!undo && history.canRedo()) {
                    history.redo();
                  }
                }
              });
    }
  }

  static void refreshDesignUndo(JComponent field) {
    if (field != null
        && field.getClientProperty("studio.refreshDesignUndo") instanceof Runnable update)
      update.run();
  }

  static boolean outsideLimits(MemberValue value, MemberPresentation p, Consumer<String> refusal) {
    if (p.minimum().isEmpty() && p.maximum().isEmpty()) return false;
    var exact =
        value instanceof MemberValue.NumberValue number
            ? ExactNumber.parse(number.spelling())
            : null;
    if (p.minimum().isPresent() && compare(value, exact, p.minimum().get()) < 0) {
      refusal.accept("Enter at least " + limit(p.minimum().get(), p));
      return true;
    }
    if (p.maximum().isPresent() && compare(value, exact, p.maximum().get()) > 0) {
      refusal.accept("Enter at most " + limit(p.maximum().get(), p));
      return true;
    }
    return false;
  }

  private static int compare(MemberValue value, ExactNumber exact, MemberValue bound) {
    if (value instanceof MemberValue.IntegerValue integer)
      return Long.compare(integer.value(), ((MemberValue.IntegerValue) bound).value());
    return exact.compareTo(ExactNumber.parse(((MemberValue.NumberValue) bound).spelling()));
  }

  private static String limit(MemberValue value, MemberPresentation p) {
    return value.toJson() + p.unit().map(u -> " " + u).orElse("") + ".";
  }
}
