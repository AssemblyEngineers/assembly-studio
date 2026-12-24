package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MemberDataFileTest {
  private static final String PLAIN = "fixture.test:kits/plain.aekit";

  private final Files files = new Files();
  private final List<Object> saved = new ArrayList<>();

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  // Plant: a form that hides an unset kit, or shows a default without saying which kit it is.
  @Test
  void anUnsetKitShowsItsDefaultAndWhatTheKitIsCalled() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit(null)), files, null);
      try {
        var field = named(form, "field-kit", JTextField.class);
        assertEquals("", field.getText());
        assertEquals(PLAIN, field.getClientProperty("JTextField.placeholderText"));
        files.answer(PLAIN, new DataFiles.State(Optional.of("plain"), Optional.empty(), true));
        assertEquals("Default kit plain", note(form));

        files.answer(PLAIN, problem("No file at this path.", false));
        assertEquals("Default kit: No file at this path.", note(form));
        assertFalse(named(form, "open-field-kit", AbstractButton.class).isEnabled());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aWrittenKitSaysItsNameOrWhatIsWrongWithIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        var field = named(form, "field-kit", JTextField.class);
        assertEquals("kits/yard.aekit", field.getText());
        var open = named(form, "open-field-kit", AbstractButton.class);
        assertFalse(open.isEnabled(), "nothing is known of the file yet");
        // Tab reaches both buttons, as it reaches the value.
        assertTrue(open.isFocusable());
        assertTrue(named(form, "choose-field-kit", AbstractButton.class).isFocusable());

        files.answer(
            "kits/yard.aekit", new DataFiles.State(Optional.of("yard"), Optional.empty(), true));
        assertEquals("Kit yard", note(form));
        assertTrue(field.getAccessibleContext().getAccessibleDescription().endsWith("Kit yard"));
        open.doClick();
        assertEquals(List.of("kits/yard.aekit"), files.opened);

        var one = "1 finding in this kit. Open it to see it.";
        files.answer("kits/yard.aekit", problem(one, true));
        assertEquals(one, note(form));
        assertTrue(mark(form).isVisible(), "a problem has its icon beside its words");
      } finally {
        form.dispose();
      }
      assertEquals(List.of("kits/yard.aekit"), files.closed);
    });
  }

  // Plant: an Open that opens the written value while the field holds another.
  @Test
  void openOpensWhatTheFieldShows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit(null)), files, null);
      try {
        files.answer(PLAIN, new DataFiles.State(Optional.of("plain"), Optional.empty(), true));
        named(form, "open-field-kit", AbstractButton.class).doClick();
        named(form, "field-kit", JTextField.class).setText("kits/yard.aekit");
        named(form, "open-field-kit", AbstractButton.class).doClick();
        assertEquals(List.of(PLAIN, "kits/yard.aekit"), files.opened);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a chosen file that is written some other way than a typed one.
  @Test
  void aChosenFileIsCommittedAsATypedPathIs() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        files.browsed = new DataFiles.Browsed.Value("kits/wall.aekit");
        focus(form);
        assertTrue(form.canRunAction("inspector.browseFile"));
        form.runAction("inspector.browseFile");
        assertEquals(
            List.of(Map.of("kit", Optional.of(new MemberValue.TextValue("kits/wall.aekit")))),
            saved);
        assertEquals(List.of(true), files.browsedKits);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a refusal that leaves the form silent, or writes the path anyway.
  @Test
  void aRefusedFileSaysWhyAndWritesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        files.browsed = new DataFiles.Browsed.Refused("That file is outside this site.");
        focus(form);
        form.runAction("inspector.browseFile");
        assertEquals(List.of(), saved);
        assertEquals(
            "That file is outside this site.",
            named(form, "refusal-kit", JTextComponent.class).getText());
        assertEquals("kits/yard.aekit", named(form, "field-kit", JTextField.class).getText());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void theCommandsFollowTheSelectedSetting() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit"), plain("note", null)), files, null);
      try {
        for (var id : List.of("inspector.chooseFile", "inspector.browseFile", "inspector.openFile"))
          assertFalse(form.canRunAction(id), id);
        focus(form);
        assertTrue(form.canRunAction("inspector.chooseFile"));
        assertFalse(form.canRunAction("inspector.openFile"), "nothing to open yet");
        files.answer(
            "kits/yard.aekit", new DataFiles.State(Optional.of("yard"), Optional.empty(), true));
        form.runAction("inspector.openFile");
        assertEquals(List.of("kits/yard.aekit"), files.opened);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a read-only form that offers to choose a file it cannot write.
  @Test
  void aReadOnlyFormOpensButDoesNotChoose() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, "The site is read-only.");
      try {
        assertNull(named(form, "choose-field-kit", AbstractButton.class));
        files.answer(
            "kits/yard.aekit", new DataFiles.State(Optional.of("yard"), Optional.empty(), true));
        named(form, "open-field-kit", AbstractButton.class).doClick();
        assertEquals(List.of("kits/yard.aekit"), files.opened);
        assertNull(named(form, "field-kit", JTextField.class), "the value cannot be typed either");
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a setting that takes any file asking the chooser and the list for kits only.
  @Test
  void aSettingThatIsNoKitAsksForAnyFileAndStaysHiddenWhileUnset() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(plain("table", "tables/rows.csv"), plain("note", null)), files, null);
      try {
        assertNull(named(form, "field-note", JTextField.class));
        files.browsed = new DataFiles.Browsed.Value("tables/more.csv");
        var table = named(form, "field-table", JTextField.class);
        for (var listener : table.getFocusListeners())
          listener.focusGained(new FocusEvent(table, FocusEvent.FOCUS_GAINED));
        form.runAction("inspector.browseFile");
        assertEquals(List.of(false), files.browsedKits);
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aFormWithNoSourceOfFilesKeepsItsTextField() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), null, null);
      try {
        assertNotNull(named(form, "field-kit", JTextField.class));
        assertNull(named(form, "open-field-kit", AbstractButton.class));
      } finally {
        form.dispose();
      }
    });
  }

  private static Member kit(String written) {
    return member("kit", written);
  }

  private static Member plain(String name, String written) {
    return member(name, written);
  }

  private static Member member(String name, String written) {
    return new Member(
        name,
        MemberType.DATA_FILE,
        false,
        List.of(),
        List.of(),
        Optional.ofNullable(written)
            .map(text -> new Member.Written(new MemberValue.TextValue(text), null)));
  }

  private MemberForm form(List<Member> members, DataFiles source, String readOnly) {
    var form = new AtomicReference<MemberForm>();
    // The presentation a reply gives: only the kit setting has a default.
    MemberPresentation.Provider presentation =
        member ->
            member.name().equals("kit")
                ? new MemberPresentation(
                    "Kit",
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.of(new MemberValue.TextValue(PLAIN)),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    List.of(),
                    Map.of(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty())
                : MemberPresentation.fallback(member);
    form.set(
        MemberForm.elementSettings(
            members,
            new MemberForm.References(
                List.of(), Map.of(), MemberForm.SettingPictures.NONE, null, source),
            readOnly,
            (member, value, current, done) -> saved.add(Map.of(member, value)),
            action -> form.get().runAction(action),
            presentation,
            null,
            null,
            component -> {},
            new MemberForm.ElementControls(
                null, null, null, null, null, null, null, MemberForm.EditAvailability.ALL),
            null));
    return form.get();
  }

  /// Selects the kit setting as taking the keyboard to it does.
  private static void focus(MemberForm form) {
    var field = named(form, "field-kit", JTextField.class);
    for (var listener : field.getFocusListeners())
      listener.focusGained(new FocusEvent(field, FocusEvent.FOCUS_GAINED));
  }

  private static String note(MemberForm form) {
    var row = named(form, "file-field-kit", JComponent.class);
    return texts(row).stream().filter(text -> !text.isEmpty()).reduce("", String::concat);
  }

  private static List<String> texts(Container root) {
    var found = new ArrayList<String>();
    for (var child : root.getComponents()) {
      if (child instanceof Prose prose && prose.getParent().isVisible()) found.add(prose.getText());
      else if (child instanceof Container nested) found.addAll(texts(nested));
    }
    return found;
  }

  private static JComponent mark(MemberForm form) {
    var row = named(form, "file-field-kit", JComponent.class);
    return (JComponent) labelled(row);
  }

  private static Component labelled(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && label.getIcon() != null) return label;
      if (child instanceof Container nested && !(child instanceof AbstractButton)) {
        var found = labelled(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends Component> T named(Container root, String name, Class<T> type) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName()) && type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var found = named(nested, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// A source of files whose answers the test gives.
  private static final class Files implements DataFiles {
    final Map<String, Consumer<State>> watched = new LinkedHashMap<>();
    final List<String> opened = new ArrayList<>();
    final List<String> closed = new ArrayList<>();
    final List<Boolean> browsedKits = new ArrayList<>();
    Browsed browsed;

    void answer(String value, State state) {
      watched.get(value).accept(state);
    }

    @Override
    public void list(boolean kits, Consumer<List<Listed>> shown) {
      shown.accept(List.of());
    }

    @Override
    public Watch watch(String value, boolean kit, Consumer<State> shown) {
      watched.put(value, shown);
      return new Watch() {
        @Override
        public void refresh() {}

        @Override
        public void close() {
          closed.add(value);
        }
      };
    }

    @Override
    public void open(String value) {
      opened.add(value);
    }

    @Override
    public Optional<Browsed> browse(Component parent, boolean kit) {
      browsedKits.add(kit);
      return Optional.ofNullable(browsed);
    }
  }

  private static DataFiles.State problem(String problem, boolean openable) {
    return new DataFiles.State(Optional.empty(), Optional.of(problem), openable);
  }
}
