package org.assemblyengine.studio.workspace;

import java.io.UncheckedIOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageServer.SavedInput;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;

/// A failed attempt to select saved inputs. Only a refusal that identifies a single input allows
/// Studio to point to its chooser. The caller knows whether a retry restores saved inputs or
/// repeats a new selection.
record SavedInputFailure(SavedInput input, String description, String details) {
  static final String RETRY_SAVED = "language.retry-saved-files";
  static final String RETRY_SELECTION = "language.retry-selection";

  static SavedInputFailure decode(Throwable failure) {
    var cause = unwrap(failure);
    return new SavedInputFailure(rejectedInput(cause), describe(cause), details(cause));
  }

  String savedHeadline() {
    return input == null
        ? "Studio couldn’t select the previous world snapshot or block list."
        : description;
  }

  String recoveryAction(String retryAction) {
    return input == null ? retryAction : changeAction(input);
  }

  String recoveryLabel() {
    return input == null ? "Retry" : Actions.get(changeAction(input)).name();
  }

  static String changeAction(SavedInput input) {
    return switch (input) {
      case SNAPSHOT -> "engine.change-snapshot";
      case BLOCK_LIST -> "engine.change-block-list";
    };
  }

  static SavedInput rejectedInput(Throwable failure) {
    return switch (failedInput(failure)) {
      case "snapshot" -> SavedInput.SNAPSHOT;
      case "registry" -> SavedInput.BLOCK_LIST;
      case null, default -> null;
    };
  }

  static String failedInput(Throwable failure) {
    return unwrap(failure) instanceof ServeRefusal refusal ? refusal.failedInput() : null;
  }

  static String describe(Throwable failure) {
    var cause = unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.describe();
    if (cause instanceof TimeoutException) return "The engine didn’t answer in time.";
    if (cause instanceof LiveLanguageServer.RequestFailure request) return request.getMessage();
    return "Studio couldn’t set the world snapshot or block list.";
  }

  static String details(Throwable failure) {
    var cause = unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.details();
    if (cause instanceof LiveLanguageServer.RequestFailure request) return request.details();
    if (cause instanceof LiveLanguageServer.RequestTimeout timeout) return timeout.details();
    return cause.toString();
  }

  static Throwable unwrap(Throwable failure) {
    while ((failure instanceof CompletionException || failure instanceof UncheckedIOException)
        && failure.getCause() != null) failure = failure.getCause();
    return failure;
  }
}
