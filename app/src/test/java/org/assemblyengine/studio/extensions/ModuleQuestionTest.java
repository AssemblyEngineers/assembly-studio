package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.TextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// A module's question, built and answered without a window. The keys a window passes to the dialog
/// are given to it here, and a real window is checked by ModuleQuestionWindowTest.
@Timeout(10)
class ModuleQuestionTest {
  @TempDir Path root;

  private final TestModuleServices services = new TestModuleServices();
  private final TestSelection selection = new TestSelection();
  private final List<ExtensionCalls.Notice> problems = new ArrayList<>();
  private final List<String> heard = new ArrayList<>();

  @Test
  void aRefusalKeepsTheButtonOffWithItsReasonAndIsAskedAgainOnEveryChange() throws Exception {
    withContext(context -> {
      var name = context.controls().text("Name", "");
      var taken = new AtomicBoolean();
      context.ask(
          question(
              name,
              () -> {
                if (name.value().isBlank()) return Optional.of("Enter a name.");
                return taken.get() ? Optional.of("That name is taken.") : Optional.empty();
              }));
      drain();
      var dialog = shown();
      var confirm = dialog.primaryButton();
      assertEquals("Name the structure", dialog.headingText());
      assertEquals("Copy style", confirm.getText());
      assertEquals("Cancel", dialog.closeButton().getText());
      assertTrue(Buttons.isBlocked(confirm));
      assertEquals("Enter a name.", confirm.getAccessibleContext().getAccessibleDescription());
      assertEquals(List.of("Enter a name."), reasons(dialog));
      confirm.doClick(0);
      assertFalse(dialog.dismissed());

      input(name).setText("house");
      assertFalse(Buttons.isBlocked(confirm), "typed, not committed");
      assertEquals(List.of(), reasons(dialog));

      taken.set(true);
      assertFalse(Buttons.isBlocked(confirm), "Studio hasn't been told");
      context.refreshActionAvailability();
      assertEquals(
          "That name is taken.", confirm.getAccessibleContext().getAccessibleDescription());

      taken.set(false);
      input(name).postActionEvent();
      assertFalse(Buttons.isBlocked(confirm), "a commit asks again");
    });
    flush();
    assertEquals(List.of(), heard);
  }

  @Test
  void aBlankSentenceIsNoRefusal() throws Exception {
    withContext(context -> {
      context.ask(question(new JPanel(), () -> Optional.of("  ")));
      drain();
      var dialog = shown();
      assertFalse(Buttons.isBlocked(dialog.primaryButton()));
      assertEquals(List.of(), reasons(dialog));
    });
  }

  // Plant: a canceled question's handle stays with its context, and its dialog with it.
  @Test
  void cancelingFinishesTheQuestionSoItsHandleCanGo() throws Exception {
    var over = new AtomicInteger();
    withContext(context -> {
      var question =
          new ModuleQuestion(
              "fixture.asks", question(new JPanel(), Optional::empty), Optional::empty);
      question.whenOver(over::incrementAndGet);
      question.dialog().dismiss();
    });
    flush();
    assertEquals(1, over.get());
    assertEquals(List.of(), heard);
  }

  @Test
  void aChangeSinceTheLastAskingStillStopsTheConfirmation() throws Exception {
    withContext(context -> {
      var taken = new AtomicBoolean();
      context.ask(
          question(
              new JPanel(),
              () -> taken.get() ? Optional.of("That name is taken.") : Optional.empty()));
      drain();
      var dialog = shown();
      taken.set(true);
      dialog.primaryButton().doClick(0);
      assertFalse(dialog.dismissed());
      assertTrue(Buttons.isBlocked(dialog.primaryButton()));
    });
    flush();
    assertEquals(List.of(), heard);
  }

  @Test
  void enterFromTheFieldCommitsItAndConfirmsOnceAfterTheDialogIsGone() throws Exception {
    var dialogs = new AtomicReference<DialogScaffold>();
    var context = new AtomicReference<ModuleContext>();
    ui(() -> {
      context.set(open());
      var name = context.get().controls().text("Name", "");
      name.onCommit(value -> heard.add("committed " + value));
      context
          .get()
          .ask(
              new Contributions.Question(
                  "Name the structure",
                  name.component(),
                  "Copy style",
                  Optional::empty,
                  () -> heard.add("confirmed, gone " + dialogs.get().dismissed())));
      dialogs.set(shown());
      input(name).setText("house");
      var field = input(name);
      assertTrue(
          dialogs
              .get()
              .answerField(
                  new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n')));
      dialogs.get().primaryButton().doClick(0);
      assertEquals(List.of("committed house"), heard, "confirmed waits for the dialog to go");
    });
    flush();
    assertEquals(List.of("committed house", "confirmed, gone true"), heard);
    ui(() -> context.get().close());
  }

  @Test
  void cancelAndEscapeRunNothing() throws Exception {
    withContext(context -> {
      context.ask(question(new JPanel(), Optional::empty));
      shown().closeButton().doClick(0);
      assertTrue(shown().dismissed());

      context.ask(question(new JPanel(), Optional::empty));
      var escape = shown().getActionMap().get(DialogScaffold.DISMISS);
      escape.actionPerformed(null);
      assertTrue(shown().dismissed());
    });
    flush();
    assertEquals(List.of(), heard);
  }

  @Test
  void anotherQuestionItsHandleAndTheContextEachTakeAQuestionAwayUnconfirmed() throws Exception {
    withContext(context -> {
      var first = context.ask(question(new JPanel(), Optional::empty));
      var replaced = shown();
      var second = context.ask(question(new JPanel(), Optional::empty));
      assertTrue(replaced.dismissed());
      var open = shown();
      first.close();
      assertFalse(open.dismissed(), "the older handle has nothing left to close");
      second.close();
      second.close();
      assertTrue(open.dismissed());

      context.ask(question(new JPanel(), Optional::empty));
      var atClose = shown();
      context.close();
      assertTrue(atClose.dismissed());
      assertThrows(
          IllegalStateException.class, () -> context.ask(question(new JPanel(), Optional::empty)));
    });
    flush();
    assertEquals(List.of(), heard);
  }

  @Test
  void aConfirmationWhoseModuleGoesBeforeItRunsDoesNotRun() throws Exception {
    withContext(context -> {
      context.ask(question(new JPanel(), Optional::empty));
      shown().primaryButton().doClick(0);
      context.close();
    });
    flush();
    assertEquals(List.of(), heard);
  }

  @Test
  void aConfirmationCanAskTheNextQuestion() throws Exception {
    var context = new AtomicReference<ModuleContext>();
    ui(() -> {
      context.set(open());
      context
          .get()
          .ask(
              new Contributions.Question(
                  "First",
                  new JPanel(),
                  "Go on",
                  Optional::empty,
                  () -> context.get().ask(question(new JPanel(), Optional::empty))));
      shown().primaryButton().doClick(0);
    });
    flush();
    ui(() -> {
      assertEquals(2, services.questions.size());
      assertFalse(shown().dismissed(), "finishing the first leaves the second open");
      context.get().refreshActionAvailability();
      context.get().close();
      assertTrue(shown().dismissed());
    });
  }

  @Test
  void aModuleThatThrowsIsReportedAndCantBeConfirmedWhileItsRefusalDoes() throws Exception {
    var listening = ExtensionCalls.listen("test.module", problems::add);
    try {
      withContext(context -> {
        context.ask(
            question(
                new JPanel(),
                () -> {
                  throw new IllegalStateException("broken refusal");
                }));
        drain();
        assertTrue(Buttons.isBlocked(shown().primaryButton()));
        assertEquals(List.of("Studio couldn’t check this."), reasons(shown()));
        assertEquals("test.module couldn’t update Studio.", problems.getFirst().message());
        problems.clear();

        context.ask(
            new Contributions.Question(
                "Second",
                new JPanel(),
                "Go on",
                Optional::empty,
                () -> {
                  throw new IllegalStateException("broken confirmation");
                }));
        shown().primaryButton().doClick(0);
      });
    } finally {
      flush();
      listening.close();
    }
    // The context closed first, so the confirmation it had not run yet never ran.
    assertEquals(List.of(), problems);
  }

  @Test
  void aThrowingConfirmationIsReportedAsTheModulesAction() throws Exception {
    var listening = ExtensionCalls.listen("test.module", problems::add);
    var context = new AtomicReference<ModuleContext>();
    try {
      ui(() -> {
        context.set(open());
        context
            .get()
            .ask(
                new Contributions.Question(
                    "First",
                    new JPanel(),
                    "Go on",
                    Optional::empty,
                    () -> {
                      throw new IllegalStateException("broken confirmation");
                    }));
        shown().primaryButton().doClick(0);
      });
      flush();
      ui(() -> context.get().close());
    } finally {
      listening.close();
    }
    assertEquals(
        List.of("test.module couldn’t finish the action."),
        problems.stream().map(ExtensionCalls.Notice::message).toList());
  }

  // The review's case: the field kept its old value, said why, and the question ran with it.
  @Test
  void aNumberTheFieldRefusedKeepsTheQuestionFromBeingConfirmedByEveryWay() throws Exception {
    withContext(context -> {
      var name = context.controls().text("Name", "gate");
      var rows = context.controls().number("Rows", 2, "");
      rows.setRange(1, 10);
      rows.onCommit(rows::setValue);
      context.ask(
          question(
              form(
                  context.controls().row("Name", name.component()),
                  context.controls().row("Rows", rows.component())),
              Optional::empty));
      drain();
      var dialog = shown();
      var confirm = dialog.primaryButton();
      var number = ((NumberField) rows.component()).input();

      for (var typed : List.of("50", "abc")) {
        number.setText(typed);
        press(dialog, number);
        assertFalse(dialog.dismissed(), "Enter in the field, " + typed);
        assertTrue(Buttons.isBlocked(confirm));
        assertEquals(List.of(rows.invalidMessage()), reasons(dialog));
        confirm.doClick(0);
        assertFalse(dialog.dismissed(), "the button, " + typed);
        press(dialog, input(name));
        assertFalse(dialog.dismissed(), "Enter in another field, " + typed);
      }

      number.setText("5");
      press(dialog, number);
      assertTrue(dialog.dismissed());
      assertEquals(5, rows.value());
    });
    flush();
    assertEquals(List.of(), heard, "the context closed before the confirmation ran");
  }

  @Test
  void aMessageTheModuleSetsOnAnyFieldIsTheReasonUntilItIsCleared() throws Exception {
    withContext(context -> {
      var controls = context.controls();
      var name = controls.text("Name", "gate");
      var rows = controls.number("Rows", 2, "");
      var ratio = controls.ratio("Slope", "1/2", "blocks per block");
      var place = controls.coordinate("Place", 0, 0, 0);
      var box =
          controls.box("Box", new Controls.Coordinate(0, 0, 0), new Controls.Coordinate(1, 1, 1));
      var menu = controls.menu("Style", List.of(new Controls.Option<>("a", "A", "")), "a");
      var walls = controls.referenceList("Walls");
      var fields =
          List.of(
              name.component(),
              rows.component(),
              ratio.component(),
              place.component(),
              box.component(),
              menu.component(),
              walls.component());
      var content = new JPanel();
      fields.forEach(content::add);
      var sentence = new AtomicReference<String>();
      context.ask(question(content, () -> Optional.ofNullable(sentence.get())));
      drain();
      var confirm = shown().primaryButton();
      assertFalse(Buttons.isBlocked(confirm));

      var setters =
          List.<Consumer<String>>of(
              name::setInvalidMessage,
              rows::setInvalidMessage,
              ratio::setInvalidMessage,
              place.axis(1)::setInvalidMessage,
              box::setInvalidMessage,
              menu::setInvalidMessage,
              walls::setInvalidMessage);
      for (int i = 0; i < setters.size(); i++) {
        var set = setters.get(i);
        set.accept("Refused " + i + ".");
        assertTrue(Buttons.isBlocked(confirm), "field " + i);
        assertEquals(List.of("Refused " + i + "."), reasons(shown()));
        set.accept(null);
        assertFalse(Buttons.isBlocked(confirm), "field " + i + " cleared");
      }

      sentence.set("The module says no.");
      name.setInvalidMessage("The field says no.");
      assertEquals(List.of("The field says no."), reasons(shown()), "the field is said first");
      name.setInvalidMessage(null);
      assertEquals(List.of("The module says no."), reasons(shown()));

      sentence.set(null);
      rows.component().setVisible(false);
      rows.setInvalidMessage("Not shown.");
      assertFalse(Buttons.isBlocked(confirm), "a hidden field shows nothing");
      rows.component().setVisible(true);
      context.refreshActionAvailability();
      assertTrue(Buttons.isBlocked(confirm));
    });
  }

  @Test
  void theRowsOfAQuestionLineUpTheirFields() throws Exception {
    withContext(context -> {
      var name = context.controls().text("Name", "gate");
      var rows = context.controls().number("Number of rows", 2, "");
      context.ask(
          question(
              form(
                  context.controls().row("Name", name.component()),
                  context.controls().row("Number of rows", rows.component())),
              Optional::empty));
      drain();
      var widths = new ArrayList<Integer>();
      labelWidths(shown(), widths);
      assertEquals(2, widths.size());
      assertEquals(widths.getFirst(), widths.getLast());
    });
  }

  @Test
  void theRefusalIsFirstAskedOnceAskHasReturned() throws Exception {
    withContext(context -> {
      var handle = new AtomicReference<Registration>();
      var asked = new ArrayList<Boolean>();
      handle.set(
          context.ask(
              question(
                  new JPanel(),
                  () -> {
                    asked.add(handle.get() != null);
                    return Optional.empty();
                  })));
      assertEquals(List.of(), asked);
      drain();
      assertEquals(List.of(true), asked);
    });
  }

  @Test
  void anotherSelectionAsksAgainOnceTheModuleHasHeardOfIt() throws Exception {
    withContext(context -> {
      var changed = new AtomicBoolean();
      var handle =
          context.ask(
              question(
                  new JPanel(),
                  () -> changed.get() ? Optional.of("The selection changed.") : Optional.empty()));
      // Added after the question's own, so it hears of the change later.
      context.selection().listen(selected -> changed.set(true));
      drain();
      assertFalse(Buttons.isBlocked(shown().primaryButton()));

      selection.change();
      drain();
      assertEquals(List.of("The selection changed."), reasons(shown()));

      handle.close();
      assertEquals(1, selection.listeners.size(), "only the module's own listener is left");
    });
  }

  @Test
  void aRefusalCantAskAQuestion() throws Exception {
    withContext(context -> {
      var refused = new AtomicInteger();
      context.ask(
          question(
              new JPanel(),
              () -> {
                assertThrows(
                    IllegalStateException.class,
                    () -> context.ask(question(new JPanel(), Optional::empty)));
                refused.incrementAndGet();
                return Optional.empty();
              }));
      drain();
      assertEquals(1, refused.get());
      assertEquals(1, services.questions.size());
      var first = shown();
      first.primaryButton().doClick(0);
      assertEquals(2, refused.get(), "also when it is asked at confirming");
      assertEquals(1, services.questions.size());

      context.ask(question(new JPanel(), Optional::empty));
      assertEquals(2, services.questions.size(), "asking works again afterwards");
    });
  }

  @Test
  void aQuestionWhoseDialogFailsToOpenIsNotKept() throws Exception {
    withContext(context -> {
      services.questionFailure = new IllegalStateException("No window to show it in.");
      var asked = new AtomicInteger();
      assertThrows(
          IllegalStateException.class,
          () ->
              context.ask(
                  question(
                      new JPanel(),
                      () -> {
                        asked.incrementAndGet();
                        return Optional.empty();
                      })));
      drain();
      context.refreshActionAvailability();
      assertEquals(0, asked.get());
      assertEquals(List.of(), selection.listeners);
    });
  }

  private interface Use {
    void accept(ModuleContext context) throws Exception;
  }

  private void withContext(Use use) throws Exception {
    ui(() -> {
      var context = open();
      try {
        use.accept(context);
      } finally {
        context.close();
      }
    });
  }

  private interface Step {
    void run() throws Exception;
  }

  private static void ui(Step step) throws Exception {
    var failure = new AtomicReference<Exception>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        step.run();
      } catch (Exception error) {
        failure.set(error);
      }
    });
    if (failure.get() != null) throw failure.get();
  }

  // What was queued on the event thread has run once an empty turn has.
  private static void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  // Runs what is queued on the event thread, from the event thread.
  private static void drain() {
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    SwingUtilities.invokeLater(loop::exit);
    loop.enter();
  }

  private static void press(DialogScaffold dialog, JTextField field) {
    assertTrue(
        dialog.answerField(
            new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n')));
  }

  private static JPanel form(Controls.FormRow... rows) {
    var form = new JPanel();
    for (var row : rows) form.add(row.component());
    return form;
  }

  // The width each row keeps for its label.
  private static void labelWidths(Component root, List<Integer> widths) {
    if (root instanceof JLabel label && label.getLabelFor() != null)
      widths.add(label.getPreferredSize().width);
    if (root instanceof Container container)
      for (var child : container.getComponents()) labelWidths(child, widths);
  }

  private ModuleContext open() {
    StudioTheme.install(Theme.DARK);
    return new ModuleContext(
        root, selection, unused(Workspace.Camera.class), services.bindings(), ignored -> {});
  }

  private static <T> T unused(Class<T> type) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, arguments) -> {
              throw new AssertionError("A question needs no " + type.getSimpleName());
            }));
  }

  private DialogScaffold shown() {
    return services.questions.getLast();
  }

  private Contributions.Question question(Controls.TextField name, Supplier<Optional<String>> why) {
    return question(name.component(), why);
  }

  private Contributions.Question question(JComponent content, Supplier<Optional<String>> why) {
    return new Contributions.Question(
        "Name the structure", content, "Copy style", why, () -> heard.add("confirmed"));
  }

  private static JTextField input(Controls.TextField field) {
    return ((TextField) field.component()).input();
  }

  private static List<String> reasons(Component root) {
    var found = new ArrayList<String>();
    if (root instanceof JTextArea area
        && "questionRefusal".equals(area.getName())
        && area.isVisible()) found.add(area.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) found.addAll(reasons(child));
    return found;
  }
}
