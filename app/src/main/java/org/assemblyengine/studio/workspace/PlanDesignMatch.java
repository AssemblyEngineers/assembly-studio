package org.assemblyengine.studio.workspace;

/// What Studio can say about one saved plan and the files currently on disk.
enum PlanDesignMatch {
  CONFIRMED(true, "Matches the saved design inputs from the last Create plan."),
  LEGACY_SOURCE(
      true, "The design files match the last Create plan. The site lock was checked by file date."),
  SAME_MODEL(true, "Same model as the plan confirmed by Create plan."),
  DATES(true, "No saved design inputs are newer than this plan. Checked by file date."),
  NEWER_FILES(false, "A saved design input is newer than this plan."),
  CHANGED(false, "Saved design inputs differ from those used by this plan."),
  UNCONFIRMED(false, "Create plan finished, but Studio could not confirm its saved design inputs."),
  UNREADABLE(false, "Studio could not read all the saved inputs used by this plan."),
  CHECKING(false, "Studio is checking this plan against the saved design."),
  UNKNOWN(false, "Studio could not check this plan against the saved design.");

  private final boolean current;
  private final String note;

  PlanDesignMatch(boolean current, String note) {
    this.current = current;
    this.note = note;
  }

  boolean current() {
    return current;
  }

  boolean confirmed() {
    return this == CONFIRMED || this == LEGACY_SOURCE;
  }

  String note() {
    return note;
  }

  PlanOutOfDate issue() {
    if (current) return null;
    return switch (this) {
      case CHANGED, NEWER_FILES -> PlanOutOfDate.DESIGN;
      default -> PlanOutOfDate.unchecked(note);
    };
  }
}
