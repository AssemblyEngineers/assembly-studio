package org.assemblyengine.studio.workspace.extension;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The elements whose solve sets the selected element, when it has none of its own.
///
/// Each selection starts a new lookup and retires the one before. An answer is kept only when it is
/// for the latest lookup, the engine still reads the same world snapshot, and the window is open,
/// so a slow answer never names solvers for an element no longer selected.
public final class SolveOwnerLookup {
  private static final Logger LOG = LoggerFactory.getLogger(SolveOwnerLookup.class);

  /// What to look up: the selected declaration, and the snapshot its reply was read from.
  public record Lookup(String element, Path file, String snapshot) {}

  private final Function<Lookup, @Nullable CompletableFuture<List<LanguageServer.Element>>> finder;
  private final Predicate<String> stillRead;
  private final BiConsumer<Boolean, List<String>> marks;
  private final Runnable changed;
  private final Runnable found;
  private long request;
  private boolean closed;
  private List<LanguageServer.Element> owners = List.of();

  /// @param finder starts a lookup, or returns null when the declaration cannot be resolved
  /// @param stillRead whether the engine still reads the snapshot a lookup was made from
  /// @param marks tells the preview whether the selected element has no solve of its own, and the
  ///   solvers found for it
  /// @param changed runs when the solve status may have changed
  /// @param found runs when a lookup found solvers, which can make actions available
  public SolveOwnerLookup(
      Function<Lookup, @Nullable CompletableFuture<List<LanguageServer.Element>>> finder,
      Predicate<String> stillRead,
      BiConsumer<Boolean, List<String>> marks,
      Runnable changed,
      Runnable found) {
    this.finder = finder;
    this.stillRead = stillRead;
    this.marks = marks;
    this.changed = changed;
    this.found = found;
  }

  /// The solvers found for the current selection, or empty.
  public List<LanguageServer.Element> owners() {
    return owners;
  }

  /// Retires the current lookup and its answer.
  public void clear() {
    request++;
    owners = List.of();
    marks.accept(false, List.of());
  }

  /// Looks up the solvers for `lookup`, or only clears when it is null because the selection has a
  /// solve of its own or none is needed.
  public void follow(@Nullable Lookup lookup) {
    clear();
    if (closed || lookup == null) {
      changed.run();
      return;
    }
    marks.accept(true, List.of());
    changed.run();
    var answer = finder.apply(lookup);
    if (answer == null) return;
    long asked = request;
    answer.whenComplete((solvers, failure) ->
        SwingUtilities.invokeLater(() -> {
          if (failure != null) logFailure(failure);
          if (closed
              || asked != request
              || !stillRead.test(lookup.snapshot())
              || failure != null
              || solvers.isEmpty()) return;
          owners = solvers;
          marks.accept(true, solvers.stream().map(LanguageServer.Element::name).toList());
          changed.run();
          found.run();
        }));
  }

  // The selection shows no solvers, as when none were found. The element's name and the message
  // can carry design text, so the message is left out.
  private static void logFailure(Throwable failure) {
    var cause =
        failure instanceof CompletionException wrapped && wrapped.getCause() != null
            ? wrapped.getCause()
            : failure;
    LOG.warn("Studio couldn’t look up the elements that solve the selection", TraceOnly.of(cause));
  }

  /// Drops any answer still on its way.
  public void close() {
    closed = true;
    request++;
  }
}
