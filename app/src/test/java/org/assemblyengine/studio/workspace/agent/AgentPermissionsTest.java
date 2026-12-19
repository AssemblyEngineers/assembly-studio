package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.agent.AgentGate;
import org.assemblyengine.studio.agent.AgentGate.Rule;
import org.assemblyengine.studio.agent.AgentGate.Verdict;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Admission;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Outcome;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Resolution;
import org.junit.jupiter.api.Test;

class AgentPermissionsTest {
  private static final Session SESSION = new Session("current", 1);
  private static final PermissionOption ALLOW = choice("yes", "allow_once");
  private static final PermissionOption REJECT = choice("no", "reject_once");
  private static final PermissionOption ALWAYS_DENY = choice("never", "reject_always");
  private static final PermissionOption UNKNOWN = choice("other", "unknown");

  private final List<Resolution> recorded = new ArrayList<>();
  private final AgentPermissions permissions = new AgentPermissions(recorded::add);

  @Test
  void onlyTheCurrentTurnMayAskAndAmbiguousChoicesAreRefused() {
    var request = request("one", ALLOW);
    var noTurn = new CompletableFuture<PermissionDecision>();
    assertEquals(Admission.IGNORED, permissions.offer(null, request, noTurn));
    assertEquals(PermissionDecision.cancel(), noTurn.join());
    var wrongSession = new CompletableFuture<PermissionDecision>();
    assertEquals(
        Admission.IGNORED, permissions.offer(new Session("old", 1), request, wrongSession));
    assertEquals(PermissionDecision.cancel(), wrongSession.join());
    assertTrue(recorded.isEmpty());

    var ambiguous = new PermissionRequest(SESSION.id(), request.tool(), List.of(), 0, true, 0);
    var answer = new CompletableFuture<PermissionDecision>();
    assertEquals(Admission.REFUSED, permissions.offer(SESSION, ambiguous, answer));
    assertEquals(PermissionDecision.cancel(), answer.join());
    assertEquals(List.of(new Resolution(ambiguous, Outcome.AMBIGUOUS)), recorded);
    assertNull(permissions.first());
  }

  @Test
  void advancingTheQueueLeavesOldControlsInert() {
    var firstRequest = request("one", ALLOW, REJECT);
    var nextRequest = request("two", ALLOW, REJECT);
    var firstAnswer = new CompletableFuture<PermissionDecision>();
    var nextAnswer = new CompletableFuture<PermissionDecision>();
    assertEquals(Admission.FIRST, permissions.offer(SESSION, firstRequest, firstAnswer));
    var first = permissions.first();
    assertEquals(Admission.QUEUED, permissions.offer(SESSION, nextRequest, nextAnswer));
    assertSame(first, permissions.first());
    assertTrue(permissions.answer(first, ALLOW));
    assertEquals(PermissionDecision.select(ALLOW.id()), firstAnswer.join());

    var next = permissions.first();
    assertSame(nextRequest, next.request());
    assertFalse(permissions.answer(first, REJECT));
    assertFalse(permissions.deny(first));
    assertFalse(nextAnswer.isDone());
    assertTrue(permissions.answer(next, REJECT));
    assertEquals(PermissionDecision.select(REJECT.id()), nextAnswer.join());
    assertEquals(
        List.of(
            new Resolution(firstRequest, Outcome.ALLOWED_ONCE),
            new Resolution(nextRequest, Outcome.REJECTED_ONCE)),
        recorded);
  }

  @Test
  void aReasonGivenWithAnAnswerIsKeptInTheRecord() {
    var request = request("one", ALLOW);
    permissions.offer(SESSION, request, new CompletableFuture<>());
    assertTrue(permissions.answer(permissions.first(), ALLOW, "Always allow ae plan"));
    assertEquals(
        List.of(new Resolution(request, Outcome.ALLOWED_ONCE, "Always allow ae plan")), recorded);
  }

  @Test
  void optionsKeepTheirProtocolIdentityAndTheAgentsPermanentChoiceIsNeverAnswered() {
    var permanent = choice("forever", "allow_always");
    var request = request("one", UNKNOWN, ALLOW, permanent, ALWAYS_DENY, REJECT);
    var answer = new CompletableFuture<PermissionDecision>();
    permissions.offer(SESSION, request, answer);
    var pending = permissions.first();
    assertEquals(List.of(REJECT, ALLOW, UNKNOWN, ALWAYS_DENY), pending.choices());
    assertFalse(permissions.answer(pending, permanent));
    assertFalse(permissions.answer(pending, choice("missing", "reject_once")));
    assertTrue(permissions.answer(pending, ALWAYS_DENY));
    assertEquals(PermissionDecision.select(ALWAYS_DENY.id()), answer.join());
    assertEquals(List.of(new Resolution(request, Outcome.ALWAYS_DENIED)), recorded);
  }

  @Test
  void cancellingRecordsEachRequestBeforeItsReply() {
    var firstRequest = request("one", ALLOW);
    var secondRequest = request("two", ALLOW);
    var first = new CompletableFuture<PermissionDecision>();
    var second = new CompletableFuture<PermissionDecision>();
    var auditAtFirstReply = first.thenApply(ignored -> List.copyOf(recorded));
    var auditAtSecondReply = second.thenApply(ignored -> List.copyOf(recorded));
    permissions.offer(SESSION, firstRequest, first);
    permissions.offer(SESSION, secondRequest, second);
    permissions.cancelAll();

    assertNull(permissions.first());
    assertEquals(PermissionDecision.cancel(), first.join());
    assertEquals(PermissionDecision.cancel(), second.join());
    var firstRecord = new Resolution(firstRequest, Outcome.CANCELLED);
    assertEquals(List.of(firstRecord), auditAtFirstReply.join());
    assertEquals(
        List.of(firstRecord, new Resolution(secondRequest, Outcome.CANCELLED)),
        auditAtSecondReply.join());

    var nextRequest = request("three", ALLOW);
    var next = new CompletableFuture<PermissionDecision>();
    permissions.offer(SESSION, nextRequest, next);
    assertTrue(permissions.deny(permissions.first()));
    assertEquals(PermissionDecision.cancel(), next.join());
    assertEquals(new Resolution(nextRequest, Outcome.DENIED), recorded.getLast());
  }

  @Test
  void studioAnswersAllowWithAllowOnceAndNeverQueuesTheRequest() {
    var request = request("one", REJECT, choice("forever", "allow_always"), ALLOW);
    var answer = new CompletableFuture<PermissionDecision>();
    assertTrue(
        permissions.answerForStudio(
            SESSION, request, answer, ruling(Verdict.ALLOW, Rule.SITE_READ)));
    assertEquals(PermissionDecision.select(ALLOW.id()), answer.join());
    assertNull(permissions.first());
    var granted = new CompletableFuture<PermissionDecision>();
    assertTrue(
        permissions.answerForStudio(SESSION, request, granted, ruling(Verdict.ALLOW, Rule.GRANT)));
    assertEquals(
        List.of(
            new Resolution(request, Outcome.ALLOWED_BY_STUDIO, "why"),
            new Resolution(request, Outcome.ALLOWED_BY_GRANT, "why")),
        recorded);
  }

  @Test
  void studioDeniesWithTheAgentsRejectOnceOrCancelsWhenThereIsNone() {
    var request = request("one", ALLOW, REJECT);
    var answer = new CompletableFuture<PermissionDecision>();
    assertTrue(
        permissions.answerForStudio(
            SESSION, request, answer, ruling(Verdict.DENY, Rule.REFUSED_COMMAND)));
    assertEquals(PermissionDecision.select(REJECT.id()), answer.join());
    var bare = request("two", ALLOW, ALWAYS_DENY);
    var cancelled = new CompletableFuture<PermissionDecision>();
    assertTrue(
        permissions.answerForStudio(
            SESSION, bare, cancelled, ruling(Verdict.DENY, Rule.REFUSED_PATH)));
    assertEquals(PermissionDecision.cancel(), cancelled.join());
    assertEquals(
        List.of(
            new Resolution(request, Outcome.DENIED_BY_STUDIO, "why"),
            new Resolution(bare, Outcome.DENIED_BY_STUDIO, "why")),
        recorded);
  }

  @Test
  void studioLeavesARequestToTheBuilderWhenItCannotAllowIt() {
    var allowed = ruling(Verdict.ALLOW, Rule.SITE_READ);
    var noAllowOnce = request("one", REJECT, choice("forever", "allow_always"));
    var answer = new CompletableFuture<PermissionDecision>();
    assertFalse(permissions.answerForStudio(SESSION, noAllowOnce, answer, allowed));
    assertFalse(
        permissions.answerForStudio(
            SESSION, request("two", ALLOW), answer, ruling(Verdict.ASK, Rule.ASKED)));
    assertFalse(permissions.answerForStudio(null, request("three", ALLOW), answer, allowed));
    assertFalse(
        permissions.answerForStudio(
            new Session("old", 1), request("four", ALLOW), answer, allowed));
    var ambiguous =
        new PermissionRequest(SESSION.id(), request("five", ALLOW).tool(), List.of(), 0, true, 0);
    assertFalse(
        permissions.answerForStudio(
            SESSION, ambiguous, answer, ruling(Verdict.DENY, Rule.AMBIGUOUS)));
    assertFalse(answer.isDone());
    assertTrue(recorded.isEmpty());
  }

  private static AgentGate.Ruling ruling(Verdict verdict, Rule rule) {
    return new AgentGate.Ruling(verdict, rule, "why");
  }

  @Test
  void replayRecordsTheOutcomeWithoutOpeningARequest() {
    var request = request("recorded", ALLOW);
    permissions.recordReplay(request, PermissionDecision.select(ALLOW.id()));
    permissions.recordReplay(request, PermissionDecision.cancel());
    assertNull(permissions.first());
    assertEquals(
        List.of(
            new Resolution(request, Outcome.ALLOWED_ONCE),
            new Resolution(request, Outcome.CANCELLED)),
        recorded);
  }

  private static PermissionOption choice(String id, String kind) {
    return new PermissionOption(id, AgentSaid.nothing(), kind);
  }

  private static PermissionRequest request(String id, PermissionOption... options) {
    return new PermissionRequest(
        SESSION.id(), ToolCall.of(Map.of("toolCallId", id)), List.of(options));
  }
}
