package org.assemblyengine.studio.workspace.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;

class WorkspaceEngineIssuesTest {
  private static final StoredInputs.Stored FIRST = snapshot("a");
  private static final StoredInputs.Stored SECOND = snapshot("b");

  private final Connection connection = new Connection();
  private final WorkspaceEngineIssues issues =
      new WorkspaceEngineIssues(connection.server(), null, WorkspaceEngine.none(), false);
  private final RecordingActions actions = new RecordingActions();
  private final List<StoredInputs.Stored> retried = new ArrayList<>();

  @Test
  void aPreviousConnectionCannotReportARejectionOrFinishItsReplacement() {
    var previous = issues.beginSnapshot(FIRST);
    connection.replace();
    // The same file can be chosen on the new connection before the old reply is delivered.
    var replacement = issues.beginSnapshot(FIRST);
    assertNotNull(replacement);
    assertFalse(issues.finishSnapshot(previous, new TimeoutException("Previous selection")));
    assertNull(issues.current());
    assertNull(issues.beginSnapshot(SECOND));

    assertTrue(issues.finishSnapshot(replacement, new TimeoutException("Current selection")));
    assertTrue(issues.current().problem().details().contains("Current selection"));
    assertSame(FIRST, issues.retrySnapshot());
  }

  @Test
  void aDetailsRetryUsesTheDisplayedFileAndExpiresWhenTheChoiceChanges() {
    var failure = new TimeoutException("No answer");
    reject(FIRST, failure);
    var retry = recovery();
    assertNotNull(retry);
    retry.run();
    assertEquals(List.of(FIRST), retried);
    assertTrue(actions.invoked.isEmpty());

    var later = issues.beginSnapshot(SECOND);
    retry.run();
    assertNull(recovery());
    assertTrue(issues.finishSnapshot(later, failure));
    retry.run();
    assertEquals(List.of(FIRST), retried);

    recovery().run();
    assertEquals(List.of(FIRST, SECOND), retried);
  }

  @Test
  void acceptingTheRejectedSnapshotClearsItsDetailsAndRetry() {
    reject(FIRST, new TimeoutException("No answer"));
    var retry = recovery();
    connection.accept(SECOND);
    assertSame(FIRST, issues.retrySnapshot());

    connection.accept(FIRST);
    assertEquals(FIRST.digest(), issues.acceptedSnapshotSelector());
    assertNull(issues.retrySnapshot());
    assertNull(issues.current());
    retry.run();
    assertTrue(retried.isEmpty());

    // Choosing the already used snapshot still sends a request, so startup can remember it.
    var current = issues.beginSnapshot(FIRST);
    assertNotNull(current);
    assertTrue(issues.finishSnapshot(current, new TimeoutException("No answer")));
    assertNull(issues.current());
  }

  @Test
  void anotherChooserCanChangeTheAcceptedInputsWhileDetailsAreOpen() {
    reject(FIRST, new TimeoutException("No answer"));
    var previous = recovery();
    connection.accept(SECOND);

    previous.run();
    assertTrue(retried.isEmpty());
    recovery().run();
    assertEquals(List.of(FIRST), retried);
  }

  @Test
  void anInheritedRefusalTakesPriorityAndItsRecoveryBelongsToThatReport() {
    reject(FIRST, new TimeoutException("No answer"));
    var previous = recovery();

    connection.savedFailure = refusal("registry");
    var saved = recovery();
    assertEquals("engine.change-block-list", issues.current().problem().actionId());
    assertEquals(
        "The engine couldn’t use the selected block list.", issues.current().problem().headline());
    previous.run();
    assertTrue(retried.isEmpty());
    saved.run();
    assertEquals(List.of("engine.change-block-list"), actions.invoked);

    connection.savedFailure = refusal("registry");
    saved.run();
    assertEquals(List.of("engine.change-block-list"), actions.invoked);
    connection.savedFailure = null;
    assertSame(FIRST, issues.retrySnapshot());
  }

  @Test
  void aReportedRejectionSurvivesReconnectButAnOpenDetailsRetryDoesNot() {
    reject(FIRST, new TimeoutException("No answer"));
    var oldRetry = recovery();
    connection.state = LanguageServer.State.UNAVAILABLE;
    assertNull(recovery());
    assertNull(issues.retrySnapshot());

    connection.replace();
    oldRetry.run();
    assertTrue(retried.isEmpty());
    recovery().run();
    assertEquals(List.of(FIRST), retried);
  }

  @Test
  void aKnownToolbarRefusalOffersTheChooserAndRechecksItsAvailability() {
    reject(FIRST, refusal("snapshot"));
    assertNull(issues.retrySnapshot());
    var choose = recovery();
    assertNotNull(choose);
    actions.unavailable = true;
    choose.run();
    assertTrue(actions.invoked.isEmpty());
    actions.unavailable = false;
    choose.run();
    assertEquals(List.of("engine.change-snapshot"), actions.invoked);
  }

  @Test
  void closingRetiresBothThePendingAnswerAndTheOpenRecovery() {
    reject(FIRST, new TimeoutException("No answer"));
    var retry = recovery();
    var pending = issues.beginSnapshot(SECOND);
    issues.close();
    assertFalse(issues.finishSnapshot(pending, new TimeoutException("Late answer")));
    retry.run();
    assertTrue(retried.isEmpty());
    assertNull(issues.current());
    assertNull(issues.retrySnapshot());
    assertNull(issues.beginSnapshot(SECOND));
  }

  private void reject(StoredInputs.Stored file, Throwable failure) {
    assertTrue(issues.finishSnapshot(issues.beginSnapshot(file), failure));
  }

  private Runnable recovery() {
    return issues.recovery(issues.current(), actions, retried::add);
  }

  private static StoredInputs.Stored snapshot(String hex) {
    return CommandTestHooks.stored(hex.repeat(64), "manifest", Instant.EPOCH);
  }

  private static ServeRefusal refusal(String input) {
    return new ServeRefusal(
        -32803, "Context rejected", Map.of("problems", List.of(Map.of("input", input))));
  }

  private static final class Connection {
    private long generation = 1;
    private LanguageContext context;
    private Throwable savedFailure;
    private LanguageServer.State state = LanguageServer.State.PAUSED;

    void replace() {
      generation++;
      context = null;
      state = LanguageServer.State.PAUSED;
    }

    void accept(StoredInputs.Stored file) {
      context = new LanguageContext(1, new LanguageContext.Input(file.digest(), "client"), null);
    }

    LanguageServer server() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "connectionGeneration" -> generation;
                    case "context" -> Optional.ofNullable(context);
                    case "savedInputFailure" -> Optional.ofNullable(savedFailure);
                    case "state" -> state;
                    default -> throw new AssertionError(method);
                  });
    }
  }

  private static final class RecordingActions implements ActionContext {
    private final List<String> invoked = new ArrayList<>();
    private boolean unavailable;

    @Override
    public void run(String id) {
      invoked.add(id);
    }

    @Override
    public String unavailableReason(String id) {
      return unavailable ? "The engine is not running." : null;
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
