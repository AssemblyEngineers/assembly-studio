package org.assemblyengine.studio.workspace.preview;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.jspecify.annotations.Nullable;

/// A bounded reading of the site's cells. Incomplete reads cannot establish a conflict's extent.
record SchematicSnapshot(Status status, List<Element> elements, Map<String, List<Run>> cells) {
  enum Status {
    COMPLETE,
    PENDING,
    LIMIT_EXCEEDED,
    READ_FAILED
  }

  static final int ELEMENT_LIMIT = 2048;
  static final int RUN_LIMIT = 4096;

  static SchematicSnapshot collect(LanguageServer lsp, List<Element> elements) {
    return collect(lsp, elements, ELEMENT_LIMIT, RUN_LIMIT);
  }

  static SchematicSnapshot collect(
      LanguageServer lsp, List<Element> elements, int elementLimit, int runLimit) {
    if (elements.size() > elementLimit) return limited();
    var collected = new Collector(elements, runLimit);
    for (var element : collected.elements)
      if (!collected.add(element.name(), lsp.elementCells(element.name()))) return limited();
    return collected.done();
  }

  private static SchematicSnapshot limited() {
    return new SchematicSnapshot(Status.LIMIT_EXCEEDED, List.of(), Map.of());
  }

  static SchematicSnapshot withoutCells(List<Element> elements) {
    return elements.size() > ELEMENT_LIMIT
        ? limited()
        : new SchematicSnapshot(Status.COMPLETE, List.copyOf(elements), Map.of());
  }

  private static final class Collector {
    private final List<Element> elements;
    private final int runLimit;
    private final Map<String, List<Run>> cells = new LinkedHashMap<>();
    private long count;

    Collector(List<Element> elements, int runLimit) {
      this.elements = List.copyOf(elements);
      this.runLimit = runLimit;
    }

    boolean add(String element, Optional<ElementCells> reply) {
      if (reply.isEmpty()) return true;
      var runs = reply.orElseThrow().runs();
      count += runs.size();
      if (count > runLimit) return false;
      cells.put(element, List.copyOf(runs));
      return true;
    }

    SchematicSnapshot done() {
      return new SchematicSnapshot(Status.COMPLETE, elements, Collections.unmodifiableMap(cells));
    }
  }

  /// One reply releases the next read in engine order. All transitions run on the event thread,
  /// including cancellation, so a retired scan can neither publish nor ask for another element.
  static final class Read {
    private final BoundElementCells source;
    private final Collector collected;
    private final CompletableFuture<SchematicSnapshot> result = new CompletableFuture<>();
    private @Nullable CompletableFuture<Optional<ElementCells>> pending;
    private int next;

    Read(BoundElementCells source) {
      this.source = source;
      collected = new Collector(source.elements(), RUN_LIMIT);
      SwingUtilities.invokeLater(this::advance);
    }

    boolean current() {
      return source.current();
    }

    CompletableFuture<SchematicSnapshot> result() {
      return result;
    }

    void cancel() {
      result.cancel(false);
      if (pending != null) pending.cancel(false);
    }

    private boolean canRead() {
      if (result.isDone()) return false;
      if (current()) return true;
      cancel();
      return false;
    }

    private void advance() {
      if (!canRead()) return;
      if (next == collected.elements.size()) {
        result.complete(collected.done());
      } else {
        var name = collected.elements.get(next++).name();
        pending = source.read(name);
        pending.whenComplete(
            (cells, failure) -> SwingUtilities.invokeLater(() -> arrived(name, cells, failure)));
      }
    }

    private void arrived(String name, Optional<ElementCells> cells, @Nullable Throwable failure) {
      pending = null;
      if (!canRead()) return;
      if (failure != null) result.completeExceptionally(failure);
      else if (!collected.add(name, cells)) result.complete(limited());
      else advance();
    }
  }
}
