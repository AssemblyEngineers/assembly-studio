package org.assemblyengine.studio.forms;

import java.awt.Point;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.FieldHistory;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.AnchorPlacement;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.jspecify.annotations.Nullable;

/// Parsing and edit bindings for member text fields.
public final class ValueControl {
  private static final String CANCEL_PENDING_SAVE = "studio.cancelPendingSave";
  private static final String ACCEPTED_TEXT = "studio.acceptedText";
  private static final String EXPLICIT_COMMIT = "studio.explicitCommit";
  private static final String KEPT_DRAFT = "studio.keptDraft";

  private static final java.util.regex.Pattern PROPERTY_NAME =
      java.util.regex.Pattern.compile("[a-z][a-z0-9_]{0,63}");
  private static final java.util.regex.Pattern PROPERTY_VALUE =
      java.util.regex.Pattern.compile("[a-z][a-z0-9_]{0,63}|0|[1-9][0-9]{0,63}");
  private static final String PROPERTIES_REFUSAL =
      "Enter properties as name=value, such as facing=north, half=top. A value is a lowercase word"
          + " or a whole number, and a name appears once.";

  private record PendingCancellation(@Nullable String spelling, Runnable cancel) {}

  private ValueControl() {}

  /// Preserves the draft when focus leaves the field. Enter and action events still submit it.
  public static void requireExplicitCommit(JTextField field) {
    field.putClientProperty(EXPLICIT_COMMIT, Boolean.TRUE);
  }

  enum Mode {
    EDIT,
    COPY,
    DISPLAY
  }

  static JComponent create(
      String name,
      MemberPresentation p,
      MemberType type,
      @Nullable MemberValue value,
      boolean optionalField,
      Mode mode,
      boolean staged,
      BiConsumer<JTextField, MemberValue> save,
      Consumer<String> refusal) {
    String text = text(value);
    JComponent control;
    if (mode == Mode.DISPLAY) {
      control =
          StudioTheme.fg(
              shownValue(value == null ? "Not set" : Html.literal(p.display(type, value))),
              "text-primary");
      AnchorPlacement.tipOn(control, AnchorPlacement.Side.BELOW);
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
    String help = p.help(type);
    control.getAccessibleContext().setAccessibleDescription(help);
    control.setToolTipText(Html.literal(help.isEmpty() ? p.label() : help));
    control.setMaximumSize(control.getPreferredSize());
    return control;
  }

  /// A read-only value whose help opens under it, as an editable field's does, instead of on it.
  private static JLabel shownValue(String text) {
    return new JLabel(text) {
      @Override
      public @Nullable Point getToolTipLocation(MouseEvent event) {
        return AnchorPlacement.tip(this, event);
      }
    };
  }

  /// The text a member's field shows for its value, which is empty when the member is not set.
  static String text(@Nullable MemberValue value) {
    if (value == null) return "";
    if (value instanceof MemberValue.PropertiesValue properties) return properties.text();
    return String.valueOf(value.toJson());
  }

  private static void validate(
      JTextField source,
      boolean optionalField,
      MemberType type,
      BiConsumer<JTextField, MemberValue> save,
      Consumer<String> refusal) {
    if ((source.getText().isEmpty()
            || type == MemberType.PROPERTIES && isEmptyProperties(source.getText()))
        && optionalField) {
      save.accept(source, null);
    } else if (type == MemberType.INTEGERS) {
      var entries = integers(source.getText());
      if (entries == null) {
        refusal.accept("Enter whole numbers separated by commas, such as [3, 0, 5].");
      } else save.accept(source, entries);
    } else if (type == MemberType.PROPERTIES) {
      var entries = properties(source.getText());
      if (entries == null) refusal.accept(PROPERTIES_REFUSAL);
      else save.accept(source, entries);
    } else save.accept(source, new MemberValue.TextValue(source.getText()));
  }

  /// Whether the text holds no properties at all: blank, or empty braces. The engine refuses an
  /// empty record, so such text clears the setting instead.
  static boolean isEmptyProperties(String text) {
    var body = text.strip();
    return body.isEmpty()
        || body.startsWith("{")
            && body.endsWith("}")
            && body.length() >= 2
            && body.substring(1, body.length() - 1).isBlank();
  }

  /// Reads a list of whole numbers as the design writes it, with or without its brackets. Whether
  /// an entry is in range for the kind, such as a radius below 0, is left to the engine and the
  /// extension, since a kind's bounds for each entry are only suggestions.
  ///
  /// @return the list, or null when the text is not a list of whole numbers
  static MemberValue.@Nullable IntegersValue integers(String text) {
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

  /// A word, or a whole number that fits a signed 64-bit integer. The engine reads the number from
  /// the design's text and refuses one outside that range, such as 20 digits.
  private static boolean propertyValue(String value) {
    if (!PROPERTY_VALUE.matcher(value).matches()) return false;
    if (!Character.isDigit(value.charAt(0))) return true;
    try {
      Long.parseLong(value);
      return true;
    } catch (NumberFormatException outOfRange) {
      return false;
    }
  }

  /// Reads block state properties as `name=value` entries separated by commas or spaces, with or
  /// without the design's braces and its `=` spaced. A name is lowercase letters, digits and
  /// underscores from a letter. The engine writes a value bare, so a value is such a word or a
  /// whole number without a sign or leading zero that fits a signed 64-bit integer. A word and a
  /// name are at most 64 characters, and a name appears once. Empty text is refused here: the field
  /// clears the setting for it, since the engine refuses an empty record.
  ///
  /// @return the entries in the order written, or null when the text is not valid properties
  static MemberValue.@Nullable PropertiesValue properties(String text) {
    var body = text.strip();
    if (body.startsWith("{") && body.endsWith("}"))
      body = body.substring(1, body.length() - 1).strip();
    else if (body.startsWith("{") || body.endsWith("}")) return null;
    var entries = new java.util.LinkedHashMap<String, String>();
    if (body.isEmpty()) return null;
    for (var entry : body.replaceAll("\\s*=\\s*", "=").split("[,\\s]+", -1)) {
      var parts = entry.split("=", -1);
      if (parts.length != 2) return null;
      var name = parts[0];
      var value = parts[1];
      if (!PROPERTY_NAME.matcher(name).matches() || !propertyValue(value)) return null;
      if (entries.put(name, value) != null) return null;
    }
    return entries.isEmpty() ? null : new MemberValue.PropertiesValue(entries);
  }

  private static void listen(JTextField field, Consumer<JTextField> commit, Runnable reverted) {
    field.putClientProperty(ACCEPTED_TEXT, field.getText());
    field.addActionListener(e -> {
      if (saving(field)) return;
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
                return !field.getText().equals(field.getClientProperty(ACCEPTED_TEXT))
                    || field.getClientProperty(CANCEL_PENDING_SAVE) != null;
              }

              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                revertOrCancel(field, reverted);
              }
            });
    field.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            if (!e.isTemporary()
                && !Boolean.TRUE.equals(field.getClientProperty(EXPLICIT_COMMIT))
                && !saving(field)
                && !field.getText().equals(field.getClientProperty(KEPT_DRAFT))
                && !field.getText().equals(field.getClientProperty(ACCEPTED_TEXT))) {
              submit(field, commit);
            }
          }
        });
  }

  /// Whether the field's own text is the one being saved. Other text is a newer edit.
  private static boolean saving(JTextField field) {
    return field.getClientProperty(CANCEL_PENDING_SAVE) instanceof PendingCancellation pending
        && field.getText().equals(pending.spelling());
  }

  /// Keeps the field's text, whose save was refused, from being saved by losing focus. The person
  /// sends it again with Enter, having seen why it was not made.
  static void holdDraft(JTextField field) {
    field.putClientProperty(KEPT_DRAFT, field.getText());
    var number = EditSubmissions.numberOf(field);
    if (number != null) number.holdDraft();
  }

  private static void submit(JTextField field, Consumer<JTextField> commit) {
    if (!field.isEnabled() || !field.isEditable()) return;
    commit.accept(field);
  }

  private static void revertOrCancel(JTextField field, Runnable reverted) {
    var accepted = (String) field.getClientProperty(ACCEPTED_TEXT);
    var text = field.getText();
    if (field.getClientProperty(CANCEL_PENDING_SAVE) instanceof PendingCancellation pending
        && (text.equals(pending.spelling()) || text.equals(accepted))) {
      pending.cancel().run();
    } else if (!text.equals(accepted)) {
      field.setText(accepted);
      reverted.run();
    }
  }

  /// Escape and blur follow accepted text. Merely attempting a save leaves that baseline in place.
  static void accept(JTextField field, @Nullable String spelling) {
    if (tracksText(field)) field.putClientProperty(ACCEPTED_TEXT, spelling);
  }

  static boolean tracksText(JTextField field) {
    return field.getClientProperty(ACCEPTED_TEXT) != null;
  }

  static void cancelPendingSave(
      JTextField field, @Nullable String spelling, @Nullable Runnable cancel) {
    field.putClientProperty(
        CANCEL_PENDING_SAVE, cancel == null ? null : new PendingCancellation(spelling, cancel));
    if (field.getClientProperty("studio.numberField")
        instanceof org.assemblyengine.studio.ui.kit.NumberField number)
      number.cancelPendingSave(cancel);
  }

  static @Nullable FieldSelection restoreSaveInput(JTextField previous, JTextField replacement) {
    var selection = tracksText(previous) ? new FieldSelection(previous) : null;
    replacement.putClientProperty(ACCEPTED_TEXT, previous.getClientProperty(ACCEPTED_TEXT));
    replacement.putClientProperty(
        CANCEL_PENDING_SAVE, previous.getClientProperty(CANCEL_PENDING_SAVE));
    if (selection == null || !selection.matches(replacement))
      replacement.setText(previous.getText());
    if (selection != null) selection.apply(replacement);
    if (previous.getClientProperty("studio.numberField")
            instanceof org.assemblyengine.studio.ui.kit.NumberField oldNumber
        && replacement.getClientProperty("studio.numberField")
            instanceof org.assemblyengine.studio.ui.kit.NumberField newNumber)
      newNumber.copyPendingFrom(oldNumber);
    cancelPendingSave(previous, null, null);
    return selection;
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

  static void designUndo(
      JTextField field, Supplier<String> acceptedText, Consumer<String> dispatch) {
    if (field.getClientProperty("studio.numberField") instanceof NumberField number) {
      var history = FieldHistory.install(field, number::acceptedDisplayText, dispatch);
      number.addPropertyChangeListener("kit.accepted", event -> history.resetAtAcceptedText());
      number.addPropertyChangeListener("kit.restore", event -> history.resetAtAcceptedText());
    } else {
      FieldHistory.install(field, acceptedText, dispatch);
    }
  }

  static void refreshDesignUndo(@Nullable JComponent field) {
    var history = FieldHistory.at(field);
    if (history != null) history.resetAtAcceptedText();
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

  private static int compare(MemberValue value, @Nullable ExactNumber exact, MemberValue bound) {
    if (value instanceof MemberValue.IntegerValue integer)
      return Long.compare(integer.value(), ((MemberValue.IntegerValue) bound).value());
    // A bound that is not a whole number limits only a number.
    return Objects.requireNonNull(exact)
        .compareTo(ExactNumber.parse(((MemberValue.NumberValue) bound).spelling()));
  }

  private static String limit(MemberValue value, MemberPresentation p) {
    return value.toJson() + p.unit().map(u -> " " + u).orElse("") + ".";
  }
}
