package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.BlockProperties;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The state properties of a cells element's block, as the Inspector offers them.
class BlockPropertyRowsTest {
  private static final BlockProperties DOOR = door();

  private final List<Optional<MemberValue>> edits = new ArrayList<>();
  private Consumer<MemberForm.Submission> answer;
  private boolean answers = true;
  private Optional<BlockProperties> known = Optional.of(DOOR);
  private Runnable ready;

  static BlockProperties door() {
    var values = new LinkedHashMap<String, List<String>>();
    values.put("facing", List.of("north", "south", "west", "east"));
    values.put("half", List.of("upper", "lower"));
    values.put("hinge", List.of("left", "right"));
    values.put("open", List.of("true", "false"));
    return new BlockProperties(
        values, Map.of("facing", "north", "half", "lower", "hinge", "left", "open", "false"));
  }

  @BeforeEach
  void theme() throws Exception {
    onEdt(() -> StudioTheme.install(Theme.DARK));
  }

  MemberForm form(Map<String, String> entries, String readOnly) {
    var cells =
        new MemberForm.CellControls() {
          @Override
          public JComponent block(JTextField field) {
            return field;
          }

          @Override
          public JComponent adoption(JButton toggle, boolean adopted) {
            return toggle;
          }

          @Override
          public Optional<BlockProperties> properties(String block, Runnable whenRead) {
            assertEquals("minecraft:oak_door", block);
            ready = whenRead;
            return known;
          }
        };
    return MemberForm.elementSettings(
        List.of(
            member(
                "block", MemberType.RESOURCE_ID, new MemberValue.TextValue("minecraft:oak_door")),
            member("properties", MemberType.PROPERTIES, new MemberValue.PropertiesValue(entries))),
        new MemberForm.References(List.of()),
        readOnly,
        (name, value, current, done) -> {
          assertEquals("properties", name);
          edits.add(value);
          answer = done;
          if (answers) done.accept(MemberForm.Submission.APPLIED);
        },
        id -> {},
        MemberPresentation::fallback,
        new ElementShapes(),
        null,
        null,
        new MemberForm.ElementControls(
            cells, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
        null);
  }

  private static Member member(String name, MemberType type, MemberValue value) {
    return new Member(
        name, type, false, List.of(), List.of(), Optional.of(new Member.Written(value, null)));
  }

  @Test
  void eachPropertyOffersWhatTheBlockAllowsAndSaysWhatUnsetMeans() throws Exception {
    onEdt(() -> {
      var form = form(Map.of("facing", "south"), null);
      assertNull(named(form, "field-properties"), "the rows replace the text field");
      assertEquals(
          List.of("Not set (North)", "North", "South", "West", "East"), labels(form, "facing"));
      assertEquals("South", shown(form, "facing"));
      assertEquals("Not set (Lower)", shown(form, "half"));
      form.dispose();
    });
  }

  @Test
  void aChoiceChangesOnlyItsPropertyAndUnsettingTheLastClearsTheSetting() throws Exception {
    onEdt(() -> {
      var form = form(ordered("hinge", "left", "facing", "north"), null);
      choose(form, "facing", "East");
      choose(form, "open", "True");
      assertEquals(
          List.of(
              properties("hinge", "left", "facing", "east"),
              properties("hinge", "left", "facing", "east", "open", "true")),
          edits);
      choose(form, "hinge", "Not set (Left)");
      choose(form, "open", "Not set (False)");
      choose(form, "facing", "Not set (North)");
      assertEquals(Optional.empty(), edits.getLast());
      form.dispose();
    });
  }

  /// A refused or repeated choice must not leave a menu showing what the design does not have.
  @Test
  void aMenuGoesBackToTheDesignWhenAChoiceIsNotSaved() throws Exception {
    onEdt(() -> {
      answers = false;
      var form = form(Map.of("facing", "north"), null);
      choose(form, "facing", "East");
      choose(form, "hinge", "Right");
      assertEquals(1, edits.size(), "a second edit waits for the first");
      answer.accept(new MemberForm.Submission(false, "The design changed."));
      assertEquals("North", shown(form, "facing"));
      assertEquals("Not set (Left)", shown(form, "hinge"));
      form.dispose();
    });
  }

  /// A block change can leave properties behind that the new block lacks.
  @Test
  void aPropertyTheBlockLacksKeepsARowThatRemovesIt() throws Exception {
    onEdt(() -> {
      var form = form(ordered("facing", "up", "waterlogged", "true"), null);
      assertTrue(description(form, "facing").contains("Not a value this block allows."));
      assertTrue(description(form, "waterlogged").contains("Not a property of this block."));
      choose(form, "waterlogged", "Not set");
      assertEquals(List.of(properties("facing", "up")), edits);
      assertNull(named(form, "field-properties-waterlogged"));
      form.dispose();
    });
  }

  @Test
  void theTextFieldStandsInUntilTheBlockListIsRead() throws Exception {
    onEdt(() -> {
      known = Optional.empty();
      var form = form(Map.of("facing", "north"), null);
      var text = assertInstanceOf(JTextField.class, named(form, "field-properties"));
      text.setText("facing=nor");
      known = Optional.of(DOOR);
      ready.run();
      assertEquals(text, named(form, "field-properties"), "text being typed is kept");
      text.setText("facing=north");
      ready.run();
      assertNull(named(form, "field-properties"));
      assertEquals("North", shown(form, "facing"));
      form.dispose();
    });
  }

  @Test
  void aReadOnlyFormListsOnlyWhatIsSet() throws Exception {
    onEdt(() -> {
      var form = form(Map.of("facing", "north"), "This design is read-only.");
      assertNull(named(form, "field-properties-facing"));
      assertNull(ready, "the block list is not needed to show what the design says");
      form.dispose();
    });
  }

  @Test
  void aLongListOfValuesFitsItsMenu() throws Exception {
    onEdt(() -> {
      var notes = IntStream.rangeClosed(0, 24).mapToObj(Integer::toString).toList();
      known = Optional.of(new BlockProperties(Map.of("note", notes), Map.of("note", "0")));
      var form = form(Map.of("note", "12"), null);
      assertEquals("12", shown(form, "note"));
      choose(form, "note", "24");
      assertEquals(List.of(properties("note", "24")), edits);
      form.dispose();
    });
  }

  private static Map<String, String> ordered(String... pairs) {
    var entries = new LinkedHashMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) entries.put(pairs[i], pairs[i + 1]);
    return entries;
  }

  private static Optional<MemberValue> properties(String... pairs) {
    return Optional.of(new MemberValue.PropertiesValue(ordered(pairs)));
  }

  @SuppressWarnings("unchecked")
  private static JComboBox<DescribedMenu.Option<String>> menu(Container form, String property) {
    var menu = named(form, "field-properties-" + property);
    assertNotNull(menu, property);
    return (JComboBox<DescribedMenu.Option<String>>) menu;
  }

  private static List<String> labels(Container form, String property) {
    var menu = menu(form, property);
    return IntStream.range(0, menu.getItemCount())
        .mapToObj(i -> menu.getItemAt(i).label())
        .toList();
  }

  private static String shown(Container form, String property) {
    return menu(form, property).getSelectedItem().toString();
  }

  private static String description(Container form, String property) {
    return menu(form, property).getAccessibleContext().getAccessibleDescription();
  }

  private static void choose(Container form, String property, String label) {
    menu(form, property).setSelectedIndex(labels(form, property).indexOf(label));
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }
}
