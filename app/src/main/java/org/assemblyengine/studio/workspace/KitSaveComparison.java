package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Which answer of the engine settles a kit save, and which elements that answer newly calls stale.
///
/// The engine compiles painting before it is saved, so what a kit makes stale is already pending
/// when the save happens. The elements to compare with are therefore those of the last complete
/// answer taken while no kit held unsaved changes. The first complete answer that covers a save
/// settles it, whatever is unsaved by then, and no later one speaks for it.
final class KitSaveComparison {
  /// One complete answer of the engine.
  ///
  /// @param broken whether the design has an error that refuses a solve, under which the engine
  ///   calls nothing stale
  /// @param unsavedKit whether any open kit holds changes its file does not
  /// @param stale the elements whose solved data the findings call stale
  record Answer(
      long connection, long compile, boolean broken, boolean unsavedKit, Set<String> stale) {}

  /// A settled save.
  ///
  /// @param made the elements stale now that were not before the save
  /// @param save which save this was, counting from the first
  record Settled(Path kit, Set<String> made, long save) {}

  // Null until there is an answer to compare with.
  private @Nullable Set<String> before;
  private long connection;
  private long compile;
  // The kit saved and not yet settled.
  private @Nullable Path saved;
  private long savedAt;
  private long saves;

  /// A kit was saved.
  ///
  /// @param running whether the engine is there to answer for it
  /// @param answered the compile that answered for the open text, or empty while one is on its way
  void saved(Path kit, boolean running, OptionalLong answered) {
    saves++;
    saved = running && before != null ? kit : null;
    savedAt = answered.orElse(compile);
  }

  /// Takes the next complete answer, and returns the save it settles with elements newly stale.
  Optional<Settled> answered(Answer answer) {
    if (answer.connection() != connection) {
      // Another connection numbers its compiles afresh and may count from other inputs.
      connection = answer.connection();
      before = null;
      saved = null;
      saves++;
    }
    compile = answer.compile();
    Optional<Settled> settled = Optional.empty();
    if (saved != null) {
      var made = new LinkedHashSet<>(answer.stale());
      // A save is kept only while there is an answer to compare it with.
      made.removeAll(requireNonNull(before));
      // Still the answer from before the save, which may not have counted the saved text yet.
      if (made.isEmpty() && answer.compile() <= savedAt) return Optional.empty();
      if (!made.isEmpty() && !answer.broken())
        settled = Optional.of(new Settled(saved, made, saves));
      saved = null;
    }
    if (!answer.broken() && !answer.unsavedKit()) before = answer.stale();
    return settled;
  }

  /// Whether no kit has been saved, and no connection made, since `settled`.
  boolean latest(Settled settled) {
    return settled.save() == saves;
  }

  /// A kit's save has been blamed for `elements`. They count as stale from here on, so that a later
  /// save is not told of them again while unsaved painting keeps the older answer in place.
  void told(Set<String> elements) {
    // What settled the latest save was compared with an answer, which only a new connection drops.
    var held = new HashSet<>(requireNonNull(before));
    held.addAll(elements);
    before = held;
  }
}
