package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FormatRewrite;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/** Reviews and runs the local formatter under session-wide editor ownership. */
public final class FormatRewritePanel extends LocalCommandPanel {
  private final FormatSession session;

  public static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      FormatSession session,
      WorkspaceEngine engines) {
    return showDialog(
        parent,
        "Format site",
        withEngine(withOwner(new FormatRewritePanel(site, session, () -> {}), owner), engines));
  }

  FormatRewritePanel(Path site, FormatSession session, Runnable closeDialog) {
    this(
        site,
        session,
        () -> {
          var formatter = new FormatRewrite();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return formatter.run(invocation);
            }

            public void cancel() {
              formatter.cancel();
            }
          };
        },
        closeDialog);
  }

  FormatRewritePanel(
      Path site, FormatSession session, Supplier<? extends Run> runs, Runnable closeDialog) {
    super(
        Risk.ORDINARY,
        site,
        runs,
        closeDialog,
        120_000,
        "formatRewrite",
        "Format all saved design and kit files in this site.",
        "Rewrite formatting in all saved design and kit files, including files not open here. Save or discard open edits and stop other writers first; cancellation or failure can leave partial changes.",
        "Format site",
        "Cancel");
    this.session = Objects.requireNonNull(session);
  }

  @Override
  protected String preparationMessage() {
    return "Preparing formatter…";
  }

  @Override
  protected String effect(List<Invocation> frozen) {
    return "Studio will rewrite the formatting of every saved design and kit file in "
        + siteName()
        + ", including files not open here.";
  }

  @Override
  protected Invocation invocation() {
    return FormatRewrite.invocation(engine(), site());
  }

  @Override
  protected void prepareSubmission(
      List<Invocation> frozen,
      BiConsumer<LocalCommandRuns.@Nullable Entry, @Nullable PreparationProblem> done) {
    var invocation = frozen.getFirst();
    session.reserve(
        site(),
        admission -> {
          var reservation = admission.reservation();
          if (reservation == null) {
            // An admission without a reservation says why.
            var refusal = Objects.requireNonNull(admission.refusal());
            done.accept(null, new PreparationProblem(refusal, admission.details()));
            return;
          }
          if (!acceptingSubmission()) {
            releaseUnlaunched(
                reservation, done, new PreparationProblem("Preparation cancelled.", null));
            return;
          }
          LocalCommandRuns.Entry entry;
          try {
            entry = submitReserved(invocation, reservation);
          } catch (RuntimeException failure) {
            releaseUnlaunched(
                reservation,
                done,
                new PreparationProblem("Formatting could not start.", failure.toString()));
            return;
          }
          deliverSubmitted(done, entry);
        });
  }

  private static void releaseUnlaunched(
      FormatSession.Reservation reservation,
      BiConsumer<LocalCommandRuns.@Nullable Entry, @Nullable PreparationProblem> done,
      PreparationProblem problem) {
    var report =
        new CommandReport(problem.message(), "", "", ProcessRunner.Lifecycle.notLaunched());
    try {
      reservation
          .reconcile(report)
          .whenComplete((ignored, failure) ->
              SwingUtilities.invokeLater(() ->
                  done.accept(null, failure == null ? problem : cleanupFailed(problem, failure))));
    } catch (RuntimeException failure) {
      done.accept(null, cleanupFailed(problem, failure));
    }
  }

  private static PreparationProblem cleanupFailed(PreparationProblem problem, Throwable failure) {
    return new PreparationProblem(
        problem.message()
            + " Studio couldn’t update open editors. Check the files and reopen the site before"
            + " running another command.",
        problem.detail() == null ? failure.toString() : problem.detail() + "\n" + failure);
  }
}
