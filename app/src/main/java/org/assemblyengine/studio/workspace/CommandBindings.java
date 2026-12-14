package org.assemblyengine.studio.workspace;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.Actions;

/// Connects built-in action IDs to the open site's owners. A binding keeps a command and its
/// availability check together. Neither the selected plan nor the result of a check is cached.
final class CommandBindings {
  private record Binding(
      Consumer<String> invoke,
      Supplier<String> reason,
      BiFunction<String, String, String> checkPlan) {
    String dispatch(String plan) {
      String unavailable = reason.get();
      String refusal = checkPlan.apply(plan, unavailable);
      if (refusal == null && unavailable != null) return unavailable;
      if (refusal == null) invoke.accept(plan);
      return refusal;
    }
  }

  private final Map<String, Binding> bindings = new HashMap<>();

  void bind(String id, Runnable invoke) {
    bind(id, invoke, () -> null);
  }

  void bind(String id, Runnable invoke, Supplier<String> reason) {
    Objects.requireNonNull(invoke);
    bindPlan(id, ignored -> invoke.run(), reason);
  }

  /// The toolbar, plan list and comparison can target different plans. Resolve the destination at
  /// the caller and pass that exact ID into the command that opens the review.
  void bindPlan(String id, Consumer<String> invoke, Supplier<String> reason) {
    bindPlan(id, invoke, reason, (plan, refusal) -> refusal);
  }

  /// A menu asks about the command in general. An invocation can have a stricter refusal for its
  /// particular plan, even when that plan is different from the one selected in the list.
  void bindPlan(
      String id,
      Consumer<String> invoke,
      Supplier<String> reason,
      BiFunction<String, String, String> checkPlan) {
    Actions.get(id);
    var binding =
        new Binding(
            Objects.requireNonNull(invoke),
            Objects.requireNonNull(reason),
            Objects.requireNonNull(checkPlan));
    if (bindings.putIfAbsent(id, binding) != null) {
      throw new IllegalArgumentException("Two handlers for " + id);
    }
  }

  void delegate(Consumer<String> invoke, Function<String, String> reason, String... ids) {
    for (var id : ids) bind(id, () -> invoke.accept(id), () -> reason.apply(id));
  }

  void unavailable(String reason, String... ids) {
    Objects.requireNonNull(reason);
    delegate(
        id -> {
          throw new IllegalStateException(reason);
        },
        id -> reason,
        ids);
  }

  void verifyCoverage() {
    for (var action : Actions.all()) {
      if (!bindings.containsKey(action.id())) {
        throw new IllegalStateException("Missing workspace binding for " + action.id());
      }
    }
  }

  String unavailableReason(String id) {
    var binding = bindings.get(id);
    if (binding != null) return binding.reason().get();
    Actions.get(id);
    return "This workspace is still opening.";
  }

  /// Availability can change while a menu or the command palette is open.
  String dispatch(String id, String plan) {
    var binding = bindings.get(id);
    return binding == null ? unavailableReason(id) : binding.dispatch(plan);
  }
}
