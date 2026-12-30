package org.assemblyengine.studio.workspace.site;

import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer.CheckStop;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.jspecify.annotations.Nullable;

/// Why the Site tree has nothing to list under its design files. Each case names a different next
/// step, so none stands in for another.
///
/// @param kind which case this is
/// @param text the sentence to show
/// @param offersNewFile whether creating a design file is the way forward
public record SiteStatus(Kind kind, String text, boolean offersNewFile) {
  enum Kind {
    NO_FILES,
    NO_DESIGN,
    LOADING,
    ENGINE_OFF,
    CHECK_STOPPED,
    FINDINGS,
    PAUSED,
    NO_ELEMENTS
  }

  /// What the engine and the files say, with nothing assumed beyond them.
  ///
  /// @param hasElements whether any design file has an element or declaration row, including ones
  ///   the engine listed before it restarted
  /// @param stop the stop of the current check, when there is one; its own sentence names what to
  ///   do next
  /// @param hasFindings whether the engine reports any finding
  /// @return null when there are rows to show
  public static @Nullable SiteStatus of(
      boolean hasFiles,
      boolean hasDesigns,
      boolean hasElements,
      State engine,
      Optional<CheckStop> stop,
      boolean hasFindings) {
    if (!hasFiles) return new SiteStatus(Kind.NO_FILES, "This site has no files yet.", true);
    if (!hasDesigns)
      return new SiteStatus(
          Kind.NO_DESIGN,
          "This site has no design file yet. Elements appear here once one exists.",
          true);
    if (hasElements) return null;
    return switch (engine) {
      case RELOADING ->
          plain(Kind.LOADING, "Loading the design. Elements appear here when the engine is ready.");
      case STOPPED, UNAVAILABLE ->
          plain(
              Kind.ENGINE_OFF,
              "No elements to list. The engine is not running, so Studio can’t read the design.");
      // The engine pauses for stale elements, which a stopped check and findings both cause.
      case PAUSED -> paused(stop, hasFindings);
      case READY -> plain(Kind.NO_ELEMENTS, "The design has no elements yet.");
    };
  }

  private static SiteStatus paused(Optional<CheckStop> stop, boolean hasFindings) {
    if (stop.isPresent()) return plain(Kind.CHECK_STOPPED, stop.get().sentence());
    if (hasFindings)
      return plain(
          Kind.FINDINGS,
          "No elements to list. The design has findings. Fix them and the check can list"
              + " elements.");
    return plain(
        Kind.PAUSED, "No elements to list. The engine paused the check and has not said why.");
  }

  private static SiteStatus plain(Kind kind, String text) {
    return new SiteStatus(kind, text, false);
  }
}
