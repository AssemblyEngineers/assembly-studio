package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.CompletionException;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.jspecify.annotations.Nullable;

/// Asks the engine what a solve of everything out of date would run, for the state of the design
/// the preview stands over. An answer is given only while that state holds, so that an old order is
/// never shown as the current one, and is asked for only of a design the engine has bound. Used on
/// the event dispatch thread.
final class SolveOrder {
  /// What the engine has said about the design as it is now.
  sealed interface Answer {
    /// The engine is checking the design, so there is nothing to ask about yet.
    record Checking() implements Answer {}

    /// The question is on its way.
    record Asking() implements Answer {}

    /// The check ended and the engine's answers still do not describe the design: it did not bind,
    /// or it has never bound.
    record NotCurrent() implements Answer {}

    /// Studio's engine stopped the check of the design as it is now, so whether it binds is not
    /// known.
    ///
    /// @param why the stop's own sentence
    record Stopped(String why) implements Answer {}

    record Listed(JobClient.Pending pending) implements Answer {}

    /// The engine is older than the question.
    record Unsupported() implements Answer {}

    /// @param why a sentence for the builder
    record Failed(String why) implements Answer {}
  }

  private static final long METHOD_NOT_FOUND = -32601;
  // The request has no parameters to be wrong. Engines from before it read any unknown job method
  // as one that lacks its job id, and say so with this.
  private static final long INVALID_PARAMS = -32602;

  /// What an answer belongs to. A change of any of these asks again.
  private record Design(long connection, long source, long revision, String snapshot) {}

  private final LanguageServer language;
  private final JobClient jobs;
  private final Runnable answered;
  private @Nullable Design asked;
  private Answer answer = new Answer.Asking();
  private long unsupported = -1;

  /// @param answered told on the event dispatch thread when an answer has arrived
  SolveOrder(LanguageServer language, Runnable answered) {
    this.language = language;
    jobs = new JobClient(ServeChannel.over(language));
    this.answered = answered;
  }

  /// The answer for the design as it is now, asking for it when there is none. Never waits.
  Answer current() {
    long connection = language.connectionGeneration();
    boolean older = connection == unsupported;
    // Until the check ends the engine would answer about the design as it was before.
    if (language.checkingDesign() || !language.checkedWithChosenInputs()) {
      forget();
      return older ? new Answer.Unsupported() : new Answer.Checking();
    }
    // A stop leaves the status of the check before it, which says nothing about this one.
    var stop = language.checkStop();
    if (stop.isPresent()) {
      forget();
      return new Answer.Stopped(stop.get().sentence());
    }
    // After a check that did not bind, it answers from the last design that did.
    if (!language.designCurrent()) {
      forget();
      return new Answer.NotCurrent();
    }
    if (older) return new Answer.Unsupported();
    var design =
        new Design(
            connection,
            language.designSourceRevision(),
            language.elementsRevision(),
            language.elementsSnapshot().orElse(""));
    if (!design.equals(asked)) ask(design);
    return answer;
  }

  /// Drops the answer, so that the next read asks again. Solver data on disk can change what a run
  /// would refuse without changing the design.
  void forget() {
    asked = null;
  }

  private void ask(Design design) {
    asked = design;
    answer = new Answer.Asking();
    jobs.onConnection(design.connection())
        .pending()
        .whenComplete(
            (result, failure) -> SwingUtilities.invokeLater(() -> finish(design, result, failure)));
  }

  private void finish(
      Design design, JobClient.@Nullable Pending result, @Nullable Throwable failure) {
    if (!design.equals(asked)) return;
    // A request that didn't fail has its result.
    answer =
        failure == null
            ? new Answer.Listed(requireNonNull(result))
            : failed(design.connection(), failure);
    answered.run();
  }

  private Answer failed(long connection, Throwable failure) {
    var cause =
        failure instanceof CompletionException wrapped && wrapped.getCause() != null
            ? wrapped.getCause()
            : failure;
    var refusal = cause instanceof ServeError error ? error : null;
    if (refusal != null
        && (refusal.code() == METHOD_NOT_FOUND || refusal.code() == INVALID_PARAMS)) {
      unsupported = connection;
      return new Answer.Unsupported();
    }
    StudioDiagnostics.warn("The solve order could not be listed", TraceOnly.of(cause));
    var why = "Studio couldn’t list the elements.";
    return new Answer.Failed(refusal == null ? why : why + " " + refusal.describe());
  }
}
