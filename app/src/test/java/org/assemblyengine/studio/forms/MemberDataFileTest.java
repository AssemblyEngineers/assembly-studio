package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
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

  // Plant: a note or an Open that stays with the saved file while the field holds another.
  @Test
  void theNoteAndOpenFollowWhatIsTypedBeforeItIsSaved() throws Exception {
    var form = new AtomicReference<MemberForm>();
    SwingUtilities.invokeAndWait(() -> {
      form.set(form(List.of(kit(null)), files, null));
      files.answer(PLAIN, new DataFiles.State(Optional.of("plain"), Optional.empty(), true));
      named(form.get(), "open-field-kit", AbstractButton.class).doClick();
      named(form.get(), "field-kit", JTextField.class).setText("kits/yard.aekit");

      assertEquals("", note(form.get()), "nothing beside it is about the default now");
      assertFalse(named(form.get(), "open-field-kit", AbstractButton.class).isEnabled());
    });
    try {
      // Looked up once typing pauses, without a commit.
      await(() -> files.watched.containsKey("kits/yard.aekit"));
      SwingUtilities.invokeAndWait(() -> {
        files.answer("kits/yard.aekit", problem("No file at this path.", true));
        assertEquals("No file at this path.", note(form.get()));
        named(form.get(), "open-field-kit", AbstractButton.class).doClick();
        assertEquals(List.of(PLAIN, "kits/yard.aekit"), files.opened);
        assertEquals(List.of(), saved);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> form.get().dispose());
    }
  }

  // Plant: a watch bound to the value the row was built with.
  @Test
  void afterASaveTheNoteItsAccessibleTextAndOpenBelongToTheNewFile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/gone.aekit")), files, null);
      try {
        files.answer("kits/gone.aekit", problem("No file at this path.", false));
        var field = named(form, "field-kit", JTextField.class);

        type(field, "kits/yard.aekit");
        answers.removeFirst().accept(MemberForm.Submission.APPLIED);
        files.answer(
            "kits/yard.aekit", new DataFiles.State(Optional.of("yard"), Optional.empty(), true));

        assertEquals(List.of("kits/gone.aekit"), files.closed);
        assertEquals("Kit yard", note(form));
        var said = field.getAccessibleContext().getAccessibleDescription();
        assertTrue(said.endsWith("Kit yard") && !said.contains("No file"), said);
        assertFalse(mark(form).isVisible());
        named(form, "open-field-kit", AbstractButton.class).doClick();
        assertEquals(List.of("kits/yard.aekit"), files.opened);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a typed path that skips the rules Browse refuses a file with.
  @Test
  void aTypedFileTheRulesRefuseStaysInTheFieldAndWritesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        var wrong = "A kit setting takes only a .aekit file.";
        files.refusals.put("tables/rows.csv", wrong);
        var field = named(form, "field-kit", JTextField.class);

        type(field, "tables/rows.csv");

        assertEquals(List.of(), saved);
        assertEquals("tables/rows.csv", field.getText());
        files.answer("tables/rows.csv", problem(wrong, true));
        assertEquals(wrong, note(form));
        assertTrue(mark(form).isVisible());
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a saved file that has gone, refused when its field is committed unchanged.
  @Test
  void aSavedValueIsNotRefusedAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/gone.aekit")), files, null);
      try {
        files.refusals.put("kits/gone.aekit", "No file at this path.");
        named(form, "field-kit", JTextField.class).postActionEvent();
        assertEquals(List.of(), saved);
        assertEquals(0, files.asked);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a choice compared with the field, which drops the very path that was just typed.
  @Test
  void choosingTheTypedPathSavesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        focus(form);
        named(form, "field-kit", JTextField.class).setText("kits/wall.aekit");
        files.browsed = new DataFiles.Browsed.Value("kits/wall.aekit");
        form.runAction("inspector.browseFile");
        assertEquals(List.of(wrote("kits/wall.aekit")), saved);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a list button that works while a write is in flight, whose choice is then dropped.
  @Test
  void theListIsHeldWhileASaveIsPending() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        var field = named(form, "field-kit", JTextField.class);
        var choose = named(form, "choose-field-kit", AbstractButton.class);
        assertFalse(choose.isRequestFocusEnabled(), "a click leaves what is typed uncommitted");
        focus(form);
        type(field, "kits/wall.aekit");

        assertFalse(choose.isEnabled());
        assertFalse(form.canRunAction("inspector.chooseFile"));
        // Alt and Down, which would open a window here and fail without a display.
        field.getActionMap().get("chooseDataFile").actionPerformed(null);
        assertEquals(0, files.listed);

        answers.removeFirst().accept(MemberForm.Submission.APPLIED);
        assertTrue(choose.isEnabled());
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: an Add setting picker that offers the kit setting already on screen.
  @Test
  void addSettingLeavesOutAKitShownByItsDefault() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var alone = form(List.of(kit(null)), files, null);
      try {
        assertFalse(alone.canRunAction("inspector.addSetting"));
        assertNull(named(alone, "addSetting", AbstractButton.class));
      } finally {
        alone.dispose();
      }
    });
  }

  // Plant: an answer from the modal chooser typed into a form that has been replaced.
  @Test
  void aChooserAnswerThatReachesAClosedFormChangesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      var field = named(form, "field-kit", JTextField.class);
      files.browsed = new DataFiles.Browsed.Value("kits/wall.aekit");
      files.whileBrowsing = form::dispose;
      focus(form);
      form.runAction("inspector.browseFile");
      assertEquals("kits/yard.aekit", field.getText());
      assertEquals(List.of(), saved);
    });
  }

  // Plant: a replaced row that starts following again when its field is written to.
  @Test
  void aClosedFormFollowsNothingNew() throws Exception {
    var field = new AtomicReference<JTextField>();
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      field.set(named(form, "field-kit", JTextField.class));
      form.dispose();
      field.get().setText("kits/wall.aekit");
    });
    // Longer than the pause before a typed path is looked up.
    Thread.sleep(600);
    SwingUtilities.invokeAndWait(
        () -> assertEquals(Set.of("kits/yard.aekit"), files.watched.keySet()));
  }

  // Plant: a value that is read once, though its file can change with no word from the engine.
  @Test
  void comingBackToTheValueReadsItsFileAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(kit("kits/yard.aekit")), files, null);
      try {
        assertEquals(0, files.refreshed);
        focus(form);
        assertEquals(1, files.refreshed);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a kit setting with no default that is not taken for one.
  @Test
  void aKitSettingWithNoDefaultIsToldByWhatItNames() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var form = form(List.of(plain("table", "kits/yard.aekit")), files, null);
      try {
        assertEquals(List.of(true), files.watchedAsKits);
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
        var field = named(form, "field-kit", JTextField.class);
        assertEquals("kits/yard.aekit", field.getText());

        // A typed path that is refused is not what that row was about.
        files.refusals.put("kits/gone.aekit", "No file at this path.");
        type(field, "kits/gone.aekit");
        assertFalse(named(form, "refusal-kit", JTextComponent.class).isVisible());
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

  // Plant: another key for the list, a kit name that moves the row in hand, or a list that stays
  // up over a form that has been replaced.
  @Test
  void inAWindowAltAndDownOpensAListThatKeepsItsRowAndCloses() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var form = new AtomicReference<MemberForm>();
    var frame = new AtomicReference<JFrame>();
    files.holdList = true;
    SwingUtilities.invokeAndWait(() -> {
      form.set(form(List.of(kit("kits/yard.aekit")), files, null));
      var window = new JFrame("Data file");
      window.setContentPane(form.get());
      window.setSize(400, 500);
      window.setVisible(true);
      window.toFront();
      frame.set(window);
    });
    try {
      await(() -> {
        var field = named(form.get(), "field-kit", JTextField.class);
        if (!field.isFocusOwner()) field.requestFocusInWindow();
        return field.isFocusOwner();
      });
      SwingUtilities.invokeAndWait(() -> {
        var field = named(form.get(), "field-kit", JTextField.class);
        field.dispatchEvent(
            new KeyEvent(
                field,
                KeyEvent.KEY_PRESSED,
                System.currentTimeMillis(),
                InputEvent.ALT_DOWN_MASK,
                KeyEvent.VK_DOWN,
                KeyEvent.CHAR_UNDEFINED));
      });
      await(() -> popup() != null && files.listShown != null);
      SwingUtilities.invokeAndWait(() -> {
        var list = named(popup().getContentPane(), "dataFileList", JList.class);
        var search = named(popup().getContentPane(), "dataFileSearch", JTextField.class);
        var unnamed = Optional.<String>empty();
        files.listShown.accept(
            List.of(
                new DataFiles.Listed("kits/broken.aekit", unnamed),
                new DataFiles.Listed("kits/yard.aekit", unnamed),
                new DataFiles.Listed("kits/wall.aekit", unnamed)));
        assertEquals(1, list.getSelectedIndex(), "the file the setting names");
        search.getActionMap().get("next").actionPerformed(null);
        assertEquals(2, list.getSelectedIndex());

        files.listShown.accept(
            List.of(
                new DataFiles.Listed("kits/broken.aekit", unnamed),
                new DataFiles.Listed("kits/yard.aekit", Optional.of("yard")),
                new DataFiles.Listed("kits/wall.aekit", unnamed)));
        assertEquals(2, list.getSelectedIndex(), "a name must not move the row in hand");

        form.get().dispose();
        assertNull(popup(), "the list goes with its form");
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        form.get().dispose();
        frame.get().dispose();
      });
    }
  }

  private static JDialog popup() {
    for (var window : Window.getWindows())
      if (window instanceof JDialog dialog
          && dialog.isShowing()
          && named(dialog.getContentPane(), "dataFileList", JList.class) != null) return dialog;
    return null;
  }

  private static Map<String, Optional<MemberValue>> wrote(String path) {
    return Map.of("kit", Optional.of(new MemberValue.TextValue(path)));
  }

  /// Types a value and presses Enter.
  private static void type(JTextField field, String value) {
    field.setText(value);
    field.postActionEvent();
  }

  private static void await(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var met = new AtomicBoolean();
    while (!met.get()) {
      assertTrue(System.nanoTime() < deadline, "timed out");
      Thread.sleep(20);
      SwingUtilities.invokeAndWait(() -> met.set(condition.getAsBoolean()));
    }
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

  private final List<Consumer<MemberForm.Submission>> answers = new ArrayList<>();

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
            (member, value, current, done) -> {
              saved.add(Map.of(member, value));
              answers.add(done);
            },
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
    Runnable whileBrowsing = () -> {};
    final List<Boolean> watchedAsKits = new ArrayList<>();
    int refreshed;
    int listed;
    boolean holdList;
    Consumer<List<Listed>> listShown;
    int asked;

    void answer(String value, State state) {
      watched.get(value).accept(state);
    }

    @Override
    public void list(boolean kits, Consumer<List<Listed>> shown) {
      listed++;
      if (holdList) listShown = shown;
      else shown.accept(List.of());
    }

    @Override
    public Watch watch(String value, boolean kit, Consumer<State> shown) {
      watched.put(value, shown);
      watchedAsKits.add(kit);
      return new Watch() {
        @Override
        public void refresh() {
          refreshed++;
        }

        @Override
        public void close() {
          closed.add(value);
        }
      };
    }

    final Map<String, String> refusals = new LinkedHashMap<>();

    @Override
    public Optional<String> refusal(String value, boolean kit) {
      asked++;
      return Optional.ofNullable(refusals.get(value));
    }

    @Override
    public void open(String value) {
      opened.add(value);
    }

    @Override
    public Optional<Browsed> browse(Component parent, boolean kit) {
      browsedKits.add(kit);
      whileBrowsing.run();
      return Optional.ofNullable(browsed);
    }
  }

  private static DataFiles.State problem(String problem, boolean openable) {
    return new DataFiles.State(Optional.empty(), Optional.of(problem), openable);
  }
}
