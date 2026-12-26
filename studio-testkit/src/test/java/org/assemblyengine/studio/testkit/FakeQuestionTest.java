package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JPanel;
import javax.swing.JTextField;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.junit.jupiter.api.Test;

class FakeQuestionTest {
  @Test
  void aTestReadsTheTitleAndTheRefusalAndConfirmsOnceItCan() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var name = context.controls().text("Name", "");
      var confirmed = new AtomicInteger();
      var question = question("Copy the style", name, confirmed);
      context.ask(question);

      var open = context.openQuestion().orElseThrow();
      assertEquals("Copy the style", open.title());
      assertEquals(Optional.of("Enter a name."), open.refusal().get());
      assertEquals(List.of("question Copy the style"), context.outstandingRegistrations());

      var refused = assertThrows(AssertionError.class, context::confirmQuestion);
      assertTrue(refused.getMessage().contains("Enter a name."), refused.getMessage());
      assertSame(question, context.openQuestion().orElseThrow(), "it stays open");
      assertEquals(0, confirmed.get());

      ((JTextField) name.component()).setText("house");
      assertEquals("house", name.value());
      context.confirmQuestion();
      assertEquals(1, confirmed.get());
      assertTrue(context.openQuestion().isEmpty());
      assertTrue(context.outstandingRegistrations().isEmpty());
      assertThrows(AssertionError.class, context::confirmQuestion, "nothing is open");
      assertThrows(AssertionError.class, context::cancelQuestion, "nothing is open");
      context.close();
      return null;
    });
  }

  @Test
  void cancelingClosingAndAskingAgainRunNothing() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var confirmed = new AtomicInteger();

      context.ask(free("First", confirmed));
      context.cancelQuestion();
      assertTrue(context.openQuestion().isEmpty());

      var handle = context.ask(free("Second", confirmed));
      handle.close();
      assertTrue(context.openQuestion().isEmpty());
      handle.close();

      var older = context.ask(free("Third", confirmed));
      context.ask(free("Fourth", confirmed));
      assertEquals("Fourth", context.openQuestion().orElseThrow().title());
      assertEquals(List.of("question Fourth"), context.outstandingRegistrations());
      older.close();
      assertEquals("Fourth", context.openQuestion().orElseThrow().title(), "it was replaced");

      context.close();
      assertTrue(context.outstandingRegistrations().isEmpty());
      assertThrows(IllegalStateException.class, context::openQuestion);
      assertThrows(IllegalStateException.class, () -> context.ask(free("Fifth", confirmed)));
      assertEquals(0, confirmed.get());
      return null;
    });
  }

  // The question goes before the callback, so a module can ask the next one from it.
  @Test
  void confirmingCanAskTheNextQuestion() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var heard = new ArrayList<String>();
      context.ask(
          new Contributions.Question(
              "First",
              new JPanel(),
              "Go on",
              Optional::empty,
              () -> {
                heard.add("first");
                context.ask(free("Second", new AtomicInteger()));
              }));
      context.confirmQuestion();
      assertEquals(List.of("first"), heard);
      assertEquals("Second", context.openQuestion().orElseThrow().title());
      context.close();
      return null;
    });
  }

  @Test
  void theTextFieldCommitsWhatIsTypedOnceAndKeepsTheReasonsItIsGiven() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var field = context.controls().text("Name", "one\ntwo");
      var input = (JTextField) field.component();
      var committed = new ArrayList<String>();
      field.onCommit(committed::add);
      assertEquals("one two", field.value());
      assertEquals("Name", input.getAccessibleContext().getAccessibleName());

      input.postActionEvent();
      assertEquals(List.of(), committed, "nothing changed");
      input.setText("house");
      input.postActionEvent();
      input.postActionEvent();
      assertEquals(List.of("house"), committed);

      field.setInvalidMessage("That name is taken.");
      assertEquals("That name is taken.", field.invalidMessage());
      input.postActionEvent();
      assertEquals(List.of("house", "house"), committed, "a refused name can be tried again");
      assertEquals(null, field.invalidMessage());

      field.setValue("barn");
      assertEquals("barn", field.value());
      input.postActionEvent();
      assertEquals(2, committed.size(), "a set value is not committed");

      field.setDisabledReason("Select a structure.");
      assertFalse(input.isEnabled());
      assertEquals("Select a structure.", field.disabledReason());
      input.setText("shed");
      input.postActionEvent();
      assertEquals(2, committed.size());
      context.close();
      assertThrows(IllegalStateException.class, field::value);
      return null;
    });
  }

  private static Contributions.Question question(
      String title, Controls.TextField name, AtomicInteger confirmed) {
    return new Contributions.Question(
        title,
        name.component(),
        "Copy style",
        () -> name.value().isBlank() ? Optional.of("Enter a name.") : Optional.empty(),
        confirmed::incrementAndGet);
  }

  private static Contributions.Question free(String title, AtomicInteger confirmed) {
    return new Contributions.Question(
        title, new JPanel(), "Go on", Optional::empty, confirmed::incrementAndGet);
  }
}
