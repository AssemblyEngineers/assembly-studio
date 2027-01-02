package org.assemblyengine.studio.extensions;

import java.util.function.BiPredicate;
import java.util.function.Consumer;

/// Asks whether to load an extension's Studio module. Called on the EDT.
@FunctionalInterface
public interface LoadPrompt {
  /// Asks about the module `name` with this `fingerprint`, and returns once the question is off the
  /// screen.
  ///
  /// `reply` takes the choice on the EDT as it is made, and it counts from then. A modal dialog
  /// runs its own event loop, and a dialog opened later runs inside that one, so this call can
  /// return long after the choice. The returned value counts only where `reply` was never called.
  LoadChoice ask(String name, String fingerprint, Consumer<LoadChoice> reply);

  /// A prompt whose choice is known only when it returns.
  static LoadPrompt onReturn(BiPredicate<String, String> prompt) {
    return (name, fingerprint, reply) -> LoadChoice.of(prompt.test(name, fingerprint));
  }
}
