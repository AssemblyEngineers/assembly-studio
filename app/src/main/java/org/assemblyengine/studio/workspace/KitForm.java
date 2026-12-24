package org.assemblyengine.studio.workspace;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;

/// A dialog that asks for what a kit command needs and makes the change. It closes once the change
/// is made. A change that is refused leaves it open with the reason below the buttons.
final class KitForm {
  /// The name of the line that says why nothing was made.
  static final String PROBLEM = "kitProblem";

  /// A change the dialog asks for. It completes on the event thread with why nothing was made, or
  /// empty once it is.
  interface Change {
    /// @param wanted false once the dialog is dismissed, which calls the change off
    CompletableFuture<Optional<String>> make(BooleanSupplier wanted);
  }

  private final DialogScaffold dialog;
  private final JButton action;
  private final Prose note = Prose.small("", "danger-text");
  private boolean working;

  KitForm(String heading, String label, DialogScaffold.Risk risk, JComponent body) {
    dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, risk)
            .heading(heading)
            .body(body)
            .closeLabel("Cancel");
    action = dialog.primary(label);
    note.setName(PROBLEM);
    note.setVisible(false);
    dialog.buttonNote(note);
  }

  DialogScaffold dialog() {
    return dialog;
  }

  /// The button that asks for the change.
  JButton action() {
    return action;
  }

  /// @param invalid why what is in the dialog can't be asked for, or null
  /// @param change the change that what is in the dialog asks for
  /// @param made runs once the change is made and the dialog has closed
  void onSubmit(Supplier<String> invalid, Supplier<Change> change, Runnable made) {
    action.addActionListener(event -> submit(invalid, change, made));
  }

  private void submit(Supplier<String> invalid, Supplier<Change> change, Runnable made) {
    if (working || dialog.dismissed()) return;
    var wrong = invalid.get();
    if (wrong != null) {
      refuse(wrong);
      return;
    }
    working = true;
    action.setEnabled(false);
    change
        .get()
        .make(() -> !dialog.dismissed())
        .whenComplete((refused, failure) -> {
          working = false;
          if (failure != null) {
            finishRefused("Studio couldn’t make the change.");
          } else if (refused.isPresent()) {
            finishRefused(refused.get());
          } else {
            dialog.dismiss();
            // After the dialog's window has given the focus back, so what takes it now keeps it.
            SwingUtilities.invokeLater(made);
          }
        });
  }

  private void finishRefused(String reason) {
    if (dialog.dismissed()) return;
    action.setEnabled(true);
    refuse(reason);
  }

  void refuse(String reason) {
    note.setText(reason);
    note.getAccessibleContext().setAccessibleName(reason);
    note.setVisible(true);
    dialog.fit();
  }
}
