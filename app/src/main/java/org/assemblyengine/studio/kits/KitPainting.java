package org.assemblyengine.studio.kits;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/// How painted grids become the new text of a kit file Studio reads itself.
@FunctionalInterface
public interface KitPainting {
  /// A replacement of the text from `start` to `end`, in UTF-16 units of the text it was made for.
  record Edit(int start, int end, String text) {}

  /// The file's new text, the edits that make it and what the engine reads in it beyond the grids,
  /// or why there is none. Either `refusal` is null or the other three are.
  record Painted(
      @Nullable String text,
      @Nullable List<Edit> edits,
      @Nullable KitDetails details,
      @Nullable String refusal) {
    static Painted of(String text, List<Edit> edits, KitDetails details) {
      return new Painted(text, List.copyOf(edits), details, null);
    }

    static Painted refused(String refusal) {
      return new Painted(null, null, null, refusal);
    }
  }

  /// The text that paints the grids of `painted` over `original`, whose details `painted` holds,
  /// already checked to read back as those grids. It completes on the event thread, and never
  /// exceptionally.
  CompletableFuture<Painted> paint(String original, EngineKits.Grids painted);
}
