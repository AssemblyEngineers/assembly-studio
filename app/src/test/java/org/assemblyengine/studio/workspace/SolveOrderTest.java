package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// When the engine is asked for the solve order, and which answer is given for which design.
class SolveOrderTest {
  private static final String SNAPSHOT = "a".repeat(64);

  private final List<CompletableFuture<Object>> asked = new ArrayList<>();
  private final AtomicInteger answered = new AtomicInteger();
  private long connection = 1;
  private long source = 1;
  private long revision = 1;
  private String snapshot = "one";
  private boolean checking;
  private boolean chosenInputs = true;
  private boolean bound = true;
  private LanguageServer.CheckStop stopped;
  private final SolveOrder order = new SolveOrder(language(), answered::incrementAndGet);

  @Test
  void asksOnceForOneStateOfTheDesignAndGivesTheReplyAsSent() throws Exception {
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(1, asked.size());

    reply(
        0,
        """
        {"snapshot": "%s",
         "pending": [
           {"element": "trunk", "kind": "road", "component": "test.chain", "solver": "lay",
            "finding": {"code": "AE3005", "cause": "stale", "message": "Out of date."}},
           {"element": "bridge", "kind": "carried",
            "finding": {"code": "AE3003", "cause": "dependency", "message": "Waits."}}],
         "refused": [
           {"code": "AE8029", "cause": "no_solver", "message": "No solver.", "name": "bridge"}]}
        """);

    assertEquals(1, answered.get());
    var pending = assertInstanceOf(SolveOrder.Answer.Listed.class, current()).pending();
    var solves = pending.solves().orElseThrow();
    assertEquals(
        List.of("trunk", "bridge"), solves.stream().map(solve -> solve.element()).toList());
    assertEquals(Optional.of("lay"), solves.get(0).solver());
    assertEquals(Optional.empty(), solves.get(1).solver());
    assertEquals("bridge", pending.refused().getFirst().name());
    assertEquals(1, asked.size());
  }

  @Test
  void anOrderTheEngineDoesNotKnowIsNotAnEmptyOne() throws Exception {
    current();
    reply(0, "{\"snapshot\": \"%s\", \"pending\": null, \"refused\": []}");
    var pending = assertInstanceOf(SolveOrder.Answer.Listed.class, current()).pending();
    assertEquals(Optional.empty(), pending.solves());
  }

  // Plant: an answer is kept for a design it was not given about.
  @ParameterizedTest
  @ValueSource(strings = {"connection", "source", "revision", "snapshot"})
  void aChangeOfTheDesignAsksAgainAndTheOldAnswerIsNeverShown(String changed) throws Exception {
    current();
    reply(0, listing("old"));
    change(changed);
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  // Plant: a reply that arrives after the design moved is taken as the answer for the new one.
  @Test
  void aLateReplyAboutAnEarlierDesignIsDropped() throws Exception {
    current();
    source++;
    current();
    reply(0, listing("old"));
    assertEquals(0, answered.get());
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    reply(1, listing("new"));
    var pending = assertInstanceOf(SolveOrder.Answer.Listed.class, current()).pending();
    assertEquals("new", pending.solves().orElseThrow().getFirst().element());
  }

  // Plant: the engine is asked while it checks, and answers about the design before the edit.
  @ParameterizedTest
  @ValueSource(strings = {"checking", "inputs"})
  void nothingIsAskedOrKeptWhileTheEngineChecksTheDesign(String why) throws Exception {
    current();
    reply(0, listing("old"));
    checking = why.equals("checking");
    chosenInputs = !why.equals("inputs");
    assertInstanceOf(SolveOrder.Answer.Checking.class, current());
    assertEquals(1, asked.size());
    checking = false;
    chosenInputs = true;
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  // Plant: after a check that did not bind, the order of the older design is asked for and shown.
  @Test
  void aDesignTheEngineCouldNotBindIsNotAskedAboutUntilItBinds() throws Exception {
    current();
    reply(0, listing("old"));
    bound = false;
    assertInstanceOf(SolveOrder.Answer.NotCurrent.class, current());
    assertEquals(1, asked.size());
    bound = true;
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  // Plant: a stopped check leaves the status of the one before it, and is read as a design that did
  // or did not bind.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aStoppedCheckIsSaidAsItselfAndNothingIsAsked(boolean boundBefore) throws Exception {
    current();
    reply(0, listing("old"));
    bound = boundBefore;
    stopped = stop("Design checks stopped because they took too long.");
    var said = assertInstanceOf(SolveOrder.Answer.Stopped.class, current());
    assertEquals("Design checks stopped because they took too long.", said.why());
    assertEquals(1, asked.size());
    stopped = null;
    bound = true;
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  @Test
  void anOlderEnginesDesignThatDidNotBindIsNotCurrentEither() throws Exception {
    current();
    refuse(0, new ServeRefusal(-32602, "Invalid params", Map.of()));
    checking = true;
    bound = false;
    assertInstanceOf(SolveOrder.Answer.Unsupported.class, current());
    checking = false;
    assertInstanceOf(SolveOrder.Answer.NotCurrent.class, current());
    bound = true;
    assertInstanceOf(SolveOrder.Answer.Unsupported.class, current());
    stopped = stop("Design checks stopped because they took too long.");
    assertInstanceOf(SolveOrder.Answer.Stopped.class, current());
    stopped = null;
    assertInstanceOf(SolveOrder.Answer.Unsupported.class, current());
    assertEquals(1, asked.size());
  }

  @Test
  void forgettingAsksAgainForTheSameDesign() throws Exception {
    current();
    reply(0, listing("old"));
    SwingUtilities.invokeAndWait(order::forget);
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  // Plant: an engine without the request reads as one that failed, or is asked on every change.
  @ParameterizedTest
  @CsvSource({"-32601, Method not found", "-32602, Invalid params"})
  void anEngineWithoutTheRequestIsNotAskedAgainOnThatConnection(long code, String message)
      throws Exception {
    current();
    refuse(0, new ServeRefusal(code, message, Map.of()));
    assertInstanceOf(SolveOrder.Answer.Unsupported.class, current());
    source++;
    assertInstanceOf(SolveOrder.Answer.Unsupported.class, current());
    assertEquals(1, asked.size());
    connection++;
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
    assertEquals(2, asked.size());
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "-32801 | Content modified | The site changed before the engine could finish.",
        "-32603 | Internal error   | The engine couldn’t finish this task."
      })
  void anyOtherRefusalIsAFailureAndAChangeAsksAgain(long code, String message, String said)
      throws Exception {
    current();
    refuse(0, new ServeRefusal(code, message, Map.of()));
    assertEquals(
        "Studio couldn’t list the elements. " + said,
        assertInstanceOf(SolveOrder.Answer.Failed.class, current()).why());
    revision++;
    assertInstanceOf(SolveOrder.Answer.Asking.class, current());
  }

  @Test
  void anAnswerThatNeverComesOrBreaksTheContractIsAFailure() throws Exception {
    current();
    refuse(0, new TimeoutException());
    assertEquals(
        "Studio couldn’t list the elements.",
        assertInstanceOf(SolveOrder.Answer.Failed.class, current()).why());
    revision++;
    current();
    reply(1, "{\"snapshot\": \"%s\", \"refused\": []}");
    assertEquals(
        "Studio couldn’t list the elements.",
        assertInstanceOf(SolveOrder.Answer.Failed.class, current()).why());
  }

  private static LanguageServer.CheckStop stop(String sentence) {
    return new LanguageServer.CheckStop(sentence, "time_limit", false);
  }

  private static String listing(String element) {
    return """
    {"snapshot": "%%s", "refused": [],
     "pending": [{"element": "%s", "kind": "road",
       "finding": {"code": "AE3005", "cause": "stale", "message": "Out of date."}}]}
    """
        .formatted(element);
  }

  private void change(String what) {
    switch (what) {
      case "connection" -> connection++;
      case "source" -> source++;
      case "revision" -> revision++;
      default -> snapshot = "two";
    }
  }

  private SolveOrder.Answer current() throws Exception {
    return onEdt(order::current);
  }

  private static <T> T onEdt(Supplier<T> read) throws Exception {
    var value = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> value.set(read.get()));
    return value.get();
  }

  private void reply(int request, String json) throws Exception {
    asked.get(request).complete(Json.parse(json.formatted(SNAPSHOT)));
    SwingUtilities.invokeAndWait(() -> {});
  }

  private void refuse(int request, Throwable why) throws Exception {
    asked.get(request).completeExceptionally(why);
    SwingUtilities.invokeAndWait(() -> {});
  }

  private LanguageServer language() {
    InvocationHandler answer =
        (proxy, method, args) ->
            switch (method.getName()) {
              case "connectionGeneration" -> connection;
              case "designSourceRevision" -> source;
              case "elementsRevision" -> revision;
              case "elementsSnapshot" -> Optional.of(snapshot);
              case "checkingDesign" -> checking;
              case "checkedWithChosenInputs" -> chosenInputs;
              case "designCurrent" -> bound;
              case "checkStop" -> Optional.ofNullable(stopped);
              case "request" -> {
                assertEquals(3, args.length, "the question is tied to a connection");
                assertEquals(connection, args[2], "the one the design was read on");
                assertEquals("ae/job/pending", args[0]);
                assertEquals(null, args[1], "the request has no parameters");
                var reply = new CompletableFuture<>();
                asked.add(reply);
                yield reply;
              }
              default -> throw new UnsupportedOperationException(method.getName());
            };
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(), new Class<?>[] {LanguageServer.class}, answer);
  }
}
