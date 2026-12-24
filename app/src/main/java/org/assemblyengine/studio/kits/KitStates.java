package org.assemblyengine.studio.kits;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.UnreadReply;

/// The blocks of a section with the way they connect, as the engine says for the grid as painted.
/// Studio has no rule of its own for how blocks connect, so until an answer comes, and for a cell
/// painted since the last one, a cell is drawn as the kit writes it.
///
/// One question is out at a time, and painting meanwhile asks again once it is answered. A cell
/// painted but not saved is asked about in the text a save would write, which the engine gives.
///
/// An answer comes from the engine's last checked compile, or says the blocks are as written while
/// it has none. The same question is therefore asked again when that compile changes: after the
/// first check, after another world snapshot or block list is checked, and after a restart.
///
/// Used on the event thread.
final class KitStates {
  private static final int METHOD_NOT_FOUND = -32601;

  /// @param original the kit's text as last read or written
  /// @param painted whether cells have been painted since, so the text to ask about differs
  /// @param section which section of `grids` to ask about
  record Question(String original, boolean painted, EngineKits.Grids grids, int section) {
    private Contributions.Section shown() {
      return grids.kit().sections().get(section);
    }

    private Key key() {
      return new Key(original, shown().name(), shown().cells());
    }
  }

  private record Key(String original, String section, List<String> cells) {}

  private record Answer(String section, List<String> cells, EngineKits.Shown shown) {}

  /// What an answer depends on besides the question.
  ///
  /// @param compile the snapshot of the engine's last checked compile as Studio knows it, or null
  /// @param checked whether this connection has finished a check
  private record Source(long connection, String compile, boolean checked) {
    static Source of(LanguageServer engine) {
      return new Source(
          engine.connectionGeneration(),
          engine.elementsSnapshot().orElse(null),
          engine.completedDesignCheck().isPresent());
    }

    /// Whether the engine may answer otherwise than it did when asked from here.
    ///
    /// @param answered the compile the answer came from, or null when it came from none
    boolean outdated(Source now, String answered) {
      if (now.connection != connection) return true;
      // The answer can come from a compile Studio had not heard of yet when it asked.
      if (answered != null && answered.equals(now.compile)) return false;
      // A check that has published no compile gives the engine nothing new to answer from.
      if (now.checked != checked) return now.compile != null;
      // Until a connection's first check ends, the engine has no compile to answer from.
      return checked && !Objects.equals(now.compile, compile);
    }
  }

  private final LanguageServer engine;
  private final EngineKits kits;
  private final KitPainting painting;
  private final Runnable changed;
  private Question wanted;
  // What was last asked and what the engine had then, so it is not asked twice.
  private Key asked;
  private Source askedOf;
  private boolean waiting;
  private boolean stopped;
  private Answer answer;
  // The connection whose engine said it doesn't know the request.
  private long unknownOn = -1;
  // Why the last question got no answer: the engine wasn't ready, or what failed it.
  private String unready;
  private String failed;

  /// @param painting gives the text of unsaved painting, or null for a kit that takes none
  /// @param changed told when an answer or the note may have changed
  KitStates(LanguageServer engine, KitPainting painting, Runnable changed) {
    this.engine = Objects.requireNonNull(engine);
    this.kits = new EngineKits(engine);
    this.painting = painting;
    this.changed = changed;
  }

  /// Follows the section as it is now painted.
  void follow(Question question) {
    wanted = question;
    ask();
  }

  /// The engine's state changed.
  void retry() {
    ask();
  }

  /// Drops every answer still to come.
  void stop() {
    stopped = true;
  }

  /// The engine's block for the cell at `at` of the section named `section`, or null when the last
  /// answer doesn't speak for what is painted there now.
  EngineKits.Block block(String section, int at, String paint) {
    if (answer == null || !answer.section().equals(section)) return null;
    if (at >= answer.cells().size() || !answer.cells().get(at).equals(paint)) return null;
    return answer.shown().blocks().get(at);
  }

  /// Whether the blocks of the last answer come from a checked compile, rather than as written.
  boolean compiled() {
    return answer != null && answer.shown().snapshot() != null;
  }

  /// Why blocks on the screen may not be connected as the engine would place them, and what is
  /// drawn in their place, or null while there is nothing to say.
  String note() {
    if (wanted == null) return null;
    var why = whyNot();
    if (why == null) return null;
    var blocks = why.contains("blocks") ? "they’re" : "blocks are";
    return why
        + (showsConnected()
            ? ", so " + blocks + " drawn as last connected, and newly painted ones as written."
            : ", so " + blocks + " drawn as written.");
  }

  /// Why the engine has not connected what is painted, or null when it has or is about to.
  private String whyNot() {
    if (unready != null) return unready;
    if (engine.connectionGeneration() == unknownOn)
      return "This engine can’t say how blocks connect";
    if (failed != null) return failed;
    if (answer == null || answer.shown().snapshot() != null) return null;
    if (engine.completedDesignCheck().isEmpty()) return "The engine is still checking the design";
    var context = engine.chosenContext();
    if (context.map(chosen -> chosen.snapshot() == null || chosen.registry() == null).orElse(true))
      return "No world snapshot and block list are chosen";
    if (engine.diagnostics().stream().anyMatch(SolveStanding::designError))
      return "The design has findings";
    return "The engine has no checked design to connect with";
  }

  /// Whether any cell on the screen is drawn as the engine connected it.
  private boolean showsConnected() {
    if (answer == null || answer.shown().snapshot() == null) return false;
    var shown = wanted.shown();
    return IntStream.range(0, shown.cells().size())
        .anyMatch(at ->
            !shown.cells().get(at).isEmpty()
                && block(shown.name(), at, shown.cells().get(at)) != null);
  }

  private void ask() {
    if (stopped || waiting || wanted == null) return;
    var state = EngineKits.unready(engine.state());
    if (state != null) {
      settle(state.substring(0, state.length() - 1), failed);
      return;
    }
    var source = Source.of(engine);
    if (source.connection() == unknownOn) {
      forget();
      return;
    }
    var key = wanted.key();
    if (key.equals(asked)) {
      var answered = answeredBy();
      if (!askedOf.outdated(source, answered)) {
        // Studio has caught up with the compile that answered, so the next change is one from it.
        // The compile named when asking can come back under the same name, and would pass for none.
        if (answered != null && answered.equals(source.compile())) askedOf = source;
        return;
      }
    }
    asked = key;
    askedOf = source;
    waiting = true;
    settle(null, failed);
    var question = wanted;
    CompletableFuture<String> written;
    try {
      written = text(question);
    } catch (RuntimeException | Error failure) {
      notAsked(failure);
      return;
    }
    written
        .thenCompose(text -> kits.section(text, question.shown().name()))
        .whenComplete((shown, failure) -> answered(question, shown, failure));
  }

  /// Ends a question that could not be put at all. Left waiting, the preview would never ask again.
  private void notAsked(Throwable failure) {
    waiting = false;
    StudioDiagnostics.record("kit question not asked error=" + failure.getClass().getSimpleName());
    settle(
        null,
        (failure instanceof OutOfMemoryError
                ? "Studio ran out of memory asking the engine"
                : "Studio couldn’t ask the engine")
            + " how these blocks connect");
  }

  /// What an earlier engine answered is not what this one, which can't say, would.
  private void forget() {
    boolean shown = answer != null;
    answer = null;
    settle(null, null);
    if (shown) changed.run();
  }

  /// The compile the answer to the last question came from, or null.
  private String answeredBy() {
    return answer == null || failed != null || !answer.cells().equals(asked.cells())
        ? null
        : answer.shown().snapshot();
  }

  private void settle(String nextUnready, String nextFailed) {
    if (Objects.equals(unready, nextUnready) && Objects.equals(failed, nextFailed)) return;
    unready = nextUnready;
    failed = nextFailed;
    changed.run();
  }

  private CompletableFuture<String> text(Question question) {
    if (!question.painted() || painting == null)
      return CompletableFuture.completedFuture(question.original());
    return painting
        .paint(question.original(), question.grids())
        .thenApply(painted -> {
          // Studio's own failure to read the reply is kept, so the note doesn't blame the engine.
          if (painted.failure() instanceof UnreadReply unread) throw unread;
          if (painted.refusal() != null) throw new IllegalStateException(painted.refusal());
          return painted.text();
        });
  }

  private void answered(Question question, EngineKits.Shown shown, Throwable failure) {
    waiting = false;
    if (stopped) return;
    var section = question.shown();
    if (failure == null && shown.blocks().size() == section.cells().size()) {
      answer = new Answer(section.name(), section.cells(), shown);
      failed = null;
    } else refused(failure);
    changed.run();
    ask();
  }

  private void refused(Throwable failure) {
    var cause = EngineKits.cause(failure);
    if (cause instanceof ServeRefusal refusal && refusal.code() == METHOD_NOT_FOUND)
      unknownOn = askedOf.connection();
    else if (cause instanceof UnreadReply unread)
      failed = unread.getMessage().substring(0, unread.getMessage().length() - 1);
    // A restart is no verdict on the blocks, and the connection that replaces this one is asked.
    else if (!(cause instanceof LanguageServer.EngineRestartedException))
      failed = "The engine couldn’t work out how these blocks connect";
  }
}
