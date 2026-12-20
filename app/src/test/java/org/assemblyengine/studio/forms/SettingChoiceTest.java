package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// One case per outcome of choosing an optional setting. Each asserts the words a person reads and
/// what reaches the element, so a label cannot drift from its effect.
class SettingChoiceTest {
  private static final Member OTHER =
      new Member("other", MemberType.INTEGER, false, List.of(), List.of(), Optional.empty());

  private final List<Optional<MemberValue>> edits = new ArrayList<>();
  private final List<String> drawn = new ArrayList<>();
  private final AtomicReference<MemberForm> form = new AtomicReference<>();

  private static Member unset(String name, MemberType type, List<String> words) {
    return new Member(name, type, false, words, List.of(), Optional.empty());
  }

  private static MemberPresentation presentation(
      Optional<MemberValue> defaultValue,
      Optional<String> inherits,
      Optional<MemberValue> inheritedValue) {
    return new MemberPresentation(
        "Setting",
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        defaultValue,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.empty(),
        inherits,
        inheritedValue,
        Optional.empty(),
        false);
  }

  private MemberForm.Submit submit() {
    return (name, value, current, done) -> {
      edits.add(value);
      done.accept(MemberForm.Submission.APPLIED);
    };
  }

  private ShapeDrawing drawing() {
    return new ShapeDrawing() {
      @Override
      public void redraw(ElementShapes.ShapeId id) {}

      @Override
      public void add(String member) {
        drawn.add(member);
      }

      @Override
      public String pickReason(ElementShapes.ShapeId id) {
        return null;
      }

      @Override
      public String addReason(String member) {
        return null;
      }

      @Override
      public void pickLevel(ElementShapes.LevelId id) {}

      @Override
      public String pickLevelReason(ElementShapes.LevelId id) {
        return null;
      }

      @Override
      public LevelCheck reachableLevels(ElementShapes.LevelId id) {
        return null;
      }

      @Override
      public void changeHeight(ElementShapes.ShapeId id) {}

      @Override
      public String changeHeightReason(ElementShapes.ShapeId id) {
        return null;
      }

      @Override
      public void addPoint(ElementShapes.ShapeId id) {}

      @Override
      public String addPointReason(ElementShapes.ShapeId id) {
        return null;
      }
    };
  }

  /// An element form with `member` and one more unset setting, so the picker lists both.
  private MemberForm element(Member member, MemberPresentation shown, ShapeDrawing drawing) {
    var created =
        new MemberForm(
            List.of(member, OTHER),
            List.of(),
            null,
            submit(),
            id -> form.get().runAction(id),
            candidate -> candidate == member ? shown : MemberPresentation.fallback(candidate),
            null,
            drawing);
    form.set(created);
    return created;
  }

  /// Opens the picker, selects `member`'s row and reports what the row says before it is chosen.
  private Row row(MemberForm created, Member member) {
    ((AbstractButton) find(created, "addSetting")).doClick();
    var search = (JTextField) find(created, "settingSearch");
    search.setText("Setting");
    @SuppressWarnings("unchecked")
    var list = (JList<Member>) find(created, "unsetSettings");
    var index = list.getModel().getSize();
    for (int i = 0; i < index; i++) {
      if (list.getModel().getElementAt(i) != member) continue;
      list.setSelectedIndex(i);
      var component =
          (JComponent)
              list.getCellRenderer().getListCellRendererComponent(list, member, i, true, false);
      return new Row(
          component.getAccessibleContext().getAccessibleName(),
          component.getToolTipText(),
          ((JTextComponent) find(created, "settingOutcome")).getText(),
          search);
    }
    throw new AssertionError("The picker does not list " + member.name());
  }

  private record Row(String name, String tooltip, String line, JTextField search) {
    void choose() {
      search.getActionMap().get("ENTER").actionPerformed(null);
    }
  }

  private void onEdt(Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      test.run();
    });
  }

  @Test
  void overridingAnInheritedValueWritesThatValue() throws Exception {
    onEdt(() -> {
      var member = unset("depth", MemberType.INTEGER, List.of());
      var inherited = new MemberValue.IntegerValue(7);
      var created =
          element(
              member,
              presentation(Optional.empty(), Optional.of("site"), Optional.of(inherited)),
              null);
      var row = row(created, member);
      assertTrue(row.name().contains("Override inherited value"), row.name());
      assertEquals(
          "Copies the inherited value into this element now. Later changes to its source (site) no longer apply here.",
          row.line());
      assertEquals(row.line(), row.tooltip());
      row.choose();
      assertEquals(List.of(Optional.of(inherited)), edits);
    });
  }

  @Test
  void openingAnEmptyFieldWritesNothing() throws Exception {
    onEdt(() -> {
      var member = unset("note", MemberType.SLOT, List.of());
      var created =
          element(member, presentation(Optional.empty(), Optional.empty(), Optional.empty()), null);
      var row = row(created, member);
      assertTrue(row.name().contains("Enter a value"), row.name());
      assertEquals("Opens an empty field. Nothing is written until you enter a value.", row.line());
      row.choose();
      assertEquals(List.of(), edits);
      assertNotNull(find(created, "field-note"));
    });
  }

  // Plant: an empty record as the starting value sends {} at once, which the engine refuses.
  @Test
  void addingPropertiesOpensAnEmptyFieldAndWritesNothing() throws Exception {
    onEdt(() -> {
      var member = unset("properties", MemberType.PROPERTIES, List.of());
      var created =
          element(member, presentation(Optional.empty(), Optional.empty(), Optional.empty()), null);
      var row = row(created, member);
      assertTrue(row.name().contains("Enter a value"), row.name());
      row.choose();
      assertEquals(List.of(), edits);
      assertNotNull(find(created, "field-properties"));
    });
  }

  // Plant: an unknown type listed as an ordinary text member lets a builder overwrite a value the
  // Inspector cannot read.
  @Test
  void anUnsupportedMemberIsShownReadOnlyAndNotOfferedToAdd() throws Exception {
    onEdt(() -> {
      var written =
          new Member.Written(
              new MemberValue.UnsupportedValue("red"),
              new org.assemblyengine.studio.serve.WorkspaceEdit.Range(
                  new org.assemblyengine.studio.serve.WorkspaceEdit.Position(1, 2),
                  new org.assemblyengine.studio.serve.WorkspaceEdit.Position(1, 7)));
      var shown =
          new Member(
              "tint", MemberType.UNSUPPORTED, false, List.of(), List.of(), Optional.of(written));
      var created =
          new MemberForm(
              List.of(shown, unset("hidden", MemberType.UNSUPPORTED, List.of())),
              List.of(),
              null,
              submit(),
              id -> form.get().runAction(id),
              MemberPresentation::fallback,
              null,
              null);
      form.set(created);
      var control = find(created, "field-tint");
      assertNotNull(control);
      assertTrue(!(control instanceof JTextField), "the value is shown, not edited");
      assertEquals(null, find(created, "field-hidden"));
      assertEquals(List.of(), edits);
    });
  }

  // Plant: dropping the UNSUPPORTED guard in scalarReset leaves a Remove button that submits a
  // removal of a value the Inspector cannot read.
  @Test
  void aWrittenMemberOfAnUnsupportedTypeHasNoRemoveButton() throws Exception {
    onEdt(() -> {
      var range =
          new org.assemblyengine.studio.serve.WorkspaceEdit.Range(
              new org.assemblyengine.studio.serve.WorkspaceEdit.Position(1, 2),
              new org.assemblyengine.studio.serve.WorkspaceEdit.Position(1, 7));
      var unsupported =
          new Member(
              "tint",
              MemberType.UNSUPPORTED,
              false,
              List.of(),
              List.of(),
              Optional.of(new Member.Written(new MemberValue.UnsupportedValue("red"), range)));
      var ordinary =
          new Member(
              "depth",
              MemberType.INTEGER,
              false,
              List.of(),
              List.of(),
              Optional.of(new Member.Written(new MemberValue.IntegerValue(3), range)));
      var withRemove = buttons(plainForm(ordinary));
      assertTrue(
          withRemove.stream().anyMatch(name -> name.contains("Remove")),
          "an optional written member offers Remove: " + withRemove);
      var without = buttons(plainForm(unsupported));
      assertTrue(without.stream().noneMatch(name -> name.contains("Remove")), without.toString());
      assertEquals(List.of(), edits);
    });
  }

  // Plant: dropping the UNSUPPORTED check in canAddSetting lists the member in the picker.
  @Test
  void anUnsetMemberOfAnUnsupportedTypeIsNotListedToAdd() throws Exception {
    onEdt(() -> {
      var hidden = unset("tint", MemberType.UNSUPPORTED, List.of());
      var created = plainForm(hidden);
      ((AbstractButton) find(created, "addSetting")).doClick();
      @SuppressWarnings("unchecked")
      var list = (JList<Member>) find(created, "unsetSettings");
      var listed = new ArrayList<Member>();
      for (int i = 0; i < list.getModel().getSize(); i++)
        listed.add(list.getModel().getElementAt(i));
      assertEquals(List.of(OTHER), listed);
    });
  }

  private MemberForm plainForm(Member member) {
    var created =
        new MemberForm(
            List.of(member, OTHER),
            List.of(),
            null,
            submit(),
            id -> form.get().runAction(id),
            MemberPresentation::fallback,
            null,
            null);
    form.set(created);
    return created;
  }

  private static List<String> buttons(Container root) {
    var names = new ArrayList<String>();
    for (var component : root.getComponents()) {
      if (component instanceof AbstractButton button)
        names.add(String.valueOf(button.getAccessibleContext().getAccessibleName()));
      if (component instanceof Container child) names.addAll(buttons(child));
    }
    return names;
  }

  @Test
  void addingWithAStartingValueWritesIt() throws Exception {
    onEdt(() -> {
      var member = unset("depth", MemberType.INTEGER, List.of());
      var start = new MemberValue.IntegerValue(2);
      var created =
          element(
              member, presentation(Optional.of(start), Optional.empty(), Optional.empty()), null);
      var row = row(created, member);
      assertTrue(row.name().contains("Add with starting value"), row.name());
      assertEquals(
          "Writes a starting value to this element now. You can change it afterward.", row.line());
      row.choose();
      assertEquals(List.of(Optional.of(start)), edits);
    });
  }

  @Test
  void startingADrawingHandsTheSettingToTheDrawingTool() throws Exception {
    onEdt(() -> {
      var member = unset("area", MemberType.BOX, List.of());
      var created =
          element(
              member,
              presentation(Optional.empty(), Optional.empty(), Optional.empty()),
              drawing());
      var row = row(created, member);
      assertTrue(row.name().contains("Draw it"), row.name());
      assertEquals(
          "Starts drawing on the view. Nothing is written until you finish a shape.", row.line());
      row.choose();
      assertEquals(List.of("area"), drawn);
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void aSiteDefaultThatIsAlreadyShownJustRevealsItsField() throws Exception {
    onEdt(() -> {
      var member = unset("depth", MemberType.INTEGER, List.of());
      var fallback = new MemberValue.IntegerValue(4);
      var created =
          MemberForm.siteSettings(
              List.of(member, OTHER),
              List.of(),
              null,
              submit(),
              id -> form.get().runAction(id),
              candidate ->
                  candidate == member
                      ? presentation(Optional.of(fallback), Optional.empty(), Optional.empty())
                      : MemberPresentation.fallback(candidate),
              Map.of("depth", new SettingValue(Optional.of(fallback), ValueSource.DEFAULT)),
              List.of(),
              null);
      form.set(created);
      assertEquals("Show field", created.settingChoice(member).label());
      assertEquals(
          "Shows the field with its default. Nothing is written.",
          created.settingChoice(member).description());
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void adoptionKeepsItsOwnControlWhileAddSettingListsOnlyProperties() throws Exception {
    onEdt(() -> {
      var adopt = unset("adopt", MemberType.CHOICE, List.of("in_place"));
      var properties = unset("properties", MemberType.PROPERTIES, List.of());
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
          };
      var created =
          MemberForm.elementSettings(
              List.of(adopt, properties),
              new MemberForm.References(List.of()),
              null,
              submit(),
              id -> form.get().runAction(id),
              MemberPresentation::fallback,
              new ElementShapes(),
              null,
              null,
              new MemberForm.ElementControls(
                  cells, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
              null);
      form.set(created);
      var adoptButton = (AbstractButton) find(created, "adoptSetting");
      assertEquals("Adopt matching blocks", adoptButton.getText());
      var addButton = (AbstractButton) find(created, "addSetting");
      assertEquals("Add setting", addButton.getText());
      addButton.doClick();
      var list = (JList<?>) find(created, "unsetSettings");
      assertEquals(1, list.getModel().getSize());
      assertEquals("properties", ((Member) list.getModel().getElementAt(0)).name());
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void adoptingMatchingBlocksWritesTheOnlyAdoptionValue() throws Exception {
    onEdt(() -> {
      var member = unset("adopt", MemberType.CHOICE, List.of("in_place"));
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
          };
      var created =
          MemberForm.elementSettings(
              List.of(member),
              new MemberForm.References(List.of()),
              null,
              submit(),
              id -> form.get().runAction(id),
              MemberPresentation::fallback,
              new ElementShapes(),
              null,
              null,
              new MemberForm.ElementControls(
                  cells, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
              null);
      form.set(created);
      var choice = created.settingChoice(member);
      assertEquals("Adopt matching blocks", choice.label());
      assertEquals(
          "Keeps matching blocks where they are and lets this element take ownership of them.",
          choice.description());
      assertEquals("Adopt matching blocks", created.actionName("inspector.adoptSetting"));
      created.runAction("inspector.adoptSetting");
      assertEquals(List.of(Optional.of(new MemberValue.TextValue("in_place"))), edits);
    });
  }

  @Test
  void aChoiceWhoseOutcomeChangedWhileTheListWasOpenIsRefusedWithAReason() throws Exception {
    onEdt(() -> {
      var chosen = new ArrayList<SettingChoice>();
      var current = new AtomicReference<SettingChoice>(new SettingChoice.OpenDraft(OTHER));
      var picker =
          new SettingPicker(
              List.of(OTHER),
              MemberPresentation::fallback,
              member -> current.get(),
              chosen::add,
              () -> {});
      picker.search.getActionMap().get("ENTER").actionPerformed(null);
      assertEquals(1, chosen.size());
      var override =
          new SettingChoice.OverrideInherited(OTHER, "site", new MemberValue.IntegerValue(1));
      current.set(override);
      picker.search.getActionMap().get("ENTER").actionPerformed(null);
      assertEquals(1, chosen.size(), "The changed outcome must not be chosen unseen");
      var line = ((JTextComponent) find(picker, "settingOutcome")).getText();
      assertTrue(line.startsWith("This setting changed while the list was open."), line);
      assertTrue(line.contains(override.description()), line);
      picker.search.getActionMap().get("ENTER").actionPerformed(null);
      assertEquals(List.of(override), chosen.subList(1, 2));
    });
  }

  private static Component find(Container root, String name) {
    for (var c : root.getComponents()) {
      if (name.equals(c.getName())) return c;
      if (c instanceof Container child) {
        var found = find(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
