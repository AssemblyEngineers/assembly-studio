package org.assemblyengine.studio.forms;

import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.kit.DataFileField;

/// The data file controls of one set of Inspector rows. Closing it stops following their files and
/// takes down the list, so a rebuilt form is never answered for the controls it replaced.
final class MemberFileInputs implements AutoCloseable {
  private static final String BROWSE = "Browse…";

  /// One row of the list: a file, or the system's chooser.
  private sealed interface Row {
    record File(DataFiles.Listed file) implements Row {}

    record Browse() implements Row {}
  }

  /// @param choose shows the list, or null when the value cannot be changed
  /// @param browse shows the system's chooser, or null when the value cannot be changed
  private record Control(DataFileField field, Runnable choose, Runnable browse, Runnable open) {}

  private final DataFiles files;
  private final Map<String, Control> controls = new HashMap<>();
  private final List<DataFiles.Watch> watches = new ArrayList<>();
  private JDialog list;

  MemberFileInputs(DataFiles files) {
    this.files = files;
  }

  /// Puts the list, the Open button and what is known about the file around `value`. A form with no
  /// source of files keeps `value` as it is.
  JComponent around(MemberInputs.Binding binding, JComponent value) {
    if (files == null) return value;
    var field = binding.field;
    var fallback = field.presentation().defaultValue().map(ValueControl::text).orElse("");
    boolean kit = FormValues.takesKit(field.presentation(), field.written());
    var text = value instanceof JTextField typed && typed.isEditable() ? typed : null;
    var control = new DataFileField[1];
    var written = ValueControl.text(field.written());
    Supplier<String> named = () -> named(value, written, fallback);
    Runnable open = () -> open(named.get());
    Runnable browse = text == null ? null : () -> browse(binding, text, kit);
    Runnable choose =
        text == null ? null : () -> choose(control[0], text, named.get(), kit, browse);
    control[0] = new DataFileField(value, field.presentation().label(), choose, open);
    control[0].setName(field.name());
    follow(control[0], field.effective(), field.written() == null, kit);
    controls.put(field.member().name(), new Control(control[0], choose, browse, open));
    return control[0];
  }

  /// The command `id` on the control of the setting `member`, or null when it has no such command.
  Runnable command(String member, String id) {
    var control = controls.get(member);
    if (control == null) return null;
    return switch (id) {
      case "inspector.chooseFile" -> control.choose();
      case "inspector.browseFile" -> control.browse();
      case "inspector.openFile" -> control.field().opens() ? control.open() : null;
      default -> null;
    };
  }

  private void follow(DataFileField control, MemberValue value, boolean unset, boolean kit) {
    if (!(value instanceof MemberValue.TextValue named) || named.text().isEmpty()) return;
    var watch = files.watch(named.text(), kit, state -> show(control, state, unset, kit));
    watches.add(watch);
    // A file can change with no word from the engine, so coming back to the value reads it again.
    if (control.input() instanceof JTextField text)
      text.addFocusListener(
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              watch.refresh();
            }
          });
  }

  private static void show(
      DataFileField control, DataFiles.State state, boolean unset, boolean kit) {
    var prefix = unset ? (kit ? "Default kit: " : "Default file: ") : "";
    var note =
        state
            .problem()
            .map(problem -> prefix + problem)
            .or(() -> state.kit().map(name -> (unset ? "Default kit " : "Kit ") + name))
            .orElse(null);
    control.state(note, state.problem().isPresent(), state.openable());
  }

  /// The file the value shows: its text, or the default while it has none.
  private static String named(JComponent value, String written, String fallback) {
    // A value that cannot be edited is a label, which shows the written one.
    var shown = value instanceof JTextField text ? text.getText() : written;
    return shown.isBlank() ? fallback : shown;
  }

  private void open(String named) {
    if (!named.isBlank()) files.open(named);
  }

  private void browse(MemberInputs.Binding binding, JTextField text, boolean kit) {
    if (!binding.isOpen()) return;
    var chosen = files.browse(text, kit).orElse(null);
    if (chosen instanceof DataFiles.Browsed.Value value) pick(text, value.value());
    else if (chosen instanceof DataFiles.Browsed.Refused refused) binding.refuse(refused.reason());
  }

  /// Types the value and commits the field, so a choice is saved, undone and reviewed exactly as a
  /// typed path is.
  private static void pick(JTextField text, String value) {
    if (value.equals(text.getText())) return;
    text.setText(value);
    text.postActionEvent();
  }

  private void choose(
      DataFileField anchor, JTextField text, String named, boolean kit, Runnable browse) {
    var rows = new ArrayList<Row>(List.of(new Row.Browse()));
    var picker =
        new QuickPicker<Row>(
            "dataFile",
            kit ? "Search kits" : "Search data files",
            () -> rows,
            MemberFileInputs::title,
            row -> row instanceof Row.File file ? file.file().value() : "",
            row -> row instanceof Row.File file ? file.file().value() : BROWSE,
            MemberFileInputs::cell,
            new QuickPicker.Recents(0),
            blank -> kit ? "No kit matches your search." : "No data file matches your search.",
            row -> {
              if (row instanceof Row.File file) pick(text, file.file().value());
              else browse.run();
              return true;
            });
    var button = Buttons.secondary(BROWSE, Buttons.Height.COMPACT);
    button.setName("dataFileBrowse");
    picker.emptyAction(button, () -> true, browse);
    files.list(
        kit,
        listed -> {
          rows.clear();
          listed.forEach(file -> rows.add(new Row.File(file)));
          rows.add(new Row.Browse());
          picker.refresh();
          // Until now the only row was Browse, and the picker would keep it selected.
          if (picker.search().getText().isEmpty())
            picker.results().setSelectedValue(row(rows, named), true);
        });
    closeList();
    list = picker.show(anchor);
  }

  /// The row of the file named, or the first row.
  private static Row row(List<Row> rows, String named) {
    return rows.stream()
        .filter(row -> row instanceof Row.File file && file.file().value().equals(named))
        .findFirst()
        .orElse(rows.getFirst());
  }

  private static String title(Row row) {
    if (!(row instanceof Row.File file)) return BROWSE;
    var value = file.file().value();
    return file.file().kit().orElseGet(() -> value.substring(value.lastIndexOf('/') + 1));
  }

  private static ListRows.Cell cell(Row row) {
    if (!(row instanceof Row.File file))
      return new ListRows.Cell(
          BROWSE, "", Icons.get("folder"), false, "Choose a file under this site.");
    var value = file.file().value();
    int colon = value.indexOf(':');
    var tip = colon < 0 ? value : "From the locked library " + value.substring(0, colon);
    return new ListRows.Cell(
        title(row), value, Icons.get(colon < 0 ? "design-file" : "lock-file"), false, tip);
  }

  private void closeList() {
    if (list != null) list.dispose();
    list = null;
  }

  @Override
  public void close() {
    watches.forEach(DataFiles.Watch::close);
    watches.clear();
    controls.clear();
    closeList();
  }
}
