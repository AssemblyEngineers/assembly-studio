package org.assemblyengine.studio.workspace.preview;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;

/// The cells elements lost to later elements, read from the element cells of only those elements.
///
/// The live design layer holds the cells that stayed, so Top and Side learn the lost cells here. A
/// bound site lists which elements lost cells, so a site where none did reads nothing. All methods
/// run on the event thread.
public final class TakenCells {
  private Consumer<Map<String, List<Run>>> listener = runs -> {};
  private Map<String, List<Run>> taken = Map.of();
  private SchematicSnapshot.Read read;
  private List<Element> readFor = List.of();

  /// Sets who hears of a new reading, and tells it the current one.
  public void onChange(Consumer<Map<String, List<Run>>> next) {
    listener = next;
    next.accept(taken);
  }

  /// Reads the lost cells of the elements `source` says lost some, unless that is already done.
  void update(BoundElementCells source) {
    var losers = source.elements().stream().filter(element -> !element.taken().isEmpty()).toList();
    if (losers.isEmpty() || !source.current()) {
      clear();
      return;
    }
    if (read != null && read.current() && losers.equals(readFor)) return;
    cancel();
    readFor = losers;
    var started = new SchematicSnapshot.Read(only(source, losers));
    read = started;
    started
        .result()
        .whenComplete((snapshot, failure) -> {
          if (read != started || !started.current()) return;
          publish(failure == null ? lost(snapshot) : Map.of());
        });
  }

  /// Forgets the lost cells and stops any reading.
  void clear() {
    cancel();
    readFor = List.of();
    publish(Map.of());
  }

  void close() {
    cancel();
  }

  private void cancel() {
    var retired = read;
    read = null;
    if (retired != null) retired.cancel();
  }

  private void publish(Map<String, List<Run>> next) {
    if (next.equals(taken)) return;
    taken = next;
    listener.accept(next);
  }

  private static Map<String, List<Run>> lost(SchematicSnapshot snapshot) {
    var lost = new LinkedHashMap<String, List<Run>>();
    snapshot
        .cells()
        .forEach((element, runs) -> {
          var taken = runs.stream().filter(run -> run.takenBy() != null).toList();
          if (!taken.isEmpty()) lost.put(element, taken);
        });
    return Map.copyOf(lost);
  }

  private static BoundElementCells only(BoundElementCells source, List<Element> elements) {
    return new BoundElementCells() {
      @Override
      public List<Element> elements() {
        return elements;
      }

      @Override
      public boolean current() {
        return source.current();
      }

      @Override
      public CompletableFuture<Optional<ElementCells>> read(String element) {
        return source.read(element);
      }
    };
  }
}
