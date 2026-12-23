package org.assemblyengine.studio.kits;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;

/// The blocks of a section with the way they connect, as the engine says for the grid as painted.
/// Studio has no rule of its own for how blocks connect, so until an answer comes, and for a cell
/// painted since the last one, a cell is drawn as the kit writes it.
///
/// One question is out at a time, and painting meanwhile asks again once it is answered. A cell
/// painted but not saved is asked about in the text a save would write, which the engine gives.
///
/// Used on the event thread.
final class KitStates {
  private static final int METHOD_NOT_FOUND = -32601;
  private static final String AS_WRITTEN = "so they’re drawn as written.";
  private static final String UNKNOWN = "This engine can’t say how blocks connect, " + AS_WRITTEN;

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

  private record Answer(String section, List<String> cells, List<EngineKits.Block> blocks) {}

  private final LanguageServer engine;
  private final EngineKits kits;
  private final KitPainting painting;
  private final Runnable changed;
  private Question wanted;
  // What was last asked, and on which connection, so it is not asked twice.
  private Key asked;
  private long askedOn;
  // The connection whose engine said it doesn't know the request.
  private long unknownOn = -1;
  private boolean waiting;
  // Whether the last question found the engine not ready, so a change of its state asks again.
  private boolean unanswered;
  private boolean stopped;
  private Answer answer;
  private String note;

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
    if (engine.connectionGeneration() == askedOn && !unanswered) return;
    asked = null;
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
    return answer.blocks().get(at);
  }

  /// Why the blocks are drawn as the kit writes them, or null while there is nothing to say.
  String note() {
    return note;
  }

  private void ask() {
    if (stopped || waiting || wanted == null) return;
    var unready = EngineKits.unready(engine.state());
    unanswered = unready != null;
    if (unready != null) {
      asked = null;
      say(unready + " Blocks are drawn as written.");
      return;
    }
    long generation = engine.connectionGeneration();
    if (generation == unknownOn) {
      askedOn = generation;
      say(UNKNOWN);
      return;
    }
    var key = wanted.key();
    if (key.equals(asked) && generation == askedOn) return;
    asked = key;
    askedOn = generation;
    waiting = true;
    say(null);
    var question = wanted;
    text(question)
        .thenCompose(text -> kits.section(text, question.shown().name()))
        .whenComplete((blocks, failure) -> answered(question, generation, blocks, failure));
  }

  private CompletableFuture<String> text(Question question) {
    if (!question.painted() || painting == null)
      return CompletableFuture.completedFuture(question.original());
    return painting
        .paint(question.original(), question.grids())
        .thenApply(painted -> {
          if (painted.refusal() != null) throw new IllegalStateException(painted.refusal());
          return painted.text();
        });
  }

  private void answered(
      Question question, long generation, List<EngineKits.Block> blocks, Throwable failure) {
    waiting = false;
    if (stopped) return;
    var shown = question.shown();
    if (failure == null && blocks.size() == shown.cells().size()) {
      answer = new Answer(shown.name(), shown.cells(), blocks);
      note = null;
    } else refused(generation, failure);
    changed.run();
    ask();
  }

  private void refused(long generation, Throwable failure) {
    var cause = failure;
    while (cause instanceof CompletionException && cause.getCause() != null)
      cause = cause.getCause();
    if (cause instanceof ServeRefusal refusal && refusal.code() == METHOD_NOT_FOUND) {
      unknownOn = generation;
      note = UNKNOWN;
    } else if (cause instanceof LanguageServer.EngineRestartedException) {
      unanswered = true;
      asked = null;
    } else note = "The engine couldn’t work out how these blocks connect, " + AS_WRITTEN;
  }

  private void say(String next) {
    if (Objects.equals(note, next)) return;
    note = next;
    changed.run();
  }
}
