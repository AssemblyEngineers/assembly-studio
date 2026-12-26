package org.assemblyengine.studio.extensions;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.Refusable;

/// A module's question in Studio's compact dialog: its content, a button with its word and Cancel.
/// The module hears nothing unless the builder confirms, which the builder can't while the module
/// refuses or a field in the content shows an invalid message. All of it runs on the EDT.
final class ModuleQuestion {
  private static final String UNCHECKED = "Studio couldn’t check this.";

  private final String componentId;
  private final Contributions.Question question;
  private final Supplier<Optional<String>> ask;
  private final JComponent content;
  private final DialogScaffold dialog;
  private final JButton confirm;
  // Under the buttons, so they stay where they are when the reason appears or goes.
  private final Prose reason = Prose.small("", "text-secondary");
  private Runnable over = () -> {};
  private Optional<String> refusal = Optional.empty();
  private boolean checking;
  private boolean confirmed;
  private boolean withdrawn;

  /// @param ask asks the question's refusal. It is not asked until [#recheck] is called.
  ModuleQuestion(
      String componentId, Contributions.Question question, Supplier<Optional<String>> ask) {
    this.componentId = componentId;
    this.question = question;
    this.ask = ask;
    content = ExtensionCalls.pane(componentId, "question content", question::content);
    // The dialog's own surface shows, not a pane's.
    content.setOpaque(false);
    if (question.content() instanceof JPanel panel) panel.setOpaque(false);
    dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(question.title())
            .body(content)
            .closeLabel("Cancel")
            .answerFromFields()
            .onDismiss(() -> {
              if (!confirmed) over.run();
            });
    confirm = dialog.primary(question.confirm());
    confirm.addActionListener(event -> confirm());
    reason.setName("questionRefusal");
    dialog.buttonNote(reason);
  }

  DialogScaffold dialog() {
    return dialog;
  }

  /// Runs `action` once the question is finished with: canceled by the builder, or confirmed and
  /// run.
  void whenOver(Runnable action) {
    over = Objects.requireNonNull(action);
  }

  /// Takes the question away without confirming it, even one the builder has just confirmed and
  /// whose work has not run yet.
  void withdraw() {
    withdrawn = true;
    dialog.dismiss();
  }

  /// Asks the module again whether the question can be confirmed, and reads what its fields show.
  void recheck() {
    // A refusal that changes a field or refreshes actions would ask itself again.
    if (checking || dialog.dismissed()) return;
    checking = true;
    try {
      var answer =
          ExtensionCalls.call(
              componentId,
              "question refusal",
              () -> Objects.requireNonNull(ask.get()).filter(s -> !s.isBlank()),
              () -> Optional.of(UNCHECKED));
      // Read after the module has answered, and ahead of its answer: the field says what to fix.
      var rows = new ArrayList<FormRow>();
      refusal = fieldMessage(content, rows).or(() -> answer);
      Buttons.block(confirm, refusal.orElse(null));
      reason.setText(refusal.orElse(""));
      reason.setVisible(refusal.isPresent());
      FormRow.alignLabels(rows);
      dialog.fit();
    } finally {
      checking = false;
    }
  }

  // The first invalid message a field shows. Collects the form rows on the way, whose labels share
  // a width; a kit field's own rows line up among themselves.
  private static Optional<String> fieldMessage(Component component, List<FormRow> rows) {
    if (!component.isVisible()) return Optional.empty();
    var found =
        component instanceof Refusable field
            ? Optional.ofNullable(field.invalidMessage()).filter(s -> !s.isBlank())
            : Optional.<String>empty();
    if (component instanceof FormRow row) rows.add(row);
    if (!(component instanceof Container container)) return found;
    var within = component instanceof FormRow || component instanceof Refusable;
    var inner = within ? new ArrayList<FormRow>() : rows;
    for (var child : container.getComponents()) {
      var message = fieldMessage(child, inner);
      if (found.isEmpty()) found = message;
    }
    return found;
  }

  private void confirm() {
    if (dialog.dismissed()) return;
    // What the module knows may have changed without a field changing.
    recheck();
    if (refusal.isPresent()) return;
    confirmed = true;
    dialog.dismiss();
    // Queued behind the window's own closing events, so the module runs with the dialog gone and
    // focus back.
    SwingUtilities.invokeLater(() -> {
      if (withdrawn) return;
      ExtensionCalls.run(componentId, "action question confirm", question.confirmed());
      over.run();
    });
  }
}
