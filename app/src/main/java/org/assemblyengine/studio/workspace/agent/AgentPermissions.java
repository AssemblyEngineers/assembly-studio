package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.agent.AgentGate;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.jspecify.annotations.Nullable;

/// Permission decisions for one workspace, serialized by its host. An approval belongs to the first
/// request, and Studio's own answers to the ones it settles without asking the builder.
final class AgentPermissions {
  enum Admission {
    IGNORED,
    REFUSED,
    QUEUED,
    FIRST
  }

  enum Outcome {
    AMBIGUOUS,
    CANCELLED,
    DENIED,
    ALLOWED_ONCE,
    ALLOWED_BY_STUDIO,
    ALLOWED_BY_GRANT,
    DENIED_BY_STUDIO,
    ALWAYS_ALLOWED,
    REJECTED_ONCE,
    ALWAYS_DENIED,
    ANSWERED
  }

  /// @param reason Studio's own words for why it answered, or an empty string when the builder did
  record Resolution(PermissionRequest request, Outcome outcome, String reason) {
    Resolution(PermissionRequest request, Outcome outcome) {
      this(request, outcome, "");
    }
  }

  static final class Pending {
    private final PermissionRequest request;
    private final CompletableFuture<PermissionDecision> answer;

    private Pending(PermissionRequest request, CompletableFuture<PermissionDecision> answer) {
      this.request = request;
      this.answer = answer;
    }

    PermissionRequest request() {
      return request;
    }

    Optional<PermissionOption> allowOnce() {
      return firstOption("allow_once");
    }

    Optional<PermissionOption> rejectOnce() {
      return firstOption("reject_once");
    }

    private Optional<PermissionOption> firstOption(String kind) {
      return request.options().stream().filter(option -> option.kind().equals(kind)).findFirst();
    }

    /// Pair the keyboard choices with the first two buttons and keep protocol order for the rest.
    List<PermissionOption> choices() {
      var ordered = new ArrayList<PermissionOption>();
      rejectOnce().ifPresent(ordered::add);
      allowOnce().ifPresent(ordered::add);
      for (var option : request.options()) {
        if (!ordered.contains(option) && !permanentApproval(option)) ordered.add(option);
      }
      return ordered;
    }
  }

  private final ArrayDeque<Pending> waiting = new ArrayDeque<>();
  private final Consumer<Resolution> record;

  AgentPermissions(Consumer<Resolution> record) {
    this.record = record;
  }

  /// The host supplies a session only while its current agent can ask for permission.
  Admission offer(
      @Nullable Session accepting,
      PermissionRequest request,
      CompletableFuture<PermissionDecision> answer) {
    if (accepting == null || !accepting.id().equals(request.sessionId())) {
      answer.complete(PermissionDecision.cancel());
      return Admission.IGNORED;
    }
    var pending = new Pending(request, answer);
    if (request.sameIds()) {
      resolve(pending, PermissionDecision.cancel(), Outcome.AMBIGUOUS, "");
      return Admission.REFUSED;
    }
    waiting.addLast(pending);
    return waiting.size() == 1 ? Admission.FIRST : Admission.QUEUED;
  }

  int size() {
    return waiting.size();
  }

  @Nullable Pending first() {
    return waiting.peekFirst();
  }

  boolean isFirst(@Nullable Pending pending) {
    return pending != null && pending == first();
  }

  static boolean rejects(PermissionOption option) {
    return option.kind().startsWith("reject");
  }

  private static boolean permanentApproval(PermissionOption option) {
    return option.kind().equals("allow_always");
  }

  boolean answer(Pending pending, PermissionOption option) {
    return answer(pending, option, "");
  }

  /// Answers the first request with one of its choices. `reason` is kept in the record, such as the
  /// rule an Always allow made.
  boolean answer(Pending pending, PermissionOption option, String reason) {
    if (!isFirst(pending) || !pending.request.options().contains(option)) return false;
    if (permanentApproval(option)) return false;
    advance();
    resolve(pending, PermissionDecision.select(option.id()), outcomeOf(option), reason);
    return true;
  }

  /// Answers a request for Studio, without asking the builder, as the gate ruled. Answers false
  /// when the builder is to be asked: the gate said so, the request came from no open session, or
  /// it offered no way to allow once and the gate would have allowed. A request Studio denies is
  /// turned down with the agent's own reject once choice, or cancelled when it offered none.
  boolean answerForStudio(
      @Nullable Session accepting,
      PermissionRequest request,
      CompletableFuture<PermissionDecision> answer,
      AgentGate.Ruling ruling) {
    if (accepting == null || !accepting.id().equals(request.sessionId()) || request.sameIds())
      return false;
    var pending = new Pending(request, answer);
    switch (ruling.verdict()) {
      case ALLOW -> {
        var once = pending.allowOnce();
        if (once.isEmpty()) return false;
        var outcome =
            ruling.rule() == AgentGate.Rule.GRANT
                ? Outcome.ALLOWED_BY_GRANT
                : Outcome.ALLOWED_BY_STUDIO;
        resolve(pending, PermissionDecision.select(once.get().id()), outcome, ruling.reason());
        return true;
      }
      case DENY -> {
        var decision =
            pending
                .rejectOnce()
                .map(option -> PermissionDecision.select(option.id()))
                .orElseGet(PermissionDecision::cancel);
        resolve(pending, decision, Outcome.DENIED_BY_STUDIO, ruling.reason());
        return true;
      }
      case ASK -> {
        return false;
      }
    }
    return false;
  }

  boolean deny(Pending pending) {
    if (!isFirst(pending)) return false;
    advance();
    resolve(pending, PermissionDecision.cancel(), Outcome.DENIED, "");
    return true;
  }

  void cancelAll() {
    for (var pending : waiting)
      resolve(pending, PermissionDecision.cancel(), Outcome.CANCELLED, "");
    waiting.clear();
  }

  /// Replay describes a past decision without offering any of its choices in the current turn.
  void recordReplay(PermissionRequest request, PermissionDecision decision) {
    var outcome =
        decision
            .optionId()
            .flatMap(id ->
                request.options().stream().filter(option -> option.id().equals(id)).findFirst())
            .map(AgentPermissions::outcomeOf)
            .orElse(Outcome.CANCELLED);
    record.accept(new Resolution(request, outcome));
  }

  private static Outcome outcomeOf(PermissionOption option) {
    return switch (option.kind()) {
      case "allow_once" -> Outcome.ALLOWED_ONCE;
      case "allow_always" -> Outcome.ALWAYS_ALLOWED;
      case "reject_once" -> Outcome.REJECTED_ONCE;
      case "reject_always" -> Outcome.ALWAYS_DENIED;
      default -> Outcome.ANSWERED;
    };
  }

  private void advance() {
    waiting.removeFirst();
  }

  private void resolve(
      Pending pending, PermissionDecision decision, Outcome outcome, String reason) {
    // Completing the future can send the decision to the agent immediately.
    record.accept(new Resolution(pending.request, outcome, reason));
    pending.answer.complete(decision);
  }
}
