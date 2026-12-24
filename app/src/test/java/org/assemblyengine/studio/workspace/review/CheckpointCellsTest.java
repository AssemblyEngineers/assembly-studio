package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.proposal.Review;
import org.junit.jupiter.api.Test;

/// Reading a checkpoint's cells again with a second engine: one read per checkpoint and inputs,
/// none left running, and a failure said and tried again only when asked.
class CheckpointCellsTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String REGISTRY = "b".repeat(64);
  private static final String OTHER = "c".repeat(64);

  /// A second engine that has checked the files and leaves each answer about cells to the test.
  private static final class Engine {
    final LanguageContext context;
    final List<CompletableFuture<Object>> asked = new CopyOnWriteArrayList<>();
    final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    volatile boolean closed;
    volatile boolean refuseFiles;
    final LanguageServer server;

    Engine(LanguageContext context) {
      this.context = context;
      InvocationHandler handler =
          (proxy, method, args) ->
              switch (method.getName()) {
                case "state" -> closed ? LanguageServer.State.STOPPED : LanguageServer.State.READY;
                case "context" -> Optional.of(context);
                case "elementsSnapshot" -> Optional.of("d".repeat(64));
                case "checkingDesign" -> false;
                case "designCurrent" -> true;
                case "openDocument" -> {
                  if (refuseFiles) throw new IllegalStateException("No documents");
                  yield null;
                }
                case "onChange" -> {
                  var listener = (Runnable) args[0];
                  listeners.add(listener);
                  yield (Runnable) () -> listeners.remove(listener);
                }
                case "request" -> {
                  var answer = new CompletableFuture<Object>();
                  if ("ae/scene/designCells".equals(args[0])) asked.add(answer);
                  yield answer;
                }
                case "close" -> {
                  closed = true;
                  yield null;
                }
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "test engine";
                default ->
                    method.isDefault()
                        ? InvocationHandler.invokeDefault(proxy, method, args)
                        : null;
              };
      server =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  handler);
    }

    void changed() {
      for (var listener : List.copyOf(listeners)) listener.run();
    }
  }

  private final List<Engine> engines = new ArrayList<>();
  private final AtomicInteger done = new AtomicInteger();
  private boolean refuseNextFiles;

  private final CheckpointCells cells =
      new CheckpointCells(
          Path.of("."),
          context -> {
            var engine = new Engine(context);
            engine.refuseFiles = refuseNextFiles;
            engines.add(engine);
            return engine.server;
          });

  private static Optional<LanguageContext> inputs(String snapshot) {
    return Optional.of(
        new LanguageContext(
            1,
            new LanguageContext.Input(snapshot, "client"),
            new LanguageContext.Input(REGISTRY, "client")));
  }

  private static Review review(Review.FileDiff... files) {
    return new Review(
        3,
        Instant.EPOCH,
        List.of(files),
        Optional.empty(),
        "",
        Optional.empty(),
        Optional.empty(),
        List.of());
  }

  private static Review review(Review.ComparedFiles compared) {
    var plain = review();
    return new Review(
        plain.checkpoint(),
        plain.created(),
        compared,
        plain.design(),
        plain.designNote(),
        plain.before(),
        plain.after(),
        plain.annotations(),
        plain.beforeUnread(),
        plain.afterUnread(),
        plain.beforeReadAgain(),
        plain.beforeAgain());
  }

  private static Review added() {
    return review(
        new Review.FileDiff(
            "platform.ae", FileChange.Kind.ADDED, false, true, null, "block platform {}\n"));
  }

  private CheckpointCells.Now ask(Review review, Optional<LanguageContext> context) {
    return cells.cells(review, context, done::incrementAndGet);
  }

  private static String says(CheckpointCells.Now now) {
    return now.says().map(Review.Again::says).orElse("");
  }

  private static ServeRefusal refusal(long code, String message) {
    return new ServeRefusal(code, message, Map.of("reason", "test"));
  }

  @Test
  void aReadSaysItIsRunningAndIsAskedForOnceForTheSameInputs() {
    assertEquals(CheckpointCells.READING, says(ask(added(), inputs(SNAPSHOT))));
    assertEquals(CheckpointCells.READING, says(ask(added(), inputs(SNAPSHOT))));
    assertEquals(1, engines.size());
    assertEquals(1, engines.get(0).asked.size(), "the engine was ready, so it was asked at once");
  }

  @Test
  void aChangedKitThatNoDesignNamesDoesNotStopTheCellsBeingReadAgain() {
    var design = added().files().getFirst();
    var kit =
        new Review.FileDiff(
            "data/kits/spare.aekit", FileChange.Kind.CHANGED, true, true, "old", "new");
    var compared =
        new Review.ComparedFiles(List.of(design, kit), Map.of(), List.of(), Set.of(), List.of());
    assertEquals(CheckpointCells.DATA_CHANGED, says(ask(review(compared), inputs(SNAPSHOT))));

    var unnamed =
        new Review.ComparedFiles(
            List.of(design, kit), Map.of(), List.of(), Set.of("data/kits/spare.aekit"), List.of());
    assertEquals(CheckpointCells.READING, says(ask(review(unnamed), inputs(SNAPSHOT))));
  }

  @Test
  void otherInputsEndTheReadOfTheOldOnesAndCloseItsEngine() {
    ask(added(), inputs(SNAPSHOT));
    ask(added(), inputs(OTHER));
    assertEquals(2, engines.size());
    assertTrue(engines.get(0).closed, "the engine for the old inputs is closed");
    assertTrue(engines.get(0).listeners.isEmpty());
    assertFalse(engines.get(1).closed);
  }

  @Test
  void closingEndsTheReadAndStartsNoOtherUntilAReviewOpens() {
    ask(added(), inputs(SNAPSHOT));
    cells.close();
    assertTrue(engines.get(0).closed);
    assertEquals(CheckpointCells.Now.NONE, ask(added(), inputs(SNAPSHOT)));
    assertEquals(1, engines.size(), "a refresh that was on its way starts no engine once closed");
    cells.open();
    assertEquals(CheckpointCells.READING, says(ask(added(), inputs(SNAPSHOT))));
    assertEquals(2, engines.size());
  }

  @Test
  void aFailureClosesTheEngineIsSaidWithDetailsAndIsTriedAgainOnlyWhenAsked() {
    ask(added(), inputs(SNAPSHOT));
    engines.get(0).asked.get(0).completeExceptionally(refusal(-32803, "Compile stopped"));
    assertTrue(engines.get(0).closed);
    assertEquals(1, done.get());
    var failed = ask(added(), inputs(SNAPSHOT));
    var again = failed.says().orElseThrow();
    assertEquals(CheckpointCells.FAILED, again.says());
    assertTrue(again.retry());
    assertTrue(again.detail().startsWith("ae/scene/designCells: "), again.detail());
    assertTrue(again.detail().contains("Compile stopped"), again.detail());
    assertEquals(1, engines.size(), "the refresh after a failure does not read again by itself");

    cells.retry();
    assertEquals(CheckpointCells.READING, says(ask(added(), inputs(SNAPSHOT))));
    assertEquals(2, engines.size(), "Retry reads again");
  }

  @Test
  void anEngineThatStopsIsAFailureThatCanBeRetried() {
    ask(added(), inputs(SNAPSHOT));
    engines.get(0).closed = true;
    engines.get(0).changed();
    var again = ask(added(), inputs(SNAPSHOT)).says().orElseThrow();
    assertEquals(CheckpointCells.FAILED, again.says());
    assertTrue(again.detail().contains("The engine stopped"), again.detail());
    cells.retry();
    ask(added(), inputs(SNAPSHOT));
    assertEquals(2, engines.size());
  }

  @Test
  void aCompileThatMovedOnIsAskedAgainAtTheNextChange() {
    ask(added(), inputs(SNAPSHOT));
    var engine = engines.get(0);
    engine.asked.get(0).completeExceptionally(refusal(-32801, "Content modified"));
    assertFalse(engine.closed, "a compile that moved on is not a failure");
    assertEquals(CheckpointCells.READING, says(ask(added(), inputs(SNAPSHOT))));
    engine.changed();
    assertEquals(2, engine.asked.size(), "the next change asks again");
  }

  @Test
  void anEngineThatCannotTakeTheFilesIsClosed() {
    refuseNextFiles = true;
    var again = ask(added(), inputs(SNAPSHOT)).says().orElseThrow();
    assertTrue(engines.get(0).closed);
    assertEquals(CheckpointCells.FAILED, again.says());
    assertTrue(again.detail().contains("No documents"), again.detail());
  }

  @Test
  void changedDataFilesSayTheCellsCannotBeRebuiltAndStartNoEngine() {
    var data =
        review(
            new Review.FileDiff(
                "terrain.bin", FileChange.Kind.CHANGED, true, false, null, null, "x", false));
    var now = ask(data, inputs(SNAPSHOT));
    assertEquals(CheckpointCells.DATA_CHANGED, says(now));
    assertFalse(now.says().orElseThrow().retry());
    assertTrue(engines.isEmpty());
  }

  @Test
  void withoutBothInputsNothingIsReadAndBeforeKeepsWhyTheCheckpointHasNone() {
    var noRegistry =
        Optional.of(new LanguageContext(1, new LanguageContext.Input(SNAPSHOT, "client"), null));
    assertEquals(CheckpointCells.Now.NONE, ask(added(), noRegistry));
    assertTrue(engines.isEmpty());
  }
}
