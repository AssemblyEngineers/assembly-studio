package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.workspace.site.SecondEngine;
import org.jspecify.annotations.Nullable;

/// The design cells of a checkpoint that kept none, read again from the checkpoint's own files.
///
/// A checkpoint keeps the cells the engine gave when it was saved, and keeps none when the engine
/// could give none then, as when no block list was chosen. Its design files are kept whole, though,
/// and the files the review changed hold their checkpoint text in the review. So a second engine,
/// started with the snapshot and block list chosen now, is given that text over the files on disk:
/// an added file as empty text, a deleted one as its old text. Its cells are the checkpoint's
/// design as the current inputs place it. They are read only when every changed file is a design
/// file with text, since a data or store file cannot be given to the engine that way.
///
/// The cells are kept for one checkpoint and one choice of inputs, and asked for again when either
/// changes. A read that fails is kept until a refresh asks again. Called on any thread; `done` runs
/// on the engine's thread when a read finishes.
final class CheckpointCells {
  // A second engine compiles the whole site, so it is given as long as a slow first compile takes.
  private static final int READ_SECONDS = 180;
  private static final long REGION_LIMIT = 30_000_000L;

  private record Key(
      long checkpoint, String snapshot, String registry, Map<String, String> texts) {}

  /// Where reading the checkpoint's cells again stands.
  ///
  /// @param cells the cells, once read
  /// @param says what Before says instead of why the checkpoint kept none, or empty when the inputs
  ///   chosen now do not allow a read either
  record Now(Optional<DesignCellsFile> cells, Optional<Review.Again> says) {
    static final Now NONE = new Now(Optional.empty(), Optional.empty());
  }

  static final String READING = "Reading the checkpoint’s cells again…";
  static final String FAILED = "Studio couldn’t read the checkpoint’s cells again.";
  static final String DATA_CHANGED =
      "Data files changed too, so the checkpoint’s cells can’t be rebuilt from its files.";

  private final Path site;
  private final Function<LanguageContext, @Nullable LanguageServer> openEngine;
  private @Nullable Key asked;
  private @Nullable CompletableFuture<DesignCellsFile> reading;
  private boolean closed;
  private boolean retrying;

  /// @param openEngine starts a second engine with the given inputs, or gives null when none can be
  ///   started
  CheckpointCells(Path site, Function<LanguageContext, @Nullable LanguageServer> openEngine) {
    this.site = site;
    this.openEngine = openEngine;
  }

  /// The checkpoint's cells read again for `review`, or what Before says while they are read or
  /// when they cannot be. A read that is not done yet starts here and calls `done` when it ends. A
  /// failed read is kept, so `done` cannot start another at once: [#retry] lets the next call try
  /// again.
  synchronized Now cells(Review review, Optional<LanguageContext> context, Runnable done) {
    if (closed) return Now.NONE;
    var inputs = context.orElse(null);
    if (review.before().isPresent()
        || review.files().isEmpty()
        || inputs == null
        || inputs.snapshot() == null
        || inputs.registry() == null) {
      retireRead();
      return Now.NONE;
    }
    var texts = new LinkedHashMap<String, String>();
    for (var file : review.files()) {
      // A kit no design names places no cell, so its change leaves the checkpoint's cells alone.
      if (review.compared().unnamedKits().contains(file.path())) continue;
      if (!canSupplyCheckpointText(file)) {
        retireRead();
        return new Now(Optional.empty(), Optional.of(new Review.Again(DATA_CHANGED, "", false)));
      }
      texts.put(file.path(), file.before() == null ? "" : file.before());
    }
    var key =
        new Key(
            review.checkpoint(),
            inputs.snapshot().selector(),
            inputs.registry().selector(),
            Map.copyOf(texts));
    if (needsRead(key)) startRead(key, texts, inputs, done);
    retrying = false;
    // The first request always starts a read, and a retired one forgets its key with it.
    return readStatus(Objects.requireNonNull(reading));
  }

  private static boolean canSupplyCheckpointText(Review.FileDiff file) {
    return !file.data() && file.text() && !ReviewDecisions.privateStore(file.path());
  }

  private boolean needsRead(Key key) {
    if (!key.equals(asked)) return true;
    // A refresh may retry a failed read, but it must not restart an in-flight read.
    return retrying
        && reading != null
        && reading.isCompletedExceptionally()
        && !reading.isCancelled();
  }

  private void startRead(
      Key key, Map<String, String> texts, LanguageContext inputs, Runnable done) {
    retireRead();
    asked = key;
    reading = read(texts, inputs);
    reading.whenComplete((cells, failure) -> {
      if (!(failure instanceof CancellationException)) done.run();
    });
  }

  private static Now readStatus(CompletableFuture<DesignCellsFile> read) {
    if (!read.isDone())
      return new Now(Optional.empty(), Optional.of(new Review.Again(READING, "", false)));
    if (!read.isCompletedExceptionally())
      return new Now(Optional.of(read.join()), Optional.empty());
    // Only a read that ended exceptionally gets here.
    var failure = Objects.requireNonNull(failure(read));
    return new Now(
        Optional.empty(),
        Optional.of(new Review.Again(rebuildProblem(failure), detail(failure), true)));
  }

  private static String rebuildProblem(Throwable failure) {
    if (failure instanceof IOException && !(failure instanceof ServeError))
      return "The rebuilt checkpoint cells are missing or invalid. Review the file changes.";
    return FAILED;
  }

  /// Lets the next call read again after a read failed, as Retry and a refresh ask.
  synchronized void retry() {
    retrying = true;
  }

  /// Lets reads start again, for a review that opens.
  synchronized void open() {
    closed = false;
  }

  /// Ends any read in progress, and starts no other until [#open].
  synchronized void close() {
    closed = true;
    retireRead();
  }

  private void retireRead() {
    if (reading != null) reading.cancel(true);
    reading = null;
    asked = null;
  }

  private static @Nullable Throwable failure(CompletableFuture<?> failed) {
    try {
      failed.join();
      return null;
    } catch (CompletionException | CancellationException e) {
      return e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
    }
  }

  /// The exact failure, for Details.
  static String detail(Throwable failure) {
    if (failure instanceof ServeError refusal)
      return "ae/scene/designCells: " + refusal.refusal().details();
    if (failure instanceof TimeoutException)
      return "No cells within " + READ_SECONDS + " seconds of starting the engine";
    return String.valueOf(failure);
  }

  private CompletableFuture<DesignCellsFile> read(
      Map<String, String> texts, LanguageContext inputs) {
    var engine = openEngine.apply(inputs);
    if (engine == null)
      return CompletableFuture.failedFuture(
          new IllegalStateException("No engine could be started to read with"));
    var asking = new AtomicBoolean();
    return SecondEngine.<DesignCellsFile>ask(
        engine,
        texts,
        inputs,
        READ_SECONDS,
        result -> {
          long connection = engine.connectionGeneration();
          var compile = engine.elementsSnapshot();
          if (compile.isEmpty()
              || !engine.designCurrent()
              || !engine.checkedWithChosenInputs()
              || !asking.compareAndSet(false, true)) return;
          var versions = engine.elementVersions();
          readBinding(engine, new ReviewCompile(connection, compile.get()), versions, texts)
              .whenComplete((cells, failure) -> {
                var cause =
                    failure instanceof CompletionException && failure.getCause() != null
                        ? failure.getCause()
                        : failure;
                // A compile that moved on is not a failure: the next change asks again.
                if (cells == null && (cause == null || cause instanceof ServeError.ContentModified))
                  asking.set(false);
                else if (cause != null) result.completeExceptionally(cause);
                else result.complete(cells);
              });
        });
  }

  private CompletableFuture<DesignCellsFile> readBinding(
      LanguageServer engine,
      ReviewCompile binding,
      Map<String, Integer> versions,
      Map<String, String> texts) {
    var channel = ServeChannel.pinned(ServeChannel.over(engine), binding.connection(), () -> {});
    var region =
        new Span(
            new Point(-REGION_LIMIT, -REGION_LIMIT, -REGION_LIMIT),
            new Point(REGION_LIMIT, REGION_LIMIT, REGION_LIMIT));
    return new SceneClient(channel)
        .designCells(binding.snapshot(), region)
        .thenCompose(reply -> {
          // Startup can publish a binding before the supplied text has been checked.
          if (!reply.versions().keySet().containsAll(texts.keySet()))
            return CompletableFuture.completedFuture(null);
          // A name alone does not prove that the engine used the checkpoint text for that file.
          if (!binding.snapshot().equals(reply.compile()) || !reply.versions().equals(versions))
            return CompletableFuture.failedFuture(
                new IOException("The engine returned cells for a different checkpoint check."));
          return reply.load(site);
        });
  }
}
