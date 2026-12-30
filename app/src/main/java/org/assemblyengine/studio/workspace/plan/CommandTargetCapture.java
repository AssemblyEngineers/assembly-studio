package org.assemblyengine.studio.workspace.plan;

import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Fixes the plan or receipt a command acts on, with its version, at the moment the command is
/// chosen, so a catalog published while its form is open cannot move it to another version.
///
/// An inspection still on display takes precedence over the catalog for the plan it shows, since it
/// is what the builder looked at while a different selection may be being read.
public final class CommandTargetCapture {
  private final SiteScope scope;
  private final SavedPlanDisplay display;
  private final PlanStanding standing;
  private final ReceiptSummary receipts;

  public CommandTargetCapture(
      SiteScope scope, SavedPlanDisplay display, PlanStanding standing, ReceiptSummary receipts) {
    this.scope = scope;
    this.display = display;
    this.standing = standing;
    this.receipts = receipts;
  }

  /// The target of the command `form` for the plan or receipt `id`, or null with no id.
  public @Nullable CommandTarget target(CommandForm form, @Nullable String id) {
    if (id == null) return null;
    if (form.readsPlanTarget()) {
      // Staging takes its source from the catalog. Plan actions can also come from an
      // inspection still on display while a different selection is being read.
      var displayed = form.usesPlan() ? display.displayed(id) : null;
      return displayed != null
          ? new CommandTarget(scope, id, displayed.manifestFingerprint())
          : catalogPlan(standing.freshness(), id);
    }
    var version = id.equals(display.selectedReceiptId()) ? receipts.version(id) : null;
    return new CommandTarget(scope, id, version);
  }

  /// Why Check can't take the receipt `id`, by what the summary on show read of it, or null. Only
  /// the selected receipt has been read, so any other receipt is left to the command.
  public @Nullable String checkRefusal(@Nullable String id) {
    return id != null && id.equals(display.selectedReceiptId()) ? receipts.checkRefusal(id) : null;
  }

  /// The plan `id` at the version the publication `freshness` gives it, or null with no id.
  public @Nullable CommandTarget catalogPlan(PlanFreshness freshness, @Nullable String id) {
    return id == null ? null : new CommandTarget(scope, id, freshness.planVersion(id));
  }
}
