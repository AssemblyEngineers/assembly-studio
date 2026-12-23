package org.assemblyengine.studio.kits;

import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.api.Contributions;

/// How painting becomes the new text of a kit file Studio reads itself.
@FunctionalInterface
public interface KitPainting {
  /// The file's new text, or why there is none. Exactly one of the two is null.
  record Painted(String text, String refusal) {
    static Painted of(String text) {
      return new Painted(text, null);
    }

    static Painted refused(String refusal) {
      return new Painted(null, refusal);
    }
  }

  /// The text that paints `kit` over `original`, already checked to read back as `kit`. It
  /// completes on the event thread, and never exceptionally.
  CompletableFuture<Painted> paint(String original, Contributions.Kit kit);
}
