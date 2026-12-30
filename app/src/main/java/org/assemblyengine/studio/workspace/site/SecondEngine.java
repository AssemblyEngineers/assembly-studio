package org.assemblyengine.studio.workspace.site;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.jspecify.annotations.Nullable;

/// A question put to a second engine that was given other text than the files on disk, as Review
/// does to read what a checkpoint or an agent's saved files hold.
///
/// The engine is the caller's to start and this helper's to close: it is closed when the answer
/// comes, when it fails, after the time given, and when giving it the text fails, so none is left
/// running.
public final class SecondEngine {
  private SecondEngine() {}

  /// Gives `engine` the texts and, at each change once it runs with `inputs`, lets `ask` put the
  /// question. `ask` completes the result it is given when it has the answer, and may be called
  /// again before then.
  ///
  /// @param texts the text of each file, by its path relative to the site
  /// @param inputs the snapshot and block list it must use, or empty for any
  public static <T> CompletableFuture<T> ask(
      LanguageServer engine,
      Map<String, String> texts,
      @Nullable LanguageContext inputs,
      int seconds,
      Consumer<CompletableFuture<T>> ask) {
    var result = new CompletableFuture<T>();
    try {
      texts.forEach((path, text) -> engine.openDocument(Path.of(path), text));
      var selecting = new java.util.concurrent.atomic.AtomicBoolean();
      Runnable check =
          () -> {
            if (result.isDone()) return;
            if (engine.state() == LanguageServer.State.STOPPED) {
              result.completeExceptionally(new IllegalStateException("The engine stopped"));
              return;
            }
            if (matches(inputs, engine.context().orElse(null))) ask.accept(result);
            else if (inputs != null
                && engine instanceof LanguageServerSession session
                && session.world().isPresent()
                && selecting.compareAndSet(false, true)) {
              session
                  .setContext(choice(inputs.snapshot()), choice(inputs.registry()))
                  .whenComplete((chosen, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                  });
            }
          };
      var unsubscribe = engine.onChange(check);
      result
          .orTimeout(seconds, TimeUnit.SECONDS)
          .whenComplete((answer, failure) -> {
            unsubscribe.run();
            engine.close();
          });
      check.run();
    } catch (RuntimeException e) {
      result.completeExceptionally(e);
      engine.close();
    }
    return result;
  }

  private static LanguageContext.Change choice(LanguageContext.@Nullable Input input) {
    return input == null
        ? LanguageContext.Change.CLEAR
        : LanguageContext.Change.select(input.selector());
  }

  private static boolean matches(
      @Nullable LanguageContext expected, @Nullable LanguageContext actual) {
    return expected == null
        || expected.empty()
        || actual != null
            && Objects.equals(selector(expected.snapshot()), selector(actual.snapshot()))
            && Objects.equals(selector(expected.registry()), selector(actual.registry()));
  }

  private static @Nullable String selector(LanguageContext.@Nullable Input input) {
    return input == null ? null : input.selector();
  }
}
