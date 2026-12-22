package org.assemblyengine.studio.workspace.worldchange;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationRecovery;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.cli.StagePresentation;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;

/** Read-only observations owned by the application and explicit local inspection. */
public final class RecoveryPanel extends DialogScaffold {
  interface Inspect {
    RecoveryInspection.Result inspect(Path site);
  }

  private static final int DISPLAY_LIMIT = 32;

  /// How many lines the two text areas show before they scroll, and how many commands the list
  /// does.
  private static final int TEXT_LINES = 8;

  private static final int HISTORY_ROWS = 5;

  private final Path site;
  private final Runnable stopLateExit;
  private final Inspect inspect;
  private final DefaultListModel<MutationRuns.Run> history = new DefaultListModel<>();
  private final JList<MutationRuns.Run> list = new JList<>(history);
  private final JTextArea runDetails = details("recoveryRunDetails");
  private final JTextArea savedCommands = details("recoverySavedCommands");
  private final JTextArea records = details("recoveryRecords");
  private final JButton refresh = primary("Inspect local records");
  private SwingWorker<RecoveryInspection.Result, Void> worker;
  private long generation;
  private boolean closed;

  public static JDialog show(Component parent, Path site, MutationRuns runs) {
    return new RecoveryPanel(site, runs, RecoveryInspection::inspect)
        .show(parent, "Inspect local recovery");
  }

  RecoveryPanel(Path site, MutationRuns runs, Inspect inspect) {
    super(Width.WIDE, Risk.ORDINARY);
    heading("Inspect the commands and records saved for this site.");
    this.site = site.toAbsolutePath().normalize();
    this.inspect = inspect;
    intro("Site: " + this.site);
    list.setName("recoveryHistory");
    list.setVisibleRowCount(HISTORY_ROWS);
    savedCommands.setRows(HISTORY_ROWS);
    ListRows.install(list, run -> new ListRows.Cell(describe(run), null));
    var form =
        FormLayout.form()
            .field(
                "Commands from this Studio session (up to 100 finished commands)",
                new JScrollPane(list))
            .field("Selected command and saved results", scroll(runDetails))
            .field(
                "Saved uncertain commands",
                scroll(savedCommands),
                "Studio matches saved commands by folder path. The current world state is unknown."
                    + " Studio keeps up to "
                    + MutationRuns.recoveryLimit()
                    + " uncertain commands across all sites. Large records can reduce that number."
                    + " Select Inspect local records to look for what the engine reported.")
            .field("Local records", scroll(records));
    // Each label belongs to the text a person reads, not to the scroll pane around it.
    form.labelAt(0, 0).setLabelFor(list);
    form.labelAt(1, 0).setLabelFor(runDetails);
    form.labelAt(2, 0).setLabelFor(savedCommands);
    form.labelAt(3, 0).setLabelFor(records);
    body(form);
    closeLabel("Close");
    refresh.setName("recoveryInspect");
    refresh.addActionListener(e -> inspectRecords());
    onDismiss(this::close);
    records.setText(
        "Select Inspect local records to read the site’s local files. No inspection has run.");
    list.addListSelectionListener(e -> {
      if (!e.getValueIsAdjusting()) {
        cancelInspection();
        showSelected();
      }
    });
    stopLateExit = runs.onLateExit(this.site, this::runChanged);
    for (var run : runs.history(this.site)) {
      history.addElement(run);
      if (run.running()) run.completion().thenRun(() -> runChanged(run));
    }
    if (history.isEmpty()) {
      list.setVisibleRowCount(1);
      runDetails.setRows(1);
      runDetails.setText("No commands are listed in this Studio session.");
    } else list.setSelectedIndex(history.size() - 1);
    loadSavedCommands(runs);
  }

  private void runChanged(MutationRuns.Run run) {
    SwingUtilities.invokeLater(() -> {
      if (closed || !history.contains(run)) return;
      list.repaint();
      if (list.getSelectedValue() == run) showSelected();
    });
  }

  /// The row of a command in the list: what it was and how it ended.
  private static String describe(MutationRuns.Run run) {
    String status = "Running";
    if (!run.running()) {
      var outcome =
          MutationOutcome.interpret(
              run.observation().orElse(null),
              run.review().mode(),
              run.review().artifact(),
              run.review().server().name());
      status = historyStatus(outcome.status(), stoppedAfterCapture(run));
    }
    return operationName(run.review().mode()) + " " + run.review().artifact() + " | " + status;
  }

  private static String operationName(MutationReview.Mode mode) {
    return switch (mode) {
      case APPLY -> "Apply";
      case ROLLBACK -> "Roll back";
      case ROLLBACK_STAGED -> "Roll back staged";
    };
  }

  private void loadSavedCommands(MutationRuns runs) {
    savedCommands.setText("Reading saved uncertain commands…");
    runs.readRecovery(site)
        .whenComplete((saved, failure) -> {
          Runnable show =
              () -> {
                if (!closed) showSavedCommands(saved, failure != null, runs.recoverySaveFailed());
              };
          if (SwingUtilities.isEventDispatchThread()) show.run();
          else SwingUtilities.invokeLater(show);
        });
  }

  private void showSavedCommands(
      List<MutationRecovery> saved, boolean readFailed, boolean saveFailed) {
    var text = new StringBuilder();
    if (saveFailed) text.append("Studio couldn’t save some uncertain commands.\n\n");
    if (readFailed) text.append("Studio couldn’t read saved uncertain commands.");
    else if (saved.isEmpty()) text.append("No earlier uncertain commands are saved for this site.");
    else
      for (var command : saved.reversed()) {
        appendSavedCommand(text, command);
        text.append("\n\n");
      }
    savedCommands.setText(text.toString().stripTrailing());
    savedCommands.setCaretPosition(0);
  }

  private static void appendSavedCommand(StringBuilder text, MutationRecovery command) {
    text.append(operationName(command.mode()));
    if (command.reviewedReceipt() != null)
      text.append(" applied change ").append(command.reviewedReceipt()).append(" from");
    text.append(" plan ").append(command.plan()).append(" on ").append(command.server());
    text.append("\nOutcome unknown.");
    String status = savedStatus(command.capturedStatus());
    if (!status.isEmpty()) text.append(' ').append(status);
    text.append("\nSeen by Studio: ").append(Dates.format(command.observedAt()));
    if (command.reportedReceipt() != null)
      text.append("\nReported record: ").append(command.reportedReceipt());
    var stages = command.stages();
    int omitted = Math.max(0, stages.size() - DISPLAY_LIMIT);
    if (omitted > 0) text.append("\nEarlier reported stages omitted: ").append(omitted);
    for (var stage : stages.subList(omitted, stages.size())) {
      boolean rollback = stage.reverses() != null;
      text.append("\nReported stage ").append(StagePresentation.number(stage.index()));
      text.append(": record ").append(stage.receipt());
      if (rollback)
        text.append(", rolls back ")
            .append(stage.reverses())
            .append(", ")
            .append(RollbackReport.requested(stage.cells()));
      else text.append(", cells ").append(stage.cells());
    }
  }

  private static String savedStatus(MutationOutcome.Status status) {
    return switch (status) {
      case REPORTED_FAULT -> "The engine reported a fault.";
      case REPORTED_REFUSAL -> "The engine reported a refusal after recording stages.";
      case REPORTED_SUCCESS ->
          "The engine reported completion. Studio couldn’t confirm it against the saved records.";
      case TERMINATION_UNCONFIRMED ->
          "Studio later confirmed that the command and its tracked child processes had stopped.";
      case INTERRUPTED -> "The command was interrupted.";
      case LIMITED -> "Studio reached the output limit.";
      case INVALID_UTF8 -> "The output contained invalid text.";
      case DRAIN_TIMEOUT -> "Studio couldn’t collect all the output in time.";
      case IO_FAILURE -> "Studio couldn’t read all the output.";
      case TOO_MANY_PROCESSES ->
          "Studio stopped the command because it started too many processes.";
      case UNKNOWN, REVIEW_REFUSED, STARTUP_FAILURE -> "";
    };
  }

  private static JTextArea details(String name) {
    var area = new JTextArea();
    area.setName(name);
    area.setEditable(false);
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    area.setRows(TEXT_LINES);
    return area;
  }

  private static JScrollPane scroll(JTextArea area) {
    var scroll = new JScrollPane(area);
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    return scroll;
  }

  static String historyStatus(MutationOutcome.Status status) {
    return switch (status) {
      case REVIEW_REFUSED -> "Not launched (review refused)";
      case STARTUP_FAILURE -> "Not launched (startup failed; outcome unknown)";
      case TERMINATION_UNCONFIRMED -> "May still be running";
      case REPORTED_SUCCESS -> "Reported completion";
      case REPORTED_REFUSAL -> "Reported refusal";
      case REPORTED_FAULT -> "Reported fault";
      case INTERRUPTED -> "Interrupted; outcome unknown";
      case LIMITED -> "Capture limited; outcome unknown";
      case INVALID_UTF8 -> "Invalid output; outcome unknown";
      case DRAIN_TIMEOUT -> "Output drain timed out; outcome unknown";
      case IO_FAILURE -> "Output read failed; outcome unknown";
      case TOO_MANY_PROCESSES -> "Stopped by Studio (too many processes); outcome unknown";
      case UNKNOWN -> "Outcome unknown";
    };
  }

  private static String historyStatus(MutationOutcome.Status status, boolean stoppedAfterCapture) {
    return stoppedAfterCapture ? "Stopped, outcome unknown" : historyStatus(status);
  }

  private static boolean stoppedAfterCapture(MutationRuns.Run run) {
    return run.terminationWasUnconfirmed() && !run.ownershipUnresolved();
  }

  private void showSelected() {
    var run = list.getSelectedValue();
    if (run == null) {
      runDetails.setText("Select a command to read its saved result, or inspect local records.");
      return;
    }
    var review = run.review();
    var text = new StringBuilder("Server: ").append(review.server().name());
    boolean stoppedAfterCapture = stoppedAfterCapture(run);
    if (run.running()) appendRunning(text, run);
    else appendFinished(text, run, stoppedAfterCapture);
    text.append("\n\nProcess reports and local records do not prove the current world state. ");
    if (review.mode() == MutationReview.Mode.APPLY)
      text.append("Fetch a new world snapshot to check an applied change. ");
    if (!stoppedAfterCapture)
      text.append(
          "If a command may still be running, check and stop it and its child processes before trying again.");
    text.append("\n\nCommand:\n")
        .append(new Invocation(review.executable(), review.site(), review.arguments()).preview());
    runDetails.setText(text.toString());
    runDetails.setCaretPosition(0);
  }

  private static void appendRunning(StringBuilder text, MutationRuns.Run run) {
    text.append(
        run.collectingEvidence()
            ? "\nReading the saved records and the ownership index."
            : "\nRunning. The result will appear when the command finishes.");
    appendProcessFlags(text, run.cancellationRequested(), run.deadlineReached());
  }

  private static void appendFinished(
      StringBuilder text, MutationRuns.Run run, boolean stoppedAfterCapture) {
    var review = run.review();
    var observation = run.observation().orElseThrow();
    var result =
        MutationOutcome.interpret(
            observation, review.mode(), review.artifact(), review.server().name());
    boolean reportedSuccess = result.status() == MutationOutcome.Status.REPORTED_SUCCESS;
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    text.append("\nStatus: ").append(historyStatus(result.status(), stoppedAfterCapture));
    if (result.completeness() == MutationOutcome.Completeness.PARTIAL)
      text.append("\nOnly part of the engine report could be used.");
    if (stoppedAfterCapture)
      text.append(
          "\nAfter collecting the result, Studio confirmed that the command and the child processes it tracked had stopped.");
    else if (!reportedSuccess) text.append('\n').append(result.summary());
    else {
      var choice = MutationEventDisplay.readChoice(run.readChoice());
      if (!choice.isEmpty()) text.append('\n').append(choice);
    }
    appendProcessFlags(text, observation.cancellationRequested(), observation.deadlineReached());
    MutationEventDisplay.appendReport(text, result, review.mode());
    if (reportedSuccess && apply) text.append("\n\n").append(result.summary());
    run.evidence().ifPresent(evidence -> appendLocalEvidence(text, evidence));
  }

  private static void appendProcessFlags(
      StringBuilder text, boolean cancellationRequested, boolean deadlineReached) {
    if (cancellationRequested) text.append("\nCancellation was requested.");
    if (deadlineReached) text.append("\nThe local time limit was reached.");
  }

  private static void appendLocalEvidence(StringBuilder text, MutationEvidence.Result evidence) {
    text.append("\n\nSaved local results read at ")
        .append(evidence.observedAt())
        .append(": ")
        .append(evidence.status())
        .append('\n')
        .append(evidence.reason());
    if (evidence.store() != null)
      text.append("\nSaved records: ").append(evidence.store().status());
    if (evidence.index() != null)
      text.append("\nOwnership index: ").append(evidence.index().status());
    for (var match : evidence.events().stream().limit(DISPLAY_LIMIT).toList())
      text.append('\n')
          .append(match.receiptId())
          .append(": ")
          .append(match.status())
          .append("; ")
          .append(match.reason());
    if (evidence.events().size() > DISPLAY_LIMIT) text.append("\nAdditional matches omitted.");
    text.append("\nNew record IDs (origin unknown): ")
        .append(evidence.newReceipts().stream().limit(DISPLAY_LIMIT).toList());
    text.append("\nChanged record IDs (origin unknown): ")
        .append(evidence.changedReceipts().stream().limit(DISPLAY_LIMIT).toList());
    if (evidence.newReceipts().size() > DISPLAY_LIMIT
        || evidence.changedReceipts().size() > DISPLAY_LIMIT)
      text.append("\nAdditional record IDs omitted.");
  }

  private void inspectRecords() {
    if (closed || worker != null) return;
    long request = ++generation;
    records.setText("Inspecting local records…");
    refresh.setEnabled(false);
    worker =
        new SwingWorker<>() {
          @Override
          protected RecoveryInspection.Result doInBackground() {
            return inspect.inspect(site);
          }

          @Override
          protected void done() {
            if (closed || request != generation) return;
            worker = null;
            refresh.setEnabled(true);
            try {
              showRecords(get());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              records.setText("Local inspection was interrupted; status unknown.");
            } catch (ExecutionException | RuntimeException e) {
              records.setText("Local inspection failed; status unknown.");
            }
          }
        };
    worker.execute();
  }

  private void showRecords(RecoveryInspection.Result result) {
    var store = result.store();
    var text =
        new StringBuilder("Local files for ")
            .append(result.site())
            .append("\nInspection started: ")
            .append(result.observedAt());
    text.append("\nSaved records: ").append(store.status()).append("; ").append(store.reason());
    text.append("\nPending index marker: ")
        .append(
            store.pendingIndex()
                ? "Recorded"
                : (store.acceptedReceipts().isPresent() ? "Not recorded" : "Unknown"));
    var candidates = store.reconciliation();
    text.append("\nRecords needing repair: ")
        .append(
            store.acceptedReceipts().isPresent()
                ? candidates.size()
                : "Unknown; store inspection incomplete");
    for (var candidate : candidates.stream().limit(DISPLAY_LIMIT).toList())
      text.append("\n")
          .append(candidate.id())
          .append("; ")
          .append(candidate.kind())
          .append("; ")
          .append(candidate.state());
    if (candidates.size() > DISPLAY_LIMIT) text.append("\nAdditional candidates omitted.");
    result
        .index()
        .ifPresentOrElse(
            index ->
                text.append("\nOwnership index: ")
                    .append(index.status())
                    .append("; ")
                    .append(index.reason()),
            () -> text.append("\nOwnership index: Unknown; the saved records are unavailable."));
    text.append(
        "\n\nRecords are sampled separately and may change during or after inspection. They do not prove the current world state or who created the files.");
    records.setText(text.toString());
    records.setCaretPosition(0);
  }

  private void cancelInspection() {
    generation++;
    if (worker != null) {
      worker.cancel(true);
      worker = null;
      records.setText("Inspection cancelled after selection changed; status unknown.");
      refresh.setEnabled(!closed);
    }
  }

  public void close() {
    closed = true;
    stopLateExit.run();
    cancelInspection();
    refresh.setEnabled(false);
  }
}
