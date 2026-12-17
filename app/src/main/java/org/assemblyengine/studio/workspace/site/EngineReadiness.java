package org.assemblyengine.studio.workspace.site;

import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;

/// Whether the engine can receive authoring work, extension jobs and tools alike.
///
/// Findings in the design put the language server in [LanguageServer.State#PAUSED], which says
/// nothing against the engine: it still answers requests against its retained binding and refuses
/// the ones it cannot admit in its own words. Studio therefore declines locally only when no engine
/// is running to ask.
public final class EngineReadiness {
  public static final String STARTING = "The engine is starting.";
  public static final String NOT_RUNNING = "Start the engine to use this action.";

  private EngineReadiness() {}

  public static boolean stopped(LanguageServer lsp) {
    var state = lsp.state();
    return state == LanguageServer.State.STOPPED
        || state == LanguageServer.State.UNAVAILABLE
            && lsp instanceof LanguageServerSession session
            && !session.command().isEmpty();
  }

  /// Whether a request can reach the engine in this state.
  public static boolean accepts(LanguageServer.State state) {
    return refusal(state).isEmpty();
  }

  /// Why a request cannot reach the engine in this state, or empty when it can.
  public static Optional<String> refusal(LanguageServer.State state) {
    return switch (state) {
      case READY, PAUSED -> Optional.empty();
      case RELOADING -> Optional.of(STARTING);
      case STOPPED, UNAVAILABLE -> Optional.of(NOT_RUNNING);
    };
  }
}
