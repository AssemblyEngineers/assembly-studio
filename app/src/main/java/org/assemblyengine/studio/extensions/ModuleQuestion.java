package org.assemblyengine.studio.extensions;

import java.util.Objects;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;

/// A module's question in Studio's compact dialog: its content, a button with its word and Cancel.
/// The module hears nothing unless the builder confirms. All of it runs on the EDT.
final class ModuleQuestion {
  private static final String UNCHECKED = "Studio couldn’t check this.";

  private final String componentId;
  private final Contributions.Question question;
  private final DialogScaffold dialog;
  private final JButton confirm;
  // Under the buttons, so they stay where they are when the reason appears or goes.
  private final Prose reason = Prose.small("", "text-secondary");
  private Runnable over = () -> {};
  private Optional<String> refusal = Optional.empty();
  private boolean checking;
  private boolean confirmed;
  private boolean withdrawn;

  ModuleQuestion(String componentId, Contributions.Question question) {
    this.componentId = componentId;
    this.question = question;
    var content = ExtensionCalls.pane(componentId, "question content", question::content);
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
    recheck();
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

  /// Asks the module again whether the question can be confirmed.
  void recheck() {
    // A refusal that changes a field or refreshes actions would ask itself again.
    if (checking || dialog.dismissed()) return;
    checking = true;
    try {
      refusal =
          ExtensionCalls.call(
              componentId,
              "question refusal",
              () -> Objects.requireNonNull(question.refusal().get()).filter(s -> !s.isBlank()),
              () -> Optional.of(UNCHECKED));
      Buttons.block(confirm, refusal.orElse(null));
      reason.setText(refusal.orElse(""));
      reason.setVisible(refusal.isPresent());
      dialog.fit();
    } finally {
      checking = false;
    }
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
