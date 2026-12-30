package org.assemblyengine.studio.workspace.site;

import java.awt.Component;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;

/// A retry offered in a details dialog belongs to the window that reported the failure.
public final class WorkspaceProblems {
  private final Component owner;
  private final StatusBar status;
  private final BooleanSupplier disposed;

  public WorkspaceProblems(Component owner, StatusBar status, BooleanSupplier disposed) {
    this.owner = owner;
    this.status = status;
    this.disposed = disposed;
  }

  public void report(String key, String title, String headline, Throwable failure, Runnable retry) {
    status.problem(
        key,
        headline,
        "status.details",
        "Details",
        () -> details(title, headline, failureText(failure), "status.retry", "Retry", retry));
  }

  /// Retires the problem reported under `key`, once what failed has worked or been replaced.
  public void clear(String key) {
    status.clearProblem(key);
  }

  public static String failureText(Throwable failure) {
    var output = new StringWriter();
    failure.printStackTrace(new PrintWriter(output));
    return output.toString();
  }

  public void details(
      String title,
      String headline,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    reportDialog(headline, null, details, actionId, actionLabel, action).showModal(owner, title);
  }

  public DialogScaffold reportDialog(
      String headline,
      JComponent context,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    // A converted world refuses every write alike: the refusal is the message, with no retry.
    var converted = NewerWorld.saidIn(details);
    var next = converted ? null : action;
    if (converted) dialog.heading(NewerWorld.TITLE).intro(NewerWorld.TEXT);
    else dialog.heading(headline);
    return withDetails(
        dialog,
        context,
        details,
        actionId,
        actionLabel,
        next == null
            ? null
            : () -> {
              if (!disposed.getAsBoolean()) next.run();
            });
  }

  public static DialogScaffold dialog(
      DialogScaffold.Risk risk,
      String headline,
      String choice,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, risk).heading(headline);
    if (choice != null) dialog.intro(choice).closeLabel("Cancel").cancelByDefault();
    return withDetails(dialog, null, details, actionId, actionLabel, action);
  }

  private static DialogScaffold withDetails(
      DialogScaffold dialog,
      JComponent context,
      String details,
      String actionId,
      String actionLabel,
      Runnable action) {
    var disclosure = (Disclosure) ProblemDetails.disclosure("workspaceDetails", details);
    disclosure.toggle().setActionCommand("status.details");
    disclosure.setExpanded(dialog.introText() == null);
    dialog.body(context == null ? disclosure : Ui.stack(DialogScaffold.gap(), context, disclosure));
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
