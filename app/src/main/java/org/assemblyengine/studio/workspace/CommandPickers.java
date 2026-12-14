package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicComboBoxEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;

/// Preserves full values in the backing document while identity choices stay noneditable.
final class CommandPickers {
  private static final String LOST_SELECTION = "lostCommandSelection";
  private static final String INSPECTED_TARGET = "inspectedCommandTarget";
  private static final String CHOOSE = "commandFileChoose";

  private CommandPickers() {}

  /// The text of the label that belongs to the field, which sits beside its slot in the form.
  private static String labelOf(FormLayout.Slot slot, JTextField field) {
    if (slot.getParent() != null) {
      for (var component : slot.getParent().getComponents()) {
        if (component instanceof JLabel label && label.getLabelFor() == field) {
          return label.getText();
        }
      }
    }
    return field.getName();
  }

  static JComboBox<String> choices(JTextField field, List<String> values, String preferred) {
    @SuppressWarnings("unchecked")
    var existing = (JComboBox<String>) field.getClientProperty("commandPicker");
    var picker = existing == null ? new JComboBox<String>() : existing;
    var current = field.getText();
    if (existing == null) {
      if (!(field.getParent() instanceof FormLayout.Slot slot)) {
        throw new IllegalStateException("A picker's field must sit in a FormLayout.slot.");
      }
      picker.putClientProperty("choiceLabel", labelOf(slot, field));
      field.setVisible(false);
      field.setEditable(false);
      picker.setName(field.getName() + "Picker");
      picker
          .getAccessibleContext()
          .setAccessibleName(field.getAccessibleContext().getAccessibleName());
      field.putClientProperty("commandPicker", picker);
      picker.addActionListener(event -> {
        if (!Boolean.TRUE.equals(picker.getClientProperty("refreshing"))
            && picker.getSelectedItem() instanceof String selected) {
          // Only a picker action starts a new selection, even when it chooses the same ID.
          field.putClientProperty(INSPECTED_TARGET, null);
          if (!field.getText().equals(selected)) field.setText(selected);
          picker.setToolTipText(selected);
          picker.getAccessibleContext().setAccessibleDescription(selected);
          picker
              .getAccessibleContext()
              .setAccessibleName(picker.getClientProperty("choiceLabel") + ": " + selected);
        }
      });
      slot.set(picker);
      // The field keeps the value and stays findable by name; it is never laid out or shown.
      slot.add(field);
    }
    String chosen = values.contains(current) ? current : preferred;
    boolean available = chosen != null && values.contains(chosen);
    picker.putClientProperty("refreshing", Boolean.TRUE);
    try {
      picker.setModel(new DefaultComboBoxModel<>(values.toArray(String[]::new)));
      picker.setSelectedItem(available ? chosen : null);
    } finally {
      picker.putClientProperty("refreshing", Boolean.FALSE);
    }
    String selected = available ? chosen : "";
    if (!field.getText().equals(selected)) field.setText(selected);
    picker.setToolTipText(field.getText());
    picker
        .getAccessibleContext()
        .setAccessibleName(picker.getClientProperty("choiceLabel") + ": " + field.getText());
    return picker;
  }

  /// A handoff selects the inspected artifact before the model is rebuilt. Refreshing choices
  /// leaves the version attached so a same-ID replacement cannot become the new selection.
  static void attachTarget(JTextField field, CommandTarget target) {
    field.putClientProperty(INSPECTED_TARGET, target);
    if (!target.id().equals(field.getText())) field.setText(target.id());
  }

  static CommandTarget currentTarget(Path site, JTextField field) {
    var id = field.getText();
    if (field.getClientProperty(INSPECTED_TARGET) instanceof CommandTarget target
        && target.id().equals(id)) return target;
    return new CommandTarget(site, id, null);
  }

  static void onTargetVersionChanged(JTextField field, Runnable changed) {
    field.addPropertyChangeListener(INSPECTED_TARGET, event -> changed.run());
  }

  static JComboBox<String> identities(
      JTextField field, CommandDefaults.Choices options, CommandDefaults defaults) {
    var values = options.ids();
    var preferred = options.preferred();
    // New defaults may fill an empty form. Once a chosen ID vanishes, only a deliberate
    // selection can replace it, including after a second refresh with the same list.
    var current = field.getText();
    if (!current.isBlank()) {
      field.putClientProperty(LOST_SELECTION, values.contains(current) ? null : Boolean.TRUE);
    }
    var picker =
        choices(field, values, field.getClientProperty(LOST_SELECTION) == null ? preferred : null);
    picker.setFont(StudioTheme.font("code-small"));
    picker.setRenderer(
        new DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            if (value instanceof String id) {
              setText(defaults.labels().getOrDefault(id, CommandDefaults.shortId(id)));
              setToolTipText(id);
              getAccessibleContext().setAccessibleDescription(id);
            }
            return this;
          }
        });
    return picker;
  }

  static JComboBox<String> editableChoices(JTextField field, List<String> values) {
    String current = field.getText();
    var options = new java.util.ArrayList<>(values);
    if (!current.isBlank() && !options.contains(current)) options.add(current);
    @SuppressWarnings("unchecked")
    var existing = (JComboBox<String>) field.getClientProperty("commandPicker");
    if (existing != null && existing.isEditable()) {
      existing.setModel(new DefaultComboBoxModel<>(options.toArray(String[]::new)));
      existing.setSelectedItem(current);
      field.setText(current);
      return existing;
    }
    var picker = choices(field, options, current);
    field.setVisible(true);
    field.setEditable(true);
    field.getParent().remove(field);
    picker.setEditable(true);
    picker.setEditor(
        new BasicComboBoxEditor() {
          {
            editor = field;
          }
        });
    picker.setSelectedItem(current);
    return picker;
  }

  /// Makes a servers file field a read only path with a Choose button beside it. The field must
  /// come from [#fileField].
  static JButton file(
      JTextField field, String title, String result, String extension, Consumer<Path> selected) {
    return file(field, title, result, extension, () -> Journey.CHOOSERS, selected);
  }

  /// @param browser what asks for the file, read at each press so a test can replace it
  static JButton file(
      JTextField field,
      String title,
      String result,
      String extension,
      Supplier<Journey.Browser> browser,
      Consumer<Path> selected) {
    if (!(field.getClientProperty(CHOOSE) instanceof JButton button)
        || !(field.getParent() instanceof FormLayout.Slot slot)) {
      throw new IllegalStateException("A file field must be built with CommandPickers.fileField.");
    }
    field.setEditable(false);
    field.putClientProperty("commandFilePicker", Boolean.TRUE);
    var label = field.getAccessibleContext().getAccessibleName();
    var display = new JTextField();
    display.setEditable(false);
    display.setName(field.getName() + "Display");
    slot.set(display);
    field.setVisible(false);
    slot.add(field);
    field.putClientProperty("commandFileDisplay", display);
    Runnable showFileName =
        () -> {
          String value = field.getText();
          String name = value;
          try {
            var basename = Path.of(value).getFileName();
            if (basename != null) name = basename.toString();
          } catch (java.nio.file.InvalidPathException invalid) {
            // Keep the exact unrecognized value accessible until another file is chosen.
          }
          display.setText(name);
          display.setCaretPosition(0);
          display.setToolTipText(value.isBlank() ? null : value);
          display
              .getAccessibleContext()
              .setAccessibleName(value.isBlank() ? label : label + ": " + value);
        };
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                showFileName.run();
              }

              public void removeUpdate(DocumentEvent event) {
                showFileName.run();
              }

              public void changedUpdate(DocumentEvent event) {
                showFileName.run();
              }
            });
    showFileName.run();
    button.getAccessibleContext().setAccessibleName(title);
    button.addActionListener(event -> {
      Path start = null;
      if (!field.getText().isBlank()) {
        try {
          start = Path.of(field.getText()).toAbsolutePath().getParent();
        } catch (java.nio.file.InvalidPathException invalid) {
          // A partly edited path is not a chooser location.
        }
      }
      browser
          .get()
          .file(display, title, result, start, extension)
          .ifPresent(path -> {
            field.setText(path.toString());
            selected.accept(path);
          });
    });
    button.setVisible(true);
    DialogScaffold.refit(button);
    return button;
  }

  /// A path field with its Choose button beside it, for a form row. The button stays hidden until
  /// [#file] turns the field into a chooser, so a field without saved choices is a plain field.
  static FormLayout.Inline fileField(JTextField field) {
    var button = Buttons.secondary("Choose…");
    button.setName(field.getName() + "Choose");
    button.setVisible(false);
    field.putClientProperty(CHOOSE, button);
    return FormLayout.inline(FormLayout.slot(field), button);
  }
}
