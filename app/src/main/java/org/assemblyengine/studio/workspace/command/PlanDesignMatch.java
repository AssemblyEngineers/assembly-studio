package org.assemblyengine.studio.workspace.command;

import org.jspecify.annotations.Nullable;

/// What Studio can say about one saved plan and the files currently on disk.
public enum PlanDesignMatch {
  CONFIRMED(true, "The saved design inputs match the ones confirmed for this plan."),
  LEGACY_SOURCE(
      true,
      "The design files match the ones confirmed for this plan. Studio compared the site lock by file date only."),
  SAME_MODEL(true, "This plan and the confirmed plan record the same engine model ID."),
  DATES(
      true, "No design file was saved after this plan was made. Studio compared file dates only."),
  NEWER_FILES(
      false,
      "A design file was saved after this plan was made, so the plan may not match the design. Studio compared file dates only."),
  CHANGED(false, "Saved design inputs differ from those used by this plan."),
  UNCONFIRMED(false, "Create plan finished, but Studio couldn’t confirm its saved design inputs."),
  UNREADABLE(false, "Studio couldn’t read all the saved inputs used by this plan."),
  CHECKING(false, "Studio is checking this plan against the saved design."),
  UNKNOWN(false, "Studio couldn’t check this plan against the saved design.");

  private final boolean current;
  private final String note;

  PlanDesignMatch(boolean current, String note) {
    this.current = current;
    this.note = note;
  }

  public boolean current() {
    return current;
  }

  boolean confirmed() {
    return this == CONFIRMED || this == LEGACY_SOURCE;
  }

  public String note() {
    return note;
  }

  public @Nullable PlanOutOfDate issue() {
    if (current) return null;
    return switch (this) {
      case CHANGED -> PlanOutOfDate.DESIGN;
      case NEWER_FILES -> PlanOutOfDate.design(PlanOutOfDate.DESIGN_MAY_DIFFER, note);
      case CHECKING -> PlanOutOfDate.design(PlanOutOfDate.CHECKING_DESIGN, note);
      default -> PlanOutOfDate.design(PlanOutOfDate.DESIGN_UNCHECKED, note);
    };
  }
}
