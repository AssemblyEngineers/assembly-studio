package org.assemblyengine.studio.actions;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.jspecify.annotations.Nullable;

/// The engine Studio runs its commands with, as the Engine page of Settings reads and changes it.
///
/// Every callback runs on the event thread. A window's engine is the implementation, so a choice
/// made here is the one every command, the language service and every later site use.
public interface EngineChoice {
  /// The engine in use, if one is set.
  Optional<Engine> current();

  /// Whether Studio is still looking for an engine.
  boolean searching();

  /// Whether the engine program was chosen explicitly instead of discovered.
  default boolean hasEngineOverride() {
    return false;
  }

  /// Why Studio could not switch to the default engine, if a switch was attempted.
  default Optional<String> defaultEngineProblem() {
    return Optional.empty();
  }

  /// The running workspace's engine state, or null outside a workspace.
  default @Nullable State sessionState() {
    return null;
  }

  record State(String label, String token) {}

  /// Looks for an engine on this machine without being told where it is, whatever the choice is.
  void findInstalled(Consumer<Optional<Engine>> found);

  /// Makes `engine` the engine, and remembers it.
  void use(Engine engine);

  /// Makes the engine at `picked`, a folder or the `ae` file, the engine. Leaves the engine as it
  /// was when `picked` holds none.
  ///
  /// @param done empty when the choice was made, or why `picked` is not an engine
  void usePath(Path picked, Consumer<Optional<String>> done);

  /// Runs the engine to see whether it works, off the event thread.
  void check(Engine engine, Consumer<EngineCheck.Result> done);

  /// What went wrong in remembering the choice, if something did.
  Optional<String> saveProblem();

  /// Tries again to remember the choice, when that failed and is not running now.
  boolean retrySave();

  /// Registers a listener for a change of engine or the end of a search.
  ///
  /// @return what removes the listener
  Runnable onChange(Runnable listener);

  /// An engine choice with nothing in it, for a window that has no engine to offer.
  static EngineChoice none() {
    return new EngineChoice() {
      @Override
      public Optional<Engine> current() {
        return Optional.empty();
      }

      @Override
      public boolean searching() {
        return false;
      }

      @Override
      public void findInstalled(Consumer<Optional<Engine>> found) {
        found.accept(Optional.empty());
      }

      @Override
      public void use(Engine engine) {}

      @Override
      public void usePath(Path picked, Consumer<Optional<String>> done) {
        done.accept(Optional.of("There is no engine to change."));
      }

      @Override
      public void check(Engine engine, Consumer<EngineCheck.Result> done) {}

      @Override
      public Optional<String> saveProblem() {
        return Optional.empty();
      }

      @Override
      public boolean retrySave() {
        return false;
      }

      @Override
      public Runnable onChange(Runnable listener) {
        return () -> {};
      }
    };
  }
}
