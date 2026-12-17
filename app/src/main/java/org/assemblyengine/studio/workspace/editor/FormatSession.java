package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.SiteCommandOwnership;

/** Owns formatter admission and reconciliation for one Studio session. */
public final class FormatSession {
  /// Whether a format may run: the reservation that lets it, or the reason it may not.
  public record Admission(Reservation reservation, String refusal, String details) {
    public Admission(Reservation reservation, String refusal) {
      this(reservation, refusal, null);
    }
  }

  /// What a format's reconciliation reported for the open documents, and whether it finished.
  public record Reconciliation(List<String> documents, boolean complete) {
    public Reconciliation {
      documents = List.copyOf(documents);
    }
  }

  private record Participant(EditorPanel editor, Path path) {}

  private record Captured(EditorPanel editor, List<EditorPanel.FormatTab> tabs) {}

  private record Read(EditorPanel editor, List<EditorPanel.FormatRead> tabs) {}

  private final SiteCommandOwnership ownership;
  private final SessionOperations operations;
  private final Function<EditorPanel.FormatTab, EditorPanel.FormatRead> reader;
  private final List<EditorPanel> editors = new ArrayList<>();
  private boolean reserved;

  public FormatSession(SiteCommandOwnership ownership, SessionOperations operations) {
    this(ownership, operations, EditorPanel::formatRead);
  }

  public FormatSession(
      SiteCommandOwnership ownership,
      SessionOperations operations,
      Function<EditorPanel.FormatTab, EditorPanel.FormatRead> reader) {
    this.ownership = Objects.requireNonNull(ownership);
    this.operations = Objects.requireNonNull(operations);
    this.reader = Objects.requireNonNull(reader);
  }

  boolean uses(SiteCommandOwnership candidate) {
    return ownership == candidate;
  }

  private static void edt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Expected the UI thread.");
  }

  public void register(EditorPanel editor) {
    edt();
    if (reserved)
      throw new IllegalStateException("Wait for formatting and editor updates to finish.");
    editors.add(editor);
  }

  public void unregister(EditorPanel editor) {
    edt();
    if (reserved) return;
    editors.remove(editor);
  }

  /** Refuses pending or dirty session work and resolves site identity off the EDT. */
  public void reserve(Path root, Consumer<Admission> completed) {
    edt();
    Objects.requireNonNull(root);
    Objects.requireNonNull(completed);
    if (reserved || operations.pending() || editors.stream().anyMatch(EditorPanel::isBusy)) {
      completed.accept(
          new Admission(null, "Wait for site and file operations or formatting to finish."));
      return;
    }
    if (editors.stream().anyMatch(EditorPanel::diskOwnedElsewhere)) {
      completed.accept(new Admission(null, "Wait for the agent to finish before formatting."));
      return;
    }
    if (editors.stream().anyMatch(EditorPanel::dirty)) {
      completed.accept(
          new Admission(
              null, "Save or discard unsaved changes in all open sites before formatting."));
      return;
    }
    try {
      ownership.begin();
    } catch (IllegalStateException e) {
      completed.accept(new Admission(null, "Studio is preparing to quit."));
      return;
    }
    reserved = true;
    operations.setFormatLocked(true);
    try {
      editors.forEach(editor -> editor.formatEditing(false));
      var participants = editors.stream().map(e -> new Participant(e, e.formatSite())).toList();
      Thread.ofVirtual()
          .name("studio-format-admission")
          .start(() -> resolve(root, participants, completed));
    } catch (RuntimeException | Error failure) {
      ownership.end();
      unlock();
      completed.accept(
          new Admission(null, "Studio couldn’t prepare to format the site.", failure.toString()));
    }
  }

  private void resolve(Path root, List<Participant> participants, Consumer<Admission> completed) {
    SiteCommandOwnership.Lease lease = null;
    Path canonical = null;
    String error = null;
    String details = null;
    var matched = new ArrayList<EditorPanel>();
    var resolvedParticipants = new ArrayList<Path>();
    try {
      canonical = ownership.resolve(root);
      for (var participant : participants) {
        Path participantRoot = ownership.resolve(participant.path());
        resolvedParticipants.add(participantRoot);
        if (participantRoot.equals(canonical)) matched.add(participant.editor());
      }
      lease = ownership.acquire(canonical);
      if (lease == null) error = "Another command is using this site. Wait for it to finish.";
      else if (!canonical.equals(ownership.resolve(root)))
        error = "Site location changed. Reopen the site and try again.";
      else
        for (int index = 0; index < participants.size(); index++) {
          if (!ownership
              .resolve(participants.get(index).path())
              .equals(resolvedParticipants.get(index))) {
            error = "An open site location changed. Reopen it and try again.";
            break;
          }
        }
    } catch (IOException | RuntimeException e) {
      error = "Studio couldn’t find an open site’s folder. Reopen the site before trying again.";
      details = e.toString();
    }
    var acquired = lease;
    var resolved = canonical;
    var refusal = error;
    var failureDetails = details;
    SwingUtilities.invokeLater(() -> {
      ownership.end();
      if (refusal != null) {
        if (acquired != null) acquired.release();
        unlock();
        completed.accept(new Admission(null, refusal, failureDetails));
        return;
      }
      if (editors.stream().anyMatch(EditorPanel::dirty)) {
        acquired.release();
        unlock();
        completed.accept(
            new Admission(
                null, "An editor changed during preparation. Save or discard changes and retry."));
        return;
      }
      List<Captured> captures;
      try {
        captures = matched.stream().map(e -> new Captured(e, e.formatSnapshot())).toList();
      } catch (RuntimeException e) {
        acquired.release();
        unlock();
        completed.accept(
            new Admission(
                null,
                "Studio couldn’t prepare the open design files for formatting.",
                e.toString()));
        return;
      }
      // The callback may start a writer before throwing, so retain ownership on callback
      // failure.
      completed.accept(new Admission(new Reservation(resolved, acquired, captures), null));
    });
  }

  private void unlock() {
    // Keep admission closed until every editor has been unlocked, including reentrant
    // notifications.
    editors.forEach(editor -> editor.formatEditing(true));
    for (var editor : List.copyOf(editors)) editor.finishFormat();
    editors.removeIf(EditorPanel::formatDisposed);
    operations.setFormatLocked(false);
    reserved = false;
    for (var editor : List.copyOf(editors)) {
      try {
        editor.formatNotify();
      } catch (RuntimeException ignored) {
        // An observer cannot undo the completed ownership transition.
      }
    }
  }

  /** Retains the original lease until confirmed termination and reconciliation. */
  public final class Reservation {
    private final Path canonicalRoot;
    private final SiteCommandOwnership.Lease lease;
    private final List<Captured> captured;
    private boolean reconciling;
    private boolean unconfirmed;

    private Reservation(Path root, SiteCommandOwnership.Lease lease, List<Captured> captured) {
      canonicalRoot = root;
      this.lease = lease;
      this.captured = List.copyOf(captured);
    }

    public Path canonicalRoot() {
      return canonicalRoot;
    }

    public SiteCommandOwnership.Lease lease() {
      return lease;
    }

    public void retainUnconfirmed() {
      edt();
      unconfirmed = true;
    }

    public CompletionStage<CommandReport> reconcile(CommandReport report) {
      Objects.requireNonNull(report);
      var completion = new CompletableFuture<CommandReport>();
      SwingUtilities.invokeLater(() -> {
        try {
          if (!report.lifecycle().terminationConfirmed()) {
            retainUnconfirmed();
            completion.complete(report);
            return;
          }
          reconcileAfterTermination(result -> {
            if (!result.complete()) {
              completion.completeExceptionally(
                  new IllegalStateException(String.join("\n", result.documents())));
            } else {
              completion.complete(
                  new CommandReport(
                      report.summary()
                          + "\n\nEditor updates\n"
                          + String.join("\n", result.documents()),
                      report.stdout(),
                      report.stderr(),
                      report.lifecycle(),
                      report.observation(),
                      report.headline()));
            }
          });
        } catch (RuntimeException failure) {
          completion.completeExceptionally(failure);
        }
      });
      return completion;
    }

    public void reconcileAfterTermination(Consumer<Reconciliation> completed) {
      edt();
      if (reconciling || unconfirmed)
        throw new IllegalStateException("Open editors cannot be updated.");
      reconciling = true;
      Thread.ofVirtual()
          .name("studio-format-reconciliation")
          .start(() -> {
            try {
              var reads =
                  captured.stream()
                      .map(c -> new Read(c.editor(), c.tabs().stream().map(reader).toList()))
                      .toList();
              SwingUtilities.invokeLater(() -> {
                var results = new ArrayList<String>();
                try {
                  for (var read : reads)
                    for (var tab : read.tabs()) results.add(read.editor().formatAdopt(tab));
                  unlock();
                  lease.release();
                } catch (RuntimeException e) {
                  completed.accept(
                      new Reconciliation(
                          List.of(
                              "Open editors could not be updated. This site stays blocked: " + e),
                          false));
                  return;
                }
                completed.accept(new Reconciliation(results, true));
              });
            } catch (RuntimeException e) {
              SwingUtilities.invokeLater(() ->
                  completed.accept(
                      new Reconciliation(
                          List.of(
                              "Open editors could not be updated. This site stays blocked: " + e),
                          false)));
            }
          });
    }
  }
}
