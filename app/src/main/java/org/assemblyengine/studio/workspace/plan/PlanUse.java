package org.assemblyengine.studio.workspace.plan;

import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.PlanEvidence;

/// Read and catalog rules for the requested plan. The workspace supplies the command target and
/// read state, and [PlanEvidence] supplies decisions based on the plan's contents. A previous
/// complete inspection still supplies evidence while the plan is being read again.
public record PlanUse(String id, PlanEvidence inspection, boolean reading) {
  public static final String READING_PLAN = "Studio is reading this plan.";
  static final String PLAN_NEEDS_ATTENTION =
      "This plan needs attention: its manifest can’t be read or records findings that prevent"
          + " Apply.";

  boolean readWhole() {
    return inspection != null && inspection.readProblem() == null;
  }

  public boolean waitingForRead() {
    return reading && !readWhole();
  }

  public boolean omitRender() {
    return inspection != null && inspection.renderReason(null) != null;
  }

  /// Dispatch keeps the refusal from inspection or the command itself. The catalog is the fallback
  /// before a complete read. A pending read only delays the toolbar step, so dispatch does not
  /// depend on which plan the pane is loading.
  public String applyPreflight(String reason, SiteArtifacts.Snapshot catalog) {
    if (reason != null || id == null || readWhole()) return reason;
    for (var saved : catalog.plans())
      if (saved.id().equals(id) && !saved.clearOfBlockingFindings()) return PLAN_NEEDS_ATTENTION;
    return null;
  }
}
