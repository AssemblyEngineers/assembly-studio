package org.assemblyengine.studio.workspace.site;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.ReduceMotion;
import org.jspecify.annotations.Nullable;

/// Connects built-in action IDs to the open site's owners. A binding keeps a command and its
/// availability check together. Targets and availability are resolved at invocation.
public final class CommandBindings {
  private enum Target {
    PLAN,
    RECEIPT,
    NONE
  }

  private record Binding(
      Target target,
      Consumer<@Nullable String> invoke,
      Supplier<@Nullable String> reason,
      BiFunction<@Nullable String, @Nullable String, @Nullable String> checkTarget) {
    @Nullable String dispatch(@Nullable String plan, @Nullable String receipt) {
      String id =
          switch (target) {
            case PLAN -> plan;
            case RECEIPT -> receipt;
            case NONE -> null;
          };
      String unavailable = reason.get();
      String refusal = checkTarget.apply(id, unavailable);
      if (refusal == null && unavailable != null) return unavailable;
      if (refusal == null) invoke.accept(id);
      return refusal;
    }
  }

  private final Map<String, Binding> bindings = new HashMap<>();

  /// Starts with the commands that answer the same in every window. Reduce motion is one setting
  /// for the whole application, so a workspace offers it without a handler of its own.
  public CommandBindings() {
    bind(ReduceMotion.ID, ReduceMotion::toggle, ReduceMotion::unavailableReason);
  }

  public void bind(String id, Runnable invoke) {
    bind(id, invoke, () -> null);
  }

  public void bind(String id, Runnable invoke, Supplier<@Nullable String> reason) {
    Objects.requireNonNull(invoke);
    register(id, Target.NONE, ignored -> invoke.run(), reason, (target, refusal) -> refusal);
  }

  public void bindReceipt(
      String id, Consumer<@Nullable String> invoke, Supplier<@Nullable String> reason) {
    register(id, Target.RECEIPT, invoke, reason, (receipt, refusal) -> refusal);
  }

  /// The toolbar, plan list and comparison can target different plans. Resolve the destination at
  /// the caller and pass that exact ID into the command that opens the review.
  public void bindPlan(
      String id, Consumer<@Nullable String> invoke, Supplier<@Nullable String> reason) {
    bindPlan(id, invoke, reason, (plan, refusal) -> refusal);
  }

  /// A menu asks about the command in general. An invocation can have a stricter refusal for its
  /// particular plan, even when that plan is different from the one selected in the list.
  public void bindPlan(
      String id,
      Consumer<@Nullable String> invoke,
      Supplier<@Nullable String> reason,
      BiFunction<@Nullable String, @Nullable String, @Nullable String> checkPlan) {
    register(id, Target.PLAN, invoke, reason, checkPlan);
  }

  private void register(
      String id,
      Target target,
      Consumer<@Nullable String> invoke,
      Supplier<@Nullable String> reason,
      BiFunction<@Nullable String, @Nullable String, @Nullable String> checkTarget) {
    Actions.get(id);
    var binding =
        new Binding(
            target,
            Objects.requireNonNull(invoke),
            Objects.requireNonNull(reason),
            Objects.requireNonNull(checkTarget));
    if (bindings.putIfAbsent(id, binding) != null) {
      throw new IllegalArgumentException("Two handlers for " + id);
    }
  }

  public void delegate(
      Consumer<String> invoke, Function<String, @Nullable String> reason, String... ids) {
    for (var id : ids) bind(id, () -> invoke.accept(id), () -> reason.apply(id));
  }

  public void unavailable(String reason, String... ids) {
    Objects.requireNonNull(reason);
    delegate(
        id -> {
          throw new IllegalStateException(reason);
        },
        id -> reason,
        ids);
  }

  public void verifyCoverage() {
    for (var action : Actions.all()) {
      if (!bindings.containsKey(action.id())) {
        throw new IllegalStateException("Missing workspace binding for " + action.id());
      }
    }
  }

  public @Nullable String unavailableReason(String id) {
    var binding = bindings.get(id);
    if (binding != null) return binding.reason().get();
    Actions.get(id);
    return "This workspace is still opening.";
  }

  /// Availability can change while a menu or the command palette is open.
  public @Nullable String dispatch(String id, @Nullable String plan, @Nullable String receipt) {
    var binding = bindings.get(id);
    return binding == null ? unavailableReason(id) : binding.dispatch(plan, receipt);
  }
}
