package org.assemblyengine.studio.workspace.command;

import java.util.Objects;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageServer.SavedInput;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// A failed attempt to select saved inputs. Only a refusal that identifies a single input allows
/// Studio to point to its chooser. The caller knows whether a retry restores saved inputs or
/// repeats a new selection.
public record SavedInputFailure(@Nullable SavedInput input, String description, String details) {
  public static final String RETRY_SAVED = "language.retry-saved-files";
  public static final String RETRY_SELECTION = "language.retry-selection";

  public static SavedInputFailure decode(Throwable failure) {
    var cause = WorkspaceEngine.unwrap(failure);
    return new SavedInputFailure(
        rejectedInput(cause), describe(cause), WorkspaceEngine.failureDetails(cause));
  }

  public String savedHeadline() {
    return input == null
        ? "Studio couldn’t select the previous world snapshot or block list."
        : description;
  }

  public String recoveryAction(String retryAction) {
    return input == null ? retryAction : changeAction(input);
  }

  public String recoveryLabel() {
    return input == null ? "Retry" : Actions.get(changeAction(input)).name();
  }

  public static String changeAction(SavedInput input) {
    return switch (input) {
      case SNAPSHOT -> "engine.change-snapshot";
      case BLOCK_LIST -> "engine.change-block-list";
    };
  }

  public static @Nullable SavedInput rejectedInput(Throwable failure) {
    return switch (failedInput(failure)) {
      case "snapshot" -> SavedInput.SNAPSHOT;
      case "registry" -> SavedInput.BLOCK_LIST;
      case null, default -> null;
    };
  }

  public static @Nullable String failedInput(Throwable failure) {
    return WorkspaceEngine.unwrap(failure) instanceof ServeRefusal refusal
        ? refusal.failedInput()
        : null;
  }

  public static String describe(Throwable failure) {
    var cause = WorkspaceEngine.unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.describe();
    if (cause instanceof TimeoutException) return "The engine didn’t answer in time.";
    // A request failure is always made with a headline.
    if (cause instanceof LiveLanguageServer.RequestFailure request)
      return Objects.requireNonNull(request.getMessage());
    return "Studio couldn’t set the world snapshot or block list.";
  }
}
