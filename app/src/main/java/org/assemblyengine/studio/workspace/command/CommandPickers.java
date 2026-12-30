package org.assemblyengine.studio.workspace.command;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicComboBoxEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Keeps the exact command input in the document behind each picker.
public final class CommandPickers {
  private static final String LOST_SELECTION = "lostCommandSelection";
  private static final String INSPECTED_TARGET = "inspectedCommandTarget";
  private static final String IDENTITY_DEFAULTS = "commandIdentityDefaults";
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

  static JComboBox<String> choices(
      JTextField field, List<String> values, @Nullable String preferred) {
    @SuppressWarnings("unchecked")
    var existing = (JComboBox<String>) field.getClientProperty("commandPicker");
    var picker = existing == null ? new JComboBox<String>() : existing;
    var current = field.getText();
    if (existing == null) {
      if (!(field.getParent() instanceof FormLayout.Slot slot)) {
        throw new IllegalStateException("A picker’s field must sit in a FormLayout.slot.");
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
          describeChoice(field, picker, selected);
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
    String selected = available ? Objects.requireNonNull(chosen) : "";
    if (!field.getText().equals(selected)) field.setText(selected);
    describeChoice(field, picker, selected);
    return picker;
  }

  private static void describeChoice(JTextField field, JComboBox<?> picker, String id) {
    var defaults =
        field.getClientProperty(IDENTITY_DEFAULTS) instanceof CommandDefaults d ? d : null;
    var plan = defaults == null ? null : defaults.planDetails().labels().get(id);
    var description =
        plan != null ? plan.description() : defaults == null ? id : defaults.choiceDescription(id);
    picker.setToolTipText(plan == null ? description : multiline(description));
    var accessible = picker.getAccessibleContext();
    var name = plan == null ? id : plan.summary(id);
    accessible.setAccessibleName(picker.getClientProperty("choiceLabel") + ": " + name);
    accessible.setAccessibleDescription(description);
  }

  private static String multiline(String text) {
    return "<html>" + Html.escape(text).replace("\n", "<br>") + "</html>";
  }

  static @Nullable PlanPickerLabel selectedPlanLabel(JTextField field) {
    return field.getClientProperty(IDENTITY_DEFAULTS) instanceof CommandDefaults defaults
        ? defaults.planDetails().labels().get(field.getText())
        : null;
  }

  /// A handoff selects the inspected artifact before the model is rebuilt. Refreshing choices
  /// leaves the version attached so a same-ID replacement cannot become the new selection.
  public static void attachTarget(JTextField field, CommandTarget target) {
    field.putClientProperty(INSPECTED_TARGET, target);
    if (!target.id().equals(field.getText())) field.setText(target.id());
  }

  public static CommandTarget currentTarget(Path site, JTextField field) {
    var id = field.getText();
    if (field.getClientProperty(INSPECTED_TARGET) instanceof CommandTarget target
        && target.id().equals(id)) return target;
    if (field.getClientProperty(IDENTITY_DEFAULTS) instanceof CommandDefaults defaults
        && defaults.site().equals(site)) return new CommandTarget(defaults.scope(), id, null);
    return new CommandTarget(site, id, null);
  }

  public static void onTargetVersionChanged(JTextField field, Runnable changed) {
    field.addPropertyChangeListener(INSPECTED_TARGET, event -> changed.run());
  }

  public static JComboBox<String> identities(
      JTextField field, CommandDefaults.Choices options, CommandDefaults defaults) {
    field.putClientProperty(IDENTITY_DEFAULTS, defaults);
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
    boolean plans =
        !values.isEmpty() && defaults.planDetails().labels().containsKey(values.getFirst());
    picker.setFont(StudioTheme.font(plans ? "ui-small" : "code-small"));
    picker.setRenderer(new IdentityRenderer(defaults));
    return picker;
  }

  private static final class IdentityRenderer extends DefaultListCellRenderer {
    private final CommandDefaults defaults;
    private @Nullable PlanPickerLabel closedPlan;

    IdentityRenderer(CommandDefaults defaults) {
      this.defaults = defaults;
    }

    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      super.getListCellRendererComponent(list, value, index, selected, focus);
      var plan = value instanceof String id ? defaults.planDetails().labels().get(id) : null;
      closedPlan = index < 0 ? plan : null;
      if (plan != null) {
        var summary = plan.summary(plan.id());
        var provenance = plan.inputs().isEmpty() ? plan.date() : plan.date() + "\n" + plan.inputs();
        setText(index < 0 ? summary : multiline(summary + "\n" + provenance));
        setToolTipText(multiline(plan.description()));
        getAccessibleContext().setAccessibleDescription(plan.description());
      } else {
        var description = value instanceof String id ? defaults.choiceDescription(id) : null;
        if (value instanceof String id) setText(defaults.choiceLabel(id));
        setToolTipText(description);
        getAccessibleContext().setAccessibleDescription(description);
      }
      return this;
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
      super.setBounds(x, y, width, height);
      // The combo UI assigns the value bounds after reserving its arrow and padding.
      if (closedPlan == null || width <= 0) return;
      var insets = getInsets();
      int available = width - insets.left - insets.right;
      var summary = closedPlan.summary(closedPlan.id());
      if (!fits(summary, available))
        summary = closedPlan.summary(CommandDefaults.shortId(closedPlan.id()));
      summary = appendIfFits(summary, closedPlan.compactInputs(), available);
      setText(appendIfFits(summary, closedPlan.date(), available));
    }

    private String appendIfFits(String base, String detail, int width) {
      if (detail.isEmpty()) return base;
      var combined = base + " · " + detail;
      return fits(combined, width) ? combined : base;
    }

    private boolean fits(String text, int width) {
      return getFontMetrics(getFont()).stringWidth(text) <= width;
    }
  }

  public static JComboBox<String> editableChoices(JTextField field, List<String> values) {
    String current = field.getText();
    var options = new ArrayList<>(values);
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

  /// Connects the Choose button for a row built by [#fileField].
  ///
  /// @param browser what asks for the file, read at each press so a test can replace it
  static JButton file(
      JTextField field,
      String title,
      String result,
      String extension,
      Supplier<FileBrowser> browser,
      Consumer<Path> selected) {
    return fileChoice(
        field,
        title,
        result,
        extension,
        browser,
        path -> {
          field.setText(path.toString());
          selected.accept(path);
        });
  }

  /// Delivers an approved path to a form that checks it before changing the reviewed input.
  public static JButton fileChoice(
      JTextField field,
      String title,
      String result,
      String extension,
      Supplier<FileBrowser> browser,
      Consumer<Path> selected) {
    if (!(field.getClientProperty(CHOOSE) instanceof JButton button)) {
      throw new IllegalStateException("A file field must be built with CommandPickers.fileField.");
    }
    button.getAccessibleContext().setAccessibleName(title);
    button.addActionListener(event ->
        browser
            .get()
            .file(button, title, result, chooserFolder(field.getText()), extension)
            .ifPresent(path -> {
              // A modal chooser can return after the form has locked its inputs.
              if (button.isEnabled()) selected.accept(path);
            }));
    button.setVisible(true);
    DialogScaffold.refit(button);
    return button;
  }

  /// Summarizes the document's file value. Only Choose is an interactive control in the row.
  public static FormLayout.Inline fileField(JTextField field, String caption) {
    var button = Buttons.secondary("Choose…");
    button.setName(field.getName() + "Choose");
    button.setVisible(false);
    button.setDefaultCapable(false);
    // Return on Choose must open the chooser, even when Render is the dialog's default button.
    button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pressed");
    button.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, true), "released");
    field.putClientProperty(CHOOSE, button);

    field.setEditable(false);
    field.setFocusable(false);
    field.setVisible(false);
    field.putClientProperty("commandFilePicker", Boolean.TRUE);
    // The single-line editor's newline conversion would change a valid file name.
    field.getDocument().putProperty("filterNewlines", Boolean.FALSE);
    var display = Ui.label("", "text-primary");
    display.setName(field.getName() + "Display");
    display.setFocusable(false);
    display.putClientProperty("html.disable", Boolean.TRUE);
    field.putClientProperty("commandFileDisplay", display);
    var slot = FormLayout.slot(display);
    // The form still observes and locates its document field. A plain Container keeps that field
    // off the accessibility tree, including for readers that ask for invisible children.
    var backing = new Container();
    backing.setVisible(false);
    backing.add(field);
    slot.add(backing);
    button.setEnabled(field.isEnabled());
    field.addPropertyChangeListener("enabled", event -> button.setEnabled(field.isEnabled()));
    bindFileName(field, caption, display, button);
    var row = FormLayout.inline(slot, button);
    // The row makes room for the button's focus ring. Align the label with the form column.
    int bleed = row.bleed();
    display.setBorder(Ui.pad(0, bleed, 0, bleed));
    return row;
  }

  private static void bindFileName(
      JTextField field, String caption, JLabel display, JButton button) {
    Runnable showFileName =
        () -> {
          String value = field.getText();
          boolean empty = value.isBlank();
          String spoken = empty ? "No file chosen" : value;
          display.setText(empty ? spoken : fileName(value));
          display.setToolTipText(empty ? null : Html.literal(value));
          display.getAccessibleContext().setAccessibleName(caption + ": " + spoken);
          button.getAccessibleContext().setAccessibleDescription(spoken);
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
  }

  private static String fileName(String value) {
    try {
      Path name = Path.of(value).getFileName();
      return name == null ? value : name.toString();
    } catch (InvalidPathException invalid) {
      // Keep the exact value available while the form explains the refusal.
      return value;
    }
  }

  private static @Nullable Path chooserFolder(String value) {
    if (value.isBlank()) return null;
    try {
      return Path.of(value).toAbsolutePath().getParent();
    } catch (InvalidPathException invalid) {
      return null;
    }
  }
}
