package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.FieldHistory;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.Test;

final class MemberInputLifecycleTest {
  private record Request(
      MemberValue value, BooleanSupplier current, Consumer<MemberForm.Submission> finish) {}

  @Test
  void numberHistoryUsesTheControlSpellingThroughRestoreAndAcceptance() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var number = NumberField.ratio("Grade", " 2/6 ", "");
      var field = number.input();
      field.putClientProperty("studio.numberField", number);
      var actions = new ArrayList<String>();
      ValueControl.designUndo(field, () -> "", actions::add);
      var history = FieldHistory.at(field);
      assertEquals("2/6", field.getText());
      assertTrue(history.usesDesignHistory(false));

      field.setCaretPosition(field.getText().length());
      field.replaceSelection("0");
      var undo = field.getActionMap().get("edit.undo");
      undo.actionPerformed(new ActionEvent(field, 0, "edit.undo"));
      assertEquals("2/6", field.getText());
      assertTrue(actions.isEmpty());
      assertTrue(history.usesDesignHistory(false));
      assertFalse(history.usesDesignHistory(true));

      number.restore();
      assertTrue(history.usesDesignHistory(true));
      number.setRatio(" 6/9 ");
      assertEquals("6/9", field.getText());
      assertTrue(history.usesDesignHistory(false));
      assertTrue(history.usesDesignHistory(true));
      number.setUnset();
      assertEquals("", field.getText());
      assertTrue(history.usesDesignHistory(false));
      assertTrue(history.usesDesignHistory(true));
    });
  }

  @Test
  void aPendingExactEditAndItsRefusalFollowTheReplacementField() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var requests = new ArrayList<Request>();
      var actions = new ArrayList<String>();
      var member = written("slope", MemberType.NUMBER, new MemberValue.NumberValue("1/3"));
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) ->
                  requests.add(new Request(value.orElseThrow(), current, done)),
              actions::add);
      try {
        var changes = new AtomicInteger();
        form.onInputChanged(changes::incrementAndGet);
        var original = named(form, "field-slope", JTextField.class);
        original.setText("2/6");
        original.postActionEvent();
        var request = requests.getFirst();
        assertEquals(new MemberValue.NumberValue("2/6"), request.value());
        form.saveProgress("slope", EditSaveProgress.WAITING);

        form.pictures(MemberForm.SettingPictures.NONE);
        var replacement = named(form, "field-slope", JTextField.class);
        assertNotSame(original, replacement);
        assertEquals("2/6", replacement.getText());
        assertFalse(replacement.isEditable());
        var escape = original.getActionMap().get("restore");
        escape.actionPerformed(new ActionEvent(original, 0, ""));
        assertTrue(actions.isEmpty(), "Only the replacement can cancel this save");
        int priorChanges = changes.get();
        original.setText("3/6");
        original.postActionEvent();
        assertEquals(priorChanges, changes.get(), "Detached text is outside this form's edits");
        assertEquals(1, requests.size());
        assertTrue(request.current().getAsBoolean());
        replacement
            .getActionMap()
            .get("restore")
            .actionPerformed(new ActionEvent(replacement, 0, ""));
        assertEquals(List.of("design.cancel-save"), actions);

        request.finish().accept(new MemberForm.Submission(false, "The design changed."));
        form.saveProgress("slope", EditSaveProgress.DONE);
        assertTrue(replacement.isEditable());
        assertEquals("2/6", replacement.getText());
        var refusal = named(form, "refusal-slope", JTextComponent.class);
        assertTrue(refusal.isVisible());
        assertEquals("The design changed.", refusal.getText());
        var number = (NumberField) replacement.getParent();
        assertEquals("The design changed.", number.invalidMessage());
        assertTrue(
            replacement
                .getAccessibleContext()
                .getAccessibleDescription()
                .contains(refusal.getText()));
        replacement.postActionEvent();
        assertEquals(request.value(), requests.getLast().value());
        assertEquals(2, requests.size());
        requests.getLast().finish().accept(MemberForm.Submission.APPLIED);
        assertFalse(refusal.isVisible());
      } finally {
        form.dispose();
      }
    });
  }

  private record ViewportPick(Consumer<String> picked, Runnable cancelled, AtomicInteger closes) {}

  @Test
  void openingAddSettingRetiresTheViewportPickBeforeHidingItsRow() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var picks = new ArrayList<ViewportPick>();
      var edits = new ArrayList<MemberValue>();
      var actions = new ArrayList<String>();
      var faces =
          written("faces", MemberType.ELEMENTS, new MemberValue.ElementsValue(List.of("edge")));
      var extra =
          new Member("material", MemberType.SLOT, false, List.of(), List.of(), Optional.empty());
      var form =
          new MemberForm(
              List.of(faces, extra),
              List.of("edge", "wall"),
              null,
              (name, value, current, done) -> {
                edits.add(value.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              actions::add);
      try {
        form.onPickReference((picked, cancelled) -> {
          var addSetting = named(form, "addSetting", JButton.class);
          var request = new ViewportPick(picked, cancelled, new AtomicInteger());
          picks.add(request);
          return () -> {
            request.closes().incrementAndGet();
            picked.accept("wall");
            cancelled.run();
            if (request == picks.getFirst()) addSetting.doClick(0);
          };
        });
        var original = named(form, "field-faces", ReferenceList.class);
        original.runAction("inspector.pickReference");
        var first = picks.getFirst();
        form.runAction("inspector.addSetting");

        assertNull(find(form, "field-faces", ReferenceList.class));
        first.picked().accept("wall");
        first.cancelled().run();
        assertTrue(edits.isEmpty(), "The hidden reference row submitted an edit");
        assertEquals(1, first.closes().get());
        assertTrue(actions.isEmpty(), "Closing the pick dispatched a hidden row action");

        named(form, "closeSettingPicker", JButton.class).doClick(0);
        var replacement = named(form, "field-faces", ReferenceList.class);
        assertNotSame(original, replacement);
        replacement.runAction("inspector.pickReference");
        assertEquals(2, picks.size());
        first.picked().accept("wall");
        first.cancelled().run();
        assertTrue(edits.isEmpty());
        assertTrue(replacement.pickBanner().isVisible());

        var fresh = picks.getLast();
        fresh.picked().accept("wall");
        assertEquals(List.of(new MemberValue.ElementsValue(List.of("edge", "wall"))), edits);
        assertEquals(1, fresh.closes().get());
        assertEquals(1, first.closes().get());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void retargetingCannotArmARowHiddenByRegistrationClose() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var registrations = new AtomicInteger();
      var value = new MemberValue.TextValue("edge");
      var face = written("face", MemberType.ELEMENT, value);
      var boundary = written("boundary", MemberType.ELEMENT, value);
      var extra =
          new Member("material", MemberType.SLOT, false, List.of(), List.of(), Optional.empty());
      var form =
          new MemberForm(
              List.of(face, boundary, extra),
              List.of("edge", "wall"),
              null,
              (name, next, current, done) -> fail("The viewport did not deliver a selection"),
              id -> {});
      try {
        form.onPickReference((picked, cancelled) -> {
          registrations.incrementAndGet();
          return () -> {
            cancelled.run();
            form.runAction("inspector.addSetting");
          };
        });
        named(form, "field-face", ReferenceList.class).runAction("inspector.pickReference");
        named(form, "field-boundary", ReferenceList.class).runAction("inspector.pickReference");

        assertNull(find(form, "field-boundary", ReferenceList.class));
        named(form, "closeSettingPicker", JButton.class);
        assertEquals(1, registrations.get(), "The hidden row registered a pick");
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void onlyTheCurrentReferenceListReceivesViewportPicksAcrossRebuildAndDisposal() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var picks = new ArrayList<ViewportPick>();
      var edits = new ArrayList<MemberValue>();
      var member =
          written("faces", MemberType.ELEMENTS, new MemberValue.ElementsValue(List.of("edge")));
      var form =
          new MemberForm(
              List.of(member),
              List.of("edge", "wall"),
              null,
              (name, value, current, done) -> {
                edits.add(value.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> {});
      try {
        form.onPickReference((picked, cancelled) -> {
          var request = new ViewportPick(picked, cancelled, new AtomicInteger());
          picks.add(request);
          return () -> {
            request.closes().incrementAndGet();
            cancelled.run();
          };
        });
        var original = named(form, "field-faces", ReferenceList.class);
        original.runAction("inspector.pickReference");
        var first = picks.getFirst();
        form.pictures(MemberForm.SettingPictures.NONE);
        assertEquals(1, first.closes().get());

        var replacement = named(form, "field-faces", ReferenceList.class);
        assertNotSame(original, replacement);
        replacement.runAction("inspector.pickReference");
        var second = picks.getLast();
        first.picked().accept("wall");
        first.cancelled().run();
        original.setPicking(false);
        assertEquals(0, second.closes().get());
        assertTrue(replacement.pickBanner().isVisible());
        assertTrue(edits.isEmpty());

        second.picked().accept("wall");
        assertEquals(List.of(new MemberValue.ElementsValue(List.of("edge", "wall"))), edits);
        assertEquals(1, second.closes().get());
        named(form, "field-faces", ReferenceList.class).runAction("inspector.pickReference");
        var finalPick = picks.getLast();
        form.dispose();
        finalPick.picked().accept("edge");
        assertEquals(1, finalPick.closes().get());
        assertEquals(1, edits.size());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void saveFeedbackSitsDirectlyAboveItsSettingsRefusalThroughARelayout() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var requests = new ArrayList<Request>();
      var members =
          List.of(
              written("slope", MemberType.NUMBER, new MemberValue.NumberValue("1/3")),
              written("depth", MemberType.INTEGER, new MemberValue.IntegerValue(2)));
      var form =
          new MemberForm(
              members,
              List.of(),
              null,
              (name, value, current, done) ->
                  requests.add(new Request(value.orElseThrow(), current, done)),
              action -> {});
      try {
        var field = named(form, "field-slope", JTextField.class);
        field.setText("2/6");
        field.postActionEvent();
        assertEquals(1, requests.size());
        form.saveProgress("slope", EditSaveProgress.WAITING);
        assertSaveRowAboveRefusal(form, "slope");

        form.choiceRepair(new MemberForm.ChoiceRepair("finish", "Choose a finish.", choice -> {}));
        var saveRow = named(form, "inspectorSavingEdit", JTextComponent.class).getParent();
        assertSaveRowAboveRefusal(form, "slope");

        form.saveProgress("slope", EditSaveProgress.DONE);
        assertNull(saveRow.getParent(), "A finished save leaves no feedback row");
      } finally {
        form.dispose();
      }
    });
  }

  private static void assertSaveRowAboveRefusal(MemberForm form, String member) {
    var status = named(form, "inspectorSavingEdit", JTextComponent.class);
    var saveRow = status.getParent();
    var refusalRow = named(form, "refusal-" + member, JTextComponent.class).getParent();
    var parent = refusalRow.getParent();
    assertNotNull(parent);
    assertEquals(parent, saveRow.getParent(), "The save row shares the refusal's parent");
    assertEquals(
        parent.getComponentZOrder(refusalRow) - 1,
        parent.getComponentZOrder(saveRow),
        "The save row sits directly before the refusal");
  }

  private static Member written(String name, MemberType type, MemberValue value) {
    return new Member(
        name, type, false, List.of(), List.of(), Optional.of(EarthworkFixture.written(value)));
  }

  private static <T extends Component> T named(Component root, String name, Class<T> type) {
    var component = find(root, name, type);
    assertNotNull(component, name);
    return component;
  }

  private static <T extends Component> T find(Component root, String name, Class<T> type) {
    if (name.equals(root.getName()) && type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
