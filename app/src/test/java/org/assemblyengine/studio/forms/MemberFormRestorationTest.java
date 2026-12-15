package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class MemberFormRestorationTest {
  private static final String SLOPE = "field-slope";
  private static final String REFUSAL = "The design changed during the save.";

  @Test
  void unchangedWrittenValueKeepsTheExactDraftRefusalAndSelection() throws Exception {
    onEdt(focus -> {
      var member = slope("1/3");
      var first =
          form(
              member,
              focus,
              null,
              (name, value, current, done) ->
                  done.accept(new MemberForm.Submission(false, REFUSAL)));
      try {
        var field = editSlope(first, focus, "2/6");
        field.postActionEvent();
        var replacement = form(slope("1/3"), focus, first);
        focus.afterCheck = replacement::dispose;
        var restored = named(replacement, SLOPE, JTextField.class);
        focus.afterGrant =
            target -> {
              if (target == restored) restored.selectAll();
            };
        focus.afterHandoff =
            () -> {
              assertSame(restored, focus.getFocusOwner());
              assertEquals("2/6", restored.getText());
              assertEquals(3, restored.getCaret().getMark());
              assertEquals(1, restored.getCaret().getDot());
              assertRefusal(replacement, restored);
            };
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void changedWrittenValueKeepsFocusWithoutTheOldDraftOrSelection() throws Exception {
    onEdt(focus -> {
      var first = form(slope("1/3"), focus, null);
      try {
        editSlope(first, focus, "2/6");
        var replacement = form(slope("12/25"), focus, first);
        focus.afterCheck = replacement::dispose;
        var field = named(replacement, SLOPE, JTextField.class);
        assertEquals("12/25", field.getText());
        assertNull(field.getSelectedText());
        assertFalse(named(replacement, "refusal-slope", JTextComponent.class).isVisible());
        focus.afterHandoff = () -> assertSame(field, focus.getFocusOwner());
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void changingTheDeclarationDiscardsTheDraftEvenWhenTheWrittenValueMatches() throws Exception {
    onEdt(focus -> {
      var required = slope("1/3");
      var first = form(required, focus, null);
      try {
        editSlope(first, focus, "2/6");
        var optional =
            new Member(
                required.name(), required.type(), false, List.of(), List.of(), required.written());
        var replacement = form(optional, focus, first);
        focus.afterCheck = replacement::dispose;
        assertEquals("1/3", named(replacement, SLOPE, JTextField.class).getText());
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void aSameNamedControlAtAnotherAddressDoesNotReceiveFocusOrText() throws Exception {
    onEdt(focus -> {
      var first = form(rowsWithSlope(4), focus, null);
      try {
        var original = named(first, "field-rows-0-slope", JTextField.class);
        focus.grant(original);
        original.setText("2/6");
        var other = written("rows-0-slope", MemberType.NUMBER, new MemberValue.NumberValue("5/8"));
        var replacement = form(other, focus, first);
        focus.afterCheck = replacement::dispose;
        assertEquals("5/8", named(replacement, original.getName(), JTextField.class).getText());
        focus.afterHandoff = () -> assertSame(original, focus.getFocusOwner());
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void aConcurrentEditToTheRecordInvalidatesItsPositionalDraft() throws Exception {
    onEdt(focus -> {
      var first = form(rowsWithSlope(4), focus, null);
      try {
        var field = named(first, "field-rows-0-slope", JTextField.class);
        focus.grant(field);
        field.setText("2/6");
        var replacement = form(rowsWithSlope(5), focus, first);
        focus.afterCheck = replacement::dispose;
        assertEquals("1/3", named(replacement, field.getName(), JTextField.class).getText());
        assertEquals("5", named(replacement, "field-rows-0-depth", JTextField.class).getText());
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void aRefusalThatArrivesAfterNewTypingDoesNotFollowTheNewDraft() throws Exception {
    onEdt(focus -> {
      var finish = new AtomicReference<Consumer<MemberForm.Submission>>();
      var stillCurrent = new AtomicReference<BooleanSupplier>();
      var first =
          form(
              slope("1/3"),
              focus,
              null,
              (name, value, current, done) -> {
                stillCurrent.set(current);
                finish.set(done);
              });
      try {
        var field = editSlope(first, focus, "2/6");
        field.postActionEvent();
        assertTrue(stillCurrent.get().getAsBoolean());
        field.setText("3/7");
        assertFalse(stillCurrent.get().getAsBoolean());
        finish.get().accept(new MemberForm.Submission(false, REFUSAL));
        var replacement = form(slope("1/3"), focus, first);
        try {
          var restored = named(replacement, SLOPE, JTextField.class);
          assertEquals("3/7", restored.getText());
          assertFalse(named(replacement, "refusal-slope", JTextComponent.class).isVisible());
        } finally {
          replacement.dispose();
        }
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void aVisibleTextRefusalBelongsToTheRejectedSpelling() throws Exception {
    onEdt(focus -> {
      var file = written("source", MemberType.DATA_FILE, new MemberValue.TextValue("first.txt"));
      var first =
          form(
              file,
              focus,
              null,
              (name, value, current, done) ->
                  done.accept(new MemberForm.Submission(false, REFUSAL)));
      try {
        var field = named(first, "field-source", JTextField.class);
        focus.grant(field);
        field.setText("refused.txt");
        field.postActionEvent();
        assertTrue(named(first, "refusal-source", JTextComponent.class).isVisible());
        field.setText("next.txt");

        var replacement = form(file, focus, first);
        focus.afterCheck = replacement::dispose;
        assertEquals("next.txt", named(replacement, field.getName(), JTextField.class).getText());
        assertFalse(named(replacement, "refusal-source", JTextComponent.class).isVisible());
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void requestingFocusAfterLayoutRespectsAControlThatGainedFocusInTheMeantime() throws Exception {
    onEdt(focus -> {
      var first = form(slope("1/3"), focus, null);
      try {
        editSlope(first, focus, "2/6");
        var replacement = form(slope("1/3"), focus, first);
        var elsewhere = new JButton("Elsewhere");
        focus.grant(elsewhere);
        focus.afterHandoff = () -> assertSame(elsewhere, focus.getFocusOwner());
        focus.afterCheck = replacement::dispose;
      } finally {
        first.dispose();
      }
    });
  }

  @Test
  void deferredCaretRestoreStopsWhenTheFieldLosesFocus() throws Exception {
    onEdt(focus -> {
      var first = form(slope("1/3"), focus, null);
      try {
        editSlope(first, focus, "2/6");
        var replacement = form(slope("1/3"), focus, first);
        focus.afterCheck = replacement::dispose;
        var restored = named(replacement, SLOPE, JTextField.class);
        var elsewhere = new JButton("Elsewhere");
        focus.afterGrant =
            target -> {
              if (target != restored) return;
              restored.setCaretPosition(0);
              focus.grant(elsewhere);
            };
        focus.afterHandoff =
            () -> {
              assertSame(elsewhere, focus.getFocusOwner());
              assertFalse(restored.getCaret().getMark() == 3 && restored.getCaret().getDot() == 1);
            };
      } finally {
        first.dispose();
      }
    });
  }

  private static void assertRefusal(MemberForm form, JTextField field) {
    var refusal = named(form, "refusal-slope", JTextComponent.class);
    assertTrue(refusal.isVisible());
    assertEquals(REFUSAL, refusal.getText());
    assertTrue(field.getAccessibleContext().getAccessibleDescription().contains(REFUSAL));
  }

  private static JTextField editSlope(MemberForm form, TestFocus focus, String spelling) {
    var field = named(form, SLOPE, JTextField.class);
    focus.grant(field);
    field.setText(spelling);
    field.setCaretPosition(spelling.length());
    field.moveCaretPosition(1);
    return field;
  }

  private static Member slope(String spelling) {
    return written("slope", MemberType.NUMBER, new MemberValue.NumberValue(spelling));
  }

  private static Member written(String name, MemberType type, MemberValue value) {
    return new Member(
        name, type, true, List.of(), List.of(), Optional.of(EarthworkFixture.written(value)));
  }

  private static Member rowsWithSlope(int depth) {
    var value =
        new MemberValue.RecordsValue(
            List.of(
                Map.of(
                    "slope", new MemberValue.NumberValue("1/3"),
                    "depth", new MemberValue.IntegerValue(depth))));
    return new Member(
        "rows",
        MemberType.RECORDS,
        true,
        List.of(),
        List.of(
            new Member.Field("slope", MemberType.NUMBER, true, List.of()),
            new Member.Field("depth", MemberType.INTEGER, true, List.of())),
        Optional.of(EarthworkFixture.written(value)));
  }

  private static MemberForm form(Member member, TestFocus focus, MemberForm previous) {
    return form(member, focus, previous, (name, value, current, done) -> fail("Unexpected save"));
  }

  private static MemberForm form(
      Member member, TestFocus focus, MemberForm previous, MemberForm.Submit submit) {
    return MemberForm.elementSettings(
        List.of(member),
        new MemberForm.References(List.of()),
        null,
        submit,
        id -> {},
        MemberPresentation::fallback,
        null,
        null,
        focus::grant,
        new MemberForm.ElementControls(
            null, null, null, null, null, null, null, MemberForm.EditAvailability.ALL),
        previous);
  }

  private static <T extends Component> T named(Container root, String name, Class<T> type) {
    var found = find(root, name, type);
    assertNotNull(found, name);
    return found;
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

  private static void onEdt(Consumer<TestFocus> test) throws Exception {
    var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new TestFocus();
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(focus));
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        test.accept(focus);
      });
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> focus.afterHandoff.run());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        try {
          focus.afterCheck.run();
        } finally {
          KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
        }
      });
    }
  }

  private static final class TestFocus extends DefaultKeyboardFocusManager {
    private Runnable afterHandoff = () -> {};
    private Runnable afterCheck = () -> {};
    private Consumer<JComponent> afterGrant = target -> {};

    void grant(JComponent next) {
      var previous = getFocusOwner();
      setGlobalFocusOwner(next);
      if (previous != null)
        for (var listener : previous.getFocusListeners())
          listener.focusLost(new FocusEvent(previous, FocusEvent.FOCUS_LOST, true, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, previous));
      afterGrant.accept(next);
    }
  }
}
