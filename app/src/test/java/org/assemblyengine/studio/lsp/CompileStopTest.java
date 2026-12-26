package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Every reason `ae serve` gives for stopping its compile process, sent at each point of the
/// sequence a person follows to repeat a plan after an unsaved edit: the edit, the save that Repeat
/// makes, the check of the saved text, and the quiet after that check has published.
///
/// What a caller such as the plan workflow can observe is whether a check is still running and
/// whether a stop ended it. A caller that sees a stop and no running check gives up, so that pair
/// must appear only when the engine will not check the design again by itself, and the stop's
/// sentence must say what does start the next check.
class CompileStopTest {
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final Path GRADE = Path.of("grade.ae");
  private static final String SNAPSHOT = "a".repeat(64);

  @TempDir Path site;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private final List<ControlledServe> started = new CopyOnWriteArrayList<>();
  private LiveLanguageServer server;
  private ControlledServe serve;
  private int compiles;

  /// What a caller saw at one change: the stop, if any, and whether a check was running.
  private record Seen(Optional<LanguageServer.CheckStop> stop, boolean checking) {}

  private final List<Seen> seen = new CopyOnWriteArrayList<>();

  @AfterEach
  void endEveryProcess() {
    if (server != null) server.close();
    for (var process : started) process.exit(0);
  }

  private void ready() throws Exception {
    server =
        new LiveLanguageServer(
            List.of("ae", "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            builder -> {
              var process = new ControlledServe();
              started.add(process);
              launched.add(process);
              return process;
            },
            (slow, expired) -> () -> {},
            new ManualEngineTimer().timers().get(),
            new SavedDocumentWrites());
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    serve.initialize();
    EngineWaits.awaitReady(server);
    server.onChange(serve::wake);
    server.openDocument(site.resolve(GRADE), "grade a");
    publish();
    server.onChange(() -> seen.add(new Seen(server.checkStop(), server.checkingDesign())));
  }

  private boolean settled() {
    return !server.checkingDesign() && !server.elementsStale();
  }

  /// Publishes a compile of the text Studio has open and answers each query until Studio holds it.
  private void publish() throws Exception {
    var versions = server.fileVersions();
    status(versions);
    Map<String, Object> query;
    while ((query = serve.nextUnless("ae/elements", this::settled)) != null)
      serve.reply(
          query,
          Map.of(
              "elements", List.of(), "versions", versions, "stale", false, "snapshot", SNAPSHOT));
  }

  private void status(Map<String, Integer> versions) {
    serve.notify(
        "ae/status",
        Map.of(
            "compile",
            ++compiles,
            "context",
            0,
            "versions",
            versions,
            "checks",
            List.of(Map.of("name", "source", "state", "passed"))));
  }

  /// A view with findings stays stale. It is published while its check still counts as running, so
  /// a listener that only looked then would wait for a check that has ended.
  @Test
  void listenersAreToldAgainOnceTheCheckOfAStaleViewSettles() throws Exception {
    ready();
    var published = Optional.of("b".repeat(64));
    var during = new CountDownLatch(1);
    var after = new CountDownLatch(1);
    server.onChange(() -> {
      if (published.equals(server.elementsSnapshot()))
        (server.checkingDesign() ? during : after).countDown();
    });
    server.changeDocument(site.resolve(GRADE), "grade b");
    for (var query : queriesSoFar())
      serve.reply(
          query,
          Map.of(
              "elements",
              List.of(),
              "versions",
              server.fileVersions(),
              "stale",
              true,
              "snapshot",
              published.get()));
    assertTrue(during.await(WAIT.toNanos(), TimeUnit.NANOSECONDS), "told while checking");
    assertTrue(after.await(WAIT.toNanos(), TimeUnit.NANOSECONDS), "told after the check settled");
  }

  /// Takes every query Studio has written, including the ones it queued for the notifications sent
  /// so far. A reply is read after every notification sent before it, and a request queued after
  /// that reply is written after whatever those notifications queued.
  private List<Map<String, Object>> queriesSoFar() throws Exception {
    for (int round = 0; round < 2; round++) {
      var sync = server.request("ae/sync", Map.of());
      serve.reply(serve.next("ae/sync"), null);
      sync.get(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    }
    return serve.drain("ae/elements");
  }

  /// The person edits without saving and runs Repeat, which saves first. Returns the queries the
  /// engine holds for the check of the saved text.
  private List<Map<String, Object>> editAndSave() throws Exception {
    server.changeDocument(site.resolve(GRADE), "grade b");
    server.saveDocument(site.resolve(GRADE), "grade b");
    return serve.takeAfter("textDocument/didSave", "ae/elements");
  }

  /// Stops the compile process as the engine's router does: each query it held is answered with the
  /// stop, then the stop is announced with the versions it was compiling, then an overflow asks for
  /// the text again.
  private void stop(String reason, List<Map<String, Object>> held) {
    for (var query : held) serve.refuse(query, -32803, "Compile stopped", Map.of("reason", reason));
    serve.notify(
        "ae/compile/stopped",
        Map.of("reason", reason, "seconds", 120, "versions", server.fileVersions()));
    if (reason.equals("overflow")) serve.notify("ae/resync", Map.of());
  }

  private void awaitStop() throws InterruptedException {
    EngineWaits.await(
        server,
        () -> server.checkStop().isPresent() && !server.checkingDesign(),
        WAIT,
        () -> "the stop to end the check");
  }

  @ParameterizedTest
  @ValueSource(strings = {"time_limit", "resource", "exited"})
  void aStopThatEndsTheCheckSaysWhatStartsTheNextOne(String reason) throws Exception {
    ready();
    stop(reason, editAndSave());
    awaitStop();

    var stop = server.checkStop().orElseThrow();
    assertEquals(reason, stop.reason());
    assertEquals(
        switch (reason) {
          case "time_limit" ->
              "Design checks stopped because they took too long. They run again once the design,"
                  + " world snapshot or block list changes.";
          case "resource" ->
              "Design checks stopped because the engine couldn’t store their results. They start"
                  + " again when you edit the design or choose Retry design checks.";
          default ->
              "Design checks stopped because the engine’s checker ended. They start again when"
                  + " you edit the design or choose Retry design checks.";
        },
        stop.sentence());
    // The engine refuses the same inputs again only after a time limit.
    assertEquals(!reason.equals("time_limit"), stop.retry());
  }

  @Test
  void aStopShowsTheEngineOutputKeptBeforeIt() throws Exception {
    ready();
    serve.stderr("checker: out of memory");
    stop("exited", editAndSave());
    awaitStop();

    awaitDetailsContaining("checker: out of memory");
    assertTrue(server.noticeDetails().orElseThrow().contains("ae/compile/stopped"));
  }

  @Test
  void aStopWithNoOutputSaysNothingAboutOutput() throws Exception {
    ready();
    stop("exited", editAndSave());
    awaitStop();

    assertFalse(server.noticeDetails().orElseThrow().toLowerCase().contains("output"));
  }

  @Test
  void outputThatArrivesJustAfterTheStopIsIncludedWhenTheDetailsAreRead() throws Exception {
    ready();
    stop("exited", editAndSave());
    awaitStop();
    assertFalse(server.noticeDetails().orElseThrow().contains("late line"));

    serve.stderr("late line");
    awaitDetailsContaining("late line");
  }

  @Test
  void aNewerConnectionsOutputNeverAppearsUnderAnOlderStop() throws Exception {
    ready();
    var older = serve;
    older.stderr("older line");
    stop("exited", editAndSave());
    awaitStop();
    awaitDetailsContaining("older line");
    var generation = server.connectionGeneration();

    server.restart();
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    serve.initialize();
    EngineWaits.awaitReplacement(server, generation);
    older.stderr("older line after restart");
    serve.stderr("newer line");

    assertEquals(Optional.empty(), server.checkStop());
    assertEquals(Optional.empty(), server.noticeDetails());
    publish();
    stop("exited", editAndSave());
    awaitStop();
    awaitDetailsContaining("newer line");
    var details = server.noticeDetails().orElseThrow();
    assertFalse(details.contains("older line"), details);
  }

  private void awaitDetailsContaining(String line) throws InterruptedException {
    var deadline = System.nanoTime() + WAIT.toNanos();
    while (!server.noticeDetails().orElse("").contains(line)) {
      if (System.nanoTime() > deadline)
        throw new AssertionError("Details never held " + line + ": " + server.noticeDetails());
      Thread.sleep(5);
    }
  }

  @Test
  void retryAfterTheCheckerEndedChecksTheSavedTextAgain() throws Exception {
    ready();
    stop("exited", editAndSave());
    awaitStop();

    server.retryDesignChecks();
    assertTrue(server.checkingDesign(), "Retry starts a check at once");
    publish();
    assertEquals(Optional.empty(), server.checkStop());
  }

  @Test
  void anOverflowNeverLooksLikeTheEndOfTheCheckBecauseTheEngineChecksAgainByItself()
      throws Exception {
    ready();
    stop("overflow", editAndSave());
    serve.next("textDocument/didChange");
    publish();

    assertEquals(Optional.empty(), server.checkStop());
    for (var change : seen)
      assertFalse(
          change.stop().isPresent() && !change.checking(),
          "A caller saw the check end with " + change.stop() + " in " + seen);
  }

  @Test
  void aCheckerThatEndsAfterTheSavedTextWasCheckedLeavesThatCheckStanding() throws Exception {
    ready();
    editAndSave();
    publish();
    // The compile process ends while idle. The engine keeps what it published and announces the
    // stop with the versions that compile had, which are the ones Studio holds results for.
    serve.notify(
        "ae/compile/stopped",
        Map.of("reason", "exited", "seconds", 120, "versions", server.fileVersions()));
    // A reply after the announcement proves Studio has read it.
    var probe = server.request("ae/probe", Map.of());
    serve.reply(serve.next("ae/probe"), null);
    probe.get(WAIT.toNanos(), TimeUnit.NANOSECONDS);

    assertEquals(Optional.empty(), server.checkStop());
    assertFalse(server.elementsStale());
    assertEquals(LanguageServer.State.READY, server.state());
  }

  @Test
  void aQueryRefusedByACheckerThatEndedBetweenChecksIsAskedOnceMore() throws Exception {
    ready();
    var saved = editAndSave();
    var versions = server.fileVersions();
    status(versions);
    // The checker published, then ended before it answered the queries for that check.
    stop("exited", both(saved, queriesSoFar()));
    // The next query starts a new checker, seeded with what the last one published.
    serve.reply(
        serve.next("ae/elements"),
        Map.of("elements", List.of(), "versions", versions, "stale", false, "snapshot", SNAPSHOT));
    EngineWaits.await(server, this::settled, WAIT, () -> "the elements of the published check");
    assertEquals(Optional.empty(), server.checkStop());
    for (var change : seen)
      assertFalse(change.stop().isPresent(), "A caller saw a stop in " + seen);
  }

  @Test
  void aCheckerThatEndsAgainBeforeAnsweringIsAStop() throws Exception {
    ready();
    var saved = editAndSave();
    status(server.fileVersions());
    stop("exited", both(saved, queriesSoFar()));
    stop("exited", List.of(serve.next("ae/elements")));
    awaitStop();
    assertTrue(server.checkStop().orElseThrow().retry());
  }

  private static List<Map<String, Object>> both(
      List<Map<String, Object>> first, List<Map<String, Object>> then) {
    var all = new ArrayList<>(first);
    all.addAll(then);
    return all;
  }
}
