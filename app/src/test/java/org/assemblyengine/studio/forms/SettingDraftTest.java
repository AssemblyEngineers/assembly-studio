package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The four endings of a draft: saved, canceled, superseded and element gone.
class SettingDraftTest {
  private static final MemberValue.IntegerValue NINE = new MemberValue.IntegerValue(9);
  private static final Member OTHER =
      new Member("other", MemberType.INTEGER, false, List.of(), List.of(), Optional.empty());

  private final List<Optional<MemberValue>> edits = new ArrayList<>();
  private final AtomicReference<MemberForm> current = new AtomicReference<>();
  private final AtomicReference<JComponent> focus = new AtomicReference<>();

  private static Member note(Optional<Member.Written> written) {
    return new Member("note", MemberType.SLOT, false, List.of(), List.of(), written);
  }

  private MemberForm open(List<Member> members, MemberForm previous) {
    var form =
        MemberForm.elementSettings(
            members,
            new MemberForm.References(List.of()),
            null,
            (name, value, inputCurrent, done) -> {
              edits.add(value);
              done.accept(MemberForm.Submission.APPLIED);
            },
            id -> current.get().runAction(id),
            MemberPresentation::fallback,
            new ElementShapes(),
            null,
            focus::set,
            new MemberForm.ElementControls(
                null, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
            previous);
    current.set(form);
    return form;
  }

  /// Opens the empty `note` field through the picker, as a person would.
  private MemberForm openDraft() {
    var form = open(List.of(note(Optional.empty()), OTHER), null);
    ((AbstractButton) find(form, "addSetting")).doClick();
    var search = (JTextField) find(form, "settingSearch");
    search.setText("Note");
    @SuppressWarnings("unchecked")
    var list = (JList<Member>) find(form, "unsetSettings");
    list.setSelectedIndex(0);
    search.getActionMap().get("ENTER").actionPerformed(null);
    assertNotNull(find(form, "field-note"));
    return form;
  }

  private void onEdt(Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      test.run();
    });
  }

  @Test
  void savingTheValueEndsTheDraftAndTheFieldKeepsItsText() throws Exception {
    onEdt(() -> {
      var form = openDraft();
      var field = (JTextField) find(form, "field-note");
      field.setText("north");
      field.postActionEvent();
      assertEquals(List.of(Optional.of(new MemberValue.TextValue("north"))), edits);
      assertEquals("north", ((JTextField) find(form, "field-note")).getText());
    });
  }

  @Test
  void cancelingClosesTheFieldWritesNothingAndReturnsFocusToAddSetting() throws Exception {
    onEdt(() -> {
      var form = openDraft();
      ((AbstractButton) find(form, "remove-note--1")).doClick();
      assertNull(find(form, "field-note"));
      assertEquals(List.of(), edits);
      assertSame(find(form, "addSetting"), focus.get());
    });
  }

  @Test
  void aNewerReadThatWritesTheSettingSupersedesTheDraftAndSaysSo() throws Exception {
    onEdt(() -> {
      var form = openDraft();
      var written = new Member.Written(new MemberValue.TextValue("east"), null);
      var next = open(List.of(note(Optional.of(written)), OTHER), form);
      assertEquals("east", ((JTextField) find(next, "field-note")).getText());
      assertEquals(
          "The design changed. Studio closed the unsaved Note field.",
          ((JLabel) find(next, "settingHelp")).getText().replaceAll("<[^>]+>", ""));
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void aReadThatStillLeavesTheSettingUnsetKeepsTheOpenDraft() throws Exception {
    onEdt(() -> {
      var form = openDraft();
      var next = open(List.of(note(Optional.empty()), OTHER), form);
      assertNotNull(find(next, "field-note"));
      assertEquals(" ", ((JLabel) find(next, "settingHelp")).getText());
    });
  }

  @Test
  void aReadThatNoLongerDeclaresTheSettingDropsTheDraftWithoutAMessage() throws Exception {
    onEdt(() -> {
      var form = openDraft();
      var next = open(List.of(OTHER), form);
      assertNull(find(next, "field-note"));
      assertEquals(" ", ((JLabel) find(next, "settingHelp")).getText());
      assertEquals(List.of(), edits);
    });
  }

  @Test
  void escapeInThePickerClosesItAndReturnsFocusToAddSetting() throws Exception {
    onEdt(() -> {
      var form = open(List.of(note(Optional.empty()), OTHER), null);
      ((AbstractButton) find(form, "addSetting")).doClick();
      var search = (JTextField) find(form, "settingSearch");
      assertSame(search, focus.get());
      search.getActionMap().get("ESCAPE").actionPerformed(null);
      assertNull(find(form, "settingSearch"));
      assertSame(find(form, "addSetting"), focus.get());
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
