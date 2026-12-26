package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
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
  void theRefusalIsAskedOnceAskHasReturnedAndItsAnswerKeptUntilItIsAskedAgain() {
    var loaded = new AtomicBoolean();
    var seen = new ArrayList<Boolean>();
    var handle = new AtomicReference<Registration>();
    var confirmed = new AtomicInteger();
    var context = Edt.call(FakeStudioContext::new);
    Edt.call(() -> {
      handle.set(
          context.ask(
              question(
                  new JPanel(),
                  () -> {
                    seen.add(handle.get() != null);
                    return loaded.get() ? Optional.empty() : Optional.of("Reading the names.");
                  },
                  confirmed)));
      assertEquals(List.of(), seen);
      return null;
    });
    Edt.call(() -> {
      assertEquals(List.of(true), seen);
      loaded.set(true);
      var refused = assertThrows(AssertionError.class, context::confirmQuestion);
      assertTrue(refused.getMessage().contains("Reading the names."), refused.getMessage());
      context.refreshActionAvailability();
      context.confirmQuestion();
      assertEquals(1, confirmed.get());

      // It could be confirmed when it was last asked, and no longer can.
      context.ask(
          question(
              new JPanel(),
              () -> loaded.get() ? Optional.empty() : Optional.of("Reading the names."),
              confirmed));
      context.refreshActionAvailability();
      loaded.set(false);
      assertThrows(AssertionError.class, context::confirmQuestion);
      assertEquals(1, confirmed.get());
      context.close();
      return null;
    });
  }

  @Test
  void aChangeOfAFieldOrTheSelectionAsksAgain() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var name = context.controls().text("Name", "gate");
      var rows = context.controls().number("Rows", 2, "");
      var segmented =
          context
              .controls()
              .segmented(
                  "Side",
                  List.of(new Controls.Option<>("a", "A", ""), new Controls.Option<>("b", "B", "")),
                  "a");
      var content = new JPanel();
      content.add(name.component());
      content.add(rows.component());
      content.add(segmented.component());
      var asked = new AtomicInteger();
      context.ask(
          question(
              content,
              () -> {
                asked.incrementAndGet();
                return Optional.empty();
              },
              new AtomicInteger()));
      int before = asked.get();
      name.setValue("house");
      assertTrue(asked.get() > before, "a text set");

      before = asked.get();
      ((JTextField) rows.component()).setText("3");
      assertTrue(asked.get() > before, "a number typed");

      before = asked.get();
      ((JToggleButton) ((JPanel) segmented.component()).getComponent(1)).doClick(0);
      assertTrue(asked.get() > before, "a choice made");

      before = asked.get();
      context.select(new Workspace.Selected(List.of()));
      assertEquals(before + 1, asked.get(), "another selection");
      context.close();
      return null;
    });
  }

  @Test
  void aFieldThatShowsAnInvalidMessageKeepsTheQuestionFromBeingConfirmed() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var controls = context.controls();
      var name = controls.text("Name", "gate");
      var rows = controls.number("Rows", 2, "");
      rows.setRange(1, 10);
      var box =
          controls.box("Box", new Controls.Coordinate(0, 0, 0), new Controls.Coordinate(1, 1, 1));
      var menu = controls.menu("Style", List.of(new Controls.Option<>("a", "A", "")), "a");
      var walls = controls.referenceList("Walls");
      var content = new JPanel();
      content.add(controls.row("Name", name.component()).component());
      content.add(controls.row("Rows", rows.component()).component());
      content.add(box.component());
      content.add(menu.component());
      content.add(walls.component());
      var confirmed = new AtomicInteger();
      context.ask(question(content, Optional::empty, confirmed));

      var number = (JTextField) rows.component();
      number.setText("50");
      number.postActionEvent();
      var refused = assertThrows(AssertionError.class, context::confirmQuestion);
      assertTrue(refused.getMessage().contains(rows.invalidMessage()), refused.getMessage());
      number.setText("5");
      number.postActionEvent();

      for (var set :
          List.<Consumer<String>>of(
              name::setInvalidMessage,
              box::setInvalidMessage,
              menu::setInvalidMessage,
              walls::setInvalidMessage)) {
        set.accept("No.");
        assertThrows(AssertionError.class, context::confirmQuestion);
        set.accept(null);
      }
      walls.setReferences(List.of(new Controls.Reference("gone", "", "", true)));
      assertThrows(AssertionError.class, context::confirmQuestion, "a name that is missing");
      walls.setReferences(List.of());

      name.component().setVisible(false);
      name.setInvalidMessage("Not shown.");
      context.confirmQuestion();
      assertEquals(1, confirmed.get());
      context.close();
      return null;
    });
  }

  @Test
  void aRefusalCantAskAQuestion() {
    Edt.call(() -> {
      var context = new FakeStudioContext();
      var refused = new AtomicInteger();
      var confirmed = new AtomicInteger();
      context.ask(
          question(
              new JPanel(),
              () -> {
                assertThrows(
                    IllegalStateException.class, () -> context.ask(free("Another", confirmed)));
                refused.incrementAndGet();
                return Optional.empty();
              },
              confirmed));
      context.confirmQuestion();
      assertTrue(refused.get() > 0);
      assertEquals(1, confirmed.get());
      context.ask(free("Another", confirmed));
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

  private static Contributions.Question question(
      JComponent content, Supplier<Optional<String>> why, AtomicInteger confirmed) {
    return new Contributions.Question(
        "Copy the style", content, "Copy style", why, confirmed::incrementAndGet);
  }

  private static Contributions.Question free(String title, AtomicInteger confirmed) {
    return new Contributions.Question(
        title, new JPanel(), "Go on", Optional::empty, confirmed::incrementAndGet);
  }
}
