package org.assemblyengine.studio.kits;

import java.util.concurrent.CompletableFuture;

/// How painting becomes the new text of a kit file Studio reads itself.
@FunctionalInterface
public interface KitPainting {
  /// The file's new text with what the engine reads in it beyond the grids, or why there is none.
  /// Either `refusal` is null or the other two are.
  record Painted(String text, KitDetails details, String refusal) {
    static Painted of(String text, KitDetails details) {
      return new Painted(text, details, null);
    }

    static Painted refused(String refusal) {
      return new Painted(null, null, refusal);
    }
  }

  /// The text that paints the grids of `painted` over `original`, whose details `painted` holds,
  /// already checked to read back as those grids. It completes on the event thread, and never
  /// exceptionally.
  CompletableFuture<Painted> paint(String original, EngineKits.Grids painted);
}
