package org.assemblyengine.studio.workspace.site;

import java.awt.Component;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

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

  public void report(
      String key, String title, String headline, Throwable failure, @Nullable Runnable retry) {
    var said = NewerWorld.words(failure, headline, null);
    status.problem(
        key,
        said.line(),
        "status.details",
        "Details",
        () ->
            reportDialog(said, null, failureText(failure), "status.retry", "Retry", retry)
                .showModal(owner, title));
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
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    reportDialog(NewerWorld.words(headline, null), null, details, actionId, actionLabel, action)
        .showModal(owner, title);
  }

  /// @param said what the dialog says, from [NewerWorld#words] while the failure is still at hand
  public DialogScaffold reportDialog(
      NewerWorld.Words said,
      @Nullable JComponent context,
      String details,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    // A converted world refuses every write alike, so a retry is not offered.
    var next = said.again() ? action : null;
    dialog.heading(said.headline());
    if (said.reason() != null) dialog.intro(said.reason());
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
      @Nullable String choice,
      String details,
      String actionId,
      String actionLabel,
      @Nullable Runnable action) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, risk).heading(headline);
    if (choice != null) dialog.intro(choice).closeLabel("Cancel").cancelByDefault();
    return withDetails(dialog, null, details, actionId, actionLabel, action);
  }

  private static DialogScaffold withDetails(
      DialogScaffold dialog,
      @Nullable JComponent context,
      String details,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    var disclosure = (Disclosure) ProblemDetails.disclosure("workspaceDetails", details);
    disclosure.toggle().setActionCommand("status.details");
    disclosure.setExpanded(dialog.introText() == null);
    dialog.body(context == null ? disclosure : Ui.stack(DialogScaffold.gap(), context, disclosure));
    if (action != null) {
      // Whoever has an action to offer names it too.
      var recover = dialog.primary(Objects.requireNonNull(actionLabel));
      recover.setActionCommand(actionId);
      recover.addActionListener(event -> {
        dialog.dismiss();
        SwingUtilities.invokeLater(action);
      });
    }
    return dialog;
  }
}
