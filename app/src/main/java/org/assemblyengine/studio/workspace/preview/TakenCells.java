package org.assemblyengine.studio.workspace.preview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.jspecify.annotations.Nullable;

/// The cells elements lost to later elements, read from the element cells of only those elements.
///
/// The live design layer holds the cells that stayed, so Top and Side learn the lost cells here. A
/// bound site lists which elements lost cells, so a site where none did reads nothing. Only runs
/// the engine marks as taken are kept, and at most [#RUN_LIMIT] of them: past that the reading
/// keeps what it has and says it was cut short. All methods run on the event thread.
public final class TakenCells {
  static final int RUN_LIMIT = SchematicSnapshot.RUN_LIMIT;

  /// What was read.
  ///
  /// @param runs the taken runs, by the element that lost them
  /// @param truncated whether more taken runs exist than were kept
  public record Reading(Map<String, List<Run>> runs, boolean truncated) {
    public static final Reading NONE = new Reading(Map.of(), false);

    public Reading {
      runs = Map.copyOf(runs);
    }
  }

  private Consumer<Reading> listener = reading -> {};
  private Reading current = Reading.NONE;
  private @Nullable Scan scan;
  private List<Element> scanned = List.of();

  /// Sets who hears of a new reading, and tells it the current one.
  public void onChange(Consumer<Reading> next) {
    listener = next;
    next.accept(current);
  }

  /// Reads the lost cells of the elements `source` says lost some, unless that is already done.
  void update(BoundElementCells source) {
    var losers = source.elements().stream().filter(element -> !element.taken().isEmpty()).toList();
    if (losers.isEmpty() || !source.current()) {
      clear();
      return;
    }
    if (scan != null && scan.source.current() && losers.equals(scanned)) return;
    cancel();
    scanned = losers;
    scan = new Scan(source, losers);
    SwingUtilities.invokeLater(scan::advance);
  }

  /// Forgets the lost cells and stops any reading.
  void clear() {
    cancel();
    scanned = List.of();
    publish(Reading.NONE);
  }

  void close() {
    cancel();
  }

  private void cancel() {
    var retired = scan;
    scan = null;
    if (retired != null) retired.cancel();
  }

  private void publish(Reading next) {
    if (next.equals(current)) return;
    current = next;
    listener.accept(next);
  }

  /// One reply releases the next read, so a retired scan can neither publish nor ask again.
  private final class Scan {
    private final BoundElementCells source;
    private final List<Element> losers;
    private final Map<String, List<Run>> lost = new LinkedHashMap<>();
    private @Nullable CompletableFuture<Optional<ElementCells>> pending;
    private boolean cancelled;
    private int next;
    private int count;

    Scan(BoundElementCells source, List<Element> losers) {
      this.source = source;
      this.losers = losers;
    }

    void cancel() {
      cancelled = true;
      if (pending != null) pending.cancel(false);
    }

    void advance() {
      if (cancelled) return;
      if (!source.current()) {
        TakenCells.this.cancel();
        return;
      }
      if (next == losers.size()) {
        finish(false);
        return;
      }
      var name = losers.get(next++).name();
      pending = source.read(name);
      pending.whenComplete(
          (cells, failure) -> SwingUtilities.invokeLater(() -> arrived(name, cells, failure)));
    }

    private void arrived(String name, Optional<ElementCells> cells, @Nullable Throwable failure) {
      pending = null;
      if (cancelled) return;
      if (!source.current()) {
        TakenCells.this.cancel();
        return;
      }
      if (failure != null) {
        // A read that fails leaves the others standing, since each element's cells stand alone.
        advance();
        return;
      }
      var kept = new ArrayList<Run>();
      for (var run : cells.map(ElementCells::runs).orElse(List.of())) {
        if (run.takenBy() == null) continue;
        if (count >= RUN_LIMIT) {
          if (!kept.isEmpty()) lost.put(name, kept);
          finish(true);
          return;
        }
        kept.add(run);
        count++;
      }
      if (!kept.isEmpty()) lost.put(name, kept);
      advance();
    }

    private void finish(boolean truncated) {
      if (scan == this) publish(new Reading(lost, truncated));
    }
  }
}
