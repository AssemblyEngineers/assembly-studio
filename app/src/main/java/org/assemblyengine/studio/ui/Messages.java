package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Short modal dialogs for a message, a yes or no question, a choice between actions and one line
/// of text, all on the [DialogScaffold].
///
/// Each blocks until the builder answers. Closing the dialog, with Escape or the window's close
/// box, is always the non-destructive answer.
public final class Messages {
  private Messages() {}

  /// Tells the builder something that needs no decision. The dialog has Close alone.
  public static void inform(@Nullable Component parent, String title, String message) {
    var scaffold = messagePanel(message);
    scaffold.closeButton().setName("messageClose");
    scaffold.showModal(parent, title);
  }

  /// Tells the builder something went wrong. Same shape as [#inform]: the title and the words carry
  /// the severity, not an icon.
  public static void problem(@Nullable Component parent, String title, String message) {
    inform(parent, title, message);
  }

  /// Asks a question whose answer is a button.
  ///
  /// The options are buttons in order, the last one the primary. Cancel is added before the
  /// primary. Enter presses Cancel, so a habitual Enter never confirms.
  ///
  /// @param options the labels of the answers, at least one
  /// @return the index of the option pressed, or -1 for Cancel, Escape or closing the window
  public static int choose(Component parent, String title, String message, List<String> options) {
    var chosen = new int[] {-1};
    choicePanel(message, options, DialogScaffold.Risk.ORDINARY, answer -> chosen[0] = answer)
        .showModal(parent, title);
    return chosen[0];
  }

  /// The panel [#choose] shows, with its risk declared. In a dialog that destroys work every option
  /// is taken to destroy something: all are outlined, and Cancel is focused and answers Return.
  public static DialogScaffold choicePanel(
      String message, List<String> options, DialogScaffold.Risk risk, IntConsumer choose) {
    return choicePanel(message, options, risk, false, choose);
  }

  /// A choice between destroying work and one safe answer, such as Discard changes or Save. The
  /// destructive options are outlined; the safe one comes last, filled, focused and answering
  /// Return, as macOS does.
  ///
  /// @param choose receives the index of the option pressed, the safe one last
  public static DialogScaffold safeChoicePanel(
      String message, List<String> destructive, String safe, IntConsumer choose) {
    var options = new java.util.ArrayList<>(destructive);
    options.add(safe);
    return choicePanel(message, options, DialogScaffold.Risk.LOCAL_DESTRUCTIVE, true, choose);
  }

  private static DialogScaffold choicePanel(
      String message,
      List<String> options,
      DialogScaffold.Risk risk,
      boolean safeLast,
      IntConsumer choose) {
    if (options.isEmpty()) {
      throw new IllegalArgumentException("A choice needs at least one option.");
    }
    var scaffold = messagePanel(message, risk);
    scaffold.closeLabel("Cancel").cancelByDefault();
    for (int index = 0; index < options.size(); index++) {
      int answer = index;
      boolean last = index == options.size() - 1;
      var label = options.get(index);
      var button =
          !last
              ? Buttons.secondary(label)
              : safeLast ? scaffold.safePrimary(label) : scaffold.primary(label);
      button.setName("messageOption" + index);
      button.addActionListener(event -> {
        choose.accept(answer);
        scaffold.dismiss();
      });
      if (!last) {
        scaffold.secondary(button);
      }
    }
    return scaffold;
  }

  /// Asks the builder to confirm one action. Cancel is the default.
  ///
  /// @return true only when the builder pressed the confirming button
  public static boolean confirm(
      Component parent, String title, String message, String confirmLabel) {
    return choose(parent, title, message, List.of(confirmLabel)) == 0;
  }

  private static DialogScaffold messagePanel(String message) {
    return messagePanel(message, DialogScaffold.Risk.ORDINARY);
  }

  private static DialogScaffold messagePanel(String message, DialogScaffold.Risk risk) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, risk);
    int line = message.indexOf('\n');
    if (line < 0) return scaffold.heading(message);
    return scaffold.heading(message.substring(0, line)).intro(message.substring(line + 1).strip());
  }

  /// Asks for one line of text.
  ///
  /// @param label the label above the field
  /// @param initial the text the field starts with
  /// @return the text, or null when the builder cancelled
  public static @Nullable String ask(
      Component parent, String title, String label, String initial, String confirmLabel) {
    var result = new @Nullable String[1];
    askValidated(
        parent,
        title,
        label,
        initial,
        null,
        confirmLabel,
        text -> {
          result[0] = text;
          return null;
        });
    return result[0];
  }

  /// Submits the field only when `submit` returns null; otherwise it stays open with that error.
  public static void askValidated(
      Component parent,
      String title,
      String label,
      String initial,
      @Nullable String hint,
      String confirmLabel,
      Function<String, @Nullable String> submit,
      JButton... alternatives) {
    createPrompt(label, initial, hint, confirmLabel, submit, alternatives).showModal(parent, title);
  }

  /// Uses the same one-line form when checking and applying the answer requires file work.
  public static void askValidatedAsync(
      Component parent,
      String title,
      String label,
      String initial,
      String hint,
      String confirmLabel,
      BiConsumer<String, Consumer<@Nullable String>> submit) {
    createAsyncPrompt(label, initial, hint, confirmLabel, submit).showModal(parent, title);
  }

  static DialogScaffold createPrompt(
      String label,
      String initial,
      @Nullable String hint,
      String confirmLabel,
      Function<String, @Nullable String> submit,
      JButton... alternatives) {
    return createAsyncPrompt(
        label,
        initial,
        hint,
        confirmLabel,
        (text, done) -> done.accept(submit.apply(text)),
        alternatives);
  }

  static DialogScaffold createAsyncPrompt(
      String label,
      String initial,
      @Nullable String hint,
      String confirmLabel,
      BiConsumer<String, Consumer<@Nullable String>> submit,
      JButton... alternatives) {
    var pending = new boolean[1];
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY) {
          @Override
          protected boolean canDismiss() {
            return !pending[0];
          }
        };
    var field = new JTextField(initial);
    field.setName("messageInput");
    field.selectAll();
    var form = FormLayout.form().field(label, field, hint);
    var message = form.hintAt(0, 0);
    field.getAccessibleContext().setAccessibleDescription(hint);
    scaffold
        .heading("Enter " + label.toLowerCase(java.util.Locale.ROOT) + ".")
        .body(form)
        .closeLabel("Cancel")
        .initialFocus(field)
        .secondary(alternatives);
    for (var alternative : alternatives) alternative.addActionListener(event -> scaffold.dismiss());
    var confirm = scaffold.primary(confirmLabel);
    confirm.addActionListener(event -> {
      pending[0] = true;
      confirm.setEnabled(false);
      field.setEditable(false);
      scaffold.closeButton().setEnabled(false);
      submit.accept(
          field.getText(),
          problem -> {
            pending[0] = false;
            if (problem == null) {
              scaffold.dismiss();
              return;
            }
            confirm.setEnabled(true);
            field.setEditable(true);
            scaffold.closeButton().setEnabled(true);
            // The hint under the field shows the refusal. Only ask() has none, and it takes
            // every answer.
            var note = Objects.requireNonNull(message);
            note.setText(problem);
            note.getAccessibleContext().setAccessibleName(problem);
            field.getAccessibleContext().setAccessibleDescription(problem);
            field.putClientProperty("JComponent.outline", "error");
            StudioTheme.fg(note, "danger-text");
            scaffold.fit();
            field.requestFocusInWindow();
          });
    });
    return scaffold;
  }
}
