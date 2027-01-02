package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// A list of rows is saved only once every row has what it requires. Until then it is a draft that
/// says what is missing.
class ListDraftTest {
  private static final Member.Field BLOCK = required("block");
  private static final Member.Field SHAPE = required("shape");
  private static final Member.Field NOTE =
      new Member.Field("note", MemberType.SLOT, false, List.of());

  private final List<Optional<MemberValue>> edits = new ArrayList<>();
  private final AtomicReference<MemberForm> current = new AtomicReference<>();
  private MemberForm.Submission answer = MemberForm.Submission.APPLIED;

  private static Member.Field required(String name) {
    return new Member.Field(name, MemberType.RESOURCE_ID, true, List.of());
  }

  private static Member list(String name, List<Member.Field> fields, MemberValue written) {
    return new Member(
        name,
        MemberType.RECORDS,
        false,
        List.of(),
        fields,
        Optional.ofNullable(written).map(value -> new Member.Written(value, null)));
  }

  private static Map<String, MemberValue> row(String... values) {
    var row = new HashMap<String, MemberValue>();
    for (int i = 0; i < values.length; i += 2)
      row.put(values[i], new MemberValue.TextValue(values[i + 1]));
    return row;
  }

  private static MemberValue rows(Map<String, MemberValue> only) {
    return new MemberValue.RecordsValue(List.of(only));
  }

  private static MemberValue rows(Map<String, MemberValue> first, Map<String, MemberValue> second) {
    return new MemberValue.RecordsValue(List.of(first, second));
  }

  private MemberForm open(MemberForm previous, Member... members) {
    var form =
        MemberForm.elementSettings(
            List.of(members),
            new MemberForm.References(List.of()),
            null,
            (name, value, inputCurrent, done) -> {
              edits.add(value);
              done.accept(answer);
            },
            id -> current.get().runAction(id),
            MemberPresentation::fallback,
            new ElementShapes(),
            null,
            component -> {},
            new MemberForm.ElementControls(
                null, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
            previous);
    current.set(form);
    return form;
  }

  private static void choose(MemberForm form, String label) {
    press(form, "addSetting");
    var search = find(form, "settingSearch", JTextField.class);
    search.setText(label);
    find(form, "unsetSettings", JList.class).setSelectedIndex(0);
    search.getActionMap().get("ENTER").actionPerformed(null);
  }

  private static void press(MemberForm form, String name) {
    var button = find(form, name, AbstractButton.class);
    assertNotNull(button, name);
    assertTrue(button.isEnabled(), name);
    button.doClick(0);
  }

  private static void type(MemberForm form, String name, String text) {
    var field = find(form, name, JTextField.class);
    assertNotNull(field, name);
    field.setText(text);
    field.postActionEvent();
  }

  private static String note(MemberForm form, String member) {
    var note = find(form, "draft-note-" + member, JTextComponent.class);
    return note == null ? null : note.getText().replaceAll("<[^>]+>", "").strip();
  }

  private static void onEdt(Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      test.run();
    });
    // A save from a text field rebuilds the rows on the next turn.
    SwingUtilities.invokeAndWait(() -> {});
  }

  @AfterEach
  void close() throws Exception {
    onEdt(() -> {
      if (current.get() != null) current.get().dispose();
    });
  }

  @Test
  void startingAListAndAddingARowWritesNothingAndShowsTheField() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), null));
      choose(form, "Extra");
      assertEquals(List.of(), edits);
      assertEquals("Not saved yet. Add to the list to save it.", note(form, "extra"));
      press(form, "add-extra");
      assertEquals(List.of(), edits);
      assertNotNull(find(form, "field-extra-0-block", JTextField.class));
      assertTrue(note(form, "extra").endsWith("needs Block."), note(form, "extra"));
    });
  }

  @Test
  void theFirstSaveHoldsTheWholeRowAndNeverAnEmptyOne() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), null));
      choose(form, "Extra");
      press(form, "add-extra");
      type(form, "field-extra-0-block", "minecraft:stone");
      assertEquals(List.of(Optional.of(rows(row("block", "minecraft:stone")))), edits);
      assertNull(note(form, "extra"));
    });
  }

  @Test
  void aRowWithTwoRequiredFieldsWaitsForBoth() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK, SHAPE, NOTE), null));
      choose(form, "Extra");
      press(form, "add-extra");
      assertTrue(note(form, "extra").endsWith("needs Block, Shape."), note(form, "extra"));
      type(form, "field-extra-0-block", "minecraft:stone");
      assertEquals(List.of(), edits);
      assertTrue(note(form, "extra").endsWith("needs Shape."), note(form, "extra"));
    });
    onEdt(() -> {
      var form = current.get();
      assertEquals(
          "minecraft:stone", find(form, "field-extra-0-block", JTextField.class).getText());
      type(form, "field-extra-0-shape", "minecraft:slab");
      assertEquals(1, edits.size());
      var saved = (MemberValue.RecordsValue) edits.getFirst().orElseThrow();
      assertEquals(
          new MemberValue.TextValue("minecraft:stone"), saved.rows().getFirst().get("block"));
      assertEquals(
          new MemberValue.TextValue("minecraft:slab"), saved.rows().getFirst().get("shape"));
    });
  }

  @Test
  void aNewRowInAWrittenListKeepsTheWrittenRowsUntilItIsComplete() throws Exception {
    onEdt(() -> {
      var written = rows(row("block", "minecraft:stone"));
      var form = open(null, list("extra", List.of(BLOCK), written));
      press(form, "add-extra");
      assertEquals(List.of(), edits);
      type(form, "field-extra-1-block", "minecraft:dirt");
      assertEquals(
          List.of(
              Optional.of(rows(row("block", "minecraft:stone"), row("block", "minecraft:dirt")))),
          edits);
    });
  }

  @Test
  void removingTheUnfinishedRowEndsTheDraftWithoutASave() throws Exception {
    onEdt(() -> {
      var written = rows(row("block", "minecraft:stone"));
      var form = open(null, list("extra", List.of(BLOCK), written));
      press(form, "add-extra");
      press(form, "remove-extra-1");
      assertEquals(List.of(), edits);
      assertNull(note(form, "extra"));
      assertNotNull(find(form, "field-extra-0-block", JTextField.class));
      assertNull(find(form, "field-extra-1-block", JTextField.class));
    });
  }

  @Test
  void cancelShowsTheWrittenRowsAgain() throws Exception {
    onEdt(() -> {
      var written = rows(row("block", "minecraft:stone"));
      var form = open(null, list("extra", List.of(BLOCK), written));
      press(form, "add-extra");
      press(form, "remove-extra--1");
      assertEquals(List.of(), edits);
      assertNull(find(form, "field-extra-1-block", JTextField.class));
      assertEquals(
          "minecraft:stone", find(form, "field-extra-0-block", JTextField.class).getText());
    });
  }

  @Test
  void aRefusedSaveKeepsWhatWasEnteredAndNoLongerAsksForAField() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), null));
      choose(form, "Extra");
      press(form, "add-extra");
      answer = new MemberForm.Submission(false, "The engine couldn’t use that value.");
      type(form, "field-extra-0-block", "minecraft:stoone");
      assertEquals(1, edits.size());
      assertEquals(
          "minecraft:stoone", find(form, "field-extra-0-block", JTextField.class).getText());
      assertEquals("Not saved yet.", note(form, "extra"));
      answer = MemberForm.Submission.APPLIED;
      type(form, "field-extra-0-block", "minecraft:stone");
      assertEquals(Optional.of(rows(row("block", "minecraft:stone"))), edits.getLast());
      assertNull(note(form, "extra"));
    });
  }

  @Test
  void anEditAfterARefusedRemovalChangesTheRowItShows() throws Exception {
    onEdt(() -> {
      var written = rows(row("block", "minecraft:stone"), row("block", "minecraft:dirt"));
      var form = open(null, list("extra", List.of(BLOCK), written));
      press(form, "add-extra");
      answer = new MemberForm.Submission(false, null);
      type(form, "field-extra-2-block", "Oak Planks");
      press(form, "remove-extra-0");
      assertEquals("minecraft:dirt", find(form, "field-extra-0-block", JTextField.class).getText());
      assertEquals("Oak Planks", find(form, "field-extra-1-block", JTextField.class).getText());
      assertNull(find(form, "field-extra-2-block", JTextField.class));
      assertEquals("Not saved yet.", note(form, "extra"));
      answer = MemberForm.Submission.APPLIED;
      type(form, "field-extra-1-block", "minecraft:oak_planks");
      assertEquals(
          Optional.of(rows(row("block", "minecraft:dirt"), row("block", "minecraft:oak_planks"))),
          edits.getLast());
      assertNull(note(form, "extra"));
    });
  }

  @Test
  void aRefusedTextDoesNotCoverTheRowThatTakesItsPlace() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), blocks("stone", "dirt", "sand")));
      answer = new MemberForm.Submission(false, "Refused");
      type(form, "field-extra-1-block", "Oak Planks");
      press(form, "add-extra");
      assertEquals(
          List.of("minecraft:stone", "minecraft:dirt", "minecraft:sand", ""), shownBlocks(form));
      press(form, "remove-extra-0");
      assertEquals(List.of("minecraft:dirt", "minecraft:sand", ""), shownBlocks(form));
      answer = MemberForm.Submission.APPLIED;
      type(form, "field-extra-2-block", "minecraft:clay");
      assertEquals(Optional.of(blocks("dirt", "sand", "clay")), edits.getLast());
    });
  }

  @Test
  void aRefusedTextInADraftMovesWithItsRow() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), blocks("dirt", "stone", "clay")));
      press(form, "add-extra");
      answer = new MemberForm.Submission(false, "Refused");
      type(form, "field-extra-3-block", "Gravel Typo");
      type(form, "field-extra-1-block", "Oak Planks");
      press(form, "remove-extra-0");
      assertEquals(List.of("Oak Planks", "minecraft:clay", "Gravel Typo"), shownBlocks(form));
      answer = MemberForm.Submission.APPLIED;
      press(form, "remove-extra-2");
      assertEquals(
          Optional.of(rows(row("block", "Oak Planks"), row("block", "minecraft:clay"))),
          edits.getLast());
    });
  }

  private static MemberValue blocks(String... names) {
    return new MemberValue.RecordsValue(
        Arrays.stream(names).map(name -> row("block", "minecraft:" + name)).toList());
  }

  private static List<String> shownBlocks(MemberForm form) {
    var shown = new ArrayList<String>();
    for (int i = 0; ; i++) {
      var field = find(form, "field-extra-" + i + "-block", JTextField.class);
      if (field == null) return shown;
      shown.add(field.getText());
    }
  }

  @Test
  void aRefusedRowIsShownAndNotAddedTwice() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(NOTE), null));
      choose(form, "Extra");
      answer = new MemberForm.Submission(false, null);
      press(form, "add-extra");
      assertEquals(Optional.of(rows(Map.of())), edits.getLast());
      assertNotNull(find(form, "remove-extra-0", AbstractButton.class));
      press(form, "add-extra");
      assertEquals(Optional.of(rows(Map.of(), Map.of())), edits.getLast());
      assertNotNull(find(form, "remove-extra-1", AbstractButton.class));
    });
  }

  @Test
  void twoUnfinishedListsSurviveANewerRead() throws Exception {
    onEdt(() -> {
      var extra = list("extra", List.of(BLOCK), rows(row("block", "minecraft:stone")));
      var other = list("other", List.of(BLOCK), rows(row("block", "minecraft:dirt")));
      var form = open(null, extra, other);
      press(form, "add-extra");
      press(form, "add-other");
      var next = open(form, extra, other);
      assertNotNull(find(next, "field-extra-1-block", JTextField.class));
      assertNotNull(find(next, "field-other-1-block", JTextField.class));
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void aNewerReadThatChangesTheListEndsItsDraft() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), rows(row("block", "minecraft:stone"))));
      press(form, "add-extra");
      var next = open(form, list("extra", List.of(BLOCK), rows(row("block", "minecraft:sand"))));
      assertNull(find(next, "field-extra-1-block", JTextField.class));
      assertEquals("minecraft:sand", find(next, "field-extra-0-block", JTextField.class).getText());
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void aRowTheDesignAlreadyLeftIncompleteDoesNotHoldAnEditBesideIt() throws Exception {
    onEdt(() -> {
      var written = rows(row("block", ""), row("block", "minecraft:stone"));
      var form = open(null, list("extra", List.of(BLOCK), written));
      type(form, "field-extra-1-block", "minecraft:dirt");
      assertEquals(1, edits.size());
      assertFalse(edits.getFirst().isEmpty());
    });
  }

  @Test
  void removingTheLastWrittenRowIsStillSaved() throws Exception {
    onEdt(() -> {
      var form = open(null, list("extra", List.of(BLOCK), rows(row("block", "minecraft:stone"))));
      press(form, "remove-extra-0");
      assertEquals(1, edits.size());
    });
  }

  private static <T extends Component> T find(Container root, String name, Class<T> type) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName()) && type.isInstance(child)) return type.cast(child);
      if (child instanceof Container container) {
        var found = find(container, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
