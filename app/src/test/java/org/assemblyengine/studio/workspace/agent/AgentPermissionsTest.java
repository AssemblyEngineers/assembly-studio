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
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Admission;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Outcome;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Pending;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Reading;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Resolution;
import org.assemblyengine.studio.workspace.agent.AgentPermissions.Review;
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
  void advancingTheQueueRequiresItsOwnReadingAndLeavesOldControlsInert() {
    var firstRequest = request("one", ALLOW, REJECT);
    var nextRequest = request("two", ALLOW, REJECT);
    var firstAnswer = new CompletableFuture<PermissionDecision>();
    var nextAnswer = new CompletableFuture<PermissionDecision>();
    assertEquals(Admission.FIRST, permissions.offer(SESSION, firstRequest, firstAnswer));
    var first = permissions.first();
    var firstRead = show(first);
    assertEquals(Admission.QUEUED, permissions.offer(SESSION, nextRequest, nextAnswer));
    assertSame(first, permissions.first());
    assertFalse(permissions.answer(first, ALLOW));
    assertTrue(permissions.read(firstRead));
    assertTrue(permissions.answer(first, ALLOW));
    assertEquals(PermissionDecision.select(ALLOW.id()), firstAnswer.join());

    var next = permissions.first();
    assertSame(nextRequest, next.request());
    assertEquals(Review.READING, permissions.review());
    assertFalse(permissions.answer(first, REJECT));
    assertFalse(permissions.deny(first));
    assertFalse(permissions.read(firstRead));
    assertFalse(permissions.answer(next, ALLOW));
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
  void approvalRequiresReadingTheLatestShownChange() {
    var answer = new CompletableFuture<PermissionDecision>();
    permissions.offer(SESSION, request("one", ALLOW, UNKNOWN, ALWAYS_DENY), answer);
    var pending = permissions.first();
    var original = show(pending);
    assertTrue(permissions.startReading(pending).isEmpty());
    assertTrue(permissions.changed(pending));
    assertEquals(Review.CHANGED, permissions.review());
    assertFalse(permissions.read(original));
    assertTrue(permissions.startReading(pending).isEmpty());
    assertFalse(permissions.answer(pending, UNKNOWN));

    assertTrue(permissions.showChange(pending));
    var firstChange = show(pending);
    assertTrue(permissions.changed(pending));
    assertTrue(permissions.showChange(pending));
    assertEquals(Review.READING_CHANGE, permissions.review());
    assertFalse(permissions.read(firstChange));
    assertFalse(permissions.answer(pending, ALLOW));
    assertFalse(answer.isDone());

    var drawFailed = permissions.startReading(pending).orElseThrow();
    assertFalse(permissions.read(drawFailed));
    assertFalse(permissions.answer(pending, ALLOW));
    assertTrue(permissions.read(show(pending)));
    assertTrue(permissions.answer(pending, ALLOW));
    assertEquals(PermissionDecision.select(ALLOW.id()), answer.join());
  }

  @Test
  void optionsKeepTheirProtocolIdentityAndDenialDoesNotWaitForReading() {
    var permanent = choice("forever", "allow_always");
    var request = request("one", UNKNOWN, ALLOW, permanent, ALWAYS_DENY, REJECT);
    var answer = new CompletableFuture<PermissionDecision>();
    permissions.offer(SESSION, request, answer);
    var pending = permissions.first();
    assertEquals(List.of(REJECT, ALLOW, UNKNOWN, ALWAYS_DENY), pending.choices());
    assertTrue(permissions.read(show(pending)));
    assertFalse(permissions.answer(pending, permanent));
    assertFalse(permissions.answer(pending, choice("missing", "reject_once")));
    assertTrue(permissions.changed(pending));
    assertTrue(permissions.answer(pending, ALWAYS_DENY));
    assertEquals(PermissionDecision.select(ALWAYS_DENY.id()), answer.join());
    assertEquals(List.of(new Resolution(request, Outcome.ALWAYS_DENIED)), recorded);
  }

  @Test
  void cancellingRecordsEachRequestBeforeItsReplyAndInvalidatesTheReadingTimer() {
    var firstRequest = request("one", ALLOW);
    var secondRequest = request("two", ALLOW);
    var first = new CompletableFuture<PermissionDecision>();
    var second = new CompletableFuture<PermissionDecision>();
    var auditAtFirstReply = first.thenApply(ignored -> List.copyOf(recorded));
    var auditAtSecondReply = second.thenApply(ignored -> List.copyOf(recorded));
    permissions.offer(SESSION, firstRequest, first);
    var oldRead = show(permissions.first());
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
    assertFalse(permissions.read(oldRead));
    assertTrue(permissions.deny(permissions.first()));
    assertEquals(PermissionDecision.cancel(), next.join());
    assertEquals(new Resolution(nextRequest, Outcome.DENIED), recorded.getLast());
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

  private Reading show(Pending pending) {
    var reading = permissions.startReading(pending).orElseThrow();
    permissions.displayed(pending);
    return reading;
  }

  private static PermissionRequest request(String id, PermissionOption... options) {
    return new PermissionRequest(
        SESSION.id(), ToolCall.of(Map.of("toolCallId", id)), List.of(options));
  }
}
