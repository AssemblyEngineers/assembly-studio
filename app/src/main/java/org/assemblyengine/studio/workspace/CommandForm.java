package org.assemblyengine.studio.workspace;

/// Which saved artifact a form consumes. A missing explicit target is never interchangeable with a
/// default, even if the site now has only one other choice.
enum CommandForm {
  PLAN,
  FETCH,
  NOTE,
  RENDER,
  DRY_RUN,
  APPLY,
  CHECK,
  ROLLBACK;

  boolean usesPlan() {
    return switch (this) {
      case NOTE, RENDER, DRY_RUN, APPLY -> true;
      case PLAN, FETCH, CHECK, ROLLBACK -> false;
    };
  }

  String refusal(String id, CommandDefaults available) {
    if (id == null) return null;
    if (usesPlan())
      return available.plans().contains(id) ? null : "The selected plan is no longer available.";
    if (this != CHECK && this != ROLLBACK)
      throw new IllegalArgumentException(this + " takes no saved artifact");
    if (!available.receipts().contains(id))
      return "The selected receipt is no longer available. Choose a saved receipt.";
    if (this == CHECK && !available.checkable(id)) return CommandDefaults.NOT_CHECKABLE;
    if (this == ROLLBACK && !available.rollbackReceipts().contains(id))
      return "This receipt cannot be rolled back. Choose a completed Apply that has not been rolled back.";
    return null;
  }

  CommandDefaults select(String id, CommandDefaults available) {
    if (id == null) return available;
    var reason = refusal(id, available);
    if (reason != null) throw new IllegalArgumentException(reason);
    return usesPlan() ? available.selected(id, null) : available.selected(null, id);
  }
}
