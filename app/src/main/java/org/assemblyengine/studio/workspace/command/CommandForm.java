package org.assemblyengine.studio.workspace.command;

import java.util.Objects;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.jspecify.annotations.Nullable;

/// Which saved artifact a form consumes. A missing explicit target is never interchangeable with a
/// default, even if the site now has only one other choice.
public enum CommandForm {
  PLAN,
  FETCH,
  NOTE,
  RENDER,
  DRY_RUN,
  APPLY,
  CHECK,
  ROLLBACK;

  public static final String PLAN_MISSING = "The selected plan is no longer available.";
  private static final String RECEIPT_MISSING =
      "The selected applied change is no longer available. Choose another.";
  private static final String ROLLBACK_UNAVAILABLE =
      "This change cannot be rolled back. Choose a completed Apply that has not been rolled back.";

  public record Selection(
      CommandDefaults choices,
      @Nullable String refusal,
      @Nullable CommandTarget target,
      PlanInspection.@Nullable Result plan) {
    Selection(CommandDefaults choices, @Nullable String refusal) {
      this(choices, refusal, null, null);
    }
  }

  public boolean usesPlan() {
    return switch (this) {
      case NOTE, RENDER, DRY_RUN, APPLY -> true;
      case PLAN, FETCH, CHECK, ROLLBACK -> false;
    };
  }

  /// Planning can take a saved plan as the source of options, without consuming it as an artifact.
  public boolean readsPlanTarget() {
    return this == PLAN || usesPlan();
  }

  /// Read under the site lease, immediately before the worker starts the frozen command. Only a
  /// deliberate new choice may replace the version passed in by another surface.
  public @Nullable String recheck(CommandTarget target) {
    if (target.scope().world() != null) {
      try {
        target.scope().checkCurrent();
      } catch (java.io.IOException | SecurityException unavailable) {
        return selectionChangedReason();
      }
      if (!readsPlanTarget()) {
        var result = inspectReceipt(target);
        if (this == CHECK) return checkReceiptRefusal(target, result, selectionChangedReason());
        if (result.receipt() == null || target.changed(result.version()))
          return selectionChangedReason();
        return ReceiptEligibility.rollbackReason(result.receipt());
      }
      var plan = inspectPlan(target);
      if (plan.manifest() == null
          || (plan.manifest().historical() && !acceptsHistoricalPlan())
          || target.changed(plan.version())) return selectionChangedReason();
      return null;
    }
    if (this == CHECK) {
      // Picker choices may have no inspected version, but still need a fresh receipt and request.
      var result = ReceiptInspection.inspect(target.site(), target.id());
      return checkReceiptRefusal(target, result, selectionChangedReason());
    }
    if (target.version() == null) return null;
    var current =
        readsPlanTarget()
            ? PlanInspection.inspect(target.site(), target.id()).version()
            : ReceiptInspection.inspect(target.site(), target.id()).version();
    return target.changed(current) ? selectionChangedReason() : null;
  }

  public String selectionChangedReason() {
    return readsPlanTarget()
        ? "This plan changed. Choose it again or choose another plan."
        : "The file recording this change was modified. Choose the change again or choose another.";
  }

  @Nullable String refusal(@Nullable String id, CommandDefaults available) {
    if (id == null) return null;
    var missing = missing(id, available);
    if (missing != null) return missing;
    if (this == CHECK) return available.receipts().checkRefusal(id);
    if (this == ROLLBACK && !available.receipts().rollbackIds().contains(id))
      return ROLLBACK_UNAVAILABLE;
    return null;
  }

  private @Nullable String missing(String id, CommandDefaults available) {
    if (readsPlanTarget()) return available.plans().ids().contains(id) ? null : PLAN_MISSING;
    if (this != CHECK && this != ROLLBACK)
      throw new IllegalArgumentException(this + " does not take a plan or receipt.");
    return available.receipts().all().ids().contains(id) ? null : RECEIPT_MISSING;
  }

  CommandDefaults select(@Nullable String id, CommandDefaults available) {
    if (id == null) return available;
    var reason = refusal(id, available);
    if (reason != null) throw new IllegalArgumentException(reason);
    if (this == PLAN) return available;
    return usesPlan() ? available.selected(id, null) : available.selected(null, id);
  }

  /// Runs after the picker read. The requested ID must still denote an eligible artifact in this
  /// site, and a surface that showed a version must still be looking at the same saved bytes.
  Selection readTarget(@Nullable CommandTarget target, CommandDefaults available) {
    if (available.scope().world() != null && usesPlan() && available.plans().ids().isEmpty())
      return new Selection(available, PLAN_MISSING);
    if (target == null) return new Selection(available, null);
    if (!target.scope().sameScope(available.scope())) {
      if (available.scope().world() != null)
        return new Selection(
            available,
            readsPlanTarget()
                ? "This plan belongs to another world or assembly."
                : "This applied change belongs to another world or assembly.");
      var reason =
          readsPlanTarget()
              ? "This plan belongs to another site."
              : "This applied change belongs to another site.";
      return new Selection(available, reason);
    }
    // Discovery can fail because of another receipt. Only a direct read can say whether the
    // explicitly selected receipt is missing or unreadable in that case.
    var missing = this == ROLLBACK ? null : missing(target.id(), available);
    if (missing != null) return new Selection(available, missing);
    return readsPlanTarget() ? readPlan(target, available) : readReceipt(target, available);
  }

  private boolean acceptsHistoricalPlan() {
    return this == RENDER || this == NOTE;
  }

  private static ReceiptInspection.Result inspectReceipt(CommandTarget target) {
    var world = target.scope().world();
    return world == null
        ? ReceiptInspection.inspect(target.site(), target.id())
        : ReceiptInspection.inspect(world, target.id());
  }

  private static PlanInspection.Result inspectPlan(CommandTarget target) {
    var world = target.scope().world();
    return world == null
        ? PlanInspection.inspect(target.site(), target.id())
        : PlanInspection.inspect(world, target.id());
  }

  private Selection readPlan(CommandTarget target, CommandDefaults available) {
    var plan = inspectPlan(target);
    if (plan.status() == PlanInspection.Status.ABSENT)
      return new Selection(available, PLAN_MISSING);
    if (plan.manifest() == null) return new Selection(available, PlanEvidence.readReason(plan));
    if (plan.manifest().historical() && !acceptsHistoricalPlan())
      return new Selection(
          available,
          this == PLAN
              ? "Create a new plan before changing the stage limit."
              : "This plan was imported. Create a new plan for this assembly.");
    if (target.changed(plan.version()))
      return new Selection(
          available, "This plan changed. Read it again before opening the command.");
    return new Selection(
        select(target.id(), available), null, target.inspected(plan.version()), plan);
  }

  private Selection readReceipt(CommandTarget target, CommandDefaults available) {
    // Only Roll back depends on other receipts. Read the requested receipt after the store scan
    // so its own kind and version are taken from the latest target read.
    var world = target.scope().world();
    var relationships =
        this != ROLLBACK
            ? null
            : world == null
                ? ReceiptStoreInspection.inspect(target.site())
                : ReceiptStoreInspection.inspect(world);
    var result = inspectReceipt(target);
    if (result.receipt() == null)
      return new Selection(available, ReceiptEligibility.readReason(result));
    if (this == CHECK) return readCheckReceipt(target, available, result);
    if (target.changed(result.version()))
      return new Selection(
          available,
          "The file recording this change was modified. Read it again before opening the command.");
    if (relationships != null) {
      var reason = ReceiptEligibility.rollbackReason(result.receipt());
      if (reason != null) return new Selection(available, reason);
      var storeProblem = relationships.rollbackStoreProblem();
      if (storeProblem != null) return new Selection(available, storeProblem);
      if (!relationships.rollbackCandidates().contains(target.id()))
        return new Selection(available, ROLLBACK_UNAVAILABLE);
    }
    var refusal = refusal(target.id(), available);
    return refusal == null
        ? new Selection(
            available.selected(null, target.id()), null, target.inspected(result.version()), null)
        : new Selection(available, refusal);
  }

  private Selection readCheckReceipt(
      CommandTarget target, CommandDefaults available, ReceiptInspection.Result result) {
    var refusal =
        checkReceiptRefusal(
            target,
            result,
            "The file recording this change was modified. Read it again before opening the"
                + " command.");
    if (refusal != null) return new Selection(available, refusal);
    // The targeted read can be newer than the headers read for the picker.
    // readReceipt has already returned when there is no receipt.
    var receipt = Objects.requireNonNull(result.receipt());
    var current =
        available.withReceipts(
            available.receipts().withStatus(target.id(), receipt.recordedStatus()));
    return new Selection(
        current.selected(null, target.id()), null, target.inspected(result.version()), null);
  }

  private static @Nullable String checkReceiptRefusal(
      CommandTarget target, ReceiptInspection.Result result, String changedReason) {
    // A readable ineligible state gives a more useful refusal than the version alone.
    if (result.receipt() != null) {
      var status = result.receipt().recordedStatus();
      var world = target.scope().world();
      if (world != null) {
        var effective = ReceiptStoreInspection.inspect(world).effectiveStatus(target.id());
        if (effective == null) return "Studio couldn’t verify this change in world history.";
        var reason = ReceiptEligibility.checkReason(effective);
        if (reason != null) return reason;
        if (!effective.equals(status)) return changedReason;
      }
      var refusal = ReceiptEligibility.checkReason(status);
      if (refusal != null) return refusal;
    }
    return target.changed(result.version()) ? changedReason : ReceiptEligibility.readReason(result);
  }
}
