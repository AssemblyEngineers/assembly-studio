package org.assemblyengine.studio.workspace.plan;

import java.util.Objects;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.jspecify.annotations.Nullable;

/// The saved detail has one subject. A plan can be selected before its inspection reaches the pane,
/// leaving the previous plan's provenance on display. A receipt takes over the detail immediately.
/// Each explicit choice has its own identity, even when reopening the same ID.
public final class SavedArtifactSelection {
  sealed interface Subject permits Plan, Receipt {
    String id();
  }

  public enum PlanPresentation {
    SUMMARY,
    INSPECTION
  }

  public record Plan(String id, PlanPresentation presentation) implements Subject {}

  record Receipt(String id) implements Subject {}

  private @Nullable Subject subject;
  private @Nullable PlanProvenance displayedPlan;
  private boolean receiptRefreshQueued;

  @Nullable Subject subject() {
    return subject;
  }

  boolean isCurrent(Subject choice) {
    return subject == choice;
  }

  Plan selectPlan(String id, PlanPresentation presentation) {
    var plan = new Plan(Objects.requireNonNull(id), Objects.requireNonNull(presentation));
    subject = plan;
    receiptRefreshQueued = false;
    return plan;
  }

  Receipt selectReceipt(String id) {
    var receipt = new Receipt(Objects.requireNonNull(id));
    subject = receipt;
    displayedPlan = null;
    receiptRefreshQueued = false;
    return receipt;
  }

  /// Returning the preview to the design retires its plan without closing a receipt on display.
  boolean leavePlan() {
    if (subject instanceof Receipt) return false;
    subject = null;
    displayedPlan = null;
    return true;
  }

  @Nullable PlanProvenance displayedPlan() {
    return displayedPlan;
  }

  boolean publishPlan(Plan choice, PlanProvenance inspected) {
    if (!isCurrent(choice)) return false;
    if (!choice.id().equals(inspected.id()))
      throw new IllegalArgumentException("The inspection belongs to another plan");
    displayedPlan = inspected;
    return true;
  }

  /// A catalog can replace the default or ask for a reread of the chosen plan's files. It has no
  /// authority to choose a different detail while a receipt or an inspected plan is selected.
  @Nullable Plan followPlanCatalog(
      @Nullable String preferred,
      boolean preferredReadWhole,
      @Nullable String selectedVersion,
      boolean readingPlan) {
    if (subject instanceof Receipt) return null;
    if (subject instanceof Plan plan) {
      if (!readingPlan && displayedPlanReplaced(plan, selectedVersion)) return plan;
      if (plan.presentation() == PlanPresentation.INSPECTION) return null;
      if (plan.id().equals(preferred) && (readingPlan || preferredReadWhole)) return null;
    }
    return preferred == null ? null : selectPlan(preferred, PlanPresentation.SUMMARY);
  }

  private boolean displayedPlanReplaced(Plan selected, @Nullable String version) {
    return displayedPlan != null
        && selected.id().equals(displayedPlan.id())
        && !Objects.equals(displayedPlan.manifestFingerprint(), version);
  }

  /// Publish a pending receipt read before following the catalog. Repeated publications need only
  /// one follow-up, and choosing another subject retires it.
  boolean refreshReceiptNow(boolean reading) {
    if (!(subject instanceof Receipt)) return false;
    receiptRefreshQueued = reading;
    return !reading;
  }

  boolean takeReceiptRefresh(Receipt receipt) {
    if (!isCurrent(receipt) || !receiptRefreshQueued) return false;
    receiptRefreshQueued = false;
    return true;
  }
}
