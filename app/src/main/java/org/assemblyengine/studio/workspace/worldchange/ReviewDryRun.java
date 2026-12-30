package org.assemblyengine.studio.workspace.worldchange;

import java.awt.BorderLayout;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ApplyDryRun;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.Refusal;
import org.assemblyengine.studio.workspace.worldchange.MutationReviewLifetime.Reviewed;
import org.jspecify.annotations.Nullable;

/// The optional Apply rehearsal of a frozen review, and its result.
///
/// It only runs a review the form has already admitted: the form decides whether a dry run may
/// start, and this class never asks. A running dry run is a local process whose answer can come
/// after its review ended or the form closed. The dry run stays [#running()] until the event thread
/// has its answer, so a fast command cannot let a second one start before the first result is
/// shown.
final class ReviewDryRun {
  // Said beside a review that is still on show, where Edit inputs is the way back to the inputs.
  static final String INPUTS_CHANGED = "Inputs changed. Edit inputs and review the command again.";

  private final Runnable changed;
  private final Predicate<Reviewed> stillShown;
  private final JButton button = Buttons.secondary("Apply dry run");
  private final CommandBlock command = new CommandBlock("mutationDryRunCommand");
  private final Prose effect = Prose.small("", "text-secondary");
  private final Prose result = Prose.small("", "text-secondary");
  private final JPanel details = new StudioPanel(new BorderLayout());
  private final Progress progress = Progress.strip("Apply dry run");
  private LocalCommandRuns runs;
  private LocalCommandRuns.@Nullable Entry rehearsal;
  private boolean closed;

  /// @param changed refreshes the form once a dry run's answer has been taken
  /// @param stillShown whether a review is still the one on show, so its answer belongs there
  ReviewDryRun(LocalCommandRuns runs, Runnable changed, Predicate<Reviewed> stillShown) {
    this.runs = Objects.requireNonNull(runs);
    this.changed = Objects.requireNonNull(changed);
    this.stillShown = Objects.requireNonNull(stillShown);
    command.pinned().withDetails("Full arguments and environment");
    effect.setName("mutationDryRunEffect");
    button.setName("mutationDryRun");
    button.putClientProperty("studio.actionId", "server.apply-dry-run");
    result.setName("mutationDryResult");
    details.setOpaque(false);
    details.setVisible(false);
  }

  JButton button() {
    return button;
  }

  /// The line that says what the optional dry run does, above its command.
  Prose effect() {
    return effect;
  }

  CommandBlock command() {
    return command;
  }

  Prose result() {
    return result;
  }

  JComponent details() {
    return details;
  }

  JComponent progress() {
    return progress;
  }

  void use(LocalCommandRuns commands) {
    runs = Objects.requireNonNull(commands);
  }

  LocalCommandRuns runs() {
    return runs;
  }

  boolean running() {
    return rehearsal != null;
  }

  boolean hasResult() {
    return !result.getText().isEmpty();
  }

  /// Starts the dry run of a review the form admitted.
  ///
  /// @param admitted the review the admission gate returned for a dry run
  /// @param rememberServer remembers the reviewed server once the inputs still match the disk
  void start(Reviewed admitted, Runnable rememberServer) {
    var frozen = admitted.command();
    var apply = new ApplyDryRun();
    try {
      var entry =
          runs.submit(
              "applyDryRun",
              frozen.dryRunInvocation(),
              new LocalCommandPanel.Run() {
                public CommandReport run(Invocation invocation) {
                  // The last check before the server is asked, on the command's own thread.
                  try {
                    frozen.checkInputs();
                  } catch (MutationReview.ReviewException ex) {
                    return new CommandReport(
                        // A review failure is always made with its words.
                        ex.reason() == MutationReview.Failure.LINK
                                || ex.reason() == MutationReview.Failure.LIMIT
                            ? Objects.requireNonNull(ex.getMessage())
                            : INPUTS_CHANGED,
                        "",
                        "");
                  }
                  SwingUtilities.invokeLater(rememberServer);
                  return apply.run(invocation);
                }

                public void cancel() {
                  apply.cancel();
                }
              },
              120_000);
      rehearsal = entry;
      details.removeAll();
      button.setText("Apply dry run");
      say(result, "Dry run: asking the server…");
      observe(entry, admitted);
    } catch (IllegalStateException ex) {
      say(result, "The dry run could not start.");
      details.removeAll();
      details.add(ProblemDetails.disclosure("mutationDryDetails", ex.toString()));
    }
  }

  /// Shows the dry run's command beside a frozen Apply review.
  void show(MutationReview frozen) {
    var invocation = frozen.dryRunInvocation();
    effect.setText(
        "Optional: Apply dry run asks "
            + frozen.server().name()
            + " what this Apply would change, without changing the world.");
    command.review("Dry run (optional)", 1, 2).foldNames("the dry run command");
    command.show(CommandConfirmation.commands(List.of(invocation)));
    command.setDetails(invocation.preview());
  }

  /// Forgets the result of an earlier review.
  void reset() {
    result.setText("");
    button.setText("Apply dry run");
    details.removeAll();
  }

  /// @param visible whether a frozen Apply review is on show
  /// @param refusal why a dry run cannot start now, or null
  void update(boolean visible, @Nullable Refusal refusal) {
    command.setVisible(visible);
    effect.setVisible(visible);
    button.setVisible(visible);
    button.setEnabled(refusal == null);
    button.setToolTipText(refusal == null ? effect.getText() : refusal.reason());
    result.setVisible(visible && !result.getText().isEmpty());
    details.setVisible(result.isVisible() && details.getComponentCount() > 0);
    progress.setVisible(running());
  }

  /// Takes no more answers: a dry run that finishes from now on changes nothing on show.
  void close() {
    closed = true;
  }

  private void observe(LocalCommandRuns.Entry entry, Reviewed reviewed) {
    Runnable listener =
        new Runnable() {
          public void run() {
            SwingUtilities.invokeLater(() -> {
              if (entry.running()) return;
              entry.unsubscribe(this);
              if (entry != rehearsal) return;
              // Keep the activity pending until the EDT receives its result. A fast command can
              // finish before a second activation, or before its completion listener is installed.
              rehearsal = null;
              if (closed) return;
              if (stillShown.test(reviewed)) showResult(entry);
              changed.run();
            });
          }
        };
    entry.subscribe(listener);
    listener.run();
  }

  private void showResult(LocalCommandRuns.Entry entry) {
    var report = entry.report();
    String text =
        entry.releaseBlocked()
            ? "The dry run may still be running. Check and stop it and its child processes before trying again."
            : report == null ? "No result was reported." : report.headline();
    if (report != null) {
      if (entry.dryRunCanRetry()) button.setText("Retry");
      boolean succeeded =
          !entry.releaseBlocked() && report.observation() instanceof CommandReport.DryRun;
      details.add(
          succeeded
              ? ProblemDetails.outcome("mutationDryDetails", entry.resultText())
              : ProblemDetails.disclosure("mutationDryDetails", entry.resultText()));
    }
    say(result, "Dry run: " + Dates.format(Instant.now()) + ". " + text);
  }

  /// Sets a paragraph and the name a screen reader reads for it.
  private static void say(Prose paragraph, String text) {
    paragraph.setText(text);
    paragraph.getAccessibleContext().setAccessibleName(text);
  }
}
