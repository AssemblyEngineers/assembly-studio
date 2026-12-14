package org.assemblyengine.studio.workspace;

/// Builder-facing explanation and one repair, with verbatim details kept out of the main line.
///
/// A stop that names a setting offers that setting's own action first, and may also offer to show
/// where it stopped as a quieter `secondary` link.
record DesignMessage(Kind kind, String text, String details, Action action, Action secondary) {
  DesignMessage(Kind kind, String text, String details, Action action) {
    this(kind, text, details, action, null);
  }

  enum Kind {
    STATE("solve", "text-secondary"),
    WARNING("warning", "warning-text"),
    FINDING("error", "danger-text"),
    PROBLEM("error", "danger-text"),
    STOP("warning", "warning-text"),
    EARLIER_STOP("warning", "text-secondary");

    final String icon;
    final String token;

    Kind(String icon, String token) {
      this.icon = icon;
      this.token = token;
    }

    boolean stop() {
      return this == STOP || this == EARLIER_STOP;
    }
  }

  /// @param description what the action does in full, for its tooltip, when the label is short for
  ///   it, or null
  record Action(String id, String label, Runnable run, String description) {
    Action(String id, String label, Runnable run) {
      this(id, label, run, null);
    }
  }
}
