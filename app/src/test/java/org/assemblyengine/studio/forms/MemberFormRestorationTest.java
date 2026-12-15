package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.ContainerOrderFocusTraversalPolicy;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class MemberFormRestorationTest {
  private static final String SLOPE = "field-slope";
  private static final String REFUSAL = "The design changed during the save.";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aBusyTextFieldCanSaveItsDraftAfterTheEarlierSaveFinishes(boolean blur) throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var form =
          form(
              List.of(dataFile("first", "one.txt"), dataFile("second", "two.txt")),
              focus::transfer,
              null,
              recordSaves(saves));
      focus.afterCheck = form::dispose;
      var first = named(form, "field-first", JTextField.class);
      var second = named(form, "field-second", JTextField.class);
      focus.transfer(first);
      first.setText("new-one.txt");
      focus.transfer(second);
      assertSave(saves.getFirst(), "first", new MemberValue.TextValue("new-one.txt"));

      second.setText("new-two.txt");
      focus.press(second, KeyEvent.VK_ENTER, '\n');
      assertEquals(1, saves.size());
      saves.getFirst().finish().accept(MemberForm.Submission.APPLIED);
      assertEquals("new-two.txt", second.getText());
      assertSame(second, focus.getFocusOwner());
      assertEquals(1, saves.size());

      if (blur) focus.transfer(first);
      else focus.press(second, KeyEvent.VK_ENTER, '\n');
      assertEquals(2, saves.size());
      assertSave(saves.getLast(), "second", new MemberValue.TextValue("new-two.txt"));
      saves.getLast().finish().accept(MemberForm.Submission.APPLIED);
      assertFalse(escapeAction(second).isEnabled());
    });
  }

  @Test
  void escapeCancelsAPrintAndStillRevertsTheUnacceptedText() throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var actions = new ArrayList<String>();
      var form =
          new MemberForm(
              List.of(dataFile("source", "first.txt")),
              List.of(),
              null,
              recordSaves(saves),
              actions::add);
      focus.afterCheck = form::dispose;
      var field = named(form, "field-source", JTextField.class);
      focus.transfer(field);
      field.setText("submitted.txt");
      focus.press(field, KeyEvent.VK_ENTER, '\n');
      form.saveProgress("source", EditSaveProgress.PREPARING);
      focus.press(field, KeyEvent.VK_ESCAPE, (char) 27);
      assertEquals(List.of("design.cancel-save"), actions);
      assertEquals("submitted.txt", field.getText());

      form.saveProgress("source", EditSaveProgress.DONE);
      saves.getFirst().finish().accept(MemberForm.Submission.NOT_APPLIED);
      assertTrue(escapeAction(field).isEnabled());
      focus.press(field, KeyEvent.VK_ESCAPE, (char) 27);
      assertEquals("first.txt", field.getText());
      assertEquals(1, saves.size());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void settlingATextSaveKeepsTheNewerDraftAndSelection(boolean applied) throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var form =
          form(List.of(dataFile("source", "first.txt")), focus::transfer, null, recordSaves(saves));
      focus.afterCheck = form::dispose;
      var field = named(form, "field-source", JTextField.class);
      focus.transfer(field);
      field.setText("submitted.txt");
      focus.press(field, KeyEvent.VK_ENTER, '\n');
      var save = saves.getFirst();
      assertSave(save, "source", new MemberValue.TextValue("submitted.txt"));
      field.setText("newer.txt");
      field.setCaretPosition(6);
      field.moveCaretPosition(2);
      focus.press(field, KeyEvent.VK_ENTER, '\n');
      assertEquals(1, saves.size());
      assertFalse(save.current().getAsBoolean());

      save.finish()
          .accept(
              applied ? MemberForm.Submission.APPLIED : new MemberForm.Submission(false, REFUSAL));
      assertSame(field, focus.getFocusOwner());
      assertEquals("newer.txt", field.getText());
      assertEquals(6, field.getCaret().getMark());
      assertEquals(2, field.getCaret().getDot());
      assertFalse(named(form, "refusal-source", JTextComponent.class).isVisible());
      assertTrue(escapeAction(field).isEnabled());
      focus.press(field, KeyEvent.VK_ESCAPE, (char) 27);
      assertEquals(applied ? "submitted.txt" : "first.txt", field.getText());
      assertFalse(escapeAction(field).isEnabled());
      assertEquals(1, saves.size());
    });
  }

  @Test
  void writingADefaultedTextSettingKeepsTheNewerDraftAcrossRelayout() throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var member =
          new Member("source", MemberType.DATA_FILE, false, List.of(), List.of(), Optional.empty());
      var fallback =
          new WorkspaceClient.SettingValue(
              Optional.of(new MemberValue.TextValue("site.txt")),
              WorkspaceClient.ValueSource.DEFAULT);
      var form =
          MemberForm.siteSettings(
              List.of(member),
              List.of(),
              null,
              recordSaves(saves),
              id -> fail("Unexpected action " + id),
              MemberPresentation::fallback,
              Map.of("source", fallback),
              List.of(),
              null);
      focus.afterCheck = form::dispose;
      var field = named(form, "field-source", JTextField.class);
      focus.transfer(field);
      field.setText("submitted.txt");
      focus.press(field, KeyEvent.VK_ENTER, '\n');
      assertSave(saves.getFirst(), "source", new MemberValue.TextValue("submitted.txt"));
      field.setText("newer.txt");
      field.setCaretPosition(6);
      field.moveCaretPosition(2);
      saves.getFirst().finish().accept(MemberForm.Submission.APPLIED);

      var replacement = named(form, "field-source", JTextField.class);
      assertNotSame(field, replacement);
      assertEquals("newer.txt", replacement.getText());
      assertEquals(6, replacement.getCaret().getMark());
      assertEquals(2, replacement.getCaret().getDot());
      focus.press(replacement, KeyEvent.VK_ESCAPE, (char) 27);
      assertEquals("submitted.txt", replacement.getText());
      assertEquals(1, saves.size());
    });
  }

  @Test
  void returnRetriesTheSameDraftAfterTabStartsAnEarlierSave() throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var form =
          form(
              List.of(integer("width", 1), integer("depth", 2)),
              focus::transfer,
              null,
              recordSaves(saves));
      form.setFocusCycleRoot(true);
      form.setFocusTraversalPolicy(headlessTraversal());
      var host = new JPanel();
      // Realize the controls for Swing traversal without exposing an on-screen location.
      host.setVisible(false);
      host.add(form);
      host.addNotify();
      focus.afterCheck =
          () -> {
            form.dispose();
            host.removeNotify();
          };

      var width = named(form, "field-width", JTextField.class);
      var depth = named(form, "field-depth", JTextField.class);
      focus.transfer(width);
      focus.typeOver(width, '3');
      focus.tab(width);
      assertSame(depth, focus.getFocusOwner());
      assertSave(saves.getFirst(), "width", new MemberValue.IntegerValue(3));
      assertFalse(width.isEditable());

      focus.typeOver(depth, '4');
      focus.press(depth, KeyEvent.VK_ENTER, '\n');
      assertEquals(1, saves.size());
      assertEquals("4", depth.getText());
      assertTrue(depth.isEditable());
      saves.getFirst().finish().accept(MemberForm.Submission.APPLIED);

      focus.afterHandoff =
          () -> {
            assertSame(depth, focus.getFocusOwner());
            assertEquals("4", depth.getText());
            assertEquals(1, saves.size(), "Completing the first save must not submit the draft");
            focus.press(depth, KeyEvent.VK_ENTER, '\n');
            assertEquals(2, saves.size());
            var retry = saves.getLast();
            assertSave(retry, "depth", new MemberValue.IntegerValue(4));
            focus.press(depth, KeyEvent.VK_ENTER, '\n');
            assertEquals(2, saves.size(), "Return during an admitted save must not submit twice");
            retry.finish().accept(MemberForm.Submission.APPLIED);
            focus.press(depth, KeyEvent.VK_ENTER, '\n');
            assertEquals(2, saves.size(), "Return after acceptance must not submit twice");
          };
    });
  }

  @Test
  void completingABoxSaveRestoresAnotherFieldsDraftAndCaret() throws Exception {
    onEdt(focus -> {
      var saves = new ArrayList<Save>();
      var area = written("area", MemberType.BOX, EarthworkFixture.box(0, 0, 0, 6, 6, 6));
      var form =
          form(List.of(area, integer("depth", 2)), focus::transfer, null, recordSaves(saves));
      focus.afterCheck = form::dispose;
      var coordinate = named(form, "Area Min X", JTextField.class);
      var depth = named(form, "field-depth", JTextField.class);
      focus.transfer(coordinate);
      focus.typeOver(coordinate, '1');
      focus.press(coordinate, KeyEvent.VK_ENTER, '\n');
      assertEquals(1, saves.size());
      assertSave(
          saves.getFirst(),
          "area",
          new MemberValue.BoxValue(new Span(new Point(1, 0, 0), new Point(6, 6, 6))));

      focus.transfer(depth);
      focus.typeOver(depth, '4');
      depth.setCaretPosition(1);
      depth.moveCaretPosition(0);
      saves.getFirst().finish().accept(MemberForm.Submission.APPLIED);

      var restored = named(form, "field-depth", JTextField.class);
      assertNotSame(depth, restored);
      assertEquals("1", named(form, "Area Min X", JTextField.class).getText());
      focus.afterGrant =
          target -> {
            if (target == restored) restored.selectAll();
          };
      focus.afterHandoff =
          () -> {
            assertSame(restored, focus.getFocusOwner());
            assertEquals("4", restored.getText());
            assertEquals(1, restored.getCaret().getMark());
            assertEquals(0, restored.getCaret().getDot());
            assertEquals(1, saves.size(), "Restoring a focused draft must not submit it");
            focus.press(restored, KeyEvent.VK_ENTER, '\n');
            assertEquals(2, saves.size());
            assertSave(saves.getLast(), "depth", new MemberValue.IntegerValue(4));
            saves.getLast().finish().accept(MemberForm.Submission.APPLIED);
          };
    });
  }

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

  private static Member integer(String name, long value) {
    return written(name, MemberType.INTEGER, new MemberValue.IntegerValue(value));
  }

  private static Member dataFile(String name, String path) {
    return written(name, MemberType.DATA_FILE, new MemberValue.TextValue(path));
  }

  private static Action escapeAction(JTextField field) {
    var key = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
    return field.getActionMap().get(field.getInputMap().get(key));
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
    return form(List.of(member), focus::grant, previous, submit);
  }

  private static MemberForm form(
      List<Member> members,
      Consumer<JComponent> requestFocus,
      MemberForm previous,
      MemberForm.Submit submit) {
    return MemberForm.elementSettings(
        members,
        new MemberForm.References(List.of()),
        null,
        submit,
        id -> {},
        MemberPresentation::fallback,
        null,
        null,
        requestFocus,
        new MemberForm.ElementControls(
            null, null, null, null, null, null, null, MemberForm.EditAvailability.ALL),
        previous);
  }

  private record Save(
      String member,
      MemberValue value,
      BooleanSupplier current,
      Consumer<MemberForm.Submission> finish) {}

  private static MemberForm.Submit recordSaves(List<Save> saves) {
    return (member, value, current, finish) ->
        saves.add(new Save(member, value.orElseThrow(), current, finish));
  }

  private static void assertSave(Save save, String member, MemberValue value) {
    assertEquals(member, save.member());
    assertEquals(value, save.value());
    assertTrue(save.current().getAsBoolean());
  }

  private static ContainerOrderFocusTraversalPolicy headlessTraversal() {
    var eligibility =
        new LayoutFocusTraversalPolicy() {
          @Override
          public boolean accept(Component component) {
            return super.accept(component);
          }
        };
    // Use Swing's component eligibility with tree order, which needs no window layout.
    return new ContainerOrderFocusTraversalPolicy() {
      @Override
      protected boolean accept(Component component) {
        return eligibility.accept(component);
      }
    };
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
      grant(next, true);
    }

    void transfer(JComponent next) {
      grant(next, false);
    }

    private void grant(JComponent next, boolean temporaryLoss) {
      var previous = getFocusOwner();
      setGlobalFocusOwner(next);
      if (previous != null)
        for (var listener : previous.getFocusListeners())
          listener.focusLost(new FocusEvent(previous, FocusEvent.FOCUS_LOST, temporaryLoss, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, previous));
      afterGrant.accept(next);
    }

    void typeOver(JTextField field, char character) {
      field.selectAll();
      redispatchEvent(
          field, new KeyEvent(field, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, character));
    }

    void press(Component field, int code, char character) {
      for (int event : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED))
        redispatchEvent(field, new KeyEvent(field, event, 0, 0, code, character));
    }

    void tab(Component field) {
      processKeyEvent(
          field, new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_TAB, '\t'));
      var next = getFocusOwner();
      processKeyEvent(
          next, new KeyEvent(next, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, '\t'));
      processKeyEvent(next, new KeyEvent(next, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_TAB, '\t'));
    }

    @Override
    public void focusNextComponent(Component from) {
      var root = from.getFocusCycleRootAncestor();
      transfer((JComponent) root.getFocusTraversalPolicy().getComponentAfter(root, from));
    }
  }
}
