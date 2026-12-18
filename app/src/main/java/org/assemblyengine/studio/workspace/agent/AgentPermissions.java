package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Session;

/// Permission decisions for one workspace, serialized by its host. An approval belongs to the first
/// request and to the version of it that has been shown long enough to read.
final class AgentPermissions {
  enum Admission {
    IGNORED,
    REFUSED,
    QUEUED,
    FIRST
  }

  enum Review {
    READING,
    CHANGED,
    READING_CHANGE,
    READY
  }

  enum Outcome {
    AMBIGUOUS,
    CANCELLED,
    DENIED,
    ALLOWED_ONCE,
    ALWAYS_ALLOWED,
    REJECTED_ONCE,
    ALWAYS_DENIED,
    ANSWERED
  }

  record Resolution(PermissionRequest request, Outcome outcome) {}

  static final class Reading {
    private boolean displayed;

    private Reading() {}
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
  private Review review = Review.READING;
  private Reading reading;

  AgentPermissions(Consumer<Resolution> record) {
    this.record = record;
  }

  /// The host supplies a session only while its current agent can ask for permission.
  Admission offer(
      Session accepting, PermissionRequest request, CompletableFuture<PermissionDecision> answer) {
    if (accepting == null || !accepting.id().equals(request.sessionId())) {
      answer.complete(PermissionDecision.cancel());
      return Admission.IGNORED;
    }
    var pending = new Pending(request, answer);
    if (request.sameIds()) {
      resolve(pending, PermissionDecision.cancel(), Outcome.AMBIGUOUS);
      return Admission.REFUSED;
    }
    waiting.addLast(pending);
    return waiting.size() == 1 ? Admission.FIRST : Admission.QUEUED;
  }

  int size() {
    return waiting.size();
  }

  Pending first() {
    return waiting.peekFirst();
  }

  boolean isFirst(Pending pending) {
    return pending != null && pending == first();
  }

  Review review() {
    return review;
  }

  /// The host queues the timer while building the card and confirms installation separately.
  Optional<Reading> startReading(Pending pending) {
    if (!isFirst(pending) || reading != null || review == Review.CHANGED || review == Review.READY)
      return Optional.empty();
    reading = new Reading();
    return Optional.of(reading);
  }

  void displayed(Pending pending) {
    if (isFirst(pending) && reading != null) reading.displayed = true;
  }

  /// A timer can outlive a request or the version it was drawn from. It can finish reading only for
  /// its own card and only if that card was installed successfully.
  boolean read(Reading ticket) {
    if (ticket == null || ticket != reading) return false;
    reading = null;
    if (!ticket.displayed) return false;
    review = Review.READY;
    return true;
  }

  boolean changed(Pending pending) {
    if (!isFirst(pending) || review == Review.CHANGED) return false;
    review = Review.CHANGED;
    reading = null;
    return true;
  }

  boolean showChange(Pending pending) {
    if (!isFirst(pending) || review != Review.CHANGED) return false;
    review = Review.READING_CHANGE;
    return true;
  }

  static boolean rejects(PermissionOption option) {
    return option.kind().startsWith("reject");
  }

  private static boolean permanentApproval(PermissionOption option) {
    return option.kind().equals("allow_always");
  }

  boolean answer(Pending pending, PermissionOption option) {
    if (!isFirst(pending) || !pending.request.options().contains(option)) return false;
    if (permanentApproval(option) || (review != Review.READY && !rejects(option))) return false;
    advance();
    resolve(pending, PermissionDecision.select(option.id()), outcomeOf(option));
    return true;
  }

  boolean deny(Pending pending) {
    if (!isFirst(pending)) return false;
    advance();
    resolve(pending, PermissionDecision.cancel(), Outcome.DENIED);
    return true;
  }

  void cancelAll() {
    for (var pending : waiting) resolve(pending, PermissionDecision.cancel(), Outcome.CANCELLED);
    waiting.clear();
    resetReview();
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
    resetReview();
  }

  private void resetReview() {
    review = Review.READING;
    reading = null;
  }

  private void resolve(Pending pending, PermissionDecision decision, Outcome outcome) {
    // Completing the future can send the decision to the agent immediately.
    record.accept(new Resolution(pending.request, outcome));
    pending.answer.complete(decision);
  }
}
