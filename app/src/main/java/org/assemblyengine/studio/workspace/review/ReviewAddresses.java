package org.assemblyengine.studio.workspace.review;

import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SecondEngine;
import org.jspecify.annotations.Nullable;

/// What a review says about the design, by element and address: the members of the elements before
/// a checkpoint's changes, kept in memory when the checkpoint is taken, against the members after,
/// asked of the engine when the changed files have been checked.
///
/// The engine answers members only from the compile it retains, so the earlier members cannot be
/// asked for later: they are asked for when the checkpoint is taken, and a review of a checkpoint
/// taken before this window opened has none and lists files only. A failed request is a missing
/// answer, never an error: Review does not depend on this.
///
/// Called on the event thread. The futures complete on the channel's thread.
final class ReviewAddresses {
  // The most elements asked about at one checkpoint, so a design of thousands answers quickly.
  private static final int MOST_ELEMENTS = 400;
  // The checkpoints whose earlier members are kept.
  private static final int KEPT = 4;

  /// Where the elements and their members come from: the language service, or a test's own.
  interface Source {
    /// The design's elements now.
    List<LanguageServer.Element> elements();

    /// The identity of the compile the elements came from, or empty while none has bound.
    Optional<String> snapshot();

    /// Whether the engine has checked the files as they are now, so its answers describe them.
    boolean ready();

    default boolean checking() {
      return false;
    }

    /// The members of one element, as of `snapshot`.
    CompletableFuture<WorkspaceClient.Members> members(
        LanguageServer.Element element, String snapshot);

    /// The language service's own answers.
    static Source of(LanguageServer lsp) {
      return new Source() {
        @Override
        public List<LanguageServer.Element> elements() {
          return lsp.elements();
        }

        @Override
        public Optional<String> snapshot() {
          return lsp.elementsSnapshot();
        }

        @Override
        public boolean ready() {
          return lsp.designCurrent();
        }

        @Override
        public boolean checking() {
          return EngineReadiness.accepts(lsp.state())
              && (lsp.checkingDesign()
                  || lsp.completedDesignCheck().map(LanguageServer.DesignCheck::bound).orElse(true)
                      && !lsp.elementVersions().equals(lsp.fileVersions()));
        }

        @Override
        public CompletableFuture<WorkspaceClient.Members> members(
            LanguageServer.Element element, String snapshot) {
          return new WorkspaceClient(ServeChannel.over(lsp))
              .members(
                  element.path(),
                  new WorkspaceEdit.Position(element.first(), element.firstCharacter()),
                  snapshot);
        }
      };
    }
  }

  private record Fact(LanguageServer.Element element, WorkspaceClient.Members members) {}

  /// The answers of one round of requests, and whether every element asked about answered.
  private record Answers(Map<String, Fact> facts, boolean complete) {
    boolean readable() {
      return complete || !facts.isEmpty();
    }
  }

  private static final Answers UNREAD = new Answers(Map.of(), false);
  private static final int CAPTURE_MILLIS = 4000;
  private static final int SAVED_CHECK_SECONDS = 30;

  private record Capture(
      long checkpoint, BooleanSupplier stillSaved, CompletableFuture<Void> completion) {}

  private final boolean available;
  private final Function<@Nullable LanguageContext, @Nullable LanguageServer> openSavedEngine;
  private @Nullable Source savedSourceForTest;
  private Source source;
  private final Map<Long, Answers> before = new LinkedHashMap<>();
  private @Nullable Capture pending;
  private @Nullable Optional<String> readingBefore;
  private final Timer captureDeadline = new Timer(CAPTURE_MILLIS, event -> finish(UNREAD));

  ReviewAddresses(
      Source source,
      boolean available,
      Function<@Nullable LanguageContext, @Nullable LanguageServer> openSavedEngine) {
    this.source = source;
    this.available = available;
    this.openSavedEngine = openSavedEngine;
    captureDeadline.setRepeats(false);
  }

  /// Replaces where the elements come from, for a test with no engine.
  void source(Source next) {
    source = next;
    savedSourceForTest = next;
  }

  /// Lets a test on a busy machine wait for the earlier members, which a turn otherwise goes ahead
  /// without after [#CAPTURE_MILLIS].
  void captureLimit(Duration limit) {
    captureDeadline.setInitialDelay(Math.toIntExact(limit.toMillis()));
  }

  /// Whether the engine has checked the files as they are now.
  boolean ready() {
    return available && source.ready();
  }

  /// The compile the engine's answers would describe now, or empty while none has bound.
  Optional<String> snapshot() {
    return source.snapshot();
  }

  /// Asks for the members of every element as the design is now, to hold against the changes the
  /// checkpoint's turn will make.
  void capture(long checkpoint) {
    if (!available) return;
    ask(source, null, source.snapshot())
        .thenAccept(answers -> SwingUtilities.invokeLater(() -> remember(checkpoint, answers)));
  }

  boolean has(long checkpoint) {
    return before.containsKey(checkpoint);
  }

  boolean canCompare(long checkpoint) {
    var saved = before.get(checkpoint);
    return saved != null && saved.readable();
  }

  /// The declaration belongs to the same binding as the addresses on its side of the comparison. A
  /// missing checkpoint binding has no source position for a removed declaration.
  Optional<LanguageServer.Element> sourceElement(long checkpoint, String name, boolean earlier) {
    if (!earlier)
      return source.ready()
          ? source.elements().stream().filter(element -> element.name().equals(name)).findFirst()
          : Optional.empty();
    var saved = before.get(checkpoint);
    return saved == null
        ? Optional.empty()
        : Optional.ofNullable(saved.facts().get(name)).map(Fact::element);
  }

  /// Capture the original members once the engine has bound the saved files. An edit retires the
  /// opportunity to ask again. Replies from the original binding still belong to this checkpoint.
  CompletableFuture<Void> captureWhenCurrent(long checkpoint, BooleanSupplier stillSaved) {
    if (!available) return CompletableFuture.completedFuture(null);
    if (pending != null) finish(UNREAD);
    var completion = new CompletableFuture<Void>();
    pending = new Capture(checkpoint, stillSaved, completion);
    captureDeadline.restart();
    languageChanged();
    return completion;
  }

  void languageChanged() {
    if (pending == null || readingBefore != null) return;
    if (!pending.stillSaved().getAsBoolean()) {
      finish(UNREAD);
      return;
    }
    if (!source.ready()) {
      if (!source.checking()) finish(UNREAD);
      return;
    }
    var requested = pending;
    readingBefore = source.snapshot();
    ask(source, null, readingBefore)
        .thenAccept(answers ->
            SwingUtilities.invokeLater(() -> {
              if (pending != requested) return;
              var snapshot = readingBefore;
              readingBefore = null;
              if (!answers.readable()
                  && requested.stillSaved().getAsBoolean()
                  && (!source.ready() || !source.snapshot().equals(snapshot))) languageChanged();
              else finish(answers);
            }));
  }

  private void finish(Answers answers) {
    var captured = pending;
    if (captured == null) return;
    pending = null;
    readingBefore = null;
    captureDeadline.stop();
    remember(captured.checkpoint(), answers);
    captured.completion().complete(null);
  }

  private void remember(long checkpoint, Answers answers) {
    before.put(checkpoint, answers);
    while (before.size() > KEPT) before.remove(before.keySet().iterator().next());
  }

  void close() {
    captureDeadline.stop();
    if (pending == null) return;
    var abandoned = pending;
    pending = null;
    readingBefore = null;
    abandoned
        .completion()
        .completeExceptionally(new IllegalStateException("The workspace closed during the turn."));
  }

  /// The changes of this review by address, or none when the earlier members are not known or the
  /// engine cannot say what the files hold now.
  CompletableFuture<List<AddressChanges.Change>> changes(Review review, Optional<String> snapshot) {
    return changes(source, review, snapshot);
  }

  /// Checks the agent's saved text separately, so an open builder edit never appears as After.
  CompletableFuture<List<AddressChanges.Change>> savedChanges(
      Review review, @Nullable LanguageContext expectedContext) {
    if (savedSourceForTest != null)
      return changes(savedSourceForTest, review, savedSourceForTest.snapshot());
    var engine = openSavedEngine.apply(expectedContext);
    if (engine == null)
      return CompletableFuture.failedFuture(new IllegalStateException("Engine unavailable"));
    var source = Source.of(engine);
    var texts = new java.util.LinkedHashMap<String, String>();
    for (var file : review.files())
      if (!file.data() && file.after() != null) texts.put(file.path(), file.after());
    var asked = new AtomicBoolean();
    return SecondEngine.<List<AddressChanges.Change>>ask(
        engine,
        texts,
        expectedContext,
        SAVED_CHECK_SECONDS,
        result -> {
          if (!source.ready() || !asked.compareAndSet(false, true)) return;
          var snapshot = source.snapshot();
          // `before` belongs to the event thread, unlike the engine's change listener.
          SwingUtilities.invokeLater(() -> {
            if (result.isDone()) return;
            changes(source, review, snapshot)
                .whenComplete((found, failure) -> {
                  if (failure != null) result.completeExceptionally(failure);
                  else if (!source.snapshot().equals(snapshot) || !source.ready())
                    result.completeExceptionally(
                        new IllegalStateException("Saved design changed during check"));
                  else result.complete(found);
                });
          });
        });
  }

  private CompletableFuture<List<AddressChanges.Change>> changes(
      Source source, Review review, Optional<String> snapshot) {
    var earlier = before.get(review.checkpoint());
    if (!available || earlier == null) return CompletableFuture.completedFuture(List.of());
    var paths = new HashSet<String>();
    for (var file : review.files())
      if (!file.data() && !ReviewDecisions.privateStore(file.path())) paths.add(file.path());
    if (paths.isEmpty()) return CompletableFuture.completedFuture(List.of());
    var names = new HashSet<String>();
    for (var element : source.elements()) names.add(element.name());
    return ask(source, paths, snapshot)
        .thenApply(now -> {
          var was = new LinkedHashMap<String, WorkspaceClient.Members>();
          var is = new LinkedHashMap<String, WorkspaceClient.Members>();
          earlier
              .facts()
              .forEach((name, fact) -> {
                if (paths.contains(fact.element().path())
                    && (now.complete() || now.facts().containsKey(name)))
                  was.put(name, fact.members());
              });
          now.facts()
              .forEach((name, fact) -> {
                if (earlier.complete() || earlier.facts().containsKey(name))
                  is.put(name, fact.members());
              });
          return AddressChanges.compare(was, is, names::contains);
        });
  }

  private static CompletableFuture<Answers> ask(
      Source source, @Nullable Set<String> paths, Optional<String> snapshot) {
    var none = CompletableFuture.completedFuture(new Answers(Map.of(), false));
    if (snapshot.isEmpty()) return none;
    var elements = source.elements();
    if (!snapshot.equals(source.snapshot())) return none;
    var asked = new LinkedHashMap<String, CompletableFuture<Fact>>();
    boolean omitted = false;
    for (var element : elements) {
      if (paths != null && !paths.contains(element.path())) continue;
      if (asked.size() >= MOST_ELEMENTS) {
        omitted = true;
        break;
      }
      try {
        asked.put(
            element.name(),
            source
                .members(element, snapshot.get())
                .thenApply(members -> new Fact(element, members))
                .exceptionally(failed -> null));
      } catch (RuntimeException refused) {
        omitted = true;
      }
    }
    boolean everything = !omitted;
    return CompletableFuture.allOf(asked.values().toArray(CompletableFuture[]::new))
        .thenApply(done -> {
          var facts = new LinkedHashMap<String, Fact>();
          boolean complete = everything;
          for (var entry : asked.entrySet()) {
            var fact = entry.getValue().join();
            if (fact == null) complete = false;
            else facts.put(entry.getKey(), fact);
          }
          return new Answers(facts, complete);
        });
  }
}
