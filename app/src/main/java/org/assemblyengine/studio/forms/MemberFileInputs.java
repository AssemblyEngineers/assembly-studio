package org.assemblyengine.studio.forms;

import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JTextField;
import javax.swing.Timer;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.kit.DataFileField;
import org.jspecify.annotations.Nullable;

/// The data file controls of one set of Inspector rows. Each follows what its value shows, saved or
/// not, so the line under it, its accessible text and Open are about that file. Closing this stops
/// following and takes down the list, so a rebuilt form is never answered for the controls it
/// replaced.
final class MemberFileInputs implements AutoCloseable {
  private static final String BROWSE = "Browse…";

  /// Typing is let pause before the text is looked up, so a half typed path is not called missing.
  private static final int PAUSE_MILLIS = 250;

  /// One row of the list: a file, or the system's chooser.
  private sealed interface Row {
    record File(DataFiles.Listed file) implements Row {}

    record Browse() implements Row {}
  }

  /// What a control is about: the file its value names, and whether that is the default.
  private record Named(String file, boolean unset) {}

  private final @Nullable DataFiles files;
  private final BooleanSupplier writing;
  private final Map<String, Control> controls = new LinkedHashMap<>();
  private @Nullable JDialog list;

  /// @param writing whether the form has a write in flight
  MemberFileInputs(@Nullable DataFiles files, BooleanSupplier writing) {
    this.files = files;
    this.writing = writing;
  }

  /// Puts the list, the Open button and what is known about the file around `value`. A form with no
  /// source of files keeps `value` as it is.
  JComponent around(MemberInputs.Binding binding, JComponent value) {
    if (files == null) return value;
    var control = new Control(binding, value);
    controls.put(binding.field.member().name(), control);
    return control.view;
  }

  /// Whether a value typed for `member` may be written. One that Browse would refuse stays in the
  /// field with the reason under it, and the design is not asked to change. A value that is saved
  /// already is let through, so the form can find that there is nothing to do.
  boolean takes(String member, MemberValue next, MemberValue saved) {
    var control = controls.get(member);
    if (control == null) return true;
    control.follow();
    if (!(next instanceof MemberValue.TextValue typed) || next.equals(saved)) return true;
    if (control.source.refusal(typed.text(), control.kit).isEmpty()) return true;
    // What was refused before is not about this text.
    control.binding.clearRefusal();
    return false;
  }

  /// The command `id` on the control of the setting `member`, or null when it has no such command.
  @Nullable Runnable command(String member, String id) {
    var control = controls.get(member);
    if (control == null) return null;
    return switch (id) {
      case "inspector.chooseFile" -> control.text == null ? null : control::choose;
      case "inspector.browseFile" -> control.text == null ? null : control::browse;
      case "inspector.openFile" -> control.view.opens() ? control::open : null;
      default -> null;
    };
  }

  /// A form sends one write at a time and drops an edit offered meanwhile, so none is offered then.
  void writingChanged() {
    boolean busy = writing.getAsBoolean();
    if (busy) closeList();
    controls.values().forEach(control -> control.view.writing(busy));
  }

  private void closeList() {
    if (list != null) list.dispose();
    list = null;
  }

  @Override
  public void close() {
    controls.values().forEach(Control::close);
    controls.clear();
    closeList();
  }

  private final class Control {
    private final DataFiles source;
    private final MemberInputs.Binding binding;
    private final JComponent value;

    /// The value when it can be changed, or null.
    private final @Nullable JTextField text;

    private final String written;
    private final String fallback;
    private final boolean kit;
    private final DataFileField view;
    private final Timer pause = new Timer(PAUSE_MILLIS, event -> follow());
    private @Nullable Named followed;
    private DataFiles.@Nullable Watch watch;
    private boolean closed;

    private Control(MemberInputs.Binding binding, JComponent value) {
      // around() makes a control only with a source of files.
      source = Objects.requireNonNull(files);
      this.binding = binding;
      this.value = value;
      var field = binding.field;
      written = ValueControl.text(field.written());
      fallback = field.presentation().defaultValue().map(ValueControl::text).orElse("");
      kit = FormValues.takesKit(field.presentation(), field.written());
      text = value instanceof JTextField typed && typed.isEditable() ? typed : null;
      view =
          new DataFileField(
              value, field.presentation().label(), text == null ? null : this::choose, this::open);
      view.setName(field.name());
      view.writing(writing.getAsBoolean());
      pause.setRepeats(false);
      if (value instanceof JTextField shown) listen(shown);
      follow();
    }

    private void listen(JTextField shown) {
      ValueControl.listenText(shown, this::typed);
      // A file can change with no word from the engine, so coming back to the value reads it again.
      shown.addFocusListener(
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              if (watch != null) watch.refresh();
            }
          });
    }

    private Named named() {
      // A value that cannot be edited is a label, which shows the written one.
      var shown = value instanceof JTextField field ? field.getText() : written;
      return shown.isBlank() ? new Named(fallback, true) : new Named(shown, false);
    }

    /// What was said is of another text, so it goes at once. The new one is looked up when typing
    /// pauses, or as soon as it is committed.
    private void typed() {
      if (closed || named().equals(followed)) return;
      drop();
      view.state(null, false, false);
      pause.restart();
    }

    /// Follows the file the value names now, unless it is followed already.
    private void follow() {
      pause.stop();
      var now = named();
      if (now.equals(followed)) return;
      drop();
      followed = now;
      if (!now.file().isEmpty()) watch = source.watch(now.file(), kit, state -> show(now, state));
    }

    private void drop() {
      pause.stop();
      if (watch != null) watch.close();
      watch = null;
      followed = null;
    }

    /// The row can still be written to as it is taken down, which must follow nothing anew.
    private void close() {
      closed = true;
      drop();
    }

    private void show(Named of, DataFiles.State state) {
      var prefix = of.unset() ? (kit ? "Default kit: " : "Default file: ") : "";
      var note =
          state
              .problem()
              .map(problem -> prefix + problem)
              .or(() -> state.kit().map(name -> (of.unset() ? "Default kit " : "Kit ") + name))
              .orElse(null);
      view.state(note, state.problem().isPresent(), state.openable());
    }

    /// Opens what the value shows: its text, or the default while it has none.
    private void open() {
      var named = named().file();
      if (!named.isEmpty()) source.open(named);
    }

    private void browse() {
      if (writing.getAsBoolean()) return;
      var chosen = source.browse(text, kit).orElse(null);
      // The chooser is modal, and the form can be replaced while it is up.
      if (!binding.isOpen()) return;
      if (chosen instanceof DataFiles.Browsed.Value picked) pick(picked.value());
      else if (chosen instanceof DataFiles.Browsed.Refused refused)
        binding.refuse(refused.reason());
    }

    /// Types the value and commits the field, so a choice is saved, undone and reviewed exactly as
    /// a typed path is. The form sends nothing for a value that is saved already.
    private void pick(String chosen) {
      // Choose and Browse are offered only on a value that can be changed.
      var field = Objects.requireNonNull(text);
      field.setText(chosen);
      field.postActionEvent();
    }

    private void choose() {
      if (writing.getAsBoolean()) return;
      var picker = picker();
      closeList();
      list = picker.show(view);
    }

    private QuickPicker<Row> picker() {
      var rows = new ArrayList<Row>(List.of(new Row.Browse()));
      var picker =
          new QuickPicker<Row>(
              "dataFile",
              kit ? "Search kits" : "Search data files",
              () -> rows,
              MemberFileInputs::title,
              row -> row instanceof Row.File file ? file.file().value() : "",
              MemberFileInputs::key,
              MemberFileInputs::cell,
              new QuickPicker.Recents(0),
              blank -> kit ? "No kit matches your search." : "No data file matches your search.",
              row -> {
                // The picker closes itself. The write a choice starts must not close it first,
                // or focus is not returned.
                list = null;
                if (row instanceof Row.File file) pick(file.file().value());
                else browse();
                return true;
              });
      var button = Buttons.secondary(BROWSE, Buttons.Height.COMPACT);
      button.setName("dataFileBrowse");
      picker.emptyAction(button, () -> true, this::browse);
      var first = new boolean[] {true};
      source.list(
          kit,
          listed -> {
            var held = picker.results().getSelectedValue();
            rows.clear();
            listed.forEach(file -> rows.add(new Row.File(file)));
            rows.add(new Row.Browse());
            picker.refresh();
            // The first answer puts the current file in hand, where until now there was only
            // Browse. Later ones bring kit names, and leave the row where the person moved it.
            if (!first[0]) select(picker, held == null ? "" : key(held));
            else if (picker.search().getText().isEmpty() && !select(picker, named().file()))
              picker.results().setSelectedIndex(0);
            first[0] = false;
          });
      return picker;
    }
  }

  /// Selects the row of `key`, and says whether there is one.
  private static boolean select(QuickPicker<Row> picker, String key) {
    var model = picker.results().getModel();
    for (int index = 0; index < model.getSize(); index++)
      if (key(model.getElementAt(index)).equals(key)) {
        picker.results().setSelectedIndex(index);
        picker.results().ensureIndexIsVisible(index);
        return true;
      }
    return false;
  }

  private static String key(Row row) {
    return row instanceof Row.File file ? file.file().value() : BROWSE;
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
}
