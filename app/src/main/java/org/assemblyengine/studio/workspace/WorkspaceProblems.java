package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;

/// A retry offered in a details dialog belongs to the window that reported the failure.
final class WorkspaceProblems {
  private final Component owner;
  private final StatusBar status;
  private final BooleanSupplier disposed;

  WorkspaceProblems(Component owner, StatusBar status, BooleanSupplier disposed) {
    this.owner = owner;
    this.status = status;
    this.disposed = disposed;
  }

  void report(String key, String title, String headline, Throwable failure, Runnable retry) {
    status.problem(
        key,
        headline,
        "status.details",
        "Details",
        () -> details(title, headline, failureText(failure), "status.retry", "Retry", retry));
  }

  static String failureText(Throwable failure) {
    var output = new StringWriter();
    failure.printStackTrace(new PrintWriter(output));
    return output.toString();
  }

  void details(
      String title,
      String headline,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    dialog(
            DialogScaffold.Risk.ORDINARY,
            headline,
            null,
            details,
            actionId,
            actionLabel,
            action == null
                ? null
                : () -> {
                  if (!disposed.getAsBoolean()) action.run();
                })
        .showModal(owner, title);
  }

  static DialogScaffold dialog(
      DialogScaffold.Risk risk,
      String headline,
      String choice,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, risk).heading(headline);
    if (choice != null) dialog.intro(choice).closeLabel("Cancel").cancelByDefault();
    var disclosure = (Disclosure) ProblemDetails.disclosure("workspaceDetails", details);
    disclosure.toggle().setActionCommand("status.details");
    disclosure.setExpanded(choice == null);
    dialog.body(disclosure);
    if (action != null) {
      var recover = dialog.primary(actionLabel);
      recover.setActionCommand(actionId);
      recover.addActionListener(event -> {
        dialog.dismiss();
        SwingUtilities.invokeLater(action);
      });
    }
    return dialog;
  }
}
